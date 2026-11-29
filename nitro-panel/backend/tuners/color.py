"""Display colour control for the Bubble Builds profile.

NVIDIA-side (applied by NITRO PANEL):
  * Digital vibrance  - NVAPI DVC (experimental legacy interface, read-back verified)
  * Brightness / contrast / gamma - Windows gamma ramp (GDI SetDeviceGammaRamp, documented). This is
    the same hardware lookup table NVIDIA Control Panel's "Adjust desktop color settings" programs.
NVIDIA-side (guidance only): Hue - not exposed through any public API.
Fortnite-side (guidance only): in-game Brightness, Colour-blind mode/strength, rendering mode.
"""
from __future__ import annotations

import time
import uuid

from ..core import winapi
from ..core.util import IS_WINDOWS, data_dir, read_json, write_json
from .backup import store
from .nvapi import nvapi

DEFAULTS = {"vibrance": 50, "brightness": 50, "contrast": 50, "gamma": 1.0}

BUBBLE_PRESET = {
    "id": "bubble-default",
    "name": "Bubble Builds (starting point)",
    "builtin": True,
    "vibrance": 85,
    "brightness": 52,
    "contrast": 56,
    "gamma": 1.05,
    "fortnite": {"brightness": "110-120%", "color_blind_mode": "Off (or try Tritanope / Deuteranope at low strength)", "rendering": "Performance mode or DirectX 12"},
    "notes": "A community-style vivid look: strong digital vibrance with slightly lifted contrast. Appearance is subjective - adjust to taste.",
}

GAMMA_KEY = "color.gamma"
DVC_KEY = "color.vibrance"


def make_ramp(brightness: float, contrast: float, gamma: float) -> list[int]:
    """NVIDIA-Control-Panel-style ramp. brightness/contrast: 0-100 (50 = neutral). gamma: 0.3-2.8 (1.0 = neutral)."""
    gamma = max(0.3, min(2.8, float(gamma)))
    c = 1.0 + (float(contrast) - 50.0) / 50.0     # 0..2
    b = (float(brightness) - 50.0) / 100.0         # -0.5..+0.5
    ramp = []
    for i in range(256):
        v = i / 255.0
        v = v ** (1.0 / gamma)
        v = (v - 0.5) * c + 0.5
        v = v + b
        ramp.append(int(round(max(0.0, min(1.0, v)) * 65535)))
    return ramp


def identity_ramp() -> list[int]:
    return [int(round(i / 255.0 * 65535)) for i in range(256)]


def _ramp_matches(a: list[int], b: list[int], tol: int = 300) -> bool:
    return all(abs(x - y) <= tol for x, y in zip(a, b))


def vibrance_to_level(pct: float, max_level: int) -> int:
    pct = max(50.0, min(100.0, float(pct)))
    return int(round((pct - 50.0) / 50.0 * max_level))


def level_to_vibrance(level: int, max_level: int) -> float:
    return round(50.0 + 50.0 * level / max_level, 1) if max_level else 50.0


def status() -> dict:
    displays = winapi.displays()
    gamma = []
    for d in displays:
        ramp = winapi.get_gamma_ramp(d["device"])
        gamma.append({
            "device": d["device"],
            "monitor": d.get("monitor"),
            "primary": d.get("primary"),
            "readable": ramp is not None,
            "is_identity": bool(ramp and all(_ramp_matches(ch, identity_ramp(), 400) for ch in ramp)),
        })
    api = nvapi()
    dvc = api.dvc_get() if api.ok else []
    return {
        "platform_supported": IS_WINDOWS,
        "gamma": {"supported": any(g["readable"] for g in gamma), "displays": gamma},
        "vibrance": {
            "supported": bool(dvc),
            "reason": None if dvc else (api.error if not api.ok else "This driver does not expose the legacy NVAPI vibrance interface"),
            "displays": [{**x, "percent": level_to_vibrance(x["current"], x["max"])} for x in dvc],
            "experimental": True,
        },
        "modified": {"gamma": store.original(GAMMA_KEY) is not None, "vibrance": store.original(DVC_KEY) is not None},
    }


def apply(settings: dict) -> dict:
    """Apply vibrance + brightness/contrast/gamma. Returns honest per-part results."""
    results = {"gamma": [], "vibrance": [], "summary": []}
    b = settings.get("brightness", 50)
    c = settings.get("contrast", 50)
    g = settings.get("gamma", 1.0)
    want = make_ramp(b, c, g)

    # --- gamma ramp -----------------------------------------------------------
    displays = winapi.displays()
    if not displays:
        results["summary"].append("Brightness/contrast/gamma: not applied - no Windows displays found (Windows only).")
    else:
        originals = {}
        for d in displays:
            r = winapi.get_gamma_ramp(d["device"])
            if r is not None:
                originals[d["device"]] = r
        store.remember(GAMMA_KEY, "Display gamma ramp (brightness/contrast/gamma)", originals, "Original display colour")
        for d in displays:
            ok = winapi.set_gamma_ramp(d["device"], [want, want, want])
            back = winapi.get_gamma_ramp(d["device"]) if ok else None
            verified = bool(back and _ramp_matches(back[0], want))
            status_ = "applied" if verified else ("failed" if not ok else "unverified")
            detail = None
            if not ok:
                detail = "Windows rejected this gamma ramp (values too far from neutral). Use milder brightness/contrast/gamma values."
            elif not verified:
                detail = "Ramp was accepted but reads back differently (another app or the driver may be controlling colour)."
            results["gamma"].append({"device": d["device"], "monitor": d.get("monitor"), "status": status_, "detail": detail})
        okc = sum(1 for r in results["gamma"] if r["status"] == "applied")
        results["summary"].append(f"Brightness/contrast/gamma: applied and verified on {okc} of {len(displays)} display(s).")
        store.log(GAMMA_KEY, "Display gamma ramp", None, f"B{b} C{c} G{g}", "applied" if okc else "failed", "; ".join(r["detail"] or "" for r in results["gamma"] if r["detail"]))

    # --- digital vibrance -----------------------------------------------------
    vib = settings.get("vibrance")
    api = nvapi()
    dvc = api.dvc_get() if api.ok else []
    if vib is None:
        pass
    elif not dvc:
        reason = api.error if not api.ok else "driver does not expose the legacy vibrance interface"
        results["summary"].append(f"Digital vibrance: NOT applied - {reason}. Set it manually in NVIDIA Control Panel > Display > Adjust desktop color settings.")
    else:
        store.remember(DVC_KEY, "NVIDIA digital vibrance", {str(x["index"]): x["current"] for x in dvc}, ", ".join(f"{level_to_vibrance(x['current'], x['max'])}%" for x in dvc))
        levels = {x["index"]: vibrance_to_level(vib, x["max"]) for x in dvc}
        try:
            api.dvc_set(levels)
        except Exception as exc:
            results["summary"].append(f"Digital vibrance: failed - {exc}")
        after = {x["index"]: x for x in api.dvc_get()}
        for idx, lvl in levels.items():
            got = after.get(idx, {}).get("current")
            mx = after.get(idx, {}).get("max", 0)
            results["vibrance"].append({
                "index": idx,
                "requested": vib,
                "status": "applied" if got == lvl else "failed",
                "reads_back": level_to_vibrance(got, mx) if got is not None else None,
            })
        okv = sum(1 for r in results["vibrance"] if r["status"] == "applied")
        results["summary"].append(f"Digital vibrance: {vib}% applied and verified on {okv} of {len(levels)} NVIDIA display(s).")
        store.log(DVC_KEY, "NVIDIA digital vibrance", None, f"{vib}%", "applied" if okv else "failed", "")
    results["summary"].append("Hue: NVIDIA Control Panel only (no public API). Fortnite brightness / colour-blind mode: set in-game.")
    return results


def reset_defaults() -> dict:
    """Neutral colour: identity gamma ramp and 50% vibrance (driver default)."""
    return apply({**DEFAULTS})


def restore_original() -> dict:
    out = {"gamma": None, "vibrance": None}
    orig = store.original(GAMMA_KEY)
    if orig:
        okc = 0
        for dev, ramp in (orig["value"] or {}).items():
            if winapi.set_gamma_ramp(dev, ramp):
                okc += 1
        out["gamma"] = f"restored on {okc} display(s)"
        store.forget(GAMMA_KEY)
        store.log(GAMMA_KEY, "Display gamma ramp", None, "original", "restored", out["gamma"], action="restore")
    orig = store.original(DVC_KEY)
    if orig:
        api = nvapi()
        try:
            api.dvc_set({int(k): int(v) for k, v in orig["value"].items()})
            out["vibrance"] = f"restored to {orig.get('display')}"
            store.forget(DVC_KEY)
            store.log(DVC_KEY, "NVIDIA digital vibrance", None, orig.get("display"), "restored", "", action="restore")
        except Exception as exc:
            out["vibrance"] = f"failed: {exc}"
    return out


# --- saved Bubble Builds profiles ---------------------------------------------
_FILE = "bubble_profiles.json"


def profiles() -> list[dict]:
    return [BUBBLE_PRESET, *read_json(data_dir() / _FILE, [])]


def save_profile(p: dict) -> dict:
    items = read_json(data_dir() / _FILE, [])
    clean = {
        "name": (p.get("name") or "My Bubble Builds")[:60],
        "vibrance": max(50, min(100, float(p.get("vibrance", 50)))),
        "brightness": max(0, min(100, float(p.get("brightness", 50)))),
        "contrast": max(0, min(100, float(p.get("contrast", 50)))),
        "gamma": max(0.3, min(2.8, float(p.get("gamma", 1.0)))),
        "notes": (p.get("notes") or "")[:300],
        "fortnite": p.get("fortnite") or {},
    }
    if p.get("id") and not p.get("builtin"):
        for it in items:
            if it["id"] == p["id"]:
                it.update(clean, updated=time.time())
                write_json(data_dir() / _FILE, items)
                return it
    new = {"id": uuid.uuid4().hex[:10], "created": time.time(), **clean}
    items.append(new)
    write_json(data_dir() / _FILE, items)
    return new


def delete_profile(pid: str) -> bool:
    items = read_json(data_dir() / _FILE, [])
    new = [i for i in items if i["id"] != pid]
    write_json(data_dir() / _FILE, new)
    return len(new) != len(items)
