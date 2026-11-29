"""FPS Optimiser analysis: hardware classification, system checks and live bottleneck detection.

Tier classification is a heuristic from the GPU/CPU model name and VRAM; it is labelled as an
estimate in the UI. Bottleneck analysis uses real utilisation sampled while the user plays.
"""
from __future__ import annotations

import re
import threading
import time

import psutil

from ..core import sysinfo, winapi
from ..core.gpu import monitor as gpu_monitor
from ..core.util import IS_WINDOWS
from . import windows as wtweaks

# (pattern, tier) - checked in order. Tiers: entry < low < mid < high < enthusiast
_GPU_TIERS = [
    (r"rtx\s*50(90|80)", "enthusiast"), (r"rtx\s*40(90|80)", "enthusiast"), (r"rtx\s*3090", "enthusiast"),
    (r"rx\s*79(00|50)", "enthusiast"), (r"rx\s*9070", "enthusiast"),
    (r"rtx\s*50(70|60)", "high"), (r"rtx\s*40(70)", "high"), (r"rtx\s*30(80|70)", "high"), (r"rtx\s*2080", "high"),
    (r"rx\s*7(800|700)", "high"), (r"rx\s*6(950|900|800)", "high"), (r"rx\s*90(60)", "high"), (r"arc\s*b580", "mid"),
    (r"rtx\s*40(60)", "mid"), (r"rtx\s*30(60)", "mid"), (r"rtx\s*20(70|60)", "mid"), (r"rtx\s*50(50)", "mid"),
    (r"rx\s*7600", "mid"), (r"rx\s*6(750|700|650|600)", "mid"), (r"rx\s*5700", "mid"), (r"arc\s*a7", "mid"), (r"gtx\s*1080", "mid"),
    (r"rtx\s*30(50)", "low"), (r"gtx\s*16", "low"), (r"gtx\s*10(70|60)", "low"), (r"rx\s*(5600|5500|590|580|570)", "low"),
    (r"rx\s*6500", "low"), (r"arc\s*a(5|3)", "low"), (r"radeon\s*(780m|890m|880m)", "low"),
    (r"gtx\s*(1050|9\d\d)", "entry"), (r"(uhd|iris|hd graphics|radeon\(tm\) graphics|vega \d)", "entry"), (r"mx\s*\d", "entry"),
]

TIER_ORDER = ["entry", "low", "mid", "high", "enthusiast"]


def classify_gpu(name: str, vram_gb: float | None) -> str:
    n = (name or "").lower()
    for pat, tier in _GPU_TIERS:
        if re.search(pat, n):
            return tier
    if vram_gb:
        return "entry" if vram_gb < 3 else "low" if vram_gb < 6 else "mid" if vram_gb < 10 else "high"
    return "unknown"


def classify_cpu(model: str, threads: int | None) -> str:
    m = (model or "").lower()
    t = threads or 0
    if re.search(r"ryzen\s*[579]\s*[5-9]\d{3}x3d|ryzen\s*9\s*[79]\d{3}|core.*(i9|ultra 9)|i9-1[2-5]", m):
        return "high"
    if re.search(r"ryzen\s*[57]\s*[5-9]\d{3}|i[57]-1[2-5]\d{3}|ultra [57]", m):
        return "high" if t >= 12 else "mid"
    if re.search(r"ryzen\s*[3-7]\s*[1-4]\d{3}|i[57]-([89]|1[01])\d{3}", m):
        return "mid"
    if t >= 12:
        return "mid"
    if t >= 8:
        return "low" if re.search(r"i[357]-[2-7]\d{3}|fx-", m) else "mid"
    return "low"


def hardware_profile() -> dict:
    cpu_model = sysinfo.cpu_model()
    threads = psutil.cpu_count()
    gpus = gpu_monitor.last or gpu_monitor.read()
    gpu = None
    if gpus:
        gpu = sorted(gpus, key=lambda g: (g.get("vendor") == "NVIDIA", g.get("vendor") == "AMD", g.get("vram_total") or 0), reverse=True)[0]
    vram_gb = (gpu.get("vram_total") or 0) / 1024 ** 3 if gpu else None
    disp = winapi.displays()
    primary = next((d for d in disp if d.get("primary")), disp[0] if disp else None)
    ram = sysinfo.ram_summary() if IS_WINDOWS else {}
    ram_gb = psutil.virtual_memory().total / 1024 ** 3
    name = gpu.get("name") if gpu else None
    return {
        "cpu_model": cpu_model,
        "cpu_cores": psutil.cpu_count(logical=False),
        "cpu_threads": threads,
        "cpu_tier": classify_cpu(cpu_model, threads),
        "gpu_name": name,
        "gpu_vendor": gpu.get("vendor") if gpu else None,
        "gpu_rtx": bool(name and "rtx" in name.lower()),
        "vram_gb": round(vram_gb, 1) if vram_gb else None,
        "gpu_tier": classify_gpu(name or "", vram_gb),
        "ram_gb": round(ram_gb, 1),
        "ram_modules": ram.get("count"),
        "ram_speed_mhz": ram.get("configured_mhz") or ram.get("speed_mhz"),
        "ram_type": ram.get("type"),
        "refresh_hz": (primary or {}).get("refresh_hz"),
        "max_refresh_hz": (primary or {}).get("max_refresh_hz"),
        "resolution": f"{primary['width']}x{primary['height']}" if primary and primary.get("width") else None,
        "gsync": None,  # Not reliably detectable without the NVIDIA display API; UI asks the user
        "laptop": sysinfo.is_laptop() if IS_WINDOWS else None,
        "tier_note": "Hardware class is an estimate from model names and VRAM.",
    }


def system_checks(hw: dict) -> list[dict]:
    """Static checks with severity. Only reports what was actually measured/read."""
    checks = []

    def add(level, title, detail, fix=None):
        checks.append({"level": level, "title": title, "detail": detail, "fix": fix})

    if hw["ram_gb"] < 12:
        add("bad", f"{hw['ram_gb']:.0f} GB RAM installed", "Modern games like Fortnite recommend 16 GB. With less, Windows pages to disk and causes stutter.", "Close background apps; consider upgrading to 16 GB+.")
    elif hw["ram_gb"] < 15:
        add("warn", f"{hw['ram_gb']:.0f} GB RAM installed", "Workable, but background apps will compete with the game for memory.")
    else:
        add("ok", f"{hw['ram_gb']:.0f} GB RAM", "Enough memory for current games.")
    if hw.get("ram_modules") == 1 and not hw.get("laptop"):
        add("warn", "Single memory module detected", "One stick usually means single-channel memory, which can cost noticeable FPS in CPU-heavy games. (Some laptops use soldered memory, which this check cannot see.)", "Use two matched modules in the slots recommended by your motherboard manual.")
    if hw.get("ram_speed_mhz") and hw.get("ram_type") and "DDR4" in hw["ram_type"] and hw["ram_speed_mhz"] <= 2400:
        add("info", f"Memory running at {hw['ram_speed_mhz']} MT/s", "If your RAM is rated faster, enabling XMP/EXPO in the BIOS can improve CPU-bound performance. NITRO PANEL never changes BIOS settings.")
    if hw.get("ram_speed_mhz") and hw.get("ram_type") and "DDR5" in hw["ram_type"] and hw["ram_speed_mhz"] <= 4800:
        add("info", f"Memory running at {hw['ram_speed_mhz']} MT/s", "DDR5 at base JEDEC speed. If your kit is rated higher, XMP/EXPO in the BIOS can help.")
    if hw.get("refresh_hz") and hw.get("max_refresh_hz") and hw["max_refresh_hz"] > hw["refresh_hz"]:
        add("bad", f"Display set to {hw['refresh_hz']} Hz but supports {hw['max_refresh_hz']} Hz",
            "Your monitor is running below its maximum refresh rate - you can't see frames above the refresh rate.",
            "Settings > System > Display > Advanced display > Choose a refresh rate.")
    elif hw.get("refresh_hz"):
        add("ok", f"Display at {hw['refresh_hz']} Hz", "Running at the highest refresh rate Windows reports for this resolution.")
    plan = wtweaks.active_power_plan_name()
    if plan:
        lvl = "warn" if "saver" in plan.lower() else "info" if "balanced" in plan.lower() else "ok"
        add(lvl, f"Power plan: {plan}", "Power saver limits CPU clocks. Balanced is fine on most modern CPUs; High performance can reduce clock ramp-up delays." if lvl != "ok" else "Performance-oriented power plan active.")
    gm = wtweaks.TWEAKS["win.game_mode"].state()
    if gm["supported"] and gm["value"] is False:
        add("warn", "Game Mode is off", "Game Mode prevents Windows Update from installing drivers and showing restart prompts during play.", "Apply from the tuner below.")
    br = wtweaks.TWEAKS["win.background_recording"].state()
    if br["supported"] and br["value"] is True:
        add("warn", "Background recording is on", "Game Bar continuously records gameplay, using the GPU encoder and disk.", "Turn off from the tuner below.")
    bat = None
    try:
        bat = psutil.sensors_battery()
    except Exception:
        pass
    if bat is not None and not bat.power_plugged:
        add("bad", "Running on battery", "Laptops heavily limit CPU and GPU power on battery.", "Plug in the charger while gaming.")
    hags = sysinfo.hags_state()
    if hags.get("supported"):
        add("info", f"Hardware-accelerated GPU scheduling: {hags['label']}", "Required for DLSS Frame Generation. Changing it needs a restart; toggle in Settings > System > Display > Graphics > Change default graphics settings.")
    try:
        sysdrive = (psutil.disk_usage("C:\\") if IS_WINDOWS else psutil.disk_usage("/"))
        free_gb = sysdrive.free / 1024 ** 3
        if free_gb < 20:
            add("bad", f"Only {free_gb:.0f} GB free on the system drive", "Low free space slows updates, shader caches and the page file.", "Use the Storage Analyser to find large files.")
    except OSError:
        pass
    if hw.get("gpu_tier") in ("entry",):
        add("warn", "Entry-level graphics", "Expect to use Performance mode / low settings for high frame rates.")
    return checks


def graphics_recommendations(hw: dict) -> dict:
    """Generic (any game) profile recommendations based on hardware class."""
    tier = hw.get("gpu_tier", "unknown")
    idx = TIER_ORDER.index(tier) if tier in TIER_ORDER else 2
    names = ["Low", "Medium", "High", "Epic/Ultra"]
    def q(offset):
        return names[max(0, min(3, idx - 1 + offset))]
    refresh = hw.get("refresh_hz") or 60
    return {
        "max_fps": {
            "title": "Maximum FPS",
            "summary": "Lowest latency and highest frame rate. Visuals are secondary.",
            "items": [
                ("Overall preset", "Low"), ("Render resolution", "Native (100%)"), ("Shadows", "Off/Low"), ("Effects / particles", "Low"),
                ("Post-processing / motion blur", "Off"), ("Anti-aliasing", "Off or light TAA"), ("Textures", "Medium" if (hw.get('vram_gb') or 0) >= 6 else "Low"),
                ("Upscaling", "DLSS/FSR Performance only if GPU-bound"), ("FPS cap", f"Uncapped or ~{max(refresh, 60) * 2} if CPU-bound and stable"),
                ("V-Sync", "Off"), ("NVIDIA Reflex", "On + Boost (where supported)"),
            ],
            "tradeoff": "Noticeably worse image quality; higher power use and heat when uncapped.",
        },
        "balanced": {
            "title": "Balanced",
            "summary": "Good visuals with frame rates near your monitor refresh rate.",
            "items": [
                ("Overall preset", q(1)), ("Render resolution", "Native (100%)"), ("Shadows", q(0)), ("Effects", q(0)),
                ("Anti-aliasing", "TAA / TSR"), ("Textures", "High" if (hw.get('vram_gb') or 0) >= 8 else "Medium"),
                ("Upscaling", "DLSS/FSR Quality if below target FPS"), ("FPS cap", f"{refresh} FPS (or {refresh - 3} with G-SYNC/FreeSync)"),
                ("V-Sync", "Off (VRR handles tearing)"), ("NVIDIA Reflex", "On"),
            ],
            "tradeoff": "Small latency increase versus uncapped play.",
        },
        "visual": {
            "title": "Visual Quality",
            "summary": "Best image quality your GPU can sustain.",
            "items": [
                ("Overall preset", q(2)), ("Shadows", q(2)), ("Global illumination / RT", "On" if idx >= 3 and hw.get("gpu_rtx") else "Off"),
                ("Textures", "Epic/Ultra" if (hw.get('vram_gb') or 0) >= 10 else "High"), ("Anti-aliasing", "DLAA/TSR Epic" if idx >= 3 else "TAA"),
                ("Upscaling", "DLSS Quality" if hw.get("gpu_rtx") else "FSR/TSR Quality"), ("FPS cap", f"{refresh} FPS"), ("NVIDIA Reflex", "On"),
            ],
            "tradeoff": "Lower and less stable FPS; higher GPU temperature.",
        },
    }


class BottleneckSampler:
    """Samples per-core CPU, GPU and memory for N seconds while the user plays, then interprets."""

    def __init__(self):
        self.lock = threading.Lock()
        self.state = {"running": False}

    def start(self, seconds: int = 20) -> dict:
        seconds = max(5, min(120, int(seconds)))
        with self.lock:
            if self.state.get("running"):
                return self.state
            self.state = {"running": True, "seconds": seconds, "started": time.time(), "progress": 0}
        threading.Thread(target=self._run, args=(seconds,), daemon=True).start()
        return self.state

    def _run(self, seconds: int):
        cpu_total, core_max, gpu_util, vram_pct, ram_pct, fg_names = [], [], [], [], [], {}
        psutil.cpu_percent(percpu=True)
        end = time.time() + seconds
        while time.time() < end:
            time.sleep(1)
            per = psutil.cpu_percent(percpu=True)
            cpu_total.append(sum(per) / len(per))
            core_max.append(max(per))
            gpus = gpu_monitor.last
            g = sorted(gpus, key=lambda x: (x.get("vendor") == "NVIDIA", x.get("util") is not None, x.get("vram_total") or 0), reverse=True)[0] if gpus else None
            if g and g.get("util") is not None:
                gpu_util.append(g["util"])
            if g and g.get("vram_used") is not None and g.get("vram_total"):
                vram_pct.append(100 * g["vram_used"] / g["vram_total"])
            ram_pct.append(psutil.virtual_memory().percent)
            pid = winapi.foreground_pid()
            if pid:
                try:
                    n = psutil.Process(pid).name()
                    fg_names[n] = fg_names.get(n, 0) + 1
                except psutil.Error:
                    pass
            with self.lock:
                self.state["progress"] = 1 - max(0, end - time.time()) / seconds
        result = interpret(cpu_total, core_max, gpu_util, vram_pct, ram_pct)
        result["foreground_app"] = max(fg_names, key=fg_names.get) if fg_names else None
        with self.lock:
            self.state = {"running": False, "finished": time.time(), "result": result, "progress": 1}

    def snapshot(self) -> dict:
        with self.lock:
            return dict(self.state)


def _avg(v):
    return round(sum(v) / len(v), 1) if v else None


def interpret(cpu_total, core_max, gpu_util, vram_pct, ram_pct) -> dict:
    avg_cpu, avg_core, avg_gpu, avg_vram, avg_ram = map(_avg, (cpu_total, core_max, gpu_util, vram_pct, ram_pct))
    findings = []
    verdict = "inconclusive"
    if avg_gpu is None:
        findings.append({"level": "info", "title": "GPU utilisation unavailable", "detail": "No GPU telemetry source was available, so GPU-bound vs CPU-bound cannot be determined."})
    elif avg_gpu >= 95:
        verdict = "gpu"
        findings.append({"level": "info", "title": f"GPU-bound (GPU {avg_gpu}% busy)", "detail": "The graphics card is the limit. Lowering resolution-scaling, shadows, effects or enabling DLSS/FSR will raise FPS. CPU-side tweaks will not."})
    elif avg_core is not None and avg_core >= 90 and avg_gpu < 85:
        verdict = "cpu"
        findings.append({"level": "warn", "title": f"CPU-bound (busiest thread {avg_core}%, GPU {avg_gpu}%)", "detail": "The game's main/render thread is saturated while the GPU waits. Lower view distance and effects, close background apps, and make sure the CPU isn't thermally limited. Graphics quality settings that only load the GPU will barely change FPS."})
    elif avg_gpu < 60 and (avg_core or 0) < 70:
        verdict = "capped"
        findings.append({"level": "ok", "title": "Neither CPU nor GPU is saturated", "detail": "You are probably frame-capped (FPS limit/V-Sync) or the game was not running in the foreground during the test. That's expected with a cap."})
    else:
        verdict = "balanced"
        findings.append({"level": "ok", "title": "Balanced load", "detail": f"GPU {avg_gpu}% / busiest CPU thread {avg_core}%. No single clear bottleneck."})
    if avg_vram is not None and avg_vram >= 92:
        findings.append({"level": "warn", "title": f"VRAM nearly full ({avg_vram}%)", "detail": "Running out of video memory causes stutter. Lower texture quality."})
    if avg_ram is not None and avg_ram >= 88:
        findings.append({"level": "warn", "title": f"System RAM pressure ({avg_ram}%)", "detail": "Windows may page to disk. Close browsers/launchers while gaming."})
    return {"verdict": verdict, "avg_cpu": avg_cpu, "avg_busiest_core": avg_core, "avg_gpu": avg_gpu, "avg_vram": avg_vram, "avg_ram": avg_ram,
            "samples": len(cpu_total), "findings": findings}


bottleneck = BottleneckSampler()
