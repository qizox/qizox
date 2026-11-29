"""Backend tests. Run: python -m pytest tests -q   (works on Windows and Linux)."""
import ctypes
import os
import sys
import tempfile
import time
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
os.environ.setdefault("NITRO_DATA_DIR", tempfile.mkdtemp(prefix="nitro-test-"))

from fastapi.testclient import TestClient  # noqa: E402

from backend import api  # noqa: E402
from backend.core import netdiag, storage  # noqa: E402
from backend.core.gpu import parse_smi_csv  # noqa: E402
from backend.core.history import History  # noqa: E402
from backend.tuners import color, fortnite, nvapi  # noqa: E402
from backend.tuners.backup import BackupStore  # noqa: E402
from backend.tuners.base import Tweak  # noqa: E402
from backend.tuners.windows import _format_dx_settings, _parse_dx_settings, parse_powercfg_list  # noqa: E402


@pytest.fixture(scope="module")
def client():
    api.startup(Path(os.environ["NITRO_DATA_DIR"]) / "test-history.db")
    time.sleep(1.2)
    return TestClient(api.app)


def auth():
    return {"X-Nitro-Token": api.TOKEN}


# --------------------------------------------------------------------------- parsers
def test_powercfg_parse():
    text = """Existing Power Schemes (* Active)
-----------------------------------
Power Scheme GUID: 381b4222-f694-41f0-9685-ff5bb260df2e  (Balanced) *
Power Scheme GUID: 8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c  (High performance)
"""
    plans = parse_powercfg_list(text)
    assert [p["name"] for p in plans] == ["Balanced", "High performance"]
    assert plans[0]["active"] and not plans[1]["active"]


def test_smi_parse():
    line = "NVIDIA GeForce RTX 4070, 37, 12, 2100, 12282, 55, 85.20, 200.00, 2610, 10501, 3105, 10501, 30, P2, 566.36, 4, 16\n"
    g = parse_smi_csv(line)[0]
    assert g["name"] == "NVIDIA GeForce RTX 4070"
    assert g["util"] == 37 and g["temp_c"] == 55 and g["pstate"] == "P2"
    assert g["vram_total"] == 12282 * 1024 * 1024
    na = parse_smi_csv("GPU, [N/A], 0, 1, 2, [N/A], [N/A], [N/A], 1, 1, 1, 1, [N/A], P8, 1.0, 1, 1")[0]
    assert na["util"] is None and na["temp_c"] is None  # unavailable readings stay None, never invented


def test_ping_stats():
    st = netdiag.stats_from_samples([10, 12, None, 11, 30])
    assert st["sent"] == 5 and st["received"] == 4 and st["loss_pct"] == 20.0
    assert st["min_ms"] == 10 and st["max_ms"] == 30
    assert st["jitter_ms"] == round((2 + 1 + 19) / 3, 1)
    assert netdiag.stats_from_samples([])["avg_ms"] is None


def test_traceroute_parse():
    win = """Tracing route to 1.1.1.1 over a maximum of 20 hops
  1    <1 ms    <1 ms    <1 ms  192.168.1.1
  2     9 ms     8 ms    10 ms  10.20.0.1
  3     *        *        *     Request timed out.
"""
    hops = netdiag.parse_traceroute(win)
    assert hops[0]["ip"] == "192.168.1.1" and hops[1]["avg_ms"] == 9.0 and hops[2]["timeouts"] == 3


def test_dns_packet():
    qid, pkt = netdiag._dns_query_packet("epicgames.com")
    assert pkt[12:] .startswith(b"\x09epicgames\x03com\x00")


def test_dx_settings_roundtrip():
    d = _parse_dx_settings("VRROptimizeEnable=0;SwapEffectUpgradeEnable=1;")
    assert d == {"VRROptimizeEnable": "0", "SwapEffectUpgradeEnable": "1"}
    assert _format_dx_settings(d) == "VRROptimizeEnable=0;SwapEffectUpgradeEnable=1;"


# --------------------------------------------------------------------------- NVAPI layouts (NVIDIA SDK)
def test_nvapi_struct_sizes_match_sdk():
    # Values derived from nvapi.h with the SDK's pack(4) for NVDRS_SETTING_V1
    assert ctypes.sizeof(nvapi.NVDRS_SETTING_V1) == 12320
    assert nvapi.NVDRS_SETTING_VER1 == 0x13020
    assert ctypes.sizeof(nvapi.NVDRS_APPLICATION_V3) == 16396
    assert ctypes.sizeof(nvapi.NVDRS_PROFILE_V1) == 4116
    assert nvapi.NV_DISPLAY_DVC_INFO_VER == 0x10010
    assert nvapi.NVDRS_SETTING_V1.current.offset == 8220


def test_nvapi_labels():
    assert nvapi.value_label("power_mode", 1) == "Prefer maximum performance"
    assert nvapi.value_label("fps_limit", 0) == "Off"
    assert nvapi.value_label("fps_limit", 141) == "141 FPS"


# --------------------------------------------------------------------------- colour
def test_gamma_ramp_identity_at_defaults():
    assert color.make_ramp(50, 50, 1.0) == color.identity_ramp()
    brighter = color.make_ramp(60, 50, 1.0)
    assert all(b >= a for a, b in zip(color.identity_ramp(), brighter))


def test_vibrance_mapping():
    assert color.vibrance_to_level(50, 63) == 0
    assert color.vibrance_to_level(100, 63) == 63
    assert color.level_to_vibrance(63, 63) == 100.0


# --------------------------------------------------------------------------- tweak backup / verify / restore
class FakeTweak(Tweak):
    id = "test.fake"
    name = "Fake"

    def __init__(self):
        self.v = False
        self.stuck = False

    def snapshot(self):
        return self.v

    def restore_snapshot(self, snap):
        self.v = snap

    def current(self):
        return self.v

    def set(self, value):
        if not self.stuck:
            self.v = value


def test_tweak_apply_verify_restore(monkeypatch, tmp_path):
    from backend.tuners import base

    s = BackupStore(tmp_path / "b.json")
    monkeypatch.setattr(base, "store", s)
    t = FakeTweak()
    r = t.apply(True)
    assert r["status"] == "applied" and t.v is True
    assert s.original("test.fake")["value"] is False
    assert t.apply(True)["status"] == "unchanged"
    r = t.restore()
    assert r["status"] == "restored" and t.v is False and s.original("test.fake") is None
    # A setting that doesn't stick must be reported as failed, not applied
    t.stuck = True
    assert t.apply(True)["status"] == "failed"
    assert any(e["status"] == "failed" for e in s.entries())


def test_original_never_overwritten(tmp_path):
    s = BackupStore(tmp_path / "b.json")
    s.remember("k", "K", 1)
    s.remember("k", "K", 2)
    assert s.original("k")["value"] == 1


# --------------------------------------------------------------------------- fortnite config
SAMPLE_INI = (
    "[/Script/FortniteGame.FortGameUserSettings]\r\n"
    "FrameRateLimit=0.000000\r\n"
    "bUseVSync=True\r\n"
    "bMotionBlur=True\r\n"
    "FullscreenMode=1\r\n"
    "SomethingElse=Keep\r\n"
    "\r\n"
    "[ScalabilityGroups]\r\n"
    "sg.ResolutionQuality=100.000000\r\n"
    "sg.ViewDistanceQuality=3\r\n"
    "sg.ShadowQuality=3\r\n"
    "sg.GlobalIlluminationQuality=3\r\n"
    "sg.ReflectionQuality=3\r\n"
    "sg.AntiAliasingQuality=3\r\n"
    "sg.TextureQuality=3\r\n"
    "sg.EffectsQuality=3\r\n"
    "sg.PostProcessQuality=3\r\n"
    "sg.FoliageQuality=3\r\n"
    "sg.ShadingQuality=3\r\n"
    "\r\n"
    "[D3DRHIPreference]\r\n"
    "PreferredRHI=dx12\r\n"
)


def test_fortnite_apply_backup_restore(monkeypatch, tmp_path):
    cfg = tmp_path / "GameUserSettings.ini"
    cfg.write_bytes(SAMPLE_INI.encode("utf-8"))
    monkeypatch.setattr(fortnite, "config_file", lambda: cfg)
    monkeypatch.setattr(fortnite, "config_dir", lambda: tmp_path)
    monkeypatch.setattr(fortnite, "running", lambda: [])
    monkeypatch.setattr(fortnite, "backup_dir", lambda: tmp_path / "bk")
    (tmp_path / "bk").mkdir()
    store = BackupStore(tmp_path / "b.json")
    monkeypatch.setattr(fortnite, "store", store)

    info = fortnite.read_config()
    assert info["found"] and info["rendering_mode"].startswith("DirectX 12")
    pv = fortnite.preview_preset("competitive", 144, 8)
    assert any(r["key"] == "sg.ShadowQuality" and r["changes"] for r in pv["rows"])
    r = fortnite.apply_preset("competitive", 144, 8)
    assert r["ok"] and r["backup"]
    ini = fortnite.parse_ini(cfg.read_text(encoding="utf-8"))
    assert ini["ScalabilityGroups"]["sg.ShadowQuality"] == "0"
    assert ini["/Script/FortniteGame.FortGameUserSettings"]["FrameRateLimit"] == "144.000000"
    assert ini["/Script/FortniteGame.FortGameUserSettings"]["SomethingElse"] == "Keep"  # untouched
    assert b"\r\n" in cfg.read_bytes()  # line endings preserved
    assert "bShowGrass" not in ini["/Script/FortniteGame.FortGameUserSettings"]  # never adds unknown keys
    assert "Show grass" in r["skipped"]
    # restore original
    orig = store.original("fortnite.config")["value"]
    assert fortnite.restore_backup(orig)["ok"]
    assert cfg.read_bytes() == SAMPLE_INI.encode("utf-8")


def test_fortnite_refuses_while_running(monkeypatch, tmp_path):
    monkeypatch.setattr(fortnite, "running", lambda: [{"pid": 1, "name": "FortniteClient-Win64-Shipping.exe"}])
    assert not fortnite.apply_preset("competitive", None, 8)["ok"]


# --------------------------------------------------------------------------- storage (read-only)
def test_storage_scan(tmp_path):
    (tmp_path / "a").mkdir()
    (tmp_path / "a" / "big.bin").write_bytes(b"x" * 5000)
    (tmp_path / "small.txt").write_bytes(b"y" * 10)
    job = storage.ScanJob(str(tmp_path))
    job.run()
    assert job.done and job.files == 2 and job.bytes == 5010
    node = job.node(None)
    assert node["folders"][0]["name"] == "a" and node["folders"][0]["size"] == 5000
    assert job.summary()["top_files"][0]["name"] == "big.bin"
    assert (tmp_path / "a" / "big.bin").exists()  # nothing deleted


# --------------------------------------------------------------------------- history
def test_history_sessions(tmp_path):
    h = History(tmp_path / "h.db")
    sid = h.start_session("t")
    for i in range(20):
        h.add({"ts": 1000 + i, "cpu": i, "ram": 50})
    h.flush()
    s = h.series(sid)
    assert s["stats"]["cpu"]["max"] == 19 and s["stats"]["ram"]["avg"] == 50
    assert h.sessions()[0]["cpu_avg"] == 9.5
    h.start_session("t2")
    assert h.delete_session(sid)
    assert not h.delete_session(h.session_id)  # the active session can't be deleted


# --------------------------------------------------------------------------- API
GET_ENDPOINTS = [
    "/api/info", "/api/live", "/api/timeline", "/api/hardware", "/api/processes", "/api/fs/roots", "/api/net/overview",
    "/api/dns", "/api/tuners/windows", "/api/tuners/advisor", "/api/tuners/fortnite", "/api/tuners/nvidia",
    "/api/tuners/nvidia/profile", "/api/tuners/color", "/api/profiles", "/api/changes", "/api/history/sessions",
    "/api/settings", "/api/diagnostics/memory", "/api/diagnostics/disk", "/api/diagnostics/hardware", "/api/diagnostics/windows",
]


@pytest.mark.parametrize("path", GET_ENDPOINTS)
def test_get_endpoints(client, path):
    r = client.get(path)
    assert r.status_code == 200, r.text


def test_index_has_token(client):
    r = client.get("/")
    assert r.status_code == 200 and api.TOKEN in r.text


def test_post_requires_token(client):
    assert client.post("/api/processes/1/end").status_code == 403
    assert client.post("/api/restore-all", headers={"X-Nitro-Token": "wrong"}).status_code == 403


def test_foreign_host_rejected(client):
    assert client.get("/api/info", headers={"Host": "evil.example"}).status_code == 403


def test_live_has_real_shapes(client):
    s = client.get("/api/live").json()
    assert 0 <= s["cpu"]["usage"] <= 100
    assert s["memory"]["total"] > 0
    assert isinstance(s["gpus"], list)


def test_protected_process_refused(client):
    r = client.post(f"/api/processes/{os.getpid()}/end", headers=auth()).json()
    assert not r["ok"]


def test_storage_api(client, tmp_path):
    (tmp_path / "f.bin").write_bytes(b"z" * 100)
    r = client.post("/api/storage/scan", json={"path": str(tmp_path)}, headers=auth())
    assert r.status_code == 200, r.text
    jid = r.json()["id"]
    for _ in range(50):
        if client.get(f"/api/storage/scan/{jid}").json()["done"]:
            break
        time.sleep(0.05)
    assert client.get(f"/api/storage/scan/{jid}/summary").json()["bytes"] == 100
    assert client.get(f"/api/storage/scan/{jid}/node").status_code == 200
    assert client.post("/api/storage/scan", json={"path": str(tmp_path / "missing")}, headers=auth()).status_code == 400


@pytest.mark.skipif(sys.platform == "win32" and not os.environ.get("NITRO_TEST_APPLY"),
                    reason="Would really change this PC's settings; set NITRO_TEST_APPLY=1 to run (it restores them afterwards)")
def test_profiles_preview_and_apply(client):
    for p in client.get("/api/profiles").json()["profiles"]:
        assert client.get(f"/api/profiles/{p['id']}/preview").status_code == 200
    r = client.post("/api/profiles/balanced/apply", headers=auth()).json()
    assert r["results"]  # each step reports applied / unchanged / unsupported / failed honestly
    assert all(x["status"] in ("applied", "unchanged", "unsupported", "failed") for x in r["results"])
    assert client.post("/api/restore-all", headers=auth()).status_code == 200


def test_custom_profile_crud(client):
    p = client.post("/api/profiles", json={"name": "Mine", "steps": [{"type": "tweak", "id": "win.game_mode", "value": True}, {"type": "evil"}]}, headers=auth()).json()
    assert p["id"].startswith("custom-") and len(p["steps"]) == 1
    assert client.delete(f"/api/profiles/{p['id']}", headers=auth()).json()["ok"]


def test_diagnostics_export(client):
    r = client.post("/api/diagnostics/export", json={"sections": ["memory"]}, headers=auth()).json()
    assert "MEMORY ANALYSIS" in r["text"] and Path(r["saved_to"]).exists()


def test_bad_ping_host(client):
    assert client.post("/api/net/ping", json={"host": "a b"}, headers=auth()).status_code == 400
    assert client.post("/api/net/traceroute", json={"host": "1.1.1.1;calc"}, headers=auth()).status_code == 400
