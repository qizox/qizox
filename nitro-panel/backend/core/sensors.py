"""Live CPU / memory / disk / network / temperature readings from real sources."""
from __future__ import annotations

import json
import threading
import time
import urllib.request

import psutil

from . import winapi
from .sysinfo import cpu_base_mhz, cpu_model, disk_media_map
from .util import IS_WINDOWS, as_list, powershell_json


# ---------------------------------------------------------------------------
# CPU
# ---------------------------------------------------------------------------
class CpuMonitor:
    def __init__(self):
        psutil.cpu_percent(percpu=True)  # prime
        self._perf = winapi.PdhQuery({"perf": r"\Processor Information(_Total)\% Processor Performance"}) if IS_WINDOWS else None
        self.base_mhz = cpu_base_mhz()

    def read(self) -> dict:
        per = psutil.cpu_percent(percpu=True)
        total = sum(per) / len(per) if per else None
        freq_mhz = None
        freq_source = None
        if self._perf and self._perf.ok and self.base_mhz:
            vals = self._perf.collect().get("perf") or {}
            v = vals.get("_Total")
            if v:
                # Same calculation Task Manager uses for "Speed"
                freq_mhz = self.base_mhz * v / 100.0
                freq_source = "Processor Performance counter"
        if freq_mhz is None:
            try:
                f = psutil.cpu_freq()
                if f and f.current:
                    freq_mhz = f.current
                    freq_source = "psutil"
            except Exception:
                pass
        try:
            stats = psutil.cpu_stats()
            ctx = stats.ctx_switches
        except Exception:
            ctx = None
        return {
            "model": cpu_model(),
            "usage": total,
            "per_core": per,
            "cores_physical": psutil.cpu_count(logical=False),
            "cores_logical": psutil.cpu_count(),
            "freq_mhz": freq_mhz,
            "freq_source": freq_source,
            "base_mhz": self.base_mhz,
            "ctx_switches": ctx,
            "process_count": len(psutil.pids()),
        }


# ---------------------------------------------------------------------------
# CPU temperature (best effort, clearly labelled source)
# ---------------------------------------------------------------------------
class CpuTempMonitor:
    """Windows does not expose CPU die temperature to normal programs.

    Sources tried:
      * LibreHardwareMonitor / OpenHardwareMonitor (if the user runs it): WMI namespace or the
        LHM "Remote web server" (http://localhost:8085/data.json).
      * ACPI thermal zone performance counter (motherboard zone, NOT the CPU die; often static).
      * psutil.sensors_temperatures (Linux/macOS development).
    """

    def __init__(self):
        self.lock = threading.Lock()
        self.value: float | None = None
        self.source: str | None = None
        self.note: str | None = None
        self.zones: dict[str, float] = {}
        self._wmi_ns: str | None = None
        self._wmi_checked = 0.0
        self._last_wmi = 0.0
        self._tz = winapi.PdhQuery({"tz": r"\Thermal Zone Information(*)\High Precision Temperature"}) if IS_WINDOWS else None

    def refresh(self) -> None:
        val, src, note = None, None, None
        # 1. LibreHardwareMonitor web server
        lhm = self._lhm_web()
        if lhm is not None:
            val, src = lhm, "LibreHardwareMonitor (web server)"
        # 2. LHM/OHM WMI (detected at start + every 5 min, queried every 10s; PowerShell is relatively expensive)
        if val is None and IS_WINDOWS:
            now = time.time()
            if self._wmi_ns is None and (self._wmi_checked == 0.0 or now - self._wmi_checked > 300):
                self._wmi_checked = now
                self._wmi_ns = self._detect_wmi()
            if self._wmi_ns and now - self._last_wmi > 10:
                self._last_wmi = now
                v = self._wmi_read(self._wmi_ns)
                if v is not None:
                    self._wmi_cached = v
                else:
                    self._wmi_ns = None
            if self._wmi_ns and getattr(self, "_wmi_cached", None) is not None:
                val, src = self._wmi_cached, f"{self._wmi_ns.split('/')[-1]} (WMI)"
        # 3. ACPI thermal zones (performance counter)
        zones = {}
        if self._tz and self._tz.ok:
            raw = self._tz.collect().get("tz") or {}
            for name, tenth_k in raw.items():
                c = tenth_k / 10.0 - 273.15
                if -20 < c < 125:
                    zones[name] = round(c, 1)
        if val is None and zones:
            val = max(zones.values())
            src = "ACPI thermal zone"
            note = "Motherboard ACPI thermal zone - an approximation, not the CPU die sensor. For accurate CPU temperature run LibreHardwareMonitor."
        # 4. psutil (non-Windows)
        if val is None and hasattr(psutil, "sensors_temperatures"):
            try:
                temps = psutil.sensors_temperatures() or {}
                for key in ("coretemp", "k10temp", "zenpower", "cpu_thermal", "acpitz"):
                    if temps.get(key):
                        entries = temps[key]
                        pkg = [e.current for e in entries if "package" in (e.label or "").lower() or "tctl" in (e.label or "").lower()]
                        val = pkg[0] if pkg else max(e.current for e in entries)
                        src = f"psutil:{key}"
                        break
            except Exception:
                pass
        if val is None:
            note = "Unavailable - Windows does not expose CPU temperature without a sensor driver. Run LibreHardwareMonitor (free, open source) and NITRO PANEL will read it automatically."
        with self.lock:
            self.value, self.source, self.note, self.zones = val, src, note, zones

    def snapshot(self) -> dict:
        with self.lock:
            return {"temp_c": self.value, "source": self.source, "note": self.note, "zones": self.zones}

    @staticmethod
    def _lhm_web() -> float | None:
        try:
            with urllib.request.urlopen("http://127.0.0.1:8085/data.json", timeout=0.4) as r:
                tree = json.loads(r.read().decode("utf-8", "replace"))
        except Exception:
            return None
        best = None

        def walk(node, in_cpu=False):
            nonlocal best
            text = (node.get("Text") or "")
            img = (node.get("ImageURL") or "")
            cpu_here = in_cpu or "cpu" in img.lower()
            if cpu_here and node.get("Value") and "°C" in str(node.get("Value")):
                label = text.lower()
                try:
                    v = float(str(node["Value"]).replace("°C", "").replace(",", ".").strip())
                except ValueError:
                    v = None
                if v is not None and ("package" in label or "tctl" in label or "tdie" in label or "core (" in label):
                    best = v if best is None else max(best, v)
            for ch in node.get("Children") or []:
                walk(ch, cpu_here)

        walk(tree)
        return best

    @staticmethod
    def _detect_wmi() -> str | None:
        data = powershell_json(
            "$r=@(); foreach($n in 'root/LibreHardwareMonitor','root/OpenHardwareMonitor'){ try { $null = Get-CimInstance -Namespace $n -ClassName Sensor -ErrorAction Stop | Select-Object -First 1; $r += $n } catch {} }; $r | ConvertTo-Json -Compress",
            timeout=15,
        )
        found = as_list(data)
        return found[0] if found else None

    @staticmethod
    def _wmi_read(ns: str) -> float | None:
        data = powershell_json(
            f"Get-CimInstance -Namespace {ns} -ClassName Sensor | Where-Object {{ $_.SensorType -eq 'Temperature' -and $_.Identifier -match 'cpu' }} | Select-Object Name,Value | ConvertTo-Json -Compress",
            timeout=15,
        )
        vals = []
        for s in as_list(data):
            name = (s.get("Name") or "").lower()
            if any(k in name for k in ("package", "tctl", "tdie", "core max", "core average")):
                try:
                    vals.append(float(s.get("Value")))
                except (TypeError, ValueError):
                    pass
        if not vals:
            for s in as_list(data):
                try:
                    vals.append(float(s.get("Value")))
                except (TypeError, ValueError):
                    pass
        return max(vals) if vals else None


# ---------------------------------------------------------------------------
# Memory
# ---------------------------------------------------------------------------
def memory() -> dict:
    vm = psutil.virtual_memory()
    sw = psutil.swap_memory()
    d = {
        "total": vm.total,
        "available": vm.available,
        "used": vm.total - vm.available,
        "percent": vm.percent,
        "swap_total": sw.total,
        "swap_used": sw.used,
        "swap_percent": sw.percent,
    }
    ex = winapi.memory_status_ex()
    if ex:
        d.update(commit_used=ex["commit_used"], commit_limit=ex["commit_limit"])
    return d


# ---------------------------------------------------------------------------
# Disks
# ---------------------------------------------------------------------------
class DiskMonitor:
    def __init__(self):
        self._last = None
        self._last_t = None

    def partitions(self) -> list[dict]:
        try:
            media = disk_media_map() if IS_WINDOWS else {}
        except Exception:
            media = {}
        parts = []
        seen = set()
        for p in psutil.disk_partitions(all=False):
            if p.mountpoint in seen:
                continue
            if "cdrom" in p.opts or p.fstype == "":
                continue
            if not IS_WINDOWS and (p.mountpoint.startswith(("/snap", "/boot/efi", "/proc", "/sys")) or p.fstype in ("squashfs", "overlay", "tmpfs")):
                continue
            try:
                u = psutil.disk_usage(p.mountpoint)
            except (PermissionError, OSError):
                continue
            seen.add(p.mountpoint)
            letter = p.device[:1].upper() if IS_WINDOWS else None
            info = media.get(letter, {}) if letter else {}
            parts.append(
                {
                    "device": p.device,
                    "mount": p.mountpoint,
                    "fstype": p.fstype,
                    "total": u.total,
                    "used": u.used,
                    "free": u.free,
                    "percent": u.percent,
                    "media": info.get("media") or ("Unknown" if IS_WINDOWS else None),
                    "bus": info.get("bus"),
                    "model": info.get("model"),
                    "health": info.get("health"),
                    "removable": "removable" in p.opts,
                }
            )
        return parts

    def rates(self) -> dict:
        # Throughput
        rates = {"read_bps": None, "write_bps": None}
        try:
            io = psutil.disk_io_counters()
            now = time.time()
            if io and self._last and self._last_t:
                dt = now - self._last_t
                if dt > 0:
                    rates = {
                        "read_bps": max(0, (io.read_bytes - self._last.read_bytes) / dt),
                        "write_bps": max(0, (io.write_bytes - self._last.write_bytes) / dt),
                    }
            self._last, self._last_t = io, now
        except Exception:
            pass
        return rates

    def read(self) -> dict:
        return {"partitions": self.partitions(), **self.rates()}


# ---------------------------------------------------------------------------
# Network throughput
# ---------------------------------------------------------------------------
_VIRTUAL_PREFIX = ("loopback", "vethernet", "veth", "docker", "br-", "virbr", "local area connection*")
_VIRTUAL_CONTAINS = ("virtualbox", "vmware", "hyper-v", "wsl", "teredo", "isatap", "bluetooth", "npcap", "tap-windows", "tailscale", "zerotier", "filter-")


def is_virtual_nic(name: str) -> bool:
    n = name.lower()
    return n == "lo" or n.startswith(_VIRTUAL_PREFIX) or any(h in n for h in _VIRTUAL_CONTAINS)


class NetMonitor:
    def __init__(self):
        self._last = None
        self._last_t = None

    def read(self) -> dict:
        now = time.time()
        try:
            per = psutil.net_io_counters(pernic=True)
            stats = psutil.net_if_stats()
        except Exception:
            return {"up_bps": None, "down_bps": None, "interfaces": []}
        out = {"up_bps": 0.0, "down_bps": 0.0, "interfaces": []}
        if self._last and self._last_t:
            dt = max(1e-3, now - self._last_t)
            for name, c in per.items():
                prev = self._last.get(name)
                st = stats.get(name)
                if not prev or not st or not st.isup:
                    continue
                up = max(0, (c.bytes_sent - prev.bytes_sent) / dt)
                down = max(0, (c.bytes_recv - prev.bytes_recv) / dt)
                virtual = is_virtual_nic(name)
                out["interfaces"].append(
                    {
                        "name": name,
                        "up_bps": up,
                        "down_bps": down,
                        "speed_mbps": st.speed or None,
                        "virtual": virtual,
                        "errors": (c.errin + c.errout),
                        "drops": (c.dropin + c.dropout),
                    }
                )
                if not virtual:
                    out["up_bps"] += up
                    out["down_bps"] += down
        else:
            out["up_bps"] = out["down_bps"] = None
        self._last, self._last_t = per, now
        tot = psutil.net_io_counters()
        out["total_sent"] = tot.bytes_sent
        out["total_recv"] = tot.bytes_recv
        return out


def battery() -> dict | None:
    try:
        b = psutil.sensors_battery()
    except Exception:
        return None
    if b is None:
        return None
    return {"percent": b.percent, "plugged": b.power_plugged, "secs_left": b.secsleft if b.secsleft and b.secsleft > 0 else None}
