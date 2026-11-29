"""Shared helpers: platform detection, subprocess wrappers, data paths, caching."""
from __future__ import annotations

import json
import logging
import os
import platform
import subprocess
import sys
import threading
import time
from pathlib import Path
from typing import Any, Callable

log = logging.getLogger("nitro")

IS_WINDOWS = sys.platform == "win32"
APP_NAME = "NITRO PANEL"
APP_VERSION = "1.0.0"

# Hide console windows for child processes on Windows.
_CREATE_NO_WINDOW = 0x08000000 if IS_WINDOWS else 0


def data_dir() -> Path:
    """Per-user data folder. Windows: %LOCALAPPDATA%\\NitroPanel."""
    override = os.environ.get("NITRO_DATA_DIR")
    if override:
        p = Path(override)
    elif IS_WINDOWS:
        p = Path(os.environ.get("LOCALAPPDATA", Path.home() / "AppData" / "Local")) / "NitroPanel"
    else:
        p = Path(os.environ.get("XDG_DATA_HOME", Path.home() / ".local" / "share")) / "nitro-panel"
    p.mkdir(parents=True, exist_ok=True)
    return p


def sub_dir(name: str) -> Path:
    p = data_dir() / name
    p.mkdir(parents=True, exist_ok=True)
    return p


def run(cmd: list[str] | str, timeout: float = 15, shell: bool = False) -> tuple[int, str, str]:
    """Run a command and return (returncode, stdout, stderr). Never raises."""
    try:
        cp = subprocess.run(
            cmd,
            capture_output=True,
            timeout=timeout,
            shell=shell,
            creationflags=_CREATE_NO_WINDOW,
            stdin=subprocess.DEVNULL,
        )
        enc = "mbcs" if IS_WINDOWS else "utf-8"
        out = cp.stdout.decode(enc, errors="replace")
        err = cp.stderr.decode(enc, errors="replace")
        return cp.returncode, out, err
    except FileNotFoundError:
        return 127, "", f"command not found: {cmd if isinstance(cmd, str) else cmd[0]}"
    except subprocess.TimeoutExpired:
        return 124, "", "timed out"
    except Exception as exc:  # pragma: no cover - defensive
        return 1, "", str(exc)


def powershell(script: str, timeout: float = 25) -> tuple[int, str, str]:
    """Run a PowerShell script (Windows only)."""
    if not IS_WINDOWS:
        return 127, "", "PowerShell is only used on Windows"
    full = "[Console]::OutputEncoding=[System.Text.Encoding]::UTF8; $ProgressPreference='SilentlyContinue'; " + script
    try:
        cp = subprocess.run(
            ["powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", full],
            capture_output=True,
            timeout=timeout,
            creationflags=_CREATE_NO_WINDOW,
            stdin=subprocess.DEVNULL,
        )
        return cp.returncode, cp.stdout.decode("utf-8", errors="replace"), cp.stderr.decode("utf-8", errors="replace")
    except subprocess.TimeoutExpired:
        return 124, "", "timed out"
    except Exception as exc:
        return 1, "", str(exc)


def powershell_json(script: str, timeout: float = 25) -> Any:
    """Run PowerShell and parse JSON output (script must end with ConvertTo-Json). Returns None on failure."""
    code, out, err = powershell(script, timeout)
    out = out.strip()
    if not out:
        if err.strip():
            log.debug("powershell error: %s", err.strip()[:400])
        return None
    try:
        return json.loads(out)
    except json.JSONDecodeError:
        log.debug("powershell non-json output: %s", out[:400])
        return None


def as_list(v: Any) -> list:
    """PowerShell ConvertTo-Json returns an object (not a list) for single results."""
    if v is None:
        return []
    return v if isinstance(v, list) else [v]


class TTLCache:
    """Tiny thread-safe memo with expiry, used for slow queries (CIM, powercfg...)."""

    def __init__(self):
        self._lock = threading.Lock()
        self._data: dict[str, tuple[float, Any]] = {}

    def get(self, key: str, ttl: float, fn: Callable[[], Any]) -> Any:
        now = time.time()
        with self._lock:
            hit = self._data.get(key)
            if hit and now - hit[0] < ttl:
                return hit[1]
        val = fn()
        with self._lock:
            self._data[key] = (time.time(), val)
        return val

    def invalidate(self, prefix: str = "") -> None:
        with self._lock:
            for k in list(self._data):
                if k.startswith(prefix):
                    del self._data[k]


cache = TTLCache()


def read_json(path: Path, default: Any) -> Any:
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return default
    except Exception as exc:
        log.warning("could not read %s: %s", path, exc)
        return default


def write_json(path: Path, data: Any) -> None:
    """Atomic JSON write (write temp then replace)."""
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(data, indent=2, ensure_ascii=False), encoding="utf-8")
    os.replace(tmp, path)


def human_bytes(n: float | int | None) -> str:
    if n is None:
        return "Unavailable"
    n = float(n)
    for unit in ("B", "KB", "MB", "GB", "TB", "PB"):
        if abs(n) < 1024 or unit == "PB":
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024
    return f"{n:.1f} PB"


def os_label() -> str:
    if IS_WINDOWS:
        try:
            import winreg

            with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Windows NT\CurrentVersion") as k:
                def q(name, default=""):
                    try:
                        return winreg.QueryValueEx(k, name)[0]
                    except OSError:
                        return default

                build = int(q("CurrentBuildNumber", "0") or 0)
                product = q("ProductName", "Windows")
                # ProductName still says "Windows 10" on Windows 11 builds; correct it by build number.
                if build >= 22000 and "Windows 10" in product:
                    product = product.replace("Windows 10", "Windows 11")
                disp = q("DisplayVersion", "")
                ubr = q("UBR", "")
                return f"{product} {disp} (build {build}{'.' + str(ubr) if ubr != '' else ''})".replace("  ", " ")
        except Exception:
            pass
    return f"{platform.system()} {platform.release()} ({platform.version()})"


def is_admin() -> bool:
    if IS_WINDOWS:
        try:
            import ctypes

            return bool(ctypes.windll.shell32.IsUserAnAdmin())
        except Exception:
            return False
    try:
        return os.geteuid() == 0
    except AttributeError:
        return False
