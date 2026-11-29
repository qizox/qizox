"""Gaming profiles: named bundles of reversible changes, with an exact preview of what each changes."""
from __future__ import annotations

import time
import uuid

from ..core.util import data_dir, read_json, write_json
from . import color, dns, fortnite, nvidia
from . import windows as wt
from .advisor import hardware_profile
from .backup import store
from .nvapi import SETTINGS as NV_SETTINGS, value_label

FORTNITE_EXE = fortnite.EXE_NAME
BALANCED_GUID = "381b4222-f694-41f0-9685-ff5bb260df2e"

BUILTIN: list[dict] = [
    {
        "id": "fortnite-competitive",
        "name": "Fortnite Competitive",
        "builtin": True,
        "summary": "Lowest latency and highest FPS for Fortnite. Visual quality is deliberately reduced.",
        "tradeoffs": "Higher power use and heat while playing; Fortnite looks noticeably plainer; mouse acceleration off on the desktop.",
        "steps": [
            {"type": "tweak", "id": "win.power_plan", "value": "__performance__"},
            {"type": "tweak", "id": "win.game_mode", "value": True},
            {"type": "tweak", "id": "win.background_recording", "value": False},
            {"type": "tweak", "id": "win.mouse_precision", "value": False},
            {"type": "tweak", "id": "win.gpu_pref.fortnite", "value": 2},
            {"type": "nvidia", "scope": FORTNITE_EXE, "values": {"power_mode": 1, "texture_quality": 20, "aniso_sample_opt": 1, "vsync": 0x08416747}},
            {"type": "fortnite_config", "preset": "competitive", "fps_cap": "auto"},
        ],
    },
    {
        "id": "fortnite-bubble",
        "name": "Fortnite Bubble Builds",
        "builtin": True,
        "summary": "Competitive Fortnite setup plus the vivid Bubble Builds display colour profile.",
        "tradeoffs": "Colours are boosted for the whole desktop until you restore or reset them. Same performance trade-offs as Competitive.",
        "steps": [
            {"type": "tweak", "id": "win.power_plan", "value": "__performance__"},
            {"type": "tweak", "id": "win.game_mode", "value": True},
            {"type": "tweak", "id": "win.background_recording", "value": False},
            {"type": "tweak", "id": "win.gpu_pref.fortnite", "value": 2},
            {"type": "nvidia", "scope": FORTNITE_EXE, "values": {"power_mode": 1, "texture_quality": 20, "aniso_sample_opt": 1}},
            {"type": "fortnite_config", "preset": "competitive", "fps_cap": "auto"},
            {"type": "color", "profile": "bubble-default"},
        ],
    },
    {
        "id": "max-fps",
        "name": "Maximum FPS",
        "builtin": True,
        "summary": "System-wide performance bias for all games.",
        "tradeoffs": "Global texture filtering set to Performance (slight shimmer in every game); higher idle power with the performance power plan.",
        "steps": [
            {"type": "tweak", "id": "win.power_plan", "value": "__performance__"},
            {"type": "tweak", "id": "win.game_mode", "value": True},
            {"type": "tweak", "id": "win.background_recording", "value": False},
            {"type": "tweak", "id": "win.windowed_optimizations", "value": True},
            {"type": "nvidia", "scope": "global", "values": {"texture_quality": 10, "low_latency": 1}},
        ],
    },
    {
        "id": "balanced",
        "name": "Balanced Gaming",
        "builtin": True,
        "summary": "Sensible defaults: Balanced power plan, Game Mode on, background recording off, NVIDIA defaults with Low Latency Mode.",
        "tradeoffs": "Minimal. Slightly slower CPU clock ramp-up than High performance on some systems.",
        "steps": [
            {"type": "tweak", "id": "win.power_plan", "value": BALANCED_GUID},
            {"type": "tweak", "id": "win.game_mode", "value": True},
            {"type": "tweak", "id": "win.background_recording", "value": False},
            {"type": "tweak", "id": "win.windowed_optimizations", "value": True},
            {"type": "nvidia", "scope": "global", "values": {"power_mode": 5, "texture_quality": 0, "low_latency": 1, "vsync": 0x60925292}},
        ],
    },
]

_CUSTOM_FILE = "custom_profiles.json"


def custom_profiles() -> list[dict]:
    return read_json(data_dir() / _CUSTOM_FILE, [])


def all_profiles() -> list[dict]:
    return [*BUILTIN, *custom_profiles()]


def get_profile(pid: str) -> dict | None:
    return next((p for p in all_profiles() if p["id"] == pid), None)


def save_custom(p: dict) -> dict:
    items = custom_profiles()
    steps = [s for s in (p.get("steps") or []) if s.get("type") in ("tweak", "nvidia", "fortnite_config", "color")]
    clean = {"name": (p.get("name") or "Custom Profile")[:60], "summary": (p.get("summary") or "User-defined profile.")[:200],
             "tradeoffs": (p.get("tradeoffs") or "See each change below.")[:300], "steps": steps, "builtin": False}
    if p.get("id"):
        for it in items:
            if it["id"] == p["id"]:
                it.update(clean, updated=time.time())
                write_json(data_dir() / _CUSTOM_FILE, items)
                return it
    new = {"id": "custom-" + uuid.uuid4().hex[:8], "created": time.time(), **clean}
    items.append(new)
    write_json(data_dir() / _CUSTOM_FILE, items)
    return new


def delete_custom(pid: str) -> bool:
    items = custom_profiles()
    new = [p for p in items if p["id"] != pid]
    write_json(data_dir() / _CUSTOM_FILE, new)
    return len(new) != len(items)


def _resolve_value(step: dict):
    v = step.get("value")
    if v == "__performance__":
        return wt.TWEAKS["win.power_plan"].preferred_performance_plan()
    return v


def _fps_cap(step: dict, hw: dict) -> int | None:
    cap = step.get("fps_cap")
    if cap == "auto":
        return hw.get("refresh_hz") or 60  # match refresh rate; the UI explains the "3 below refresh" rule for G-SYNC
    if cap in (None, "", "keep"):
        return None
    return int(cap)


def preview(profile: dict) -> list[dict]:
    """Exactly what applying `profile` would change, with current -> target per item."""
    rows = []
    hw = None
    for step in profile["steps"]:
        t = step["type"]
        if t == "tweak":
            tw = wt.TWEAKS.get(step["id"])
            if not tw:
                continue
            st = tw.state()
            target = _resolve_value(step)
            row = {"group": "Windows", "name": tw.name, "where": tw.where, "tradeoff": tw.tradeoff, "supported": st["supported"] and target is not None,
                   "reason": st["reason"] if st["supported"] else st["reason"], "current": st["display"], "target": tw.display(target) if st["supported"] else None}
            if st["supported"] and target is None:
                row["reason"] = "No high-performance power plan exists on this PC (Windows only offers Balanced)."
            row["changes"] = bool(row["supported"] and st["value"] != target)
            rows.append(row)
        elif t == "nvidia":
            app = None if step["scope"] == "global" else step["scope"]
            scope_name = "Global" if app is None else ("Fortnite" if app == FORTNITE_EXE else app)
            cur = nvidia.read_scope(app)
            for key, v in step["values"].items():
                meta = NV_SETTINGS[key]
                row = {"group": f"NVIDIA ({scope_name} profile)", "name": meta["name"], "where": "NVIDIA Control Panel > Manage 3D settings", "tradeoff": meta["tradeoff"],
                       "target": value_label(key, v)}
                if cur.get("ok"):
                    cv = cur["settings"][key]["value"]
                    row.update(supported=True, current=value_label(key, cv), changes=cv != v)
                else:
                    row.update(supported=False, reason=cur.get("error"), current=None, changes=False)
                rows.append(row)
        elif t == "fortnite_config":
            hw = hw or hardware_profile()
            cap = _fps_cap(step, hw)
            pv = fortnite.preview_preset(step["preset"], cap, hw.get("vram_gb"))
            if not pv.get("ok"):
                rows.append({"group": "Fortnite settings file", "name": f"'{step['preset']}' preset", "supported": False, "reason": pv.get("error"), "changes": False})
            else:
                for r in pv["rows"]:
                    rows.append({"group": "Fortnite settings file", "name": r["label"], "supported": r["present"],
                                 "reason": None if r["present"] else "Not present in your GameUserSettings.ini - set it in-game",
                                 "current": r["current"], "target": r["target"], "changes": r["changes"], "where": "Fortnite > Settings > Video"})
        elif t == "color":
            prof = next((p for p in color.profiles() if p["id"] == step.get("profile")), None) or step.get("settings") or {}
            st = color.status()
            rows.append({"group": "Display colour", "name": "Digital vibrance", "supported": st["vibrance"]["supported"], "reason": st["vibrance"]["reason"],
                         "current": ", ".join(f"{d['percent']}%" for d in st["vibrance"]["displays"]) or None, "target": f"{prof.get('vibrance')}%", "changes": True,
                         "where": "NVIDIA Control Panel > Display > Adjust desktop color settings", "tradeoff": "Affects the whole desktop, not just Fortnite."})
            rows.append({"group": "Display colour", "name": "Brightness / contrast / gamma", "supported": st["gamma"]["supported"],
                         "reason": None if st["gamma"]["supported"] else "Gamma ramp not readable (Windows only)",
                         "current": "Neutral" if all(d["is_identity"] for d in st["gamma"]["displays"]) and st["gamma"]["displays"] else "Custom" if st["gamma"]["displays"] else None,
                         "target": f"B {prof.get('brightness')}% / C {prof.get('contrast')}% / G {prof.get('gamma')}", "changes": True,
                         "where": "NVIDIA Control Panel > Display > Adjust desktop color settings", "tradeoff": "Affects the whole desktop."})
    return rows


def apply(profile: dict) -> dict:
    results = []
    hw = None
    for step in profile["steps"]:
        t = step["type"]
        try:
            if t == "tweak":
                tw = wt.TWEAKS.get(step["id"])
                target = _resolve_value(step)
                if tw is None:
                    continue
                if target is None:
                    results.append({"name": tw.name, "status": "unsupported", "detail": "No high-performance power plan available"})
                    continue
                results.append(tw.apply(target))
            elif t == "nvidia":
                app = None if step["scope"] == "global" else step["scope"]
                results.extend(nvidia.apply_values(app, step["values"]))
            elif t == "fortnite_config":
                hw = hw or hardware_profile()
                r = fortnite.apply_preset(step["preset"], _fps_cap(step, hw), hw.get("vram_gb"))
                if r.get("ok"):
                    results.append({"name": f"Fortnite config ({step['preset']})", "status": "applied" if r.get("changed") else "unchanged",
                                    "detail": f"{len(r.get('changed', []))} settings changed; backup {r.get('backup') or 'not needed'}" +
                                              (f"; not in file: {', '.join(r['skipped'])}" if r.get("skipped") else "")})
                else:
                    results.append({"name": f"Fortnite config ({step['preset']})", "status": "failed" if fortnite.config_file() else "unsupported", "detail": r.get("error")})
            elif t == "color":
                prof = next((p for p in color.profiles() if p["id"] == step.get("profile")), None) or step.get("settings") or {}
                r = color.apply(prof)
                ok_g = any(x["status"] == "applied" for x in r["gamma"])
                ok_v = any(x["status"] == "applied" for x in r["vibrance"])
                results.append({"name": "Display colour (Bubble Builds)", "status": "applied" if (ok_g or ok_v) else "unsupported", "detail": " ".join(r["summary"])})
        except Exception as exc:
            results.append({"name": step.get("id") or t, "status": "failed", "detail": str(exc)})
    settings = read_json(data_dir() / "settings.json", {})
    settings["active_profile"] = {"id": profile["id"], "name": profile["name"], "applied": time.time()}
    write_json(data_dir() / "settings.json", settings)
    return {"profile": profile["name"], "results": results}


def restore_all() -> list[dict]:
    """One-click restore of every original value NITRO PANEL backed up."""
    out = []
    color_done = False
    for key in list(store.originals()):
        try:
            if key.startswith("win."):
                tw = wt.TWEAKS.get(key)
                if tw:
                    out.append(tw.restore())
            elif key.startswith("nv."):
                tw = nvidia.parse_tweak_id(key)
                if tw:
                    out.append(tw.restore())
            elif key.startswith("color.") and not color_done:
                color_done = True
                r = color.restore_original()
                out.append({"name": "Display colour", "status": "restored", "detail": f"gamma: {r['gamma'] or 'n/a'}; vibrance: {r['vibrance'] or 'n/a'}"})
            elif key.startswith("dns."):
                r = dns.restore(int(key.split(".", 1)[1]))
                out.append({"name": "DNS servers", "status": "restored" if r.get("ok") else "failed", "detail": r.get("error")})
            elif key == "fortnite.config":
                orig = store.original(key)
                r = fortnite.restore_backup(orig["value"])
                if r.get("ok"):
                    store.forget(key)
                out.append({"name": "Fortnite settings file", "status": "restored" if r.get("ok") else "failed", "detail": r.get("error") or f"from {orig['value']}"})
        except Exception as exc:
            out.append({"name": key, "status": "failed", "detail": str(exc)})
    settings = read_json(data_dir() / "settings.json", {})
    settings.pop("active_profile", None)
    write_json(data_dir() / "settings.json", settings)
    return out
