"""Minimal HKCU/HKLM registry helpers with exact snapshot/restore semantics."""
from __future__ import annotations

from typing import Any

from ..core.util import IS_WINDOWS

if IS_WINDOWS:
    import winreg

    HIVES = {"HKCU": winreg.HKEY_CURRENT_USER, "HKLM": winreg.HKEY_LOCAL_MACHINE}
else:  # pragma: no cover - development on non-Windows
    winreg = None
    HIVES = {}


def reg_snapshot(hive: str, path: str, name: str) -> dict:
    """{'exists': bool, 'value': Any, 'type': int|None}"""
    if not IS_WINDOWS:
        return {"exists": False, "value": None, "type": None, "unsupported": True}
    try:
        with winreg.OpenKey(HIVES[hive], path, 0, winreg.KEY_READ) as k:
            v, t = winreg.QueryValueEx(k, name)
            return {"exists": True, "value": v, "type": t}
    except FileNotFoundError:
        return {"exists": False, "value": None, "type": None}


def reg_set(hive: str, path: str, name: str, value: Any, vtype: int) -> None:
    if not IS_WINDOWS:
        raise RuntimeError("Registry is only available on Windows")
    with winreg.CreateKeyEx(HIVES[hive], path, 0, winreg.KEY_SET_VALUE) as k:
        winreg.SetValueEx(k, name, 0, vtype, value)


def reg_delete(hive: str, path: str, name: str) -> None:
    if not IS_WINDOWS:
        raise RuntimeError("Registry is only available on Windows")
    try:
        with winreg.OpenKey(HIVES[hive], path, 0, winreg.KEY_SET_VALUE) as k:
            winreg.DeleteValue(k, name)
    except FileNotFoundError:
        pass


def reg_restore(hive: str, path: str, name: str, snap: dict) -> None:
    if snap.get("exists"):
        reg_set(hive, path, name, snap["value"], snap["type"])
    else:
        reg_delete(hive, path, name)


REG_DWORD = 4
REG_SZ = 1
