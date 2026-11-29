"""GPU monitoring.

Sources, in order of preference:
  1. NVIDIA NVML (nvml.dll, installed with every NVIDIA driver) via the official
     `nvidia-ml-py` bindings.
  2. `nvidia-smi` command line (ships with the driver) if NVML bindings are missing.
  3. Windows performance counters (GPU Engine / GPU Adapter Memory) for any vendor.
     These are the same counters Task Manager uses. Temperature is not exposed there.
"""
from __future__ import annotations

import re
import shutil
import threading
import time

from . import winapi
from .sysinfo import gpu_list
from .util import IS_WINDOWS, log, run

try:
    import pynvml  # provided by the nvidia-ml-py package

    _HAS_PYNVML = True
except Exception:  # pragma: no cover
    pynvml = None
    _HAS_PYNVML = False


THROTTLE_REASONS = {
    0x1: "GPU idle",
    0x2: "Application clocks setting",
    0x4: "Software power cap",
    0x8: "Hardware slowdown",
    0x10: "Sync boost",
    0x20: "Software thermal slowdown",
    0x40: "Hardware thermal slowdown",
    0x80: "Hardware power brake",
    0x100: "Display clock setting",
}


class NvmlSource:
    def __init__(self):
        self.ok = False
        self.error = None
        self.driver = None
        self.handles = []
        if not _HAS_PYNVML:
            self.error = "nvidia-ml-py not installed"
            return
        try:
            pynvml.nvmlInit()
            self.driver = _s(pynvml.nvmlSystemGetDriverVersion())
            n = pynvml.nvmlDeviceGetCount()
            self.handles = [pynvml.nvmlDeviceGetHandleByIndex(i) for i in range(n)]
            self.ok = n > 0
            if not self.ok:
                self.error = "No NVIDIA GPU found by NVML"
        except Exception as exc:
            self.error = f"NVML unavailable: {exc}"

    def read(self) -> list[dict]:
        out = []
        for i, h in enumerate(self.handles):
            g: dict = {"index": i, "vendor": "NVIDIA", "source": "NVML", "driver_version": self.driver}

            def tryset(key, fn, transform=lambda x: x):
                try:
                    g[key] = transform(fn())
                except Exception:
                    g[key] = None

            tryset("name", lambda: pynvml.nvmlDeviceGetName(h), _s)
            tryset("util", lambda: pynvml.nvmlDeviceGetUtilizationRates(h).gpu, float)
            tryset("mem_util", lambda: pynvml.nvmlDeviceGetUtilizationRates(h).memory, float)
            try:
                mem = pynvml.nvmlDeviceGetMemoryInfo(h)
                g["vram_used"], g["vram_total"] = int(mem.used), int(mem.total)
            except Exception:
                g["vram_used"] = g["vram_total"] = None
            tryset("temp_c", lambda: pynvml.nvmlDeviceGetTemperature(h, pynvml.NVML_TEMPERATURE_GPU), float)
            tryset("power_w", lambda: pynvml.nvmlDeviceGetPowerUsage(h) / 1000.0)
            tryset("power_limit_w", lambda: pynvml.nvmlDeviceGetEnforcedPowerLimit(h) / 1000.0)
            tryset("clock_core_mhz", lambda: pynvml.nvmlDeviceGetClockInfo(h, pynvml.NVML_CLOCK_GRAPHICS))
            tryset("clock_mem_mhz", lambda: pynvml.nvmlDeviceGetClockInfo(h, pynvml.NVML_CLOCK_MEM))
            tryset("clock_core_max_mhz", lambda: pynvml.nvmlDeviceGetMaxClockInfo(h, pynvml.NVML_CLOCK_GRAPHICS))
            tryset("clock_mem_max_mhz", lambda: pynvml.nvmlDeviceGetMaxClockInfo(h, pynvml.NVML_CLOCK_MEM))
            tryset("fan_percent", lambda: pynvml.nvmlDeviceGetFanSpeed(h), float)
            tryset("pstate", lambda: f"P{pynvml.nvmlDeviceGetPerformanceState(h)}")
            tryset("pcie_gen", lambda: pynvml.nvmlDeviceGetCurrPcieLinkGeneration(h))
            tryset("pcie_gen_max", lambda: pynvml.nvmlDeviceGetMaxPcieLinkGeneration(h))
            tryset("pcie_width", lambda: pynvml.nvmlDeviceGetCurrPcieLinkWidth(h))
            tryset("pcie_width_max", lambda: pynvml.nvmlDeviceGetMaxPcieLinkWidth(h))
            tryset("temp_slowdown_c", lambda: pynvml.nvmlDeviceGetTemperatureThreshold(h, pynvml.NVML_TEMPERATURE_THRESHOLD_SLOWDOWN), float)
            try:
                mask = pynvml.nvmlDeviceGetCurrentClocksThrottleReasons(h)
                g["throttle_reasons"] = [v for k, v in THROTTLE_REASONS.items() if mask & k and k != 0x1]
            except Exception:
                g["throttle_reasons"] = None
            try:
                g["encoder_util"] = float(pynvml.nvmlDeviceGetEncoderUtilization(h)[0])
            except Exception:
                g["encoder_util"] = None
            out.append(g)
        return out


def _s(v) -> str:
    return v.decode() if isinstance(v, bytes) else str(v)


class SmiSource:
    FIELDS = [
        "name", "utilization.gpu", "utilization.memory", "memory.used", "memory.total", "temperature.gpu",
        "power.draw", "power.limit", "clocks.gr", "clocks.mem", "clocks.max.gr", "clocks.max.mem",
        "fan.speed", "pstate", "driver_version", "pcie.link.gen.current", "pcie.link.width.current",
    ]

    def __init__(self):
        self.exe = shutil.which("nvidia-smi")
        if not self.exe and IS_WINDOWS:
            for cand in (r"C:\Windows\System32\nvidia-smi.exe", r"C:\Program Files\NVIDIA Corporation\NVSMI\nvidia-smi.exe"):
                if shutil.os.path.exists(cand):
                    self.exe = cand
                    break
        self.ok = bool(self.exe)

    def read(self) -> list[dict]:
        code, out, _ = run([self.exe, f"--query-gpu={','.join(self.FIELDS)}", "--format=csv,noheader,nounits"], timeout=5)
        if code != 0:
            return []
        return parse_smi_csv(out)


def parse_smi_csv(text: str) -> list[dict]:
    def num(x):
        x = x.strip()
        try:
            return float(x)
        except ValueError:
            return None  # "[N/A]" / "[Not Supported]"

    res = []
    for i, line in enumerate(l for l in text.splitlines() if l.strip()):
        p = [c.strip() for c in line.split(",")]
        if len(p) < len(SmiSource.FIELDS):
            continue
        mib = 1024 * 1024
        res.append(
            {
                "index": i,
                "vendor": "NVIDIA",
                "source": "nvidia-smi",
                "name": p[0],
                "util": num(p[1]),
                "mem_util": num(p[2]),
                "vram_used": int(num(p[3]) * mib) if num(p[3]) is not None else None,
                "vram_total": int(num(p[4]) * mib) if num(p[4]) is not None else None,
                "temp_c": num(p[5]),
                "power_w": num(p[6]),
                "power_limit_w": num(p[7]),
                "clock_core_mhz": num(p[8]),
                "clock_mem_mhz": num(p[9]),
                "clock_core_max_mhz": num(p[10]),
                "clock_mem_max_mhz": num(p[11]),
                "fan_percent": num(p[12]),
                "pstate": p[13] if p[13] and not p[13].startswith("[") else None,
                "driver_version": p[14],
                "pcie_gen": num(p[15]),
                "pcie_width": num(p[16]),
                "throttle_reasons": None,
            }
        )
    return res


class PdhGpuSource:
    """Vendor-neutral utilisation & VRAM from Windows GPU performance counters."""

    def __init__(self):
        self.adapters = gpu_list()
        self.q = winapi.PdhQuery(
            {
                "engine": r"\GPU Engine(*)\Utilization Percentage",
                "dedicated": r"\GPU Adapter Memory(*)\Dedicated Usage",
                "shared": r"\GPU Adapter Memory(*)\Shared Usage",
            }
        )
        self.ok = self.q.ok and bool(self.adapters)

    def read(self) -> list[dict]:
        data = self.q.collect()
        engine = data.get("engine") or {}
        dedicated = data.get("dedicated") or {}
        # Sum per (luid, engine type) across processes, then take the busiest engine type (Task Manager method)
        per: dict[str, dict[str, float]] = {}
        for inst, val in engine.items():
            m = re.search(r"(luid_0x[0-9A-Fa-f]+_0x[0-9A-Fa-f]+).*engtype_(\w+)", inst)
            if not m:
                continue
            luid, eng = m.group(1).upper().replace("LUID_0X", "luid_0x").replace("_0X", "_0x"), m.group(2)
            per.setdefault(luid, {}).setdefault(eng, 0.0)
            per[luid][eng] += val
        ded: dict[str, float] = {}
        for inst, val in dedicated.items():
            m = re.search(r"(luid_0x[0-9A-Fa-f]+_0x[0-9A-Fa-f]+)", inst)
            if m:
                key = m.group(1).upper().replace("LUID_0X", "luid_0x").replace("_0X", "_0x")
                ded[key] = ded.get(key, 0) + val
        out = []
        for i, a in enumerate(self.adapters):
            key = a["luid"]
            engines = per.get(key, {})
            util = min(100.0, max(engines.values())) if engines else None
            out.append(
                {
                    "index": i,
                    "vendor": a["vendor"],
                    "source": "Windows performance counters",
                    "name": a["name"],
                    "util": util,
                    "engines": {k: round(min(100.0, v), 1) for k, v in engines.items()},
                    "vram_used": int(ded[key]) if key in ded else None,
                    "vram_total": a.get("dedicated_vram") or None,
                    "temp_c": None,
                    "driver_version": a.get("driver_version"),
                }
            )
        return out


class GpuMonitor:
    def __init__(self):
        self.lock = threading.Lock()
        self.nvml = NvmlSource()
        self.smi = SmiSource() if not self.nvml.ok else None
        self.pdh = None
        self._pdh_tried = False
        self.last: list[dict] = []
        self.last_ts = 0.0

    def _ensure_pdh(self):
        if not self._pdh_tried and IS_WINDOWS:
            self._pdh_tried = True
            try:
                self.pdh = PdhGpuSource()
            except Exception as exc:
                log.debug("PDH GPU source failed: %s", exc)

    def status(self) -> dict:
        return {
            "nvml": self.nvml.ok,
            "nvml_error": self.nvml.error,
            "nvidia_smi": bool(self.smi and self.smi.ok),
            "perf_counters": bool(self.pdh and self.pdh.ok),
        }

    def read(self) -> list[dict]:
        with self.lock:
            gpus: list[dict] = []
            if self.nvml.ok:
                gpus = self.nvml.read()
            elif self.smi and self.smi.ok:
                gpus = self.smi.read()
            # Add non-NVIDIA adapters (e.g. iGPU) from performance counters
            self._ensure_pdh()
            if self.pdh and self.pdh.ok:
                try:
                    pdh = self.pdh.read()
                except Exception as exc:
                    log.debug("PDH GPU read failed: %s", exc)
                    pdh = []
                if gpus:
                    for p in pdh:
                        if p["vendor"] != "NVIDIA":
                            p["index"] = len(gpus)
                            gpus.append(p)
                else:
                    gpus = pdh
            if not gpus:
                # Still list adapters we know about so the UI can say "telemetry unavailable"
                for i, a in enumerate(gpu_list()):
                    gpus.append({"index": i, "vendor": a["vendor"], "name": a["name"], "source": None, "util": None,
                                 "vram_total": a.get("dedicated_vram"), "vram_used": None, "temp_c": None})
            self.last = gpus
            self.last_ts = time.time()
            return gpus


monitor = GpuMonitor()
