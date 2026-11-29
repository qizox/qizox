"""Static / slow-changing hardware & OS information (cached)."""
from __future__ import annotations

import os
import platform
import re
import socket
import threading
import time

import psutil

from . import winapi
from .util import IS_WINDOWS, as_list, cache, os_label, powershell_json

MEMORY_TYPES = {20: "DDR", 21: "DDR2", 24: "DDR3", 26: "DDR4", 30: "LPDDR4", 34: "DDR5", 35: "LPDDR5"}


def cpu_model() -> str:
    def _get():
        if IS_WINDOWS:
            try:
                import winreg

                with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"HARDWARE\DESCRIPTION\System\CentralProcessor\0") as k:
                    return winreg.QueryValueEx(k, "ProcessorNameString")[0].strip()
            except OSError:
                pass
        try:
            with open("/proc/cpuinfo", encoding="utf-8") as f:
                for line in f:
                    if line.lower().startswith("model name"):
                        return line.split(":", 1)[1].strip()
        except OSError:
            pass
        return platform.processor() or "Unknown CPU"

    return cache.get("cpu_model", 3600, _get)


def cpu_base_mhz() -> float | None:
    """Base clock (Windows registry ~MHz or psutil max)."""
    if IS_WINDOWS:
        try:
            import winreg

            with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"HARDWARE\DESCRIPTION\System\CentralProcessor\0") as k:
                return float(winreg.QueryValueEx(k, "~MHz")[0])
        except OSError:
            pass
    try:
        f = psutil.cpu_freq()
        return f.max or f.current if f else None
    except Exception:
        return None


_HW_SCRIPT = r"""
$o = [ordered]@{}
try { $o.cpu = @(Get-CimInstance Win32_Processor | Select-Object Name,Manufacturer,NumberOfCores,NumberOfLogicalProcessors,MaxClockSpeed,L2CacheSize,L3CacheSize,SocketDesignation,VirtualizationFirmwareEnabled) } catch {}
try { $o.ram = @(Get-CimInstance Win32_PhysicalMemory | Select-Object Capacity,Speed,ConfiguredClockSpeed,Manufacturer,PartNumber,DeviceLocator,BankLabel,SMBIOSMemoryType,FormFactor) } catch {}
try { $o.ram_slots = (Get-CimInstance Win32_PhysicalMemoryArray | Measure-Object -Property MemoryDevices -Sum).Sum } catch {}
try { $o.board = Get-CimInstance Win32_BaseBoard | Select-Object Manufacturer,Product,Version } catch {}
try { $o.bios = Get-CimInstance Win32_BIOS | Select-Object Manufacturer,SMBIOSBIOSVersion,@{n='ReleaseDate';e={ if($_.ReleaseDate){$_.ReleaseDate.ToString('yyyy-MM-dd')} }} } catch {}
try { $o.system = Get-CimInstance Win32_ComputerSystem | Select-Object Manufacturer,Model,PCSystemType,TotalPhysicalMemory,HypervisorPresent } catch {}
try { $o.os = Get-CimInstance Win32_OperatingSystem | Select-Object Caption,Version,BuildNumber,OSArchitecture,@{n='InstallDate';e={$_.InstallDate.ToString('yyyy-MM-dd')}},@{n='LastBootUpTime';e={$_.LastBootUpTime.ToString('yyyy-MM-dd HH:mm:ss')}},RegisteredUser } catch {}
try { $o.gpu = @(Get-CimInstance Win32_VideoController | Select-Object Name,DriverVersion,@{n='DriverDate';e={ if($_.DriverDate){$_.DriverDate.ToString('yyyy-MM-dd')} }},VideoModeDescription,CurrentRefreshRate,AdapterCompatibility,PNPDeviceID) } catch {}
try { $o.disks = @(Get-PhysicalDisk | Select-Object DeviceId,FriendlyName,@{n='MediaType';e={"$($_.MediaType)"}},@{n='BusType';e={"$($_.BusType)"}},Size,@{n='HealthStatus';e={"$($_.HealthStatus)"}},SpindleSpeed) } catch {}
try { $o.partitions = @(Get-Partition | Where-Object { $_.DriveLetter } | Select-Object @{n='DriveLetter';e={"$($_.DriveLetter)"}},DiskNumber) } catch {}
try { $o.volumes = @(Get-Volume | Where-Object { $_.DriveLetter } | Select-Object @{n='DriveLetter';e={"$($_.DriveLetter)"}},FileSystemLabel,FileSystem,@{n='DriveType';e={"$($_.DriveType)"}}) } catch {}
$o | ConvertTo-Json -Depth 4 -Compress
"""


def hardware() -> dict:
    """Rich hardware inventory via CIM (Windows). Cached for 10 minutes; ~1-3 s to collect."""

    def _get():
        if not IS_WINDOWS:
            return _hardware_fallback()
        data = powershell_json(_HW_SCRIPT, timeout=45) or {}
        for k in ("cpu", "ram", "gpu", "disks", "partitions", "volumes"):
            data[k] = as_list(data.get(k))
        for m in data["ram"]:
            m["TypeName"] = MEMORY_TYPES.get(m.get("SMBIOSMemoryType"), None)
        data["collected_at"] = time.time()
        return data

    return cache.get("hardware", 600, _get)


def _hardware_fallback() -> dict:
    """Non-Windows development fallback using what psutil/proc expose (no invented values)."""
    vm = psutil.virtual_memory()
    return {
        "cpu": [{"Name": cpu_model(), "NumberOfCores": psutil.cpu_count(logical=False), "NumberOfLogicalProcessors": psutil.cpu_count()}],
        "ram": [],
        "ram_slots": None,
        "board": None,
        "bios": None,
        "system": {"TotalPhysicalMemory": vm.total, "PCSystemType": None},
        "os": {"Caption": os_label(), "Version": platform.version(), "OSArchitecture": platform.machine()},
        "gpu": [],
        "disks": [],
        "partitions": [],
        "volumes": [],
        "collected_at": time.time(),
    }


_hw_lock = threading.Lock()
_hw_loading = False


def hardware_cached() -> dict | None:
    """Non-blocking: the hardware inventory if it has been collected, else None (and start collecting)."""
    global _hw_loading
    hit = cache._data.get("hardware")
    if hit and time.time() - hit[0] < 600:
        return hit[1]
    with _hw_lock:
        if _hw_loading:
            return hit[1] if hit else None
        _hw_loading = True

    def _bg():
        global _hw_loading
        try:
            hardware()
        finally:
            _hw_loading = False

    threading.Thread(target=_bg, name="hw-inventory", daemon=True).start()
    return hit[1] if hit else None


def disk_media_map() -> dict[str, dict]:
    """Map drive letter ('C') -> {media: SSD/HDD/Unspecified, bus, model}. Non-blocking."""
    hw = hardware_cached() or {}
    disks = {}
    for d in hw.get("disks", []):
        try:
            disks[int(d.get("DeviceId"))] = d
        except (TypeError, ValueError):
            continue
    out = {}
    for p in hw.get("partitions", []):
        disk = disks.get(p.get("DiskNumber"))
        if disk and p.get("DriveLetter"):
            media = disk.get("MediaType") or "Unspecified"
            if media in ("Unspecified", "0", "") and (disk.get("BusType") == "NVMe"):
                media = "SSD"  # NVMe devices are always solid-state
            out[str(p["DriveLetter"]).upper()] = {
                "media": media,
                "bus": disk.get("BusType"),
                "model": disk.get("FriendlyName"),
                "health": disk.get("HealthStatus"),
            }
    return out


def gpu_list() -> list[dict]:
    """Hardware GPUs from DXGI (accurate VRAM), enriched with driver info from CIM."""
    def _get():
        adapters = winapi.dxgi_adapters()
        cim = (hardware_cached() or {}).get("gpu", []) if IS_WINDOWS else []
        for a in adapters:
            for c in cim:
                if c.get("Name") and c["Name"].strip().lower() == a["name"].lower():
                    a["driver_version"] = c.get("DriverVersion")
                    a["driver_date"] = c.get("DriverDate")
        return adapters

    ttl = 300 if (not IS_WINDOWS or hardware_cached()) else 15  # refresh soon if driver info wasn't ready yet
    return cache.get("gpu_list", ttl, _get)


def is_laptop() -> bool | None:
    sysinfo = hardware().get("system") or {}
    t = sysinfo.get("PCSystemType")
    if t is None:
        bat = None
        try:
            bat = psutil.sensors_battery()
        except Exception:
            pass
        return True if bat is not None else None
    return t == 2


def summary() -> dict:
    """Quick system summary that doesn't require the slow CIM query."""
    boot = psutil.boot_time()
    return {
        "hostname": socket.gethostname(),
        "os": os_label(),
        "arch": platform.machine(),
        "python": platform.python_version(),
        "cpu_model": cpu_model(),
        "cores_physical": psutil.cpu_count(logical=False),
        "cores_logical": psutil.cpu_count(),
        "ram_total": psutil.virtual_memory().total,
        "boot_time": boot,
        "uptime_s": time.time() - boot,
        "user": os.environ.get("USERNAME") or os.environ.get("USER"),
    }


def ram_summary() -> dict:
    """Interpret installed modules: count, speed, likely channel configuration (heuristic, labelled)."""
    hw = hardware()
    mods = hw.get("ram", [])
    if not mods:
        return {"modules": [], "count": None, "speed_mhz": None, "configured_mhz": None, "type": None, "slots": hw.get("ram_slots")}
    speeds = [m.get("Speed") for m in mods if m.get("Speed")]
    conf = [m.get("ConfiguredClockSpeed") for m in mods if m.get("ConfiguredClockSpeed")]
    types = {m.get("TypeName") for m in mods if m.get("TypeName")}
    return {
        "modules": mods,
        "count": len(mods),
        "speed_mhz": max(speeds) if speeds else None,
        "configured_mhz": min(conf) if conf else None,
        "type": ", ".join(sorted(types)) or None,
        "slots": hw.get("ram_slots"),
        "capacity": sum(int(m.get("Capacity") or 0) for m in mods),
    }


def hags_state() -> dict:
    """Hardware-accelerated GPU scheduling (read-only; changing it needs admin + reboot)."""
    if not IS_WINDOWS:
        return {"supported": False, "state": None, "label": "Windows only"}
    try:
        import winreg

        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"SYSTEM\CurrentControlSet\Control\GraphicsDrivers") as k:
            v = winreg.QueryValueEx(k, "HwSchMode")[0]
            return {"supported": True, "state": v == 2, "label": "On" if v == 2 else "Off"}
    except OSError:
        return {"supported": True, "state": None, "label": "Not configured (driver default)"}


def parse_cpu_vendor(model: str) -> str:
    m = model.lower()
    if "intel" in m:
        return "Intel"
    if "amd" in m or "ryzen" in m:
        return "AMD"
    if re.search(r"snapdragon|qualcomm|arm", m):
        return "ARM"
    return "Unknown"
