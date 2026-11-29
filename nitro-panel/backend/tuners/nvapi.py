"""NVIDIA driver settings via NVAPI (nvapi64.dll, installed with the NVIDIA driver).

Driver profile settings ("DRS") are what NVIDIA Control Panel > Manage 3D settings writes.
Function IDs, structure layouts, setting IDs and values are taken from NVIDIA's public NVAPI
SDK headers (github.com/NVIDIA/nvapi: nvapi_interface.h, nvapi.h, NvApiDriverSettings.h).

Digital vibrance uses the legacy NVAPI DVC functions (NvAPI_GetDVCInfo / NvAPI_SetDVCLevel).
They are NOT part of the current public SDK headers; they are the interface community tools such
as VibranceGUI use. NITRO PANEL marks this as experimental and verifies every change by reading
it back, reporting failure instead of pretending.
"""
from __future__ import annotations

import ctypes
import struct
import sys
import threading
from ctypes import POINTER, Structure, byref, c_int, c_uint32, c_void_p, sizeof

from ..core.util import IS_WINDOWS, log

# --- Function IDs from nvapi_interface.h ------------------------------------
FN = {
    "NvAPI_Initialize": 0x0150E828,
    "NvAPI_GetErrorMessage": 0x6C2D048C,
    "NvAPI_SYS_GetDriverAndBranchVersion": 0x2926AAAD,
    "NvAPI_EnumNvidiaDisplayHandle": 0x9ABDD40D,
    "NvAPI_DRS_CreateSession": 0x0694D52E,
    "NvAPI_DRS_DestroySession": 0xDAD9CFF8,
    "NvAPI_DRS_LoadSettings": 0x375DBD6B,
    "NvAPI_DRS_SaveSettings": 0xFCBC7E14,
    "NvAPI_DRS_GetBaseProfile": 0xDA8466A0,
    "NvAPI_DRS_FindApplicationByName": 0xEEE566B2,
    "NvAPI_DRS_GetSetting": 0x73BF8338,
    "NvAPI_DRS_SetSetting": 0x577DD202,
    "NvAPI_DRS_DeleteProfileSetting": 0xE4A26362,
    "NvAPI_DRS_RestoreProfileDefaultSetting": 0x53F0381E,
    "NvAPI_DRS_GetProfileInfo": 0x61CD6FD6,
    # Legacy (not in current public SDK) - experimental, read-back verified
    "NvAPI_GetDVCInfo": 0x4085DE45,
    "NvAPI_SetDVCLevel": 0x172409B4,
}

# --- Status codes from nvapi_lite_common.h ----------------------------------
NVAPI_OK = 0
NVAPI_END_ENUMERATION = -7
NVAPI_INVALID_USER_PRIVILEGE = -137
NVAPI_SETTING_NOT_FOUND = -160
NVAPI_PROFILE_NOT_FOUND = -163
NVAPI_EXECUTABLE_NOT_FOUND = -166

UNICODE_MAX = 2048


def _make_version(struct_type, ver: int) -> int:
    return sizeof(struct_type) | (ver << 16)


class NVDRS_BINARY_SETTING(Structure):
    _pack_ = 4
    _fields_ = [("valueLength", c_uint32), ("valueData", ctypes.c_uint8 * 4096)]


class _SettingValue(ctypes.Union):
    _pack_ = 4
    _fields_ = [
        ("u32", c_uint32),
        ("binary", NVDRS_BINARY_SETTING),
        ("wsz", ctypes.c_uint16 * UNICODE_MAX),
        ("u64", ctypes.c_uint64),
        ("f32", ctypes.c_float),
    ]


class NVDRS_SETTING_V1(Structure):
    _pack_ = 4  # nvapi.h: #pragma pack(push, 4) around NVDRS_SETTING_V1
    _fields_ = [
        ("version", c_uint32),
        ("settingName", ctypes.c_uint16 * UNICODE_MAX),
        ("settingId", c_uint32),
        ("settingType", c_int),
        ("settingLocation", c_int),
        ("isCurrentPredefined", c_uint32),
        ("isPredefinedValid", c_uint32),
        ("predefined", _SettingValue),
        ("current", _SettingValue),
    ]


class NVDRS_APPLICATION_V3(Structure):
    _fields_ = [
        ("version", c_uint32),
        ("isPredefined", c_uint32),
        ("appName", ctypes.c_uint16 * UNICODE_MAX),
        ("userFriendlyName", ctypes.c_uint16 * UNICODE_MAX),
        ("launcher", ctypes.c_uint16 * UNICODE_MAX),
        ("fileInFolder", ctypes.c_uint16 * UNICODE_MAX),
        ("flags", c_uint32),  # isMetro:1, isCommandLine:1, reserved:30
    ]


class NVDRS_PROFILE_V1(Structure):
    _fields_ = [
        ("version", c_uint32),
        ("profileName", ctypes.c_uint16 * UNICODE_MAX),
        ("gpuSupport", c_uint32),
        ("isPredefined", c_uint32),
        ("numOfApps", c_uint32),
        ("numOfSettings", c_uint32),
    ]


class NV_DISPLAY_DVC_INFO(Structure):
    _fields_ = [("version", c_uint32), ("currentLevel", c_uint32), ("minLevel", c_uint32), ("maxLevel", c_uint32)]


NVDRS_SETTING_VER1 = _make_version(NVDRS_SETTING_V1, 1)
NVDRS_APPLICATION_VER_V3 = _make_version(NVDRS_APPLICATION_V3, 3)
NVDRS_PROFILE_VER1 = _make_version(NVDRS_PROFILE_V1, 1)
NV_DISPLAY_DVC_INFO_VER = _make_version(NV_DISPLAY_DVC_INFO, 1)

# Location enum (nvapi.h)
LOC_CURRENT, LOC_GLOBAL, LOC_BASE, LOC_DEFAULT = 0, 1, 2, 3


def _to_unicode(s: str):
    buf = (ctypes.c_uint16 * UNICODE_MAX)()
    data = s.encode("utf-16-le")
    for i in range(min(len(data) // 2, UNICODE_MAX - 1)):
        buf[i] = struct.unpack_from("<H", data, i * 2)[0]
    return buf


def _from_unicode(arr) -> str:
    chars = []
    for v in arr:
        if v == 0:
            break
        chars.append(v)
    return struct.pack(f"<{len(chars)}H", *chars).decode("utf-16-le", "replace") if chars else ""


# --- Supported driver settings (IDs/values from NvApiDriverSettings.h) ------
SETTINGS: dict[str, dict] = {
    "power_mode": {
        "id": 0x1057EB71, "name": "Power management mode",
        "options": [(5, "Normal (driver default)"), (0, "Adaptive"), (1, "Prefer maximum performance"), (3, "Prefer consistent performance")],
        "default": 5,
        "desc": "Prefer maximum performance stops the GPU from down-clocking during gameplay, which can reduce frame-time spikes in lighter scenes.",
        "tradeoff": "Higher power draw and temperature while the game runs. Best applied to a game profile, not globally.",
    },
    "low_latency": {
        "id": 0x007BA09E, "name": "Low Latency Mode (max pre-rendered frames)",
        "options": [(0, "Off / app-controlled (default)"), (1, "On (1 frame)")],
        "default": 0,
        "desc": "Limits the CPU to queuing one frame ahead of the GPU, lowering input latency when GPU-bound. Ultra mode is set in NVIDIA Control Panel.",
        "tradeoff": "Can slightly lower average FPS when CPU-bound. Ignored by games that use NVIDIA Reflex (Fortnite does) - use Reflex in-game instead.",
    },
    "texture_quality": {
        "id": 0x00CE2691, "name": "Texture filtering - Quality",
        "options": [(0xFFFFFFF6, "High quality"), (0, "Quality (default)"), (10, "Performance"), (20, "High performance")],
        "default": 0,
        "desc": "Trades texture filtering precision for a small speed gain.",
        "tradeoff": "Performance/High performance can add slight texture shimmer. Gains are usually small (0-3%).",
    },
    "aniso_sample_opt": {
        "id": 0x00E73211, "name": "Texture filtering - Anisotropic sample optimization",
        "options": [(0, "Off (default)"), (1, "On")],
        "default": 0,
        "desc": "Reduces the number of anisotropic samples taken.",
        "tradeoff": "Minor quality loss on angled surfaces for a very small gain.",
    },
    "trilinear_opt": {
        "id": 0x002ECAF2, "name": "Texture filtering - Trilinear optimization",
        "options": [(0, "Off"), (1, "On (default)")],
        "default": 1,
        "desc": "Uses bilinear filtering where the difference is hard to see.",
        "tradeoff": "Negligible visual impact; NVIDIA enables it by default.",
    },
    "neg_lod_bias": {
        "id": 0x0019BB68, "name": "Texture filtering - Negative LOD bias",
        "options": [(0, "Allow (default)"), (1, "Clamp")],
        "default": 0,
        "desc": "Clamp prevents games from forcing sharper (shimmer-prone) textures.",
        "tradeoff": "Clamp can make some textures slightly softer.",
    },
    "vsync": {
        "id": 0x00A879CF, "name": "Vertical sync",
        "options": [(0x60925292, "Use the 3D application setting (default)"), (0x08416747, "Force off"), (0x47814940, "Force on"), (0x18888888, "Fast")],
        "default": 0x60925292,
        "desc": "Overrides the game's V-Sync. With G-SYNC, NVIDIA recommends V-Sync On in the driver plus Reflex/FPS cap to stay inside the VRR range.",
        "tradeoff": "V-Sync On adds latency without G-SYNC; Off allows tearing.",
    },
    "fps_limit": {
        "id": 0x10835002, "name": "Max frame rate",
        "options": None,  # numeric 0 (off) .. 1023
        "default": 0,
        "desc": "Driver-level FPS cap. A cap slightly below your refresh rate keeps G-SYNC active and frame times stable.",
        "tradeoff": "In-game limiters (or Reflex) usually give lower latency than the driver cap; avoid stacking several caps.",
    },
    "threaded_opt": {
        "id": 0x20C1221E, "name": "Threaded optimization",
        "options": [(0, "Auto (default)"), (1, "On"), (2, "Off")],
        "default": 0,
        "desc": "Lets the driver use extra CPU threads (mainly affects OpenGL games).",
        "tradeoff": "Auto is right for nearly every game.",
    },
}


class NvApiError(Exception):
    def __init__(self, fn: str, status: int, msg: str | None = None):
        self.fn, self.status = fn, status
        super().__init__(f"{fn} failed: {msg or status}")


class NvApi:
    def __init__(self):
        self.ok = False
        self.error: str | None = None
        self.driver: str | None = None
        self.lock = threading.Lock()
        self._fns: dict[str, object] = {}
        if not IS_WINDOWS:
            self.error = "NVAPI is only available on Windows"
            return
        dll = "nvapi64.dll" if sys.maxsize > 2 ** 32 else "nvapi.dll"
        try:
            self.dll = ctypes.CDLL(dll)
            self._qi = self.dll.nvapi_QueryInterface
            self._qi.restype = c_void_p
            self._qi.argtypes = [c_uint32]
        except (OSError, AttributeError):
            self.error = "NVIDIA driver (nvapi64.dll) not found - no NVIDIA GPU/driver installed"
            return
        init = self._fn("NvAPI_Initialize", [])
        if init is None:
            self.error = "NvAPI_Initialize not available"
            return
        st = init()
        if st != NVAPI_OK:
            self.error = f"NvAPI_Initialize failed ({st}) - no NVIDIA GPU active?"
            return
        self.ok = True
        try:
            ver = c_uint32()
            branch = (ctypes.c_char * 64)()
            f = self._fn("NvAPI_SYS_GetDriverAndBranchVersion", [POINTER(c_uint32), ctypes.c_char_p])
            if f and f(byref(ver), ctypes.cast(branch, ctypes.c_char_p)) == NVAPI_OK:
                self.driver = f"{ver.value // 100}.{ver.value % 100:02d}"
        except Exception:
            pass

    def _fn(self, name: str, argtypes: list):
        if name in self._fns:
            return self._fns[name]
        ptr = self._qi(FN[name])
        if not ptr:
            self._fns[name] = None
            return None
        f = ctypes.CFUNCTYPE(c_int, *argtypes)(ptr)
        self._fns[name] = f
        return f

    def _call(self, name: str, argtypes: list, *args, allow=(NVAPI_OK,)) -> int:
        f = self._fn(name, argtypes)
        if f is None:
            raise NvApiError(name, -3, "function not available in this driver")
        st = f(*args)
        if st not in allow:
            raise NvApiError(name, st, self.error_message(st))
        return st

    def error_message(self, status: int) -> str:
        if status == NVAPI_INVALID_USER_PRIVILEGE:
            return "Administrator rights are required to change NVIDIA driver settings (run start-admin.bat)."
        try:
            f = self._fn("NvAPI_GetErrorMessage", [c_int, ctypes.c_char_p])
            buf = ctypes.create_string_buffer(64)
            if f and f(status, buf) == NVAPI_OK:
                return f"{buf.value.decode(errors='replace')} ({status})"
        except Exception:
            pass
        return f"NVAPI status {status}"

    # --- DRS session helpers --------------------------------------------------
    def _session(self):
        h = c_void_p()
        self._call("NvAPI_DRS_CreateSession", [POINTER(c_void_p)], byref(h))
        try:
            self._call("NvAPI_DRS_LoadSettings", [c_void_p], h)
        except Exception:
            self._call("NvAPI_DRS_DestroySession", [c_void_p], h)
            raise
        return h

    def _close(self, h):
        try:
            self._call("NvAPI_DRS_DestroySession", [c_void_p], h)
        except Exception:
            pass

    def _profile(self, h, app: str | None):
        """Return (profile handle, profile name). app=None -> global (base) profile."""
        prof = c_void_p()
        if not app:
            self._call("NvAPI_DRS_GetBaseProfile", [c_void_p, POINTER(c_void_p)], h, byref(prof))
            return prof, "Global (base profile)"
        appinfo = NVDRS_APPLICATION_V3()
        appinfo.version = NVDRS_APPLICATION_VER_V3
        st = self._call("NvAPI_DRS_FindApplicationByName", [c_void_p, POINTER(ctypes.c_uint16 * UNICODE_MAX), POINTER(c_void_p), POINTER(NVDRS_APPLICATION_V3)],
                        h, byref(_to_unicode(app)), byref(prof), byref(appinfo), allow=(NVAPI_OK, NVAPI_EXECUTABLE_NOT_FOUND, NVAPI_PROFILE_NOT_FOUND))
        if st != NVAPI_OK:
            raise NvApiError("NvAPI_DRS_FindApplicationByName", st, f"{app} has no NVIDIA driver profile on this system")
        name = app
        try:
            info = NVDRS_PROFILE_V1()
            info.version = NVDRS_PROFILE_VER1
            self._call("NvAPI_DRS_GetProfileInfo", [c_void_p, c_void_p, POINTER(NVDRS_PROFILE_V1)], h, prof, byref(info))
            name = _from_unicode(info.profileName) or app
        except Exception:
            pass
        return prof, name

    def _get(self, h, prof, setting_id: int) -> dict | None:
        s = NVDRS_SETTING_V1()
        s.version = NVDRS_SETTING_VER1
        st = self._call("NvAPI_DRS_GetSetting", [c_void_p, c_void_p, c_uint32, POINTER(NVDRS_SETTING_V1)], h, prof, setting_id, byref(s),
                        allow=(NVAPI_OK, NVAPI_SETTING_NOT_FOUND))
        if st == NVAPI_SETTING_NOT_FOUND:
            return None
        return {
            "value": int(s.current.u32),
            "location": int(s.settingLocation),
            "predefined": bool(s.isCurrentPredefined),
            "predefined_value": int(s.predefined.u32) if s.isPredefinedValid else None,
            "type": int(s.settingType),
        }

    def _set(self, h, prof, setting_id: int, value: int):
        s = NVDRS_SETTING_V1()
        s.version = NVDRS_SETTING_VER1
        s.settingId = setting_id
        s.settingType = 0  # NVDRS_DWORD_TYPE
        s.current.u32 = value & 0xFFFFFFFF
        self._call("NvAPI_DRS_SetSetting", [c_void_p, c_void_p, POINTER(NVDRS_SETTING_V1)], h, prof, byref(s))

    # --- public API -----------------------------------------------------------
    def read_profile(self, app: str | None) -> dict:
        """Read all supported settings for the global profile (app=None) or an application profile."""
        if not self.ok:
            return {"ok": False, "error": self.error}
        with self.lock:
            h = self._session()
            try:
                prof, pname = self._profile(h, app)
                vals = {}
                for key, meta in SETTINGS.items():
                    r = self._get(h, prof, meta["id"])
                    if r is None:
                        vals[key] = {"value": meta["default"], "source": "driver default"}
                    else:
                        src = {LOC_CURRENT: "this profile", LOC_GLOBAL: "inherited from global", LOC_BASE: "base profile", LOC_DEFAULT: "driver default"}.get(r["location"], "?")
                        if r["location"] == LOC_CURRENT and r["predefined"]:
                            src = "NVIDIA predefined"
                        vals[key] = {"value": r["value"], "source": src}
                return {"ok": True, "profile": pname, "app": app, "settings": vals}
            except NvApiError as exc:
                return {"ok": False, "error": str(exc), "status": exc.status}
            finally:
                self._close(h)

    def snapshot_setting(self, app: str | None, key: str) -> dict:
        """Exact restorable state of one setting in one profile."""
        with self.lock:
            h = self._session()
            try:
                prof, _ = self._profile(h, app)
                r = self._get(h, prof, SETTINGS[key]["id"])
                if r is None or r["location"] != LOC_CURRENT:
                    return {"in_profile": False}
                return {"in_profile": True, "predefined": r["predefined"], "value": r["value"]}
            finally:
                self._close(h)

    def current_value(self, app: str | None, key: str) -> int:
        with self.lock:
            h = self._session()
            try:
                prof, _ = self._profile(h, app)
                r = self._get(h, prof, SETTINGS[key]["id"])
                return SETTINGS[key]["default"] if r is None else r["value"]
            finally:
                self._close(h)

    def set_values(self, app: str | None, values: dict[str, int]) -> None:
        with self.lock:
            h = self._session()
            try:
                prof, _ = self._profile(h, app)
                for key, v in values.items():
                    self._set(h, prof, SETTINGS[key]["id"], int(v))
                self._call("NvAPI_DRS_SaveSettings", [c_void_p], h)
            finally:
                self._close(h)

    def restore_setting(self, app: str | None, key: str, snap: dict) -> None:
        with self.lock:
            h = self._session()
            try:
                prof, _ = self._profile(h, app)
                sid = SETTINGS[key]["id"]
                if not snap.get("in_profile"):
                    self._call("NvAPI_DRS_DeleteProfileSetting", [c_void_p, c_void_p, c_uint32], h, prof, sid, allow=(NVAPI_OK, NVAPI_SETTING_NOT_FOUND))
                elif snap.get("predefined"):
                    self._call("NvAPI_DRS_RestoreProfileDefaultSetting", [c_void_p, c_void_p, c_uint32], h, prof, sid, allow=(NVAPI_OK, NVAPI_SETTING_NOT_FOUND))
                else:
                    self._set(h, prof, sid, int(snap["value"]))
                self._call("NvAPI_DRS_SaveSettings", [c_void_p], h)
            finally:
                self._close(h)

    # --- Digital vibrance (experimental legacy interface) ----------------------
    def display_handles(self) -> list:
        handles = []
        f = self._fn("NvAPI_EnumNvidiaDisplayHandle", [c_uint32, POINTER(c_void_p)])
        if f is None:
            return handles
        for i in range(16):
            h = c_void_p()
            if f(i, byref(h)) != NVAPI_OK:
                break
            handles.append(h)
        return handles

    def dvc_get(self) -> list[dict]:
        if not self.ok:
            return []
        f = self._fn("NvAPI_GetDVCInfo", [c_void_p, c_uint32, POINTER(NV_DISPLAY_DVC_INFO)])
        if f is None:
            return []
        out = []
        with self.lock:
            for i, h in enumerate(self.display_handles()):
                info = NV_DISPLAY_DVC_INFO()
                info.version = NV_DISPLAY_DVC_INFO_VER
                if f(h, 0, byref(info)) == NVAPI_OK:
                    out.append({"index": i, "current": info.currentLevel, "min": info.minLevel, "max": info.maxLevel})
        return out

    def dvc_set(self, levels: dict[int, int]) -> list[dict]:
        f = self._fn("NvAPI_SetDVCLevel", [c_void_p, c_uint32, c_uint32])
        if f is None:
            raise NvApiError("NvAPI_SetDVCLevel", -3, "not available in this driver")
        results = []
        with self.lock:
            handles = self.display_handles()
            for idx, level in levels.items():
                if idx >= len(handles):
                    continue
                st = f(handles[idx], 0, int(level))
                results.append({"index": idx, "status": st})
        return results


_instance: NvApi | None = None
_ilock = threading.Lock()


def nvapi() -> NvApi:
    global _instance
    with _ilock:
        if _instance is None:
            try:
                _instance = NvApi()
            except Exception as exc:  # never let NVAPI problems break the app
                log.warning("NVAPI init crashed: %s", exc)
                _instance = NvApi.__new__(NvApi)
                _instance.ok = False
                _instance.error = f"NVAPI init failed: {exc}"
                _instance.driver = None
                _instance.lock = threading.Lock()
                _instance._fns = {}
        return _instance


def value_label(key: str, value: int) -> str:
    meta = SETTINGS[key]
    if meta["options"] is None:
        return "Off" if value == 0 else f"{value} FPS"
    for v, label in meta["options"]:
        if v == value:
            return label
    return f"Custom (0x{value:08X})"
