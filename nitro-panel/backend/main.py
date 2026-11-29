"""NITRO PANEL launcher: starts the local server on 127.0.0.1 and opens the app window."""
from __future__ import annotations

import argparse
import json
import logging
import os
import shutil
import socket
import subprocess
import sys
import threading
import time
import urllib.request
import webbrowser

from .core.util import APP_NAME, APP_VERSION, IS_WINDOWS, data_dir

DEFAULT_PORT = 8765


def _port_free(port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        try:
            s.bind(("127.0.0.1", port))
            return True
        except OSError:
            return False


def _existing_instance(port: int) -> bool:
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/ping", timeout=1) as r:
            return json.loads(r.read()).get("app") == APP_NAME
    except Exception:
        return False


def open_window(url: str) -> None:
    """Prefer an app-style window (Edge/Chrome --app), fall back to the default browser."""
    if IS_WINDOWS:
        candidates = [
            os.path.expandvars(r"%ProgramFiles(x86)%\Microsoft\Edge\Application\msedge.exe"),
            os.path.expandvars(r"%ProgramFiles%\Microsoft\Edge\Application\msedge.exe"),
            os.path.expandvars(r"%ProgramFiles%\Google\Chrome\Application\chrome.exe"),
            os.path.expandvars(r"%LocalAppData%\Google\Chrome\Application\chrome.exe"),
        ]
        profile = data_dir() / "window-profile"
        for exe in candidates:
            if os.path.exists(exe):
                try:
                    subprocess.Popen([exe, f"--app={url}", f"--user-data-dir={profile}", "--window-size=1440,900", "--no-first-run",
                                      "--disable-features=Translate", "--no-default-browser-check"])
                    return
                except OSError:
                    continue
    else:
        for name in ("chromium", "chromium-browser", "google-chrome", "microsoft-edge"):
            exe = shutil.which(name)
            if exe:
                try:
                    subprocess.Popen([exe, f"--app={url}"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                    return
                except OSError:
                    pass
    webbrowser.open(url)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=f"{APP_NAME} {APP_VERSION}")
    ap.add_argument("--port", type=int, default=int(os.environ.get("NITRO_PORT", DEFAULT_PORT)))
    ap.add_argument("--no-window", action="store_true", help="do not open a window/browser")
    ap.add_argument("--debug", action="store_true")
    args = ap.parse_args(argv)

    logging.basicConfig(level=logging.DEBUG if args.debug else logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s",
                        handlers=[logging.StreamHandler(), logging.FileHandler(data_dir() / "nitro-panel.log", encoding="utf-8")])
    log = logging.getLogger("nitro")

    port = args.port
    if not _port_free(port):
        if _existing_instance(port):
            print(f"{APP_NAME} is already running - opening it.")
            if not args.no_window:
                open_window(f"http://127.0.0.1:{port}/")
            return 0
        for p in range(port + 1, port + 50):
            if _port_free(p):
                port = p
                break

    import uvicorn

    from . import api

    api.STATE["port"] = port
    api.startup()

    config = uvicorn.Config(api.app, host="127.0.0.1", port=port, log_level="warning", access_log=False)
    server = uvicorn.Server(config)

    def request_shutdown():
        server.should_exit = True

    api.STATE["shutdown"] = request_shutdown

    url = f"http://127.0.0.1:{port}/"
    print("=" * 60)
    print(f"  {APP_NAME} {APP_VERSION} is running at {url}")
    print(f"  Data folder: {data_dir()}")
    print("  Close this window (or use Quit in the app) to stop it.")
    print("=" * 60)

    if not args.no_window:
        def _open():
            for _ in range(50):
                if server.started:
                    break
                time.sleep(0.1)
            open_window(url)

        threading.Thread(target=_open, daemon=True).start()

    try:
        server.run()
    except KeyboardInterrupt:
        pass
    finally:
        api.shutdown_services()
        log.info("stopped")
    return 0


if __name__ == "__main__":
    sys.exit(main())
