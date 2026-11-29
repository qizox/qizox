"""Reversible Windows settings. Each one corresponds to a toggle in Windows Settings (or a
documented API) - no hidden/undocumented registry hacks, no services, no security features."""
from __future__ import annotations

import re

from ..core import winapi
from ..core.util import IS_WINDOWS, cache, run
from .base import Tweak, TweakError
from .registry import REG_DWORD, REG_SZ, reg_delete, reg_restore, reg_set, reg_snapshot

KNOWN_PLANS = {
    "381b4222-f694-41f0-9685-ff5bb260df2e": "Balanced",
    "8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c": "High performance",
    "a1841308-3541-4fab-bc81-f71556f20b4a": "Power saver",
    "e9a42b02-d5df-448d-aa00-03f14749eb61": "Ultimate Performance",
}

_GUID_RE = re.compile(r"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})\s*\(([^)]*)\)\s*(\*)?")


def parse_powercfg_list(text: str) -> list[dict]:
    plans = []
    for m in _GUID_RE.finditer(text):
        guid = m.group(1).lower()
        plans.append({"guid": guid, "name": m.group(2).strip() or KNOWN_PLANS.get(guid, guid), "active": bool(m.group(3))})
    return plans


def power_plans() -> list[dict]:
    if not IS_WINDOWS:
        return []
    code, out, _ = run(["powercfg", "/list"], timeout=10)
    return parse_powercfg_list(out) if code == 0 else []


class PowerPlan(Tweak):
    id = "win.power_plan"
    name = "Power plan"
    description = "Selects the Windows power plan. High performance keeps the CPU at higher clocks and wakes it faster from idle."
    tradeoff = "Higher idle power use, heat and fan noise; shorter battery life on laptops."
    where = "Control Panel > Power Options"

    def supported(self):
        if not IS_WINDOWS:
            return False, "Windows only"
        plans = power_plans()
        if len(plans) <= 1:
            return False, "Only one power plan is available (common on Modern Standby laptops). Use Settings > System > Power > Power mode instead."
        return True, None

    def options(self):
        return [{"value": p["guid"], "label": p["name"]} for p in power_plans()]

    def current(self):
        for p in power_plans():
            if p["active"]:
                return p["guid"]
        return None

    def snapshot(self):
        return self.current()

    def restore_snapshot(self, snap):
        self.set(snap)

    def set(self, value):
        code, out, err = run(["powercfg", "/setactive", value], timeout=10)
        if code != 0:
            raise TweakError((err or out).strip() or f"powercfg exit {code}")

    def preferred_performance_plan(self) -> str | None:
        plans = {p["guid"]: p for p in power_plans()}
        for guid in ("e9a42b02-d5df-448d-aa00-03f14749eb61", "8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c"):
            if guid in plans:
                return guid
        for p in plans.values():
            if "performance" in p["name"].lower():
                return p["guid"]
        return None


class RegistryToggle(Tweak):
    hive = "HKCU"
    path = ""
    value_name = ""
    on_value = 1
    off_value = 0
    default_when_missing = True

    def supported(self):
        return (True, None) if IS_WINDOWS else (False, "Windows only")

    def current(self):
        snap = reg_snapshot(self.hive, self.path, self.value_name)
        if not snap["exists"]:
            return self.default_when_missing
        return snap["value"] == self.on_value

    def snapshot(self):
        return reg_snapshot(self.hive, self.path, self.value_name)

    def restore_snapshot(self, snap):
        reg_restore(self.hive, self.path, self.value_name, snap)

    def set(self, value):
        reg_set(self.hive, self.path, self.value_name, self.on_value if value else self.off_value, REG_DWORD)


class GameMode(RegistryToggle):
    id = "win.game_mode"
    name = "Game Mode"
    description = "Windows prioritises the game, pauses Windows Update driver installs and restart notifications while you play."
    tradeoff = "Very few. On some older systems background apps (streaming/recording) may get less CPU time."
    where = "Settings > Gaming > Game Mode"
    path = r"Software\Microsoft\GameBar"
    value_name = "AutoGameModeEnabled"
    default_when_missing = True  # Windows 10 1903+ / 11 default is On


class BackgroundRecording(RegistryToggle):
    id = "win.background_recording"
    name = "Background recording (Record what happened)"
    description = "Xbox Game Bar can continuously record the last minutes of gameplay. Turning it off frees GPU encoder and disk activity."
    tradeoff = "You lose Game Bar's 'record what happened' clips (NVIDIA Instant Replay / OBS replay buffer are alternatives)."
    where = "Settings > Gaming > Captures > Record what happened"
    path = r"Software\Microsoft\Windows\CurrentVersion\GameDVR"
    value_name = "HistoricalCaptureEnabled"
    default_when_missing = False

    def options(self):
        return [{"value": True, "label": "On (recording)"}, {"value": False, "label": "Off"}]


class MousePrecision(Tweak):
    id = "win.mouse_precision"
    name = "Enhance pointer precision (mouse acceleration)"
    description = "Windows mouse acceleration. Off = cursor movement is 1:1 with physical movement, which most players prefer for consistent aim in menus and other games."
    tradeoff = "Fortnite uses raw input in-game, so this mainly affects the desktop/menus and games without raw input. Some users prefer acceleration on high-resolution desktops."
    where = "Settings > Bluetooth & devices > Mouse > Additional mouse settings > Pointer Options"

    def supported(self):
        if not IS_WINDOWS:
            return False, "Windows only"
        return (True, None) if winapi.get_mouse_params() is not None else (False, "SystemParametersInfo unavailable")

    def current(self):
        p = winapi.get_mouse_params()
        return bool(p and p[2])

    def snapshot(self):
        return winapi.get_mouse_params()

    def restore_snapshot(self, snap):
        if not winapi.set_mouse_params(snap):
            raise TweakError("SystemParametersInfo(SPI_SETMOUSE) failed")

    def set(self, value):
        params = [6, 10, 1] if value else [0, 0, 0]  # Windows defaults when enabled
        if not winapi.set_mouse_params(params):
            raise TweakError("SystemParametersInfo(SPI_SETMOUSE) failed")


_GPU_PREF_PATH = r"Software\Microsoft\DirectX\UserGpuPreferences"


def _parse_dx_settings(s: str) -> dict:
    out = {}
    for part in (s or "").split(";"):
        if "=" in part:
            k, v = part.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def _format_dx_settings(d: dict) -> str:
    return "".join(f"{k}={v};" for k, v in d.items())


class WindowedOptimizations(Tweak):
    id = "win.windowed_optimizations"
    name = "Optimizations for windowed games"
    description = "Lets DirectX 10/11 games running in windowed/borderless mode use the modern flip presentation model for lower latency and Auto HDR/VRR support."
    tradeoff = "Rare compatibility problems with very old games or overlays; can be turned off per game in Windows Graphics settings."
    where = "Settings > System > Display > Graphics > Advanced graphics settings"

    def supported(self):
        if not IS_WINDOWS:
            return False, "Windows only"
        try:
            import sys

            if sys.getwindowsversion().build < 22000:
                return False, "Requires Windows 11"
        except Exception:
            pass
        return True, None

    def current(self):
        snap = reg_snapshot("HKCU", _GPU_PREF_PATH, "DirectXUserGlobalSettings")
        return _parse_dx_settings(snap.get("value") or "").get("SwapEffectUpgradeEnable") == "1"

    def snapshot(self):
        return reg_snapshot("HKCU", _GPU_PREF_PATH, "DirectXUserGlobalSettings")

    def restore_snapshot(self, snap):
        reg_restore("HKCU", _GPU_PREF_PATH, "DirectXUserGlobalSettings", snap)

    def set(self, value):
        snap = reg_snapshot("HKCU", _GPU_PREF_PATH, "DirectXUserGlobalSettings")
        d = _parse_dx_settings(snap.get("value") or "")
        d["SwapEffectUpgradeEnable"] = "1" if value else "0"
        reg_set("HKCU", _GPU_PREF_PATH, "DirectXUserGlobalSettings", _format_dx_settings(d), REG_SZ)


class FortniteGpuPreference(Tweak):
    id = "win.gpu_pref.fortnite"
    name = "Fortnite GPU preference"
    description = "Tells Windows to run Fortnite on the high-performance GPU. Matters on laptops/PCs with both integrated and dedicated graphics."
    tradeoff = "None on desktops with one GPU. On laptops the dedicated GPU uses more battery."
    where = "Settings > System > Display > Graphics > Fortnite"

    def _exe(self):
        from .fortnite import fortnite_exe

        return fortnite_exe()

    def supported(self):
        if not IS_WINDOWS:
            return False, "Windows only"
        if not self._exe():
            return False, "Fortnite installation not found"
        gpus = cache.get("dxgi_count", 600, lambda: len(winapi.dxgi_adapters()))
        if gpus < 2:
            return False, "Only one GPU detected - Windows always uses it, so no change is needed."
        return True, None

    def options(self):
        return [{"value": 2, "label": "High performance"}, {"value": 1, "label": "Power saving"}, {"value": 0, "label": "Let Windows decide"}]

    def current(self):
        snap = reg_snapshot("HKCU", _GPU_PREF_PATH, self._exe())
        if not snap["exists"]:
            return 0
        try:
            return int(_parse_dx_settings(snap["value"]).get("GpuPreference", 0))
        except ValueError:
            return 0

    def snapshot(self):
        return reg_snapshot("HKCU", _GPU_PREF_PATH, self._exe())

    def restore_snapshot(self, snap):
        reg_restore("HKCU", _GPU_PREF_PATH, self._exe(), snap)

    def set(self, value):
        exe = self._exe()
        snap = reg_snapshot("HKCU", _GPU_PREF_PATH, exe)
        d = _parse_dx_settings(snap.get("value") or "")
        if value == 0:
            d.pop("GpuPreference", None)
            if not d:
                reg_delete("HKCU", _GPU_PREF_PATH, exe)
                return
        else:
            d["GpuPreference"] = str(value)
        reg_set("HKCU", _GPU_PREF_PATH, exe, _format_dx_settings(d), REG_SZ)


TWEAKS: dict[str, Tweak] = {t.id: t for t in (PowerPlan(), GameMode(), BackgroundRecording(), MousePrecision(), WindowedOptimizations(), FortniteGpuPreference())}


def active_power_plan_name() -> str | None:
    if not IS_WINDOWS:
        return None
    for p in power_plans():
        if p["active"]:
            return p["name"]
    return None
