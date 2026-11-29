"""Process list (Task-Manager style). Processes are only ever ended on an explicit user request,
and critical system processes are refused."""
from __future__ import annotations

import os
import threading
import time

import psutil

from . import winapi
from .util import IS_WINDOWS, run

# Ending any of these can crash or destabilise Windows; NITRO PANEL refuses to do it.
PROTECTED = {
    "system", "system idle process", "idle", "registry", "smss.exe", "csrss.exe", "wininit.exe", "winlogon.exe",
    "services.exe", "lsass.exe", "lsaiso.exe", "svchost.exe", "fontdrvhost.exe", "dwm.exe", "memory compression",
    "secure system", "msmpeng.exe", "nissrv.exe", "securityhealthservice.exe", "sgrmbroker.exe", "spoolsv.exe",
    "audiodg.exe", "wudfhost.exe", "conhost.exe", "ntoskrnl.exe", "explorer.exe", "sihost.exe", "ctfmon.exe",
    "mpdefendercoreservice.exe", "smartscreen.exe", "systemd", "init", "kthreadd",
}

# Well-known software with gaming relevance, used by the background-app analysis.
KNOWN_APPS = {
    "discord.exe": ("Discord", "overlay", "In-game overlay and hardware acceleration can cost a few FPS. Disable the overlay for Fortnite in Discord settings if you don't use it."),
    "steamwebhelper.exe": ("Steam (web helper)", "launcher", "Steam's browser components use RAM/CPU in the background. Close Steam if you are not playing Steam games."),
    "steam.exe": ("Steam", "launcher", "Close if not needed during matches."),
    "obs64.exe": ("OBS Studio", "recording", "Recording/streaming uses GPU encoder and CPU. Expected if you're streaming; close otherwise."),
    "nvcontainer.exe": ("NVIDIA Container", "driver", "Part of the NVIDIA driver/App. Leave running."),
    "nvidia overlay.exe": ("NVIDIA Overlay", "overlay", "NVIDIA App overlay (instant replay, performance overlay). Instant Replay continuously records - disable it if you don't use it."),
    "nvidia app.exe": ("NVIDIA App", "launcher", "Can be closed while playing; the driver keeps working."),
    "gamebar.exe": ("Xbox Game Bar", "overlay", "Game Bar itself is light, but background recording (Captures) costs performance."),
    "gamebarftserver.exe": ("Xbox Game Bar server", "overlay", "Game Bar background component."),
    "onedrive.exe": ("OneDrive", "sync", "Cloud sync can use disk and network while you play. Pause syncing during matches."),
    "googledrivefs.exe": ("Google Drive", "sync", "Pause syncing during matches."),
    "dropbox.exe": ("Dropbox", "sync", "Pause syncing during matches."),
    "chrome.exe": ("Google Chrome", "browser", "Browsers with many tabs/videos use significant RAM and CPU. Close or reduce tabs while gaming."),
    "msedge.exe": ("Microsoft Edge", "browser", "Browsers with many tabs/videos use significant RAM and CPU. Close or reduce tabs while gaming."),
    "firefox.exe": ("Firefox", "browser", "Browsers with many tabs/videos use significant RAM and CPU."),
    "opera.exe": ("Opera", "browser", "Browsers with many tabs/videos use significant RAM and CPU."),
    "brave.exe": ("Brave", "browser", "Browsers with many tabs/videos use significant RAM and CPU."),
    "spotify.exe": ("Spotify", "media", "Light, but hardware acceleration can use some GPU."),
    "wallpaper64.exe": ("Wallpaper Engine", "visual", "Animated wallpapers use GPU. Set it to pause when a game is fullscreen."),
    "wallpaper32.exe": ("Wallpaper Engine", "visual", "Animated wallpapers use GPU. Set it to pause when a game is fullscreen."),
    "icue.exe": ("Corsair iCUE", "rgb", "RGB/peripheral software can poll USB devices and use CPU. Usually minor."),
    "armourycrate.service.exe": ("ASUS Armoury Crate", "rgb", "Vendor utility; known to use background CPU on some systems."),
    "razer synapse 3.exe": ("Razer Synapse", "rgb", "Peripheral software; usually minor."),
    "lghub.exe": ("Logitech G HUB", "rgb", "Peripheral software; usually minor."),
    "epicgameslauncher.exe": ("Epic Games Launcher", "launcher", "Required to start Fortnite, but can be minimised. Downloads in the launcher compete for bandwidth."),
    "teams.exe": ("Microsoft Teams", "chat", "Uses RAM and CPU in the background."),
    "ms-teams.exe": ("Microsoft Teams", "chat", "Uses RAM and CPU in the background."),
    "searchindexer.exe": ("Windows Search indexer", "system", "Windows service; indexing activity settles over time. Not modified by NITRO PANEL."),
    "msmpeng.exe": ("Microsoft Defender", "security", "Security - never disable. Scans are brief; NITRO PANEL will not touch it."),
}


class ProcessTable:
    def __init__(self):
        self.lock = threading.Lock()
        self._procs: dict[int, tuple[psutil.Process, float | None]] = {}
        self.ncpu = psutil.cpu_count() or 1

    def list(self) -> dict:
        with self.lock:
            windows = winapi.pids_with_windows()
            fg = winapi.foreground_pid()
            rows = []
            alive = set()
            for p in psutil.process_iter(["pid", "name", "username", "memory_info", "num_threads", "status", "create_time", "ppid"]):
                pid = p.info["pid"]
                alive.add(pid)
                cached = self._procs.get(pid)
                if cached is None or cached[1] != p.info.get("create_time"):
                    self._procs[pid] = (p, p.info.get("create_time"))
                    proc = p
                    try:
                        proc.cpu_percent(None)  # prime; first reading is 0 by definition
                    except (psutil.NoSuchProcess, psutil.AccessDenied):
                        pass
                    cpu = None
                else:
                    proc = cached[0]
                    try:
                        cpu = proc.cpu_percent(None) / self.ncpu  # Task Manager style: % of total CPU
                    except (psutil.NoSuchProcess, psutil.AccessDenied):
                        cpu = None
                mi = p.info.get("memory_info")
                name = p.info.get("name") or f"pid {pid}"
                rows.append({
                    "pid": pid,
                    "ppid": p.info.get("ppid"),
                    "name": name,
                    "cpu": round(cpu, 2) if cpu is not None else None,
                    "mem": getattr(mi, "rss", None),          # working set
                    "private": getattr(mi, "private", None),  # private bytes (Windows)
                    "threads": p.info.get("num_threads"),
                    "user": (p.info.get("username") or "").split("\\")[-1] or None,
                    "status": p.info.get("status"),
                    "started": p.info.get("create_time"),
                    "kind": "app" if pid in windows else "background",
                    "window": windows.get(pid),
                    "foreground": pid == fg,
                    "protected": name.lower() in PROTECTED or pid in (0, 4),
                })
            for pid in list(self._procs):
                if pid not in alive:
                    del self._procs[pid]
        # Child processes of a windowed app (e.g. browser renderers) count as part of the app group
        app_pids = {r["pid"] for r in rows if r["kind"] == "app"}
        by_pid = {r["pid"]: r for r in rows}
        for r in rows:
            if r["kind"] == "background":
                parent = by_pid.get(r["ppid"])
                if parent and parent["pid"] in app_pids and parent["name"] == r["name"]:
                    r["kind"] = "app"
                    r["group_parent"] = parent["pid"]
        return {"ts": time.time(), "count": len(rows), "processes": rows}

    def details(self, pid: int) -> dict:
        try:
            p = psutil.Process(pid)
            with p.oneshot():
                d = {"pid": pid, "name": p.name()}
                for key, fn in (("exe", p.exe), ("cmdline", p.cmdline), ("cwd", p.cwd), ("priority", p.nice),
                                ("io", p.io_counters), ("connections", lambda: len(p.net_connections()))):
                    try:
                        v = fn()
                        d[key] = v._asdict() if hasattr(v, "_asdict") else v
                    except (psutil.AccessDenied, psutil.ZombieProcess, AttributeError, OSError):
                        d[key] = None
                d["priority_label"] = priority_label(d.get("priority"))
            return d
        except psutil.NoSuchProcess:
            return {"pid": pid, "error": "Process has exited"}

    def end(self, pid: int) -> dict:
        """End a process on explicit user request (UI asks for confirmation first)."""
        if pid == os.getpid():
            return {"ok": False, "error": "That is NITRO PANEL itself. Use Quit instead."}
        try:
            p = psutil.Process(pid)
            name = p.name()
        except psutil.NoSuchProcess:
            return {"ok": False, "error": "Process already exited."}
        if name.lower() in PROTECTED or pid in (0, 4):
            return {"ok": False, "error": f"{name} is a protected Windows/system process. NITRO PANEL will not end it."}
        try:
            p.terminate()
            try:
                p.wait(timeout=3)
            except psutil.TimeoutExpired:
                return {"ok": True, "message": f"Asked {name} to close; it is still shutting down."}
            return {"ok": True, "message": f"Ended {name} (PID {pid})."}
        except psutil.AccessDenied:
            return {"ok": False, "error": f"Access denied - {name} runs with higher privileges than NITRO PANEL."}
        except psutil.NoSuchProcess:
            return {"ok": True, "message": "Process already exited."}

    def open_location(self, pid: int) -> dict:
        try:
            exe = psutil.Process(pid).exe()
        except (psutil.NoSuchProcess, psutil.AccessDenied, OSError) as exc:
            return {"ok": False, "error": f"Cannot read executable path: {exc}"}
        return reveal_in_explorer(exe)


def reveal_in_explorer(path: str) -> dict:
    if not path or not os.path.exists(path):
        return {"ok": False, "error": "Path does not exist."}
    if IS_WINDOWS:
        import subprocess

        subprocess.Popen(["explorer.exe", "/select,", os.path.normpath(path)])
        return {"ok": True}
    return {"ok": False, "error": "Opening Explorer is only available on Windows."}


def priority_label(nice) -> str | None:
    if nice is None:
        return None
    if IS_WINDOWS:
        return {64: "Idle", 16384: "Below normal", 32: "Normal", 32768: "Above normal", 128: "High", 256: "Realtime"}.get(nice, str(nice))
    return str(nice)


def background_analysis(rows: list[dict]) -> list[dict]:
    """Identify running software that is commonly relevant to gaming performance. Never ends anything."""
    found: dict[str, dict] = {}
    for r in rows:
        key = r["name"].lower()
        meta = KNOWN_APPS.get(key)
        heavy = (r.get("cpu") or 0) >= 5 or (r.get("mem") or 0) >= 1.5 * 1024 ** 3
        if not meta and not heavy:
            continue
        label, cat, advice = meta if meta else (r["name"], "heavy", "Using notable CPU or memory right now.")
        g = found.setdefault(label, {"name": label, "category": cat, "advice": advice, "pids": [], "cpu": 0.0, "mem": 0, "protected": False, "exe": r["name"]})
        g["pids"].append(r["pid"])
        g["cpu"] += r.get("cpu") or 0
        g["mem"] += r.get("mem") or 0
        g["protected"] = g["protected"] or r.get("protected", False)
    items = list(found.values())
    for it in items:
        it["cpu"] = round(it["cpu"], 1)
        it["impact"] = "high" if it["cpu"] >= 10 or it["mem"] >= 2 * 1024 ** 3 else "medium" if it["cpu"] >= 3 or it["mem"] >= 700 * 1024 ** 2 or it["category"] in ("recording", "overlay") else "low"
    order = {"high": 0, "medium": 1, "low": 2}
    items.sort(key=lambda i: (order[i["impact"]], -i["cpu"], -i["mem"]))
    return items


table = ProcessTable()
