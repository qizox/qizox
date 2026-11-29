"""Thin ctypes wrappers around documented Win32 APIs.

Everything here is guarded so the module imports cleanly on non-Windows systems
(used for development/testing); functions return None / [] when unsupported.

APIs used (all documented by Microsoft):
  * PDH  (pdh.dll)          - performance counters (GPU engine utilisation, CPU performance %)
  * DXGI (dxgi.dll)         - enumerate graphics adapters, dedicated VRAM, adapter LUIDs
  * User32 / GDI32          - display modes (refresh rate), gamma ramps, visible windows
  * IPHLPAPI IcmpSendEcho   - ICMP echo (ping) without administrator rights
  * SystemParametersInfoW   - mouse acceleration ("Enhance pointer precision")
"""
from __future__ import annotations

import ctypes
import socket
import struct
import threading
from ctypes import POINTER, Structure, byref, c_double, c_long, c_ulong, c_void_p, c_wchar_p, sizeof
from typing import Any

from .util import IS_WINDOWS, log

if IS_WINDOWS:
    from ctypes import wintypes
    from ctypes.wintypes import BOOL, DWORD, HANDLE, LONG, LPCWSTR, UINT, WCHAR, WORD

# ---------------------------------------------------------------------------
# PDH performance counters
# ---------------------------------------------------------------------------
PDH_FMT_DOUBLE = 0x00000200
PDH_FMT_NOCAP100 = 0x00008000
PDH_MORE_DATA = 0x800007D2


class _PDH_FMT_COUNTERVALUE(Structure):
    _fields_ = [("CStatus", c_ulong), ("_pad", c_ulong), ("doubleValue", c_double)]


class _PDH_FMT_COUNTERVALUE_ITEM_W(Structure):
    _fields_ = [("szName", c_wchar_p), ("FmtValue", _PDH_FMT_COUNTERVALUE)]


class PdhQuery:
    """A PDH query holding several English-named counters (locale independent).

    Wildcard counters (with '*') are read with PdhGetFormattedCounterArrayW and
    returned as {instance_name: value}.
    """

    def __init__(self, paths: dict[str, str]):
        self.ok = False
        self.counters: dict[str, c_void_p] = {}
        self._lock = threading.Lock()
        if not IS_WINDOWS:
            return
        try:
            self.pdh = ctypes.WinDLL("pdh")
            self.query = c_void_p()
            if self.pdh.PdhOpenQueryW(None, None, byref(self.query)) != 0:
                return
            for key, path in paths.items():
                h = c_void_p()
                rc = self.pdh.PdhAddEnglishCounterW(self.query, c_wchar_p(path), None, byref(h))
                if rc == 0:
                    self.counters[key] = h
                else:
                    log.debug("PDH counter unavailable %s (0x%08x)", path, rc & 0xFFFFFFFF)
            self.pdh.PdhCollectQueryData(self.query)  # prime: rate counters need two samples
            self.ok = bool(self.counters)
        except Exception as exc:
            log.debug("PDH init failed: %s", exc)

    def collect(self) -> dict[str, Any]:
        out: dict[str, Any] = {}
        if not self.ok:
            return out
        with self._lock:
            if self.pdh.PdhCollectQueryData(self.query) != 0:
                return out
            for key, h in self.counters.items():
                out[key] = self._read(h)
        return out

    def _read(self, h) -> Any:
        size = c_ulong(0)
        count = c_ulong(0)
        rc = self.pdh.PdhGetFormattedCounterArrayW(h, PDH_FMT_DOUBLE | PDH_FMT_NOCAP100, byref(size), byref(count), None)
        if (rc & 0xFFFFFFFF) != PDH_MORE_DATA or size.value == 0:
            return {}
        buf = ctypes.create_string_buffer(size.value)
        rc = self.pdh.PdhGetFormattedCounterArrayW(h, PDH_FMT_DOUBLE | PDH_FMT_NOCAP100, byref(size), byref(count), buf)
        if rc != 0:
            return {}
        items = ctypes.cast(buf, POINTER(_PDH_FMT_COUNTERVALUE_ITEM_W))
        result = {}
        for i in range(count.value):
            it = items[i]
            if it.FmtValue.CStatus in (0, 1):  # PDH_CSTATUS_VALID_DATA / NEW_DATA
                result[it.szName] = it.FmtValue.doubleValue
        return result


# ---------------------------------------------------------------------------
# DXGI adapter enumeration (COM via vtable)
# ---------------------------------------------------------------------------
class _GUID(Structure):
    _fields_ = [("Data1", c_ulong), ("Data2", ctypes.c_ushort), ("Data3", ctypes.c_ushort), ("Data4", ctypes.c_ubyte * 8)]

    @classmethod
    def from_str(cls, s: str) -> "_GUID":
        import uuid

        u = uuid.UUID(s)
        g = cls()
        g.Data1, g.Data2, g.Data3 = u.fields[0], u.fields[1], u.fields[2]
        for i, b in enumerate(u.bytes[8:]):
            g.Data4[i] = b
        return g


class _LUID(Structure):
    _fields_ = [("LowPart", c_ulong), ("HighPart", c_long)]


class _DXGI_ADAPTER_DESC1(Structure):
    _fields_ = [
        ("Description", ctypes.c_wchar * 128),
        ("VendorId", ctypes.c_uint),
        ("DeviceId", ctypes.c_uint),
        ("SubSysId", ctypes.c_uint),
        ("Revision", ctypes.c_uint),
        ("DedicatedVideoMemory", ctypes.c_size_t),
        ("DedicatedSystemMemory", ctypes.c_size_t),
        ("SharedSystemMemory", ctypes.c_size_t),
        ("AdapterLuid", _LUID),
        ("Flags", ctypes.c_uint),
    ]


def _vcall(obj: c_void_p, index: int, restype, argtypes: list, *args):
    vtbl = ctypes.cast(obj, POINTER(POINTER(c_void_p))).contents
    proto = ctypes.WINFUNCTYPE(restype, c_void_p, *argtypes)
    return proto(vtbl[index])(obj, *args)


VENDORS = {0x10DE: "NVIDIA", 0x1002: "AMD", 0x1022: "AMD", 0x8086: "Intel", 0x1414: "Microsoft"}


def dxgi_adapters() -> list[dict]:
    """List hardware graphics adapters with dedicated VRAM and LUID (matches PDH instance names)."""
    if not IS_WINDOWS:
        return []
    adapters = []
    try:
        dxgi = ctypes.WinDLL("dxgi")
        factory = c_void_p()
        iid = _GUID.from_str("770aae78-f26f-4dba-a829-253c83d1b387")  # IID_IDXGIFactory1
        if dxgi.CreateDXGIFactory1(byref(iid), byref(factory)) != 0:
            return []
        i = 0
        while True:
            adapter = c_void_p()
            hr = _vcall(factory, 12, c_long, [ctypes.c_uint, POINTER(c_void_p)], i, byref(adapter))  # EnumAdapters1
            if hr != 0:
                break
            desc = _DXGI_ADAPTER_DESC1()
            if _vcall(adapter, 10, c_long, [POINTER(_DXGI_ADAPTER_DESC1)], byref(desc)) == 0:  # GetDesc1
                software = bool(desc.Flags & 2)
                if not software:
                    luid = f"luid_0x{desc.AdapterLuid.HighPart & 0xFFFFFFFF:08X}_0x{desc.AdapterLuid.LowPart:08X}"
                    adapters.append(
                        {
                            "name": desc.Description.strip(),
                            "vendor": VENDORS.get(desc.VendorId, f"0x{desc.VendorId:04X}"),
                            "vendor_id": desc.VendorId,
                            "device_id": desc.DeviceId,
                            "dedicated_vram": int(desc.DedicatedVideoMemory),
                            "shared_memory": int(desc.SharedSystemMemory),
                            "luid": luid,
                        }
                    )
            _vcall(adapter, 2, c_ulong, [])  # Release
            i += 1
        _vcall(factory, 2, c_ulong, [])
    except Exception as exc:
        log.debug("DXGI enumeration failed: %s", exc)
    # De-duplicate (same adapter can appear for multiple outputs on some systems)
    seen, uniq = set(), []
    for a in adapters:
        if a["luid"] not in seen:
            seen.add(a["luid"])
            uniq.append(a)
    return uniq


# ---------------------------------------------------------------------------
# Displays: modes (refresh rate) and gamma ramps
# ---------------------------------------------------------------------------
if IS_WINDOWS:

    class DISPLAY_DEVICEW(Structure):
        _fields_ = [
            ("cb", DWORD),
            ("DeviceName", WCHAR * 32),
            ("DeviceString", WCHAR * 128),
            ("StateFlags", DWORD),
            ("DeviceID", WCHAR * 128),
            ("DeviceKey", WCHAR * 128),
        ]

    class DEVMODEW(Structure):
        _fields_ = [
            ("dmDeviceName", WCHAR * 32),
            ("dmSpecVersion", WORD),
            ("dmDriverVersion", WORD),
            ("dmSize", WORD),
            ("dmDriverExtra", WORD),
            ("dmFields", DWORD),
            ("dmPositionX", LONG),
            ("dmPositionY", LONG),
            ("dmDisplayOrientation", DWORD),
            ("dmDisplayFixedOutput", DWORD),
            ("dmColor", ctypes.c_short),
            ("dmDuplex", ctypes.c_short),
            ("dmYResolution", ctypes.c_short),
            ("dmTTOption", ctypes.c_short),
            ("dmCollate", ctypes.c_short),
            ("dmFormName", WCHAR * 32),
            ("dmLogPixels", WORD),
            ("dmBitsPerPel", DWORD),
            ("dmPelsWidth", DWORD),
            ("dmPelsHeight", DWORD),
            ("dmDisplayFlags", DWORD),
            ("dmDisplayFrequency", DWORD),
            ("dmICMMethod", DWORD),
            ("dmICMIntent", DWORD),
            ("dmMediaType", DWORD),
            ("dmDitherType", DWORD),
            ("dmReserved1", DWORD),
            ("dmReserved2", DWORD),
            ("dmPanningWidth", DWORD),
            ("dmPanningHeight", DWORD),
        ]

    GammaRamp = (WORD * 256) * 3


def displays() -> list[dict]:
    """Active displays with resolution and refresh rate (EnumDisplayDevicesW + EnumDisplaySettingsW)."""
    if not IS_WINDOWS:
        return []
    out = []
    user32 = ctypes.windll.user32
    i = 0
    while True:
        dd = DISPLAY_DEVICEW()
        dd.cb = sizeof(dd)
        if not user32.EnumDisplayDevicesW(None, i, byref(dd), 0):
            break
        i += 1
        if not dd.StateFlags & 0x1:  # DISPLAY_DEVICE_ATTACHED_TO_DESKTOP
            continue
        dm = DEVMODEW()
        dm.dmSize = sizeof(dm)
        mon = DISPLAY_DEVICEW()
        mon.cb = sizeof(mon)
        monitor_name = dd.DeviceString
        if user32.EnumDisplayDevicesW(dd.DeviceName, 0, byref(mon), 0):
            monitor_name = mon.DeviceString or monitor_name
        entry = {
            "device": dd.DeviceName,
            "adapter": dd.DeviceString,
            "monitor": monitor_name,
            "primary": bool(dd.StateFlags & 0x4),
        }
        if user32.EnumDisplaySettingsW(dd.DeviceName, -1, byref(dm)):  # ENUM_CURRENT_SETTINGS
            entry.update(width=dm.dmPelsWidth, height=dm.dmPelsHeight, refresh_hz=dm.dmDisplayFrequency, bpp=dm.dmBitsPerPel)
        # Highest refresh rate the display mode list offers at the current resolution
        best = 0
        j = 0
        mode = DEVMODEW()
        mode.dmSize = sizeof(mode)
        while user32.EnumDisplaySettingsW(dd.DeviceName, j, byref(mode)):
            if mode.dmPelsWidth == entry.get("width") and mode.dmPelsHeight == entry.get("height"):
                best = max(best, mode.dmDisplayFrequency)
            j += 1
            if j > 2000:
                break
        entry["max_refresh_hz"] = best or entry.get("refresh_hz")
        out.append(entry)
    return out


def _display_dc(device: str):
    gdi32 = ctypes.windll.gdi32
    gdi32.CreateDCW.restype = HANDLE
    gdi32.CreateDCW.argtypes = [LPCWSTR, LPCWSTR, LPCWSTR, c_void_p]
    return gdi32.CreateDCW(device, None, None, None)


def get_gamma_ramp(device: str) -> list[list[int]] | None:
    if not IS_WINDOWS:
        return None
    gdi32 = ctypes.windll.gdi32
    hdc = _display_dc(device)
    if not hdc:
        return None
    try:
        ramp = GammaRamp()
        gdi32.GetDeviceGammaRamp.argtypes = [HANDLE, c_void_p]
        if not gdi32.GetDeviceGammaRamp(hdc, byref(ramp)):
            return None
        return [list(ramp[c]) for c in range(3)]
    finally:
        gdi32.DeleteDC.argtypes = [HANDLE]
        gdi32.DeleteDC(hdc)


def set_gamma_ramp(device: str, channels: list[list[int]]) -> bool:
    """SetDeviceGammaRamp. Windows rejects ramps that deviate too far from identity (returns False)."""
    if not IS_WINDOWS:
        return False
    gdi32 = ctypes.windll.gdi32
    hdc = _display_dc(device)
    if not hdc:
        return False
    try:
        ramp = GammaRamp()
        for c in range(3):
            for i in range(256):
                ramp[c][i] = max(0, min(65535, int(channels[c][i])))
        gdi32.SetDeviceGammaRamp.argtypes = [HANDLE, c_void_p]
        return bool(gdi32.SetDeviceGammaRamp(hdc, byref(ramp)))
    finally:
        gdi32.DeleteDC.argtypes = [HANDLE]
        gdi32.DeleteDC(hdc)


# ---------------------------------------------------------------------------
# Windows with visible top-level windows -> "Apps" in the process manager
# ---------------------------------------------------------------------------
_USER32_READY = False


def _user32():
    """user32 with explicit 64-bit-safe signatures for the window functions we call."""
    global _USER32_READY
    u = ctypes.windll.user32
    if not _USER32_READY:
        H = wintypes.HWND
        u.IsWindowVisible.argtypes = [H]
        u.GetWindow.argtypes = [H, UINT]
        u.GetWindow.restype = H
        u.GetWindowTextLengthW.argtypes = [H]
        u.GetWindowTextW.argtypes = [H, wintypes.LPWSTR, ctypes.c_int]
        u.GetWindowThreadProcessId.argtypes = [H, POINTER(DWORD)]
        u.GetWindowThreadProcessId.restype = DWORD
        u.GetForegroundWindow.restype = H
        u.GetForegroundWindow.argtypes = []
        _USER32_READY = True
    return u


def pids_with_windows() -> dict[int, str]:
    if not IS_WINDOWS:
        return {}
    user32 = _user32()
    result: dict[int, str] = {}
    WNDENUMPROC = ctypes.WINFUNCTYPE(BOOL, wintypes.HWND, wintypes.LPARAM)

    def cb(hwnd, _):
        if not user32.IsWindowVisible(hwnd):
            return True
        if user32.GetWindow(hwnd, 4):  # GW_OWNER -> owned popups are not app windows
            return True
        length = user32.GetWindowTextLengthW(hwnd)
        if length == 0:
            return True
        # Skip cloaked (e.g. suspended UWP) windows
        try:
            cloaked = ctypes.c_int(0)
            dwm = ctypes.windll.dwmapi
            dwm.DwmGetWindowAttribute.argtypes = [wintypes.HWND, DWORD, c_void_p, DWORD]
            dwm.DwmGetWindowAttribute(hwnd, 14, byref(cloaked), sizeof(cloaked))
            if cloaked.value:
                return True
        except Exception:
            pass
        buf = ctypes.create_unicode_buffer(length + 1)
        user32.GetWindowTextW(hwnd, buf, length + 1)
        pid = DWORD()
        user32.GetWindowThreadProcessId(hwnd, byref(pid))
        result.setdefault(pid.value, buf.value)
        return True

    user32.EnumWindows(WNDENUMPROC(cb), 0)
    return result


def foreground_pid() -> int | None:
    if not IS_WINDOWS:
        return None
    user32 = _user32()
    hwnd = user32.GetForegroundWindow()
    if not hwnd:
        return None
    pid = DWORD()
    user32.GetWindowThreadProcessId(hwnd, byref(pid))
    return pid.value or None


# ---------------------------------------------------------------------------
# ICMP echo (no admin needed on Windows)
# ---------------------------------------------------------------------------
if IS_WINDOWS:

    class _IP_OPTION_INFORMATION(Structure):
        _fields_ = [("Ttl", ctypes.c_ubyte), ("Tos", ctypes.c_ubyte), ("Flags", ctypes.c_ubyte), ("OptionsSize", ctypes.c_ubyte), ("OptionsData", c_void_p)]

    class _ICMP_ECHO_REPLY(Structure):
        _fields_ = [
            ("Address", c_ulong),
            ("Status", c_ulong),
            ("RoundTripTime", c_ulong),
            ("DataSize", ctypes.c_ushort),
            ("Reserved", ctypes.c_ushort),
            ("Data", c_void_p),
            ("Options", _IP_OPTION_INFORMATION),
        ]

_icmp_lock = threading.Lock()


def icmp_ping(host: str, timeout_ms: int = 1000) -> dict:
    """Single ICMP echo. Returns {ok, rtt_ms, ip, error}. Windows: IcmpSendEcho. Elsewhere: system ping."""
    try:
        ip = socket.gethostbyname(host)
    except OSError:
        return {"ok": False, "rtt_ms": None, "ip": None, "error": "DNS lookup failed"}
    if IS_WINDOWS:
        try:
            iphlp = ctypes.windll.iphlpapi
            iphlp.IcmpCreateFile.restype = HANDLE
            iphlp.IcmpSendEcho.argtypes = [HANDLE, c_ulong, c_void_p, ctypes.c_ushort, c_void_p, c_void_p, DWORD, DWORD]
            iphlp.IcmpCloseHandle.argtypes = [HANDLE]
            handle = iphlp.IcmpCreateFile()
            if not handle or handle == HANDLE(-1).value:
                raise OSError("IcmpCreateFile failed")
            try:
                addr = struct.unpack("<I", socket.inet_aton(ip))[0]
                data = b"NITROPANEL-PING-" * 2
                payload = ctypes.create_string_buffer(data, len(data))
                reply_size = sizeof(_ICMP_ECHO_REPLY) + len(data) + 8 + 32
                reply = ctypes.create_string_buffer(reply_size)
                n = iphlp.IcmpSendEcho(handle, addr, payload, len(data), None, reply, reply_size, timeout_ms)
                if n == 0:
                    return {"ok": False, "rtt_ms": None, "ip": ip, "error": "timeout"}
                r = _ICMP_ECHO_REPLY.from_buffer(reply)
                if r.Status != 0:
                    return {"ok": False, "rtt_ms": None, "ip": ip, "error": f"ICMP status {r.Status}"}
                # RoundTripTime is integer ms; <1ms replies are reported as 0
                return {"ok": True, "rtt_ms": float(r.RoundTripTime), "ip": ip, "error": None, "method": "icmp"}
            finally:
                iphlp.IcmpCloseHandle(handle)
        except Exception as exc:
            return {"ok": False, "rtt_ms": None, "ip": ip, "error": str(exc)}
    return _system_ping(ip, timeout_ms)


def _system_ping(ip: str, timeout_ms: int) -> dict:
    import re

    from .util import run

    secs = max(1, int(round(timeout_ms / 1000)))
    code, out, err = run(["ping", "-c", "1", "-W", str(secs), ip], timeout=secs + 2)
    if code == 127:
        return _tcp_ping(ip, timeout_ms)
    m = re.search(r"time[=<]([\d.]+)\s*ms", out)
    if code == 0 and m:
        return {"ok": True, "rtt_ms": float(m.group(1)), "ip": ip, "error": None, "method": "icmp"}
    reason = "timeout" if code in (1, 124) else (err.strip() or out.strip() or f"exit {code}")[:120]
    return {"ok": False, "rtt_ms": None, "ip": ip, "error": reason, "method": "icmp"}


def _tcp_ping(ip: str, timeout_ms: int) -> dict:
    """Fallback when no ICMP facility exists: time a TCP handshake to port 443 (labelled as such)."""
    import time as _t

    start = _t.perf_counter()
    try:
        with socket.create_connection((ip, 443), timeout=timeout_ms / 1000):
            pass
        return {"ok": True, "rtt_ms": (_t.perf_counter() - start) * 1000, "ip": ip, "error": None, "method": "tcp443"}
    except OSError as exc:
        return {"ok": False, "rtt_ms": None, "ip": ip, "error": f"TCP connect failed: {exc}"[:120], "method": "tcp443"}


# ---------------------------------------------------------------------------
# Mouse acceleration (Enhance pointer precision) - SystemParametersInfoW
# ---------------------------------------------------------------------------
SPI_GETMOUSE = 0x0003
SPI_SETMOUSE = 0x0004
SPIF_UPDATEINIFILE = 0x01
SPIF_SENDCHANGE = 0x02


def get_mouse_params() -> list[int] | None:
    if not IS_WINDOWS:
        return None
    arr = (ctypes.c_int * 3)()
    if ctypes.windll.user32.SystemParametersInfoW(SPI_GETMOUSE, 0, arr, 0):
        return list(arr)
    return None


def set_mouse_params(values: list[int]) -> bool:
    if not IS_WINDOWS:
        return False
    arr = (ctypes.c_int * 3)(*[int(v) for v in values[:3]])
    return bool(ctypes.windll.user32.SystemParametersInfoW(SPI_SETMOUSE, 0, arr, SPIF_UPDATEINIFILE | SPIF_SENDCHANGE))


# ---------------------------------------------------------------------------
# Memory status (commit charge) - GlobalMemoryStatusEx
# ---------------------------------------------------------------------------
def memory_status_ex() -> dict | None:
    if not IS_WINDOWS:
        return None

    class MEMORYSTATUSEX(Structure):
        _fields_ = [
            ("dwLength", c_ulong),
            ("dwMemoryLoad", c_ulong),
            ("ullTotalPhys", ctypes.c_ulonglong),
            ("ullAvailPhys", ctypes.c_ulonglong),
            ("ullTotalPageFile", ctypes.c_ulonglong),
            ("ullAvailPageFile", ctypes.c_ulonglong),
            ("ullTotalVirtual", ctypes.c_ulonglong),
            ("ullAvailVirtual", ctypes.c_ulonglong),
            ("ullAvailExtendedVirtual", ctypes.c_ulonglong),
        ]

    st = MEMORYSTATUSEX()
    st.dwLength = sizeof(st)
    if not ctypes.windll.kernel32.GlobalMemoryStatusEx(byref(st)):
        return None
    return {
        "commit_limit": st.ullTotalPageFile,
        "commit_used": st.ullTotalPageFile - st.ullAvailPageFile,
        "load_percent": st.dwMemoryLoad,
    }
