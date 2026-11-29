"""Fortnite helper: install detection, user config (GameUserSettings.ini) reading, backup,
restore and applying a small set of well-known settings.

Only the *user settings file* in %LOCALAPPDATA% is touched - the same file Fortnite's own settings
menu writes. Game files, anti-cheat and the install folder are never modified. A backup is taken
before every write, and Fortnite must be closed (it rewrites the file on exit).
"""
from __future__ import annotations

import json
import os
import re
import shutil
import time
from pathlib import Path

import psutil

from ..core.util import IS_WINDOWS, cache, data_dir, sub_dir
from .backup import store

EXE_NAME = "FortniteClient-Win64-Shipping.exe"
RUNNING_NAMES = {"fortniteclient-win64-shipping.exe", "fortnitelauncher.exe", "fortniteclient-win64-shipping_eac.exe",
                 "fortniteclient-win64-shipping_be.exe", "fortniteclient-win64-shipping_eac_eos.exe"}

SECTION_MAIN = "/Script/FortniteGame.FortGameUserSettings"
SECTION_SCAL = "ScalabilityGroups"
SECTION_RHI = "D3DRHIPreference"

# Keys NITRO PANEL understands. 'write' = may be changed by a preset (only if already present in the file,
# except ScalabilityGroups which Unreal always writes).
KNOWN_KEYS = {
    (SECTION_SCAL, "sg.ResolutionQuality"): {"label": "3D resolution (%)", "write": True},
    (SECTION_SCAL, "sg.ViewDistanceQuality"): {"label": "View distance", "write": True, "scale": True},
    (SECTION_SCAL, "sg.ShadowQuality"): {"label": "Shadows", "write": True, "scale": True},
    (SECTION_SCAL, "sg.GlobalIlluminationQuality"): {"label": "Global illumination", "write": True, "scale": True},
    (SECTION_SCAL, "sg.ReflectionQuality"): {"label": "Reflections", "write": True, "scale": True},
    (SECTION_SCAL, "sg.AntiAliasingQuality"): {"label": "Anti-aliasing", "write": True, "scale": True},
    (SECTION_SCAL, "sg.TextureQuality"): {"label": "Textures", "write": True, "scale": True},
    (SECTION_SCAL, "sg.EffectsQuality"): {"label": "Effects", "write": True, "scale": True},
    (SECTION_SCAL, "sg.PostProcessQuality"): {"label": "Post processing", "write": True, "scale": True},
    (SECTION_SCAL, "sg.FoliageQuality"): {"label": "Foliage", "write": True, "scale": True},
    (SECTION_SCAL, "sg.ShadingQuality"): {"label": "Shading", "write": True, "scale": True},
    (SECTION_MAIN, "FrameRateLimit"): {"label": "Frame rate limit", "write": True},
    (SECTION_MAIN, "bUseVSync"): {"label": "V-Sync", "write": True},
    (SECTION_MAIN, "bMotionBlur"): {"label": "Motion blur", "write": True},
    (SECTION_MAIN, "bShowGrass"): {"label": "Show grass", "write": True},
    (SECTION_MAIN, "FullscreenMode"): {"label": "Window mode", "write": False},
    (SECTION_MAIN, "ResolutionSizeX"): {"label": "Resolution width", "write": False},
    (SECTION_MAIN, "ResolutionSizeY"): {"label": "Resolution height", "write": False},
    (SECTION_MAIN, "bUseDynamicResolution"): {"label": "Dynamic resolution", "write": False},
    (SECTION_RHI, "PreferredRHI"): {"label": "Rendering API", "write": False},
    (SECTION_RHI, "PreferredFeatureLevel"): {"label": "Feature level", "write": False},
}

SCALE_LABELS = {0: "Low", 1: "Medium", 2: "High", 3: "Epic", 4: "Cinematic"}
FULLSCREEN_LABELS = {"0": "Fullscreen", "1": "Windowed fullscreen", "2": "Windowed"}


# ---------------------------------------------------------------------------
# Detection
# ---------------------------------------------------------------------------
def config_dir() -> Path | None:
    if not IS_WINDOWS:
        return None
    la = os.environ.get("LOCALAPPDATA")
    if not la:
        return None
    return Path(la) / "FortniteGame" / "Saved" / "Config" / "WindowsClient"


def config_file() -> Path | None:
    d = config_dir()
    return d / "GameUserSettings.ini" if d else None


def install_dir() -> str | None:
    def _get():
        if not IS_WINDOWS:
            return None
        manifest = Path(os.environ.get("PROGRAMDATA", r"C:\ProgramData")) / "Epic" / "UnrealEngineLauncher" / "LauncherInstalled.dat"
        try:
            data = json.loads(manifest.read_text(encoding="utf-8", errors="replace"))
            for it in data.get("InstallationList", []):
                if str(it.get("AppName", "")).lower() == "fortnite" or "fortnite" in str(it.get("InstallLocation", "")).lower():
                    loc = it.get("InstallLocation")
                    if loc and os.path.isdir(loc):
                        return loc
        except (OSError, ValueError):
            pass
        for cand in (r"C:\Program Files\Epic Games\Fortnite", r"D:\Epic Games\Fortnite", r"D:\Program Files\Epic Games\Fortnite"):
            if os.path.isdir(cand):
                return cand
        return None

    return cache.get("fortnite_install", 120, _get)


def fortnite_exe() -> str | None:
    d = install_dir()
    if not d:
        return None
    exe = os.path.join(d, "FortniteGame", "Binaries", "Win64", EXE_NAME)
    return exe if os.path.isfile(exe) else None


def running() -> list[dict]:
    out = []
    for p in psutil.process_iter(["pid", "name"]):
        if (p.info["name"] or "").lower() in RUNNING_NAMES:
            out.append({"pid": p.info["pid"], "name": p.info["name"]})
    return out


# ---------------------------------------------------------------------------
# INI handling (line-preserving; only changes exact key lines)
# ---------------------------------------------------------------------------
def _read_text(path: Path) -> tuple[str, str]:
    raw = path.read_bytes()
    if raw.startswith(b"\xff\xfe") or raw.startswith(b"\xfe\xff"):
        return raw.decode("utf-16"), "utf-16"
    if raw.startswith(b"\xef\xbb\xbf"):
        return raw[3:].decode("utf-8", errors="replace"), "utf-8-sig"
    return raw.decode("utf-8", errors="replace"), "utf-8"


def parse_ini(text: str) -> dict[str, dict[str, str]]:
    sections: dict[str, dict[str, str]] = {}
    cur = None
    for line in text.splitlines():
        s = line.strip()
        if s.startswith("[") and s.endswith("]"):
            cur = s[1:-1]
            sections.setdefault(cur, {})
        elif cur is not None and "=" in s and not s.startswith((";", "#")):
            k, v = s.split("=", 1)
            sections[cur][k.strip()] = v.strip()
    return sections


def edit_ini(text: str, changes: dict[tuple[str, str], str]) -> tuple[str, list[tuple[str, str, str, str]]]:
    """Replace values of existing keys only. Returns (new_text, [(section, key, old, new)])."""
    nl = "\r\n" if "\r\n" in text else "\n"
    lines = text.split(nl)
    cur = None
    applied = []
    for i, line in enumerate(lines):
        s = line.strip()
        if s.startswith("[") and s.endswith("]"):
            cur = s[1:-1]
            continue
        if cur is None or "=" not in s:
            continue
        k, v = s.split("=", 1)
        key = (cur, k.strip())
        if key in changes:
            new = changes[key]
            if v.strip() != new:
                indent = line[: len(line) - len(line.lstrip())]
                lines[i] = f"{indent}{k.strip()}={new}"
                applied.append((cur, k.strip(), v.strip(), new))
    return nl.join(lines), applied


def read_config() -> dict:
    f = config_file()
    if not f:
        return {"found": False, "reason": "Windows only"}
    if not f.exists():
        return {"found": False, "path": str(f), "reason": "GameUserSettings.ini not found - launch Fortnite once to create it."}
    text, enc = _read_text(f)
    ini = parse_ini(text)
    values = []
    for (sec, key), meta in KNOWN_KEYS.items():
        if key in ini.get(sec, {}):
            raw = ini[sec][key]
            values.append({"section": sec, "key": key, "label": meta["label"], "raw": raw, "display": describe_value(key, raw), "writable": meta["write"]})
    rhi = ini.get(SECTION_RHI, {})
    mode = rendering_mode(rhi)
    return {
        "found": True,
        "path": str(f),
        "modified": f.stat().st_mtime,
        "size": f.stat().st_size,
        "encoding": enc,
        "values": values,
        "rendering_mode": mode,
        "sections": len(ini),
    }


def rendering_mode(rhi: dict) -> str:
    feat = (rhi.get("PreferredFeatureLevel") or "").lower()
    api = (rhi.get("PreferredRHI") or "").lower()
    if "es31" in feat:
        return "Performance (detected from config)"
    if api == "dx12":
        return "DirectX 12 (detected from config)"
    if api == "dx11":
        return "DirectX 11 (detected from config)"
    return "Unknown - check in-game (Settings > Video > Rendering Mode)"


def describe_value(key: str, raw: str) -> str:
    if key.startswith("sg.") and key != "sg.ResolutionQuality":
        try:
            return SCALE_LABELS.get(int(float(raw)), raw)
        except ValueError:
            return raw
    if key == "sg.ResolutionQuality":
        try:
            return f"{float(raw):.0f}%"
        except ValueError:
            return raw
    if key == "FrameRateLimit":
        try:
            v = float(raw)
            return "Unlimited" if v == 0 else f"{v:.0f} FPS"
        except ValueError:
            return raw
    if key == "FullscreenMode":
        return FULLSCREEN_LABELS.get(raw, raw)
    if raw in ("True", "False"):
        return "On" if raw == "True" else "Off"
    return raw


# ---------------------------------------------------------------------------
# Backups
# ---------------------------------------------------------------------------
def backup_dir() -> Path:
    return sub_dir("fortnite_backups")


def list_backups() -> list[dict]:
    out = []
    for p in sorted(backup_dir().glob("*.ini"), reverse=True):
        meta_file = p.with_suffix(".json")
        meta = {}
        if meta_file.exists():
            try:
                meta = json.loads(meta_file.read_text(encoding="utf-8"))
            except ValueError:
                pass
        out.append({"id": p.stem, "file": str(p), "size": p.stat().st_size, "created": p.stat().st_mtime, "label": meta.get("label", "")})
    return out


def create_backup(label: str = "Manual backup") -> dict:
    f = config_file()
    if not f or not f.exists():
        return {"ok": False, "error": "Fortnite config file not found."}
    stamp = time.strftime("%Y%m%d-%H%M%S")
    dest = backup_dir() / f"GameUserSettings-{stamp}.ini"
    n = 1
    while dest.exists():
        dest = backup_dir() / f"GameUserSettings-{stamp}-{n}.ini"
        n += 1
    shutil.copy2(f, dest)
    dest.with_suffix(".json").write_text(json.dumps({"label": label[:80], "source": str(f), "created": time.time()}), encoding="utf-8")
    store.log("fortnite.config", "Fortnite config backup", None, dest.name, "applied", label, action="backup")
    return {"ok": True, "id": dest.stem, "file": str(dest)}


def restore_backup(backup_id: str) -> dict:
    if running():
        return {"ok": False, "error": "Close Fortnite first - it overwrites its settings file when it exits."}
    src = backup_dir() / f"{Path(backup_id).name}.ini"
    if not src.exists():
        return {"ok": False, "error": "Backup not found."}
    f = config_file()
    if not f:
        return {"ok": False, "error": "Windows only"}
    safety = create_backup("Automatic safety backup before restore") if f.exists() else None
    f.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src, f)
    store.log("fortnite.config", "Fortnite config", None, src.name, "restored", "restored from backup", action="restore")
    return {"ok": True, "restored": src.name, "safety_backup": safety.get("id") if safety else None}


def delete_backup(backup_id: str) -> dict:
    """Deletes one of NITRO PANEL's own backup copies (user-initiated only)."""
    src = backup_dir() / f"{Path(backup_id).name}.ini"
    if not src.exists():
        return {"ok": False, "error": "Backup not found."}
    src.unlink()
    meta = src.with_suffix(".json")
    if meta.exists():
        meta.unlink()
    return {"ok": True}


# ---------------------------------------------------------------------------
# Presets
# ---------------------------------------------------------------------------
def preset_changes(preset: str, fps_cap: int | None, vram_gb: float | None) -> dict[tuple[str, str], str]:
    tex = "0"
    if vram_gb:
        tex = "0" if vram_gb < 4 else "1" if vram_gb < 6 else "2" if vram_gb < 10 else "3"
    if preset == "competitive":
        ch = {
            (SECTION_SCAL, "sg.ResolutionQuality"): "100.000000",
            (SECTION_SCAL, "sg.ViewDistanceQuality"): "2",
            (SECTION_SCAL, "sg.ShadowQuality"): "0",
            (SECTION_SCAL, "sg.GlobalIlluminationQuality"): "0",
            (SECTION_SCAL, "sg.ReflectionQuality"): "0",
            (SECTION_SCAL, "sg.AntiAliasingQuality"): "0",
            (SECTION_SCAL, "sg.TextureQuality"): str(min(int(tex), 2)),
            (SECTION_SCAL, "sg.EffectsQuality"): "0",
            (SECTION_SCAL, "sg.PostProcessQuality"): "0",
            (SECTION_SCAL, "sg.FoliageQuality"): "0",
            (SECTION_SCAL, "sg.ShadingQuality"): "0",
            (SECTION_MAIN, "bUseVSync"): "False",
            (SECTION_MAIN, "bMotionBlur"): "False",
            (SECTION_MAIN, "bShowGrass"): "False",
        }
    elif preset == "balanced":
        ch = {
            (SECTION_SCAL, "sg.ResolutionQuality"): "100.000000",
            (SECTION_SCAL, "sg.ViewDistanceQuality"): "3",
            (SECTION_SCAL, "sg.ShadowQuality"): "1",
            (SECTION_SCAL, "sg.GlobalIlluminationQuality"): "1",
            (SECTION_SCAL, "sg.ReflectionQuality"): "1",
            (SECTION_SCAL, "sg.AntiAliasingQuality"): "1",
            (SECTION_SCAL, "sg.TextureQuality"): tex,
            (SECTION_SCAL, "sg.EffectsQuality"): "1",
            (SECTION_SCAL, "sg.PostProcessQuality"): "1",
            (SECTION_SCAL, "sg.FoliageQuality"): "1",
            (SECTION_SCAL, "sg.ShadingQuality"): "1",
            (SECTION_MAIN, "bUseVSync"): "False",
            (SECTION_MAIN, "bMotionBlur"): "False",
        }
    elif preset == "visual":
        ch = {
            (SECTION_SCAL, "sg.ResolutionQuality"): "100.000000",
            (SECTION_SCAL, "sg.ViewDistanceQuality"): "3",
            (SECTION_SCAL, "sg.ShadowQuality"): "3",
            (SECTION_SCAL, "sg.GlobalIlluminationQuality"): "3",
            (SECTION_SCAL, "sg.ReflectionQuality"): "3",
            (SECTION_SCAL, "sg.AntiAliasingQuality"): "3",
            (SECTION_SCAL, "sg.TextureQuality"): tex,
            (SECTION_SCAL, "sg.EffectsQuality"): "3",
            (SECTION_SCAL, "sg.PostProcessQuality"): "3",
            (SECTION_SCAL, "sg.FoliageQuality"): "3",
            (SECTION_SCAL, "sg.ShadingQuality"): "3",
            (SECTION_MAIN, "bShowGrass"): "True",
        }
    else:
        raise ValueError("unknown preset")
    if fps_cap is not None:
        ch[(SECTION_MAIN, "FrameRateLimit")] = f"{float(fps_cap):.6f}"
    return ch


def preview_preset(preset: str, fps_cap: int | None, vram_gb: float | None) -> dict:
    f = config_file()
    if not f or not f.exists():
        return {"ok": False, "error": "Fortnite config file not found (launch Fortnite once)." if f else "Windows only"}
    text, _ = _read_text(f)
    ini = parse_ini(text)
    rows = []
    for (sec, key), new in preset_changes(preset, fps_cap, vram_gb).items():
        cur = ini.get(sec, {}).get(key)
        rows.append({
            "section": sec, "key": key, "label": KNOWN_KEYS.get((sec, key), {}).get("label", key),
            "current": describe_value(key, cur) if cur is not None else None,
            "target": describe_value(key, new),
            "present": cur is not None,
            "changes": cur is not None and cur != new,
        })
    return {"ok": True, "rows": rows}


def apply_preset(preset: str, fps_cap: int | None, vram_gb: float | None) -> dict:
    if running():
        return {"ok": False, "error": "Close Fortnite first - it rewrites GameUserSettings.ini when it exits, which would undo the change."}
    f = config_file()
    if not f or not f.exists():
        return {"ok": False, "error": "Fortnite config file not found."}
    text, enc = _read_text(f)
    changes = preset_changes(preset, fps_cap, vram_gb)
    new_text, applied = edit_ini(text, changes)
    present = {(s, k) for s, sec in parse_ini(text).items() for k in sec}
    skipped = [KNOWN_KEYS.get(k, {}).get("label", k[1]) for k in changes if k not in present]
    if not applied:
        return {"ok": True, "changed": [], "skipped": skipped, "message": "Your config already matches this preset."}
    backup = create_backup(f"Automatic backup before '{preset}' preset")
    if not backup.get("ok"):
        return {"ok": False, "error": "Could not create a backup; nothing was changed."}
    # The first pre-change backup is the "original" used by one-click Restore All
    store.remember("fortnite.config", "Fortnite settings file (GameUserSettings.ini)", backup["id"], f"backup {backup['id']}")
    data = new_text.encode("utf-16") if enc == "utf-16" else (b"\xef\xbb\xbf" + new_text.encode("utf-8") if enc == "utf-8-sig" else new_text.encode("utf-8"))
    tmp = f.with_suffix(".ini.nitro-tmp")
    tmp.write_bytes(data)
    os.replace(tmp, f)
    # verify
    verify = parse_ini(_read_text(f)[0])
    bad = [k for (s, k, _, new) in applied if verify.get(s, {}).get(k) != new]
    rows = [{"label": KNOWN_KEYS.get((s, k), {}).get("label", k), "key": k, "from": describe_value(k, old), "to": describe_value(k, new)} for s, k, old, new in applied]
    store.log("fortnite.config", f"Fortnite config preset: {preset}", None, f"{len(applied)} settings", "applied" if not bad else "failed",
              f"backup {backup['id']}" + (f"; verification failed for {bad}" if bad else ""))
    return {"ok": not bad, "changed": rows, "skipped": skipped, "backup": backup["id"], "verify_failed": bad}


# ---------------------------------------------------------------------------
# Recommendations (text)
# ---------------------------------------------------------------------------
def recommendations(hw: dict) -> dict:
    """hw: output of advisor.hardware_profile()."""
    tier = hw.get("gpu_tier", "unknown")
    refresh = hw.get("refresh_hz") or 60
    rtx = hw.get("gpu_rtx", False)
    vram = hw.get("vram_gb") or 0
    cpu_weak = hw.get("cpu_tier") in ("low",)
    perf_mode = tier in ("entry", "low") or cpu_weak or hw.get("ram_gb", 16) < 12
    comp_cap = _cap_for(refresh, hw.get("gsync", None))
    competitive = {
        "rendering_mode": {
            "value": "Performance mode" if perf_mode else "DirectX 12 (or Performance mode for maximum FPS)",
            "why": "Performance mode uses a lighter renderer with simplified meshes and textures - the largest FPS gain available, at a clear visual cost. "
                   "DirectX 12 looks better and supports DLSS/Reflex Boost; first matches after an update may stutter while shaders compile.",
        },
        "window_mode": {"value": "Fullscreen", "why": "Fullscreen gives the lowest latency and lets G-SYNC/FreeSync work reliably."},
        "fps_cap": {"value": comp_cap["label"], "why": comp_cap["why"]},
        "vsync": {"value": "Off", "why": "V-Sync adds input latency. Use an FPS cap or G-SYNC instead."},
        "resolution_3d": {"value": "100%", "why": "Lowering 3D resolution blurs the image; only lower it if you are heavily GPU-bound."},
        "view_distance": {"value": "Far" if tier not in ("entry",) else "Medium", "why": "Mostly affects distant objects; players are drawn regardless. Far is a good balance."},
        "shadows": {"value": "Off", "why": "Shadows are one of the most expensive settings and add visual noise."},
        "global_illumination": {"value": "Off (Lumen off)", "why": "Lumen GI/reflections are very heavy."},
        "reflections": {"value": "Off", "why": "Large FPS cost for little competitive benefit."},
        "textures": {"value": "Medium" if vram >= 6 else "Low", "why": "Textures mostly cost VRAM, not FPS. Keep them within your VRAM budget to avoid stutter."},
        "effects": {"value": "Low", "why": "Reduces explosion/particle clutter."},
        "post_processing": {"value": "Low", "why": "Removes bloom/film effects for a cleaner image."},
        "anti_aliasing": {"value": "Off or TSR Low", "why": "Sharper image and more FPS; TSR Low smooths edges at small cost."},
        "nanite": {"value": "Off", "why": "Nanite virtualised geometry is GPU-heavy."},
        "ray_tracing": {"value": "Off", "why": "Hardware ray tracing has a large FPS cost."},
        "motion_blur": {"value": "Off", "why": "Blur reduces visual clarity during fast movement."},
        "reflex": {
            "value": "On + Boost" if hw.get("gpu_vendor") == "NVIDIA" else "Not available (NVIDIA only)",
            "why": "NVIDIA Reflex reduces system latency by keeping the render queue empty. Boost keeps GPU clocks high when CPU-bound (slightly more power). "
                   "With Reflex on, the driver's Low Latency Mode is ignored.",
        },
        "dlss": {"value": "Off, or Quality if GPU-bound" if rtx else "Not available (requires RTX)", "why": "DLSS raises FPS when GPU-limited; at very high FPS you are usually CPU-limited and it helps less."},
    }
    visual = {
        "rendering_mode": {"value": "DirectX 12", "why": "Required for Lumen, Nanite, DLSS and hardware ray tracing."},
        "window_mode": {"value": "Fullscreen", "why": "Best frame pacing."},
        "fps_cap": {"value": f"{refresh} FPS (monitor refresh)", "why": "Match your refresh rate for smooth pacing at high settings."},
        "vsync": {"value": "Off (use G-SYNC + cap) or On without VRR", "why": "Tear-free without extra latency when G-SYNC is available."},
        "quality_preset": {"value": "Epic" if tier in ("high", "enthusiast") else "High" if tier == "mid" else "Medium", "why": "Chosen from your GPU class."},
        "global_illumination": {"value": "Lumen Epic" if tier in ("high", "enthusiast") else "Lumen High" if tier == "mid" else "Off", "why": "Lumen adds realistic lighting at a high cost."},
        "nanite": {"value": "On" if tier in ("mid", "high", "enthusiast") else "Off", "why": "Higher geometric detail."},
        "textures": {"value": "Epic" if vram >= 10 else "High" if vram >= 6 else "Medium", "why": "Keep within your VRAM."},
        "ray_tracing": {"value": "On (with DLSS)" if rtx and tier == "enthusiast" else "Off", "why": "Only on the fastest RTX cards."},
        "dlss": {"value": "Quality" if rtx else "TSR Quality", "why": "Upscaling recovers FPS with minimal visual loss."},
        "reflex": {"value": "On" if hw.get("gpu_vendor") == "NVIDIA" else "Not available", "why": "Lower latency at no visual cost."},
    }
    return {"competitive": competitive, "visual": visual, "performance_mode_recommended": perf_mode, "fps_cap": comp_cap}


def _cap_for(refresh: int, gsync) -> dict:
    if refresh and refresh >= 100:
        return {
            "value": max(30, refresh - 3) if gsync else refresh,
            "label": f"{refresh - 3} FPS (with G-SYNC/FreeSync) or {refresh} FPS",
            "why": f"Your display runs at {refresh} Hz. With VRR, capping ~3 FPS below refresh keeps G-SYNC engaged and latency low. "
                   "Without VRR, cap at the refresh rate or a stable value you can hold during fights - consistent frame times feel better than a higher but erratic FPS.",
        }
    return {"value": 60 if not refresh else refresh, "label": f"{refresh or 60} FPS", "why": "Match your monitor's refresh rate."}
