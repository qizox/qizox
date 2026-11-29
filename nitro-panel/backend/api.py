"""FastAPI application: REST API + static frontend. Binds to 127.0.0.1 only."""
from __future__ import annotations

import os
import secrets
import subprocess
import threading
import time
from pathlib import Path
from typing import Any

from fastapi import Body, FastAPI, HTTPException, Request
from fastapi.responses import HTMLResponse, JSONResponse, PlainTextResponse, Response
from fastapi.staticfiles import StaticFiles

from .core import diagnostics, netdiag, storage, sysinfo, winapi
from .core.gpu import monitor as gpu_monitor
from .core.history import History
from .core.processes import background_analysis, reveal_in_explorer, table as proc_table
from .core.sampler import sampler
from .core.util import APP_NAME, APP_VERSION, IS_WINDOWS, cache, data_dir, is_admin, log, read_json, write_json
from .tuners import advisor, color, dns, fortnite, nvidia, profiles
from .tuners import windows as wt
from .tuners.backup import store

FRONTEND = Path(__file__).resolve().parent.parent / "frontend"
TOKEN = secrets.token_urlsafe(24)
SETTINGS_FILE = "settings.json"
DEFAULT_SETTINGS = {"latency_target": "1.1.1.1", "history_retention_days": 90, "record_history": True, "latency_enabled": True}

app = FastAPI(title=APP_NAME, version=APP_VERSION, docs_url=None, redoc_url=None, openapi_url=None)
STATE: dict[str, Any] = {"port": None, "history": None, "shutdown": None}


# ---------------------------------------------------------------------------
# Security: local-only, anti-DNS-rebinding and anti-CSRF
# ---------------------------------------------------------------------------
@app.middleware("http")
async def guard(request: Request, call_next):
    host = (request.headers.get("host") or "").split(":")[0].lower()
    if host not in ("127.0.0.1", "localhost", "testserver"):
        return PlainTextResponse("Forbidden host", status_code=403)
    if request.url.path.startswith("/api/") and request.method not in ("GET", "HEAD", "OPTIONS"):
        if request.headers.get("x-nitro-token") != TOKEN:
            return JSONResponse({"error": "Missing or invalid session token"}, status_code=403)
    resp = await call_next(request)
    resp.headers["Cache-Control"] = "no-store"
    resp.headers["X-Content-Type-Options"] = "nosniff"
    resp.headers["Referrer-Policy"] = "no-referrer"
    return resp


def settings() -> dict:
    return {**DEFAULT_SETTINGS, **read_json(data_dir() / SETTINGS_FILE, {})}


def save_settings(new: dict) -> dict:
    cur = read_json(data_dir() / SETTINGS_FILE, {})
    cur.update(new)
    write_json(data_dir() / SETTINGS_FILE, cur)
    return {**DEFAULT_SETTINGS, **cur}


def startup(history_path: Path | None = None) -> None:
    """Start background services (called by the launcher and by tests)."""
    if STATE["history"] is not None:
        return
    s = settings()
    hist = History(history_path)
    days = int(s.get("history_retention_days") or 0)
    if days > 0:
        hist.prune(days)
    hist.start_session()
    STATE["history"] = hist
    sampler.record_enabled = bool(s.get("record_history", True))
    netdiag.latency.set_target(s.get("latency_target") or "1.1.1.1")
    netdiag.latency.enabled = bool(s.get("latency_enabled", True))
    netdiag.latency.start()
    sampler.start(hist)
    # Warm slow caches in the background so first page loads are fast
    threading.Thread(target=_warm, daemon=True).start()


def _warm():
    for fn in (sysinfo.hardware, sysinfo.gpu_list, netdiag.adapters, netdiag.default_gateway):
        try:
            fn()
        except Exception as exc:
            log.debug("warm %s failed: %s", fn.__name__, exc)


def shutdown_services() -> None:
    hist = STATE.get("history")
    if hist:
        hist.end_session()
    sampler.stop()
    netdiag.latency.stop()


def history() -> History:
    if STATE["history"] is None:
        raise HTTPException(503, "History not started")
    return STATE["history"]


# ---------------------------------------------------------------------------
# Frontend
# ---------------------------------------------------------------------------
@app.get("/", response_class=HTMLResponse)
def index():
    html = (FRONTEND / "index.html").read_text(encoding="utf-8")
    return HTMLResponse(html.replace("__NITRO_TOKEN__", TOKEN))


# ---------------------------------------------------------------------------
# Core / monitoring
# ---------------------------------------------------------------------------
@app.get("/api/ping")
def ping():
    return {"app": APP_NAME, "version": APP_VERSION}


@app.get("/api/info")
def info():
    return {
        "app": APP_NAME,
        "version": APP_VERSION,
        "platform": "windows" if IS_WINDOWS else "other",
        "admin": is_admin(),
        "data_dir": str(data_dir()),
        "summary": sysinfo.summary(),
        "settings": settings(),
        "active_profile": read_json(data_dir() / SETTINGS_FILE, {}).get("active_profile"),
        "modified_count": len(store.originals()),
    }


@app.get("/api/live")
def live():
    return sampler.get()


@app.get("/api/timeline")
def timeline(seconds: int = 300):
    return {"points": sampler.get_timeline(max(10, min(300, seconds)))}


@app.get("/api/hardware")
def hardware():
    hw = sysinfo.hardware()
    return {
        "hardware": hw,
        "summary": sysinfo.summary(),
        "gpus": gpu_monitor.last or gpu_monitor.read(),
        "gpu_status": gpu_monitor.status(),
        "adapters": sysinfo.gpu_list(),
        "displays": winapi.displays(),
        "ram": sysinfo.ram_summary() if IS_WINDOWS else {},
        "hags": sysinfo.hags_state(),
    }


# ---------------------------------------------------------------------------
# Processes
# ---------------------------------------------------------------------------
@app.get("/api/processes")
def processes():
    return proc_table.list()


@app.get("/api/processes/{pid}")
def process_details(pid: int):
    return proc_table.details(pid)


@app.post("/api/processes/{pid}/end")
def process_end(pid: int):
    return proc_table.end(pid)


@app.post("/api/processes/{pid}/reveal")
def process_reveal(pid: int):
    return proc_table.open_location(pid)


# ---------------------------------------------------------------------------
# Storage analyser (read-only)
# ---------------------------------------------------------------------------
@app.get("/api/fs/roots")
def fs_roots():
    return {"roots": storage.roots()}


@app.get("/api/fs/list")
def fs_list(path: str):
    return storage.list_dir(path)


@app.post("/api/fs/pick")
def fs_pick():
    return storage.native_pick_folder()


@app.post("/api/fs/reveal")
def fs_reveal(body: dict = Body(...)):
    return reveal_in_explorer(str(body.get("path", "")))


@app.post("/api/storage/scan")
def storage_scan(body: dict = Body(...)):
    res = storage.service.start(str(body.get("path", "")))
    if "error" in res:
        raise HTTPException(400, res["error"])
    return res


def _job(job_id: str):
    job = storage.service.get(job_id)
    if not job:
        raise HTTPException(404, "Scan not found")
    return job


@app.get("/api/storage/scan/{job_id}")
def storage_progress(job_id: str):
    return _job(job_id).progress()


@app.post("/api/storage/scan/{job_id}/cancel")
def storage_cancel(job_id: str):
    return {"ok": storage.service.cancel(job_id)}


@app.get("/api/storage/scan/{job_id}/summary")
def storage_summary(job_id: str):
    job = _job(job_id)
    if not job.done:
        return job.progress()
    return job.summary()


@app.get("/api/storage/scan/{job_id}/node")
def storage_node(job_id: str, path: str | None = None):
    res = _job(job_id).node(path)
    if "error" in res:
        raise HTTPException(400, res["error"])
    return res


# ---------------------------------------------------------------------------
# Network
# ---------------------------------------------------------------------------
@app.get("/api/net/overview")
def net_overview():
    return {
        "adapters": netdiag.adapters(),
        "gateway": netdiag.default_gateway(),
        "wifi": netdiag.wifi_info(),
        "latency": netdiag.latency.snapshot(),
        "throughput": sampler.get().get("network"),
        "targets": netdiag.PUBLIC_TARGETS,
    }


@app.post("/api/net/ping")
def net_ping(body: dict = Body(...)):
    host = str(body.get("host", "")).strip()
    if not host or len(host) > 253 or any(c.isspace() for c in host):
        raise HTTPException(400, "Invalid host")
    return netdiag.ping_test(host, int(body.get("count", 20)), float(body.get("interval", 0.25)))


@app.post("/api/net/latency-target")
def net_latency_target(body: dict = Body(...)):
    host = str(body.get("host", "1.1.1.1")).strip()[:253] or "1.1.1.1"
    netdiag.latency.set_target(host)
    if "enabled" in body:
        netdiag.latency.enabled = bool(body["enabled"])
    save_settings({"latency_target": host, "latency_enabled": netdiag.latency.enabled})
    return netdiag.latency.snapshot()


@app.post("/api/net/diagnose")
def net_diagnose():
    cache.invalidate("adapters")
    cache.invalidate("gateway")
    adapters = netdiag.adapters()
    gw = netdiag.default_gateway()
    wifi = netdiag.wifi_info()
    gw_stats = netdiag.ping_test(gw["ip"], 20, 0.1) if gw else None
    inet = netdiag.ping_test(netdiag.latency.host or "1.1.1.1", 30, 0.15)
    dns_ms = netdiag.system_resolver_time()
    return {
        "gateway": gw,
        "gateway_stats": gw_stats,
        "internet_stats": inet,
        "wifi": wifi,
        "dns_lookup_ms": dns_ms,
        "findings": netdiag.analyze(gw_stats, inet, wifi, adapters),
        "recommendations": LATENCY_TIPS,
    }


LATENCY_TIPS = [
    {"title": "Use a wired connection", "detail": "Ethernet removes Wi-Fi interference, the most common cause of jitter and loss."},
    {"title": "Pick the nearest server region", "detail": "Physical distance sets the minimum possible ping. In Fortnite: Settings > Game > Matchmaking Region (Auto picks the lowest ping)."},
    {"title": "Stop large transfers while playing", "detail": "Downloads, cloud backup, game updates and 4K streaming on any device in your home fill the connection and raise latency (bufferbloat)."},
    {"title": "Enable SQM / Smart Queue Management on your router", "detail": "If your router supports it (e.g. 'Smart Queue', 'Adaptive QoS', 'cake'), it keeps latency low when the line is busy. Run the throughput test to check for bufferbloat."},
    {"title": "Restart / update your router", "detail": "Old firmware and long uptimes can degrade performance."},
    {"title": "Check Wi-Fi band and signal", "detail": "If you must use Wi-Fi, use 5 GHz or 6 GHz close to the router."},
    {"title": "What software cannot do", "detail": "No app can make packets travel faster than your route allows. NITRO PANEL measures and explains your latency - it never claims to lower ping artificially."},
]


@app.post("/api/net/traceroute")
def net_traceroute(body: dict = Body(...)):
    host = str(body.get("host", "1.1.1.1")).strip()
    if not host or any(c.isspace() or c in "&|;<>\"'`$" for c in host):
        raise HTTPException(400, "Invalid host")
    return netdiag.traceroute(host)


@app.post("/api/net/dns-benchmark")
def net_dns_benchmark():
    servers = [{"ip": p["servers"][0], "label": p["name"]} for p in dns.PRESETS if p["servers"]]
    current = []
    for a in netdiag.adapters():
        if a["up"] and not a["virtual"]:
            for s in a.get("dns", [])[:2]:
                if s not in [x["ip"] for x in servers + current] and ":" not in s:
                    current.append({"ip": s, "label": f"Current ({a['name']})", "current": True})
    return {"results": netdiag.dns_benchmark(current + servers), "explanation": dns.EXPLANATION}


@app.post("/api/net/speedtest")
def net_speedtest(body: dict = Body(default={})):
    return netdiag.speedtest.start(int(body.get("download_mb", 25)), int(body.get("upload_mb", 10)))


@app.get("/api/net/speedtest")
def net_speedtest_state():
    return netdiag.speedtest.snapshot()


@app.get("/api/dns")
def dns_status():
    return dns.status()


@app.post("/api/dns/apply")
def dns_apply(body: dict = Body(...)):
    return dns.apply(body.get("if_index"), list(body.get("servers") or []))


@app.post("/api/dns/restore")
def dns_restore(body: dict = Body(...)):
    return dns.restore(body.get("if_index"))


# ---------------------------------------------------------------------------
# Diagnostics
# ---------------------------------------------------------------------------
@app.get("/api/diagnostics/{section}")
def diag_section(section: str):
    fn = diagnostics.SECTIONS.get(section)
    if not fn:
        raise HTTPException(404, "Unknown section")
    return fn()


@app.post("/api/diagnostics/export")
def diag_export(body: dict = Body(...)):
    """Build a report from the given sections (texts already generated client-side are re-used)."""
    texts = body.get("texts") or {}
    parts = [diagnostics.header()]
    for sec in body.get("sections") or list(diagnostics.SECTIONS):
        if sec in texts and isinstance(texts[sec], str):
            parts.append(texts[sec])
        elif sec in diagnostics.SECTIONS:
            parts.append(diagnostics.SECTIONS[sec]()["text"])
    text = "\n".join(parts) + "\n"
    path = diagnostics.save_report(text)
    return {"text": text, "saved_to": path}


@app.get("/api/reports/open-folder")
def reports_folder():
    p = data_dir() / "reports"
    p.mkdir(exist_ok=True)
    if IS_WINDOWS:
        subprocess.Popen(["explorer.exe", str(p)])
        return {"ok": True, "path": str(p)}
    return {"ok": False, "path": str(p)}


# ---------------------------------------------------------------------------
# History
# ---------------------------------------------------------------------------
@app.get("/api/history/sessions")
def hist_sessions():
    h = history()
    return {"sessions": h.sessions(), "current": h.session_id, "recording": sampler.record_enabled}


@app.get("/api/history/series/{sid}")
def hist_series(sid: int, points: int = 600):
    return history().series(sid, max(50, min(3000, points)))


@app.post("/api/history/session")
def hist_new_session(body: dict = Body(default={})):
    sid = history().start_session(str(body.get("label") or "")[:120] or None)
    return {"id": sid}


@app.patch("/api/history/sessions/{sid}")
def hist_rename(sid: int, body: dict = Body(...)):
    history().rename(sid, str(body.get("label", "Session"))[:120], body.get("notes"))
    return {"ok": True}


@app.delete("/api/history/sessions/{sid}")
def hist_delete(sid: int):
    if not history().delete_session(sid):
        raise HTTPException(400, "The current session cannot be deleted")
    return {"ok": True}


@app.post("/api/history/recording")
def hist_recording(body: dict = Body(...)):
    sampler.record_enabled = bool(body.get("enabled", True))
    save_settings({"record_history": sampler.record_enabled})
    return {"recording": sampler.record_enabled}


# ---------------------------------------------------------------------------
# Tuners - Windows
# ---------------------------------------------------------------------------
@app.get("/api/tuners/windows")
def tuners_windows():
    return {"tweaks": [t.state() for t in wt.TWEAKS.values()], "hags": sysinfo.hags_state(), "admin": is_admin()}


@app.post("/api/tuners/windows/{tid}")
def tuners_windows_apply(tid: str, body: dict = Body(...)):
    t = wt.TWEAKS.get(tid)
    if not t:
        raise HTTPException(404, "Unknown setting")
    return t.apply(body.get("value"))


@app.post("/api/tuners/windows/{tid}/restore")
def tuners_windows_restore(tid: str):
    t = wt.TWEAKS.get(tid)
    if not t:
        raise HTTPException(404, "Unknown setting")
    return t.restore()


# ---------------------------------------------------------------------------
# Tuners - FPS optimiser
# ---------------------------------------------------------------------------
@app.get("/api/tuners/advisor")
def tuners_advisor():
    hw = advisor.hardware_profile()
    return {
        "hardware": hw,
        "checks": advisor.system_checks(hw),
        "graphics": advisor.graphics_recommendations(hw),
        "fortnite": fortnite.recommendations(hw),
    }


@app.post("/api/tuners/bottleneck")
def tuners_bottleneck(body: dict = Body(default={})):
    return advisor.bottleneck.start(int(body.get("seconds", 20)))


@app.get("/api/tuners/bottleneck")
def tuners_bottleneck_state():
    return advisor.bottleneck.snapshot()


# ---------------------------------------------------------------------------
# Tuners - Fortnite
# ---------------------------------------------------------------------------
@app.get("/api/tuners/fortnite")
def tuners_fortnite():
    hw = advisor.hardware_profile()
    procs = proc_table.list()["processes"]
    return {
        "install_dir": fortnite.install_dir(),
        "exe": fortnite.fortnite_exe(),
        "running": fortnite.running(),
        "config": fortnite.read_config(),
        "backups": fortnite.list_backups(),
        "recommendations": fortnite.recommendations(hw),
        "hardware": hw,
        "background": background_analysis(procs),
        "platform_supported": IS_WINDOWS,
    }


@app.post("/api/tuners/fortnite/backup")
def fn_backup(body: dict = Body(default={})):
    return fortnite.create_backup(str(body.get("label") or "Manual backup"))


@app.post("/api/tuners/fortnite/restore")
def fn_restore(body: dict = Body(...)):
    return fortnite.restore_backup(str(body.get("id", "")))


@app.delete("/api/tuners/fortnite/backup/{bid}")
def fn_delete_backup(bid: str):
    return fortnite.delete_backup(bid)


def _fn_args(body: dict):
    hw = advisor.hardware_profile()
    cap = body.get("fps_cap")
    cap = None if cap in (None, "", "keep") else int(cap)
    return str(body.get("preset", "competitive")), cap, hw.get("vram_gb")


@app.post("/api/tuners/fortnite/preview")
def fn_preview(body: dict = Body(...)):
    try:
        return fortnite.preview_preset(*_fn_args(body))
    except ValueError as exc:
        raise HTTPException(400, str(exc))


@app.post("/api/tuners/fortnite/apply")
def fn_apply(body: dict = Body(...)):
    try:
        return fortnite.apply_preset(*_fn_args(body))
    except ValueError as exc:
        raise HTTPException(400, str(exc))


@app.post("/api/tuners/fortnite/open-folder")
def fn_open_folder():
    d = fortnite.config_dir()
    if IS_WINDOWS and d and d.exists():
        subprocess.Popen(["explorer.exe", str(d)])
        return {"ok": True}
    return {"ok": False, "error": "Fortnite config folder not found."}


# ---------------------------------------------------------------------------
# Tuners - NVIDIA
# ---------------------------------------------------------------------------
@app.get("/api/tuners/nvidia")
def tuners_nvidia():
    gpus = [g for g in (gpu_monitor.last or gpu_monitor.read()) if g.get("vendor") == "NVIDIA"]
    return {
        "status": nvidia.status(),
        "gpus": gpus,
        "catalog": nvidia.settings_catalog(),
        "games": nvidia.GAMES,
        "presets": nvidia.PRESETS,
        "user_presets": nvidia.user_presets(),
        "admin": is_admin(),
    }


@app.get("/api/tuners/nvidia/profile")
def tuners_nvidia_profile(scope: str = "global"):
    return nvidia.read_scope(None if scope == "global" else scope)


@app.post("/api/tuners/nvidia/apply")
def tuners_nvidia_apply(body: dict = Body(...)):
    scope = body.get("scope", "global")
    return {"results": nvidia.apply_values(None if scope == "global" else scope, body.get("values") or {})}


@app.post("/api/tuners/nvidia/restore")
def tuners_nvidia_restore(body: dict = Body(...)):
    scope = body.get("scope", "global")
    return {"results": nvidia.restore_scope(None if scope == "global" else scope)}


@app.post("/api/tuners/nvidia/presets")
def tuners_nvidia_save_preset(body: dict = Body(...)):
    return nvidia.save_preset(str(body.get("name", "")), body.get("values") or {}, body.get("id"))


@app.delete("/api/tuners/nvidia/presets/{pid}")
def tuners_nvidia_delete_preset(pid: str):
    return {"ok": nvidia.delete_preset(pid)}


@app.post("/api/tuners/nvidia/open")
def tuners_nvidia_open(body: dict = Body(...)):
    if not IS_WINDOWS:
        return {"ok": False, "error": "Windows only"}
    target = body.get("target")
    candidates = {
        "control_panel": [
            ["explorer.exe", r"shell:AppsFolder\NVIDIACorp.NVIDIAControlPanel_56jybvy8sckqj!NVIDIACorp.NVIDIAControlPanel"],
            [r"C:\Program Files\NVIDIA Corporation\Control Panel Client\nvcplui.exe"],
        ],
        "app": [[r"C:\Program Files\NVIDIA Corporation\NVIDIA App\CEF\NVIDIA App.exe"]],
    }.get(target)
    if not candidates:
        raise HTTPException(400, "Unknown target")
    for cmd in candidates:
        if cmd[0] == "explorer.exe" or os.path.exists(cmd[0]):
            try:
                subprocess.Popen(cmd)
                return {"ok": True}
            except OSError:
                continue
    return {"ok": False, "error": "Not installed"}


# ---------------------------------------------------------------------------
# Tuners - colour / Bubble Builds
# ---------------------------------------------------------------------------
@app.get("/api/tuners/color")
def tuners_color():
    return {"status": color.status(), "profiles": color.profiles(), "defaults": color.DEFAULTS}


@app.post("/api/tuners/color/apply")
def tuners_color_apply(body: dict = Body(...)):
    return color.apply(body)


@app.post("/api/tuners/color/reset")
def tuners_color_reset():
    return color.reset_defaults()


@app.post("/api/tuners/color/restore")
def tuners_color_restore():
    return color.restore_original()


@app.post("/api/tuners/color/profiles")
def tuners_color_save(body: dict = Body(...)):
    return color.save_profile(body)


@app.delete("/api/tuners/color/profiles/{pid}")
def tuners_color_delete(pid: str):
    return {"ok": color.delete_profile(pid)}


# ---------------------------------------------------------------------------
# Gaming profiles & restore
# ---------------------------------------------------------------------------
@app.get("/api/profiles")
def profiles_list():
    return {"profiles": profiles.all_profiles(), "active": read_json(data_dir() / SETTINGS_FILE, {}).get("active_profile")}


@app.get("/api/profiles/{pid}/preview")
def profiles_preview(pid: str):
    p = profiles.get_profile(pid)
    if not p:
        raise HTTPException(404, "Profile not found")
    return {"profile": p, "rows": profiles.preview(p)}


@app.post("/api/profiles/{pid}/apply")
def profiles_apply(pid: str):
    p = profiles.get_profile(pid)
    if not p:
        raise HTTPException(404, "Profile not found")
    return profiles.apply(p)


@app.post("/api/profiles")
def profiles_save(body: dict = Body(...)):
    return profiles.save_custom(body)


@app.delete("/api/profiles/{pid}")
def profiles_delete(pid: str):
    return {"ok": profiles.delete_custom(pid)}


@app.get("/api/changes")
def changes():
    return {"originals": store.originals(), "log": store.entries()}


@app.post("/api/restore-all")
def restore_all():
    return {"results": profiles.restore_all()}


# ---------------------------------------------------------------------------
# Settings / lifecycle
# ---------------------------------------------------------------------------
@app.get("/api/settings")
def get_settings():
    return settings()


@app.post("/api/settings")
def set_settings(body: dict = Body(...)):
    allowed = {k: body[k] for k in ("history_retention_days", "record_history", "latency_target", "latency_enabled") if k in body}
    s = save_settings(allowed)
    if "record_history" in allowed:
        sampler.record_enabled = bool(allowed["record_history"])
    if "latency_target" in allowed:
        netdiag.latency.set_target(str(allowed["latency_target"]))
    if "latency_enabled" in allowed:
        netdiag.latency.enabled = bool(allowed["latency_enabled"])
    return s


@app.post("/api/shutdown")
def shutdown():
    cb = STATE.get("shutdown")
    if cb:
        threading.Timer(0.3, cb).start()
        return {"ok": True}
    return {"ok": False}


app.mount("/static", StaticFiles(directory=str(FRONTEND)), name="static")
