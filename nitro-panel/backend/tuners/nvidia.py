"""NVIDIA tuner: driver profile settings as reversible tweaks + game profiles + saved presets."""
from __future__ import annotations

import time
import uuid

from ..core.util import data_dir, read_json, write_json
from .backup import store
from .base import Tweak, TweakError
from .nvapi import SETTINGS, NvApiError, nvapi, value_label

GAMES = [
    {"id": "fortnite", "name": "Fortnite", "exe": "FortniteClient-Win64-Shipping.exe", "reflex": True},
    {"id": "valorant", "name": "VALORANT", "exe": "VALORANT-Win64-Shipping.exe", "reflex": True},
    {"id": "cs2", "name": "Counter-Strike 2", "exe": "cs2.exe", "reflex": True},
    {"id": "apex", "name": "Apex Legends", "exe": "r5apex.exe", "reflex": True},
    {"id": "overwatch", "name": "Overwatch 2", "exe": "Overwatch.exe", "reflex": True},
    {"id": "rocketleague", "name": "Rocket League", "exe": "RocketLeague.exe", "reflex": False},
    {"id": "rivals", "name": "Marvel Rivals", "exe": "Marvel-Win64-Shipping.exe", "reflex": True},
]

# Recommended driver presets (values from NvApiDriverSettings.h)
PRESETS = {
    "competitive": {
        "name": "Competitive / Max FPS",
        "values": {"power_mode": 1, "texture_quality": 20, "aniso_sample_opt": 1, "trilinear_opt": 1, "low_latency": 1, "vsync": 0x08416747},
        "notes": "Maximum responsiveness. Apply to the game's profile so the GPU only stays at high clocks while playing.",
    },
    "balanced": {
        "name": "Balanced",
        "values": {"power_mode": 5, "texture_quality": 0, "aniso_sample_opt": 0, "trilinear_opt": 1, "low_latency": 1, "vsync": 0x60925292},
        "notes": "Driver defaults with Low Latency Mode on.",
    },
    "quality": {
        "name": "Visual Quality",
        "values": {"power_mode": 5, "texture_quality": 0xFFFFFFF6, "aniso_sample_opt": 0, "trilinear_opt": 0, "low_latency": 0, "vsync": 0x60925292},
        "notes": "Best texture filtering; leave power management at Normal.",
    },
    "defaults": {
        "name": "NVIDIA defaults",
        "values": {k: m["default"] for k, m in SETTINGS.items()},
        "notes": "Driver default values for all settings NITRO PANEL manages.",
    },
}


class NvDrsTweak(Tweak):
    category = "NVIDIA"
    where = "NVIDIA Control Panel > Manage 3D settings"

    def __init__(self, app: str | None, key: str, app_name: str | None = None):
        self.app = app
        self.key = key
        meta = SETTINGS[key]
        scope = app or "global"
        self.id = f"nv.{scope}.{key}"
        self.name = f"{meta['name']} ({app_name or ('Global' if app is None else app)})"
        self.description = meta["desc"]
        self.tradeoff = meta["tradeoff"]

    def supported(self):
        api = nvapi()
        if not api.ok:
            return False, api.error
        return True, None

    def options(self):
        opts = SETTINGS[self.key]["options"]
        if opts is None:
            return []
        return [{"value": v, "label": l} for v, l in opts]

    def display(self, value):
        return "Unknown" if value is None else value_label(self.key, int(value))

    def current(self):
        return nvapi().current_value(self.app, self.key)

    def snapshot(self):
        return nvapi().snapshot_setting(self.app, self.key)

    def restore_snapshot(self, snap):
        nvapi().restore_setting(self.app, self.key, snap)

    def set(self, value):
        if SETTINGS[self.key]["options"] is None:
            value = max(0, min(1023, int(value)))
        nvapi().set_values(self.app, {self.key: int(value)})

    def apply(self, value):
        try:
            return super().apply(value)
        except NvApiError as exc:
            store.log(self.id, self.name, None, self.display(value), "failed", str(exc))
            return {"id": self.id, "name": self.name, "status": "failed", "detail": str(exc)}


def tweak_for(app: str | None, key: str) -> NvDrsTweak:
    name = None
    for g in GAMES:
        if g["exe"] == app:
            name = g["name"]
    return NvDrsTweak(app, key, name)


def parse_tweak_id(tid: str) -> NvDrsTweak | None:
    if not tid.startswith("nv."):
        return None
    rest = tid[3:]
    scope, _, key = rest.rpartition(".")
    if key not in SETTINGS:
        return None
    return tweak_for(None if scope == "global" else scope, key)


def status() -> dict:
    api = nvapi()
    return {"available": api.ok, "error": api.error, "driver": api.driver}


def read_scope(app: str | None) -> dict:
    api = nvapi()
    if not api.ok:
        return {"ok": False, "error": api.error}
    res = api.read_profile(app)
    if res.get("ok"):
        for key, v in res["settings"].items():
            v["label"] = value_label(key, v["value"])
            v["modified_by_nitro"] = store.original(f"nv.{app or 'global'}.{key}") is not None
    return res


def apply_values(app: str | None, values: dict) -> list[dict]:
    results = []
    for key, v in values.items():
        if key not in SETTINGS:
            results.append({"id": key, "status": "failed", "detail": "unknown setting"})
            continue
        results.append(tweak_for(app, key).apply(int(v)))
    return results


def restore_scope(app: str | None) -> list[dict]:
    prefix = f"nv.{app or 'global'}."
    out = []
    for tid in list(store.originals()):
        if tid.startswith(prefix):
            t = parse_tweak_id(tid)
            if t:
                try:
                    out.append(t.restore())
                except NvApiError as exc:
                    out.append({"id": tid, "status": "failed", "detail": str(exc)})
    return out


def settings_catalog() -> list[dict]:
    return [
        {"key": k, "name": m["name"], "desc": m["desc"], "tradeoff": m["tradeoff"], "default": m["default"],
         "options": [{"value": v, "label": l} for v, l in m["options"]] if m["options"] else None}
        for k, m in SETTINGS.items()
    ]


# --- user-saved NVIDIA presets ----------------------------------------------
_PRESETS_FILE = "nvidia_presets.json"


def user_presets() -> list[dict]:
    return read_json(data_dir() / _PRESETS_FILE, [])


def save_preset(name: str, values: dict, preset_id: str | None = None) -> dict:
    items = user_presets()
    clean = {k: int(v) for k, v in values.items() if k in SETTINGS}
    if preset_id:
        for p in items:
            if p["id"] == preset_id:
                p.update(name=name[:60], values=clean, updated=time.time())
                write_json(data_dir() / _PRESETS_FILE, items)
                return p
    p = {"id": uuid.uuid4().hex[:10], "name": name[:60] or "My preset", "values": clean, "created": time.time()}
    items.append(p)
    write_json(data_dir() / _PRESETS_FILE, items)
    return p


def delete_preset(preset_id: str) -> bool:
    items = user_presets()
    new = [p for p in items if p["id"] != preset_id]
    write_json(data_dir() / _PRESETS_FILE, new)
    return len(new) != len(items)
