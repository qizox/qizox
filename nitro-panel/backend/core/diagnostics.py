"""Readable diagnostic reports (plain text) built from real measurements."""
from __future__ import annotations

import datetime as dt
import os
import socket
import time

import psutil

from . import netdiag, sysinfo, winapi
from .gpu import monitor as gpu_monitor
from .processes import table as proc_table
from .util import APP_NAME, APP_VERSION, IS_WINDOWS, human_bytes as hb, is_admin, os_label, powershell_json, sub_dir

NA = "Unavailable"


def _line(label: str, value) -> str:
    return f"  {label:<30} {NA if value is None or value == '' else value}"


def _hdr(title: str) -> str:
    return f"\n{title.upper()}\n{'=' * len(title)}"


def memory_report() -> dict:
    vm = psutil.virtual_memory()
    sw = psutil.swap_memory()
    ex = winapi.memory_status_ex()
    procs = proc_table.list()["processes"]
    top = sorted([p for p in procs if p.get("mem")], key=lambda p: p["mem"], reverse=True)[:15]
    groups: dict[str, list] = {}
    for p in procs:
        if p.get("mem"):
            g = groups.setdefault(p["name"], [0, 0])
            g[0] += p["mem"]
            g[1] += 1
    top_groups = sorted(groups.items(), key=lambda kv: kv[1][0], reverse=True)[:10]
    lines = [_hdr("Memory analysis"),
             _line("Installed (usable)", hb(vm.total)),
             _line("In use", f"{hb(vm.total - vm.available)} ({vm.percent}%)"),
             _line("Available", hb(vm.available)),
             _line("Page file / swap", f"{hb(sw.used)} of {hb(sw.total)}")]
    if ex:
        lines.append(_line("Committed", f"{hb(ex['commit_used'])} of {hb(ex['commit_limit'])}"))
    ram = sysinfo.ram_summary() if IS_WINDOWS else {}
    if ram.get("count"):
        lines.append(_line("Modules", f"{ram['count']} x ({ram.get('type') or 'type ?'}) in {ram.get('slots') or '?'} slots"))
        lines.append(_line("Speed (rated / configured)", f"{ram.get('speed_mhz') or '?'} / {ram.get('configured_mhz') or '?'} MT/s"))
    lines.append("\n  Top processes by memory (working set):")
    for p in top:
        lines.append(f"    {hb(p['mem']):>10}  {p['name']} (PID {p['pid']})")
    lines.append("\n  Top applications by memory (all processes with the same name combined):")
    for name, (mem, n) in top_groups:
        lines.append(f"    {hb(mem):>10}  {name}  [{n} process{'es' if n > 1 else ''}]")
    obs = []
    if vm.percent >= 85:
        obs.append("Memory usage is high (>=85%). Close unused applications - especially browsers - before gaming.")
    if vm.total < 12 * 1024 **3:
        obs.append("Less than 12 GB RAM: modern games may stutter when background apps are open.")
    if sw.total and sw.percent > 50:
        obs.append("The page file is heavily used, meaning RAM has been under pressure.")
    if not obs:
        obs.append("No memory problems detected.")
    lines.append("\n  Observations:")
    lines += [f"    - {o}" for o in obs]
    return {"id": "memory", "title": "Memory usage analysis", "text": "\n".join(lines)}


def disk_report() -> dict:
    media = sysinfo.disk_media_map() if IS_WINDOWS else {}
    lines = [_hdr("Disk space analysis")]
    obs = []
    for p in psutil.disk_partitions(all=False):
        if "cdrom" in p.opts or not p.fstype:
            continue
        try:
            u = psutil.disk_usage(p.mountpoint)
        except OSError:
            continue
        m = media.get(p.device[:1].upper(), {}) if IS_WINDOWS else {}
        lines.append(f"\n  {p.mountpoint} ({p.fstype})  {m.get('media') or ''} {m.get('bus') or ''} {m.get('model') or ''}".rstrip())
        lines.append(_line("Capacity", hb(u.total)))
        lines.append(_line("Used", f"{hb(u.used)} ({u.percent}%)"))
        lines.append(_line("Free", hb(u.free)))
        if m.get("health"):
            lines.append(_line("Health (Windows)", m["health"]))
        free_pct = 100 - u.percent
        if free_pct < 10:
            obs.append(f"{p.mountpoint} has less than 10% free space ({hb(u.free)}).")
        if IS_WINDOWS and p.mountpoint.upper().startswith("C") and u.free < 20 * 1024 ** 3:
            obs.append("The system drive has under 20 GB free - Windows updates, shader caches and the page file need room.")
        if m.get("health") and m["health"] not in ("Healthy", "0"):
            obs.append(f"Windows reports disk health '{m['health']}' for {p.mountpoint}. Back up your data.")
    # Size of common temp locations (read-only, time-limited)
    temp_dirs = []
    if IS_WINDOWS:
        temp_dirs = [os.environ.get("TEMP"), os.path.join(os.environ.get("LOCALAPPDATA", ""), "NVIDIA", "DXCache"),
                     os.path.join(os.environ.get("LOCALAPPDATA", ""), "D3DSCache")]
    else:
        temp_dirs = ["/tmp"]
    lines.append("\n  Temporary / cache folders (size only - nothing is deleted):")
    for d in [x for x in temp_dirs if x and os.path.isdir(x)]:
        size, complete = _dir_size(d, 4.0)
        lines.append(f"    {hb(size):>10}{'+' if not complete else ' '} {d}")
    lines.append("    (+ = scan stopped after 4 s; actual size is larger)")
    lines.append("\n  Observations:")
    lines += [f"    - {o}" for o in (obs or ["No disk-space problems detected."])]
    lines.append("    - Use Windows Settings > System > Storage > Cleanup recommendations to remove files safely.")
    return {"id": "disk", "title": "Disk-space analysis", "text": "\n".join(lines)}


def _dir_size(path: str, limit_s: float) -> tuple[int, bool]:
    total = 0
    start = time.time()
    stack = [path]
    while stack:
        if time.time() - start > limit_s:
            return total, False
        d = stack.pop()
        try:
            with os.scandir(d) as it:
                for e in it:
                    try:
                        if e.is_symlink():
                            continue
                        if e.is_dir(follow_symlinks=False):
                            stack.append(e.path)
                        else:
                            total += e.stat(follow_symlinks=False).st_size
                    except OSError:
                        pass
        except OSError:
            pass
    return total, True


def network_report() -> dict:
    adapters = netdiag.adapters()
    gw = netdiag.default_gateway()
    wifi = netdiag.wifi_info()
    lines = [_hdr("Network diagnostics")]
    for a in adapters:
        if not a["up"] or a["virtual"]:
            continue
        lines.append(f"\n  {a['name']} ({a['kind']}){' - ' + a['description'] if a.get('description') else ''}")
        lines.append(_line("Link speed", a.get("link_speed") or (f"{a['speed_mbps']} Mbps" if a.get("speed_mbps") else None)))
        lines.append(_line("IPv4", ", ".join(a["ipv4"]) or None))
        lines.append(_line("IPv6", ", ".join(a["ipv6"][:2]) or None))
        lines.append(_line("DNS servers", ", ".join(a["dns"]) or None))
        lines.append(_line("MTU", a.get("mtu")))
    if wifi:
        lines.append("\n  Wi-Fi")
        for k, label in (("ssid", "Network"), ("signal_pct", "Signal %"), ("radio", "Radio"), ("band", "Band"), ("channel", "Channel"), ("rx_mbps", "Receive rate (Mbps)"), ("tx_mbps", "Transmit rate (Mbps)")):
            lines.append(_line(label, wifi.get(k)))
    lines.append("\n  Latency tests (20 ICMP echoes each)")
    gw_stats = None
    if gw:
        gw_stats = netdiag.ping_test(gw["ip"], count=20, interval=0.1)
        lines.append(_fmt_ping(f"Router {gw['ip']}", gw_stats))
    else:
        lines.append("    Default gateway not found.")
    inet = None
    for t in netdiag.PUBLIC_TARGETS[:2]:
        st = netdiag.ping_test(t["host"], count=20, interval=0.1)
        inet = inet or st
        lines.append(_fmt_ping(f"{t['label']} {t['host']}", st))
    r = netdiag.system_resolver_time("www.epicgames.com")
    lines.append(_line("\n  DNS lookup (system resolver)", f"{r} ms" if r is not None else "failed"))
    lines.append("\n  Findings:")
    for f in netdiag.analyze(gw_stats, inet, wifi, adapters):
        lines.append(f"    [{f['level'].upper()}] {f['title']}: {f['detail']}")
    return {"id": "network", "title": "Network diagnostics", "text": "\n".join(lines)}


def _fmt_ping(label: str, st: dict) -> str:
    if not st.get("received"):
        return f"    {label:<40} no replies ({st.get('last_error') or 'timeout'})"
    return (f"    {label:<40} avg {st['avg_ms']} ms | min {st['min_ms']} | max {st['max_ms']} | jitter {st['jitter_ms']} ms | "
            f"loss {st['loss_pct']}%{' (TCP connect timing)' if st.get('method') == 'tcp443' else ''}")


def hardware_report() -> dict:
    hw = sysinfo.hardware()
    lines = [_hdr("Hardware information")]
    cpu = (hw.get("cpu") or [{}])[0]
    lines.append("\n  Processor")
    lines.append(_line("Model", sysinfo.cpu_model()))
    lines.append(_line("Cores / threads", f"{psutil.cpu_count(logical=False)} / {psutil.cpu_count()}"))
    lines.append(_line("Base clock", f"{cpu.get('MaxClockSpeed')} MHz" if cpu.get("MaxClockSpeed") else (f"{sysinfo.cpu_base_mhz():.0f} MHz" if sysinfo.cpu_base_mhz() else None)))
    if cpu.get("L3CacheSize"):
        lines.append(_line("L2 / L3 cache", f"{cpu.get('L2CacheSize')} KB / {cpu.get('L3CacheSize')} KB"))
    lines.append(_line("Socket", cpu.get("SocketDesignation")))
    lines.append("\n  Memory")
    lines.append(_line("Total", hb(psutil.virtual_memory().total)))
    for m in hw.get("ram", []):
        lines.append(f"    {m.get('DeviceLocator') or m.get('BankLabel') or 'Slot'}: {hb(m.get('Capacity'))} {m.get('TypeName') or ''} "
                     f"{m.get('ConfiguredClockSpeed') or m.get('Speed') or '?'} MT/s  {(m.get('Manufacturer') or '').strip()} {(m.get('PartNumber') or '').strip()}")
    lines.append("\n  Graphics")
    for g in gpu_monitor.read():
        lines.append(f"    {g.get('name')} ({g.get('vendor')})")
        lines.append(_line("  VRAM", hb(g.get("vram_total")) if g.get("vram_total") else None))
        lines.append(_line("  Driver", g.get("driver_version")))
        lines.append(_line("  Temperature", f"{g['temp_c']:.0f} °C" if g.get("temp_c") is not None else None))
        if g.get("pcie_gen"):
            lines.append(_line("  PCIe link (current/max)", f"Gen{g.get('pcie_gen')} x{g.get('pcie_width')} / Gen{g.get('pcie_gen_max')} x{g.get('pcie_width_max')}"))
        if g.get("power_limit_w"):
            lines.append(_line("  Power limit", f"{g['power_limit_w']:.0f} W"))
        lines.append(_line("  Telemetry source", g.get("source")))
    lines.append("\n  Displays")
    for d in winapi.displays():
        lines.append(f"    {d.get('monitor')}{' (primary)' if d.get('primary') else ''}: {d.get('width')}x{d.get('height')} @ {d.get('refresh_hz')} Hz (max {d.get('max_refresh_hz')} Hz)")
    lines.append("\n  Storage devices")
    for d in hw.get("disks", []):
        lines.append(f"    {d.get('FriendlyName')}: {hb(d.get('Size'))} {d.get('MediaType')} via {d.get('BusType')} - health {d.get('HealthStatus')}")
    if not hw.get("disks"):
        lines.append("    " + NA)
    b = hw.get("board") or {}
    bios = hw.get("bios") or {}
    s = hw.get("system") or {}
    lines.append("\n  System")
    lines.append(_line("Manufacturer / model", f"{s.get('Manufacturer') or ''} {s.get('Model') or ''}".strip() or None))
    lines.append(_line("Motherboard", f"{b.get('Manufacturer') or ''} {b.get('Product') or ''}".strip() or None))
    lines.append(_line("BIOS", f"{bios.get('Manufacturer') or ''} {bios.get('SMBIOSBIOSVersion') or ''} ({bios.get('ReleaseDate') or '?'})" if bios else None))
    return {"id": "hardware", "title": "Hardware information report", "text": "\n".join(lines)}


def windows_report() -> dict:
    from ..tuners import windows as wt

    hw = sysinfo.hardware()
    os_ = hw.get("os") or {}
    lines = [_hdr("Windows system information")]
    lines.append(_line("Operating system", os_label()))
    lines.append(_line("Architecture", os_.get("OSArchitecture")))
    lines.append(_line("Installed", os_.get("InstallDate")))
    boot = dt.datetime.fromtimestamp(psutil.boot_time())
    up = time.time() - psutil.boot_time()
    lines.append(_line("Last boot", boot.strftime("%Y-%m-%d %H:%M")))
    lines.append(_line("Uptime", f"{int(up // 86400)}d {int(up % 86400 // 3600)}h {int(up % 3600 // 60)}m"))
    lines.append(_line("Computer name", socket.gethostname()))
    lines.append(_line("Running as administrator", "Yes" if is_admin() else "No"))
    lines.append(_line("Power plan", wt.active_power_plan_name()))
    for tid in ("win.game_mode", "win.background_recording", "win.mouse_precision", "win.windowed_optimizations"):
        st = wt.TWEAKS[tid].state()
        lines.append(_line(st["name"][:30], st["display"] if st["supported"] else f"n/a ({st['reason']})"))
    lines.append(_line("HW-accelerated GPU scheduling", sysinfo.hags_state().get("label")))
    if IS_WINDOWS:
        mp = powershell_json("try { Get-MpComputerStatus | Select-Object AntivirusEnabled,RealTimeProtectionEnabled | ConvertTo-Json -Compress } catch {}", timeout=20)
        if mp:
            lines.append(_line("Microsoft Defender antivirus", "On" if mp.get("AntivirusEnabled") else "Off / third-party"))
            lines.append(_line("Real-time protection", "On" if mp.get("RealTimeProtectionEnabled") else "Off"))
    lines.append(_line("Processes running", len(psutil.pids())))
    lines.append("\n  NITRO PANEL never disables security features or Windows services.")
    return {"id": "windows", "title": "Windows system information", "text": "\n".join(lines)}


SECTIONS = {
    "memory": memory_report,
    "disk": disk_report,
    "network": network_report,
    "hardware": hardware_report,
    "windows": windows_report,
}


def header() -> str:
    return (f"{APP_NAME} diagnostic report\nVersion {APP_VERSION}\nGenerated {dt.datetime.now().strftime('%Y-%m-%d %H:%M:%S')}\n"
            f"Computer: {os_label()}\nAll values were measured on this PC. 'Unavailable' means the reading is not exposed by Windows/drivers.\n")


def save_report(text: str) -> str:
    name = f"NitroPanel-Report-{dt.datetime.now().strftime('%Y%m%d-%H%M%S')}.txt"
    p = sub_dir("reports") / name
    p.write_text(text, encoding="utf-8")
    return str(p)
