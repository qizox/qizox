"""DNS configuration per network adapter.

Changing DNS servers requires administrator rights in Windows. NITRO PANEL asks Windows for
elevation (UAC prompt) for that single command, then re-reads the configuration to verify.
The original configuration (automatic/DHCP or the previous static list) is backed up first.
"""
from __future__ import annotations

import ipaddress

from ..core import netdiag
from ..core.util import IS_WINDOWS, cache, powershell
from .backup import store
from .registry import reg_snapshot

PRESETS = [
    {"id": "auto", "name": "Automatic (DHCP / ISP)", "servers": [], "about": "Uses whatever your router/ISP hands out. Often fine; some ISP resolvers are slow or unreliable."},
    {"id": "cloudflare", "name": "Cloudflare", "servers": ["1.1.1.1", "1.0.0.1"], "about": "Fast global anycast network with a strong privacy policy (no selling of query data). No filtering."},
    {"id": "google", "name": "Google Public DNS", "servers": ["8.8.8.8", "8.8.4.4"], "about": "Very reliable anycast resolver. No filtering."},
    {"id": "quad9", "name": "Quad9", "servers": ["9.9.9.9", "149.112.112.112"], "about": "Non-profit resolver that blocks known malicious domains. Slightly slower in some regions."},
    {"id": "opendns", "name": "OpenDNS (Cisco)", "servers": ["208.67.222.222", "208.67.220.220"], "about": "Long-running resolver with optional filtering via an account."},
]

EXPLANATION = (
    "DNS turns names like fortnite.com into IP addresses. A faster resolver can make websites, launchers and "
    "matchmaking lookups start slightly quicker, but it does NOT change your in-game ping: once connected, game "
    "traffic goes straight to the server's IP address. Pick the resolver that benchmarks fastest and most reliably for you."
)


def _interfaces_key(guid: str) -> str:
    return rf"SYSTEM\CurrentControlSet\Services\Tcpip\Parameters\Interfaces\{guid}"


def adapter_dns_state(adapter: dict) -> dict:
    """{'mode': 'auto'|'static', 'servers': [...]} - static list read from the registry (no admin needed)."""
    servers = adapter.get("dns") or []
    mode = "auto"
    guid = adapter.get("guid")
    if IS_WINDOWS and guid:
        snap = reg_snapshot("HKLM", _interfaces_key(guid), "NameServer")
        if snap.get("exists") and str(snap.get("value") or "").strip():
            mode = "static"
    return {"mode": mode, "servers": servers}


def status() -> dict:
    adapters = [a for a in netdiag.adapters() if a["up"] and a["ipv4"] and not a["virtual"]]
    out = []
    for a in adapters:
        st = adapter_dns_state(a)
        match = next((p["id"] for p in PRESETS if p["servers"] and p["servers"][: len(st["servers"])] == st["servers"][:2]), None)
        out.append({"name": a["name"], "if_index": a.get("if_index"), "kind": a["kind"], **st, "preset": match if st["mode"] == "static" else "auto",
                    "modified": store.original(f"dns.{a.get('if_index')}") is not None})
    return {"supported": IS_WINDOWS, "adapters": out, "presets": PRESETS, "explanation": EXPLANATION}


def _validate(servers: list[str]) -> list[str]:
    clean = []
    for s in servers:
        ipaddress.IPv4Address(s.strip())  # raises ValueError on bad input
        clean.append(s.strip())
    return clean


def _run_elevated(command: str) -> tuple[bool, str]:
    """Run one PowerShell command elevated (shows UAC). Command is built only from validated values."""
    import base64

    encoded = base64.b64encode(command.encode("utf-16-le")).decode("ascii")  # avoids any quoting issues
    script = (
        "try { $p = Start-Process -FilePath powershell.exe -Verb RunAs -WindowStyle Hidden -Wait -PassThru "
        f"-ArgumentList '-NoProfile','-NonInteractive','-EncodedCommand','{encoded}'; exit $p.ExitCode }} "
        "catch { Write-Output 'UAC_CANCELLED'; exit 1223 }"
    )
    code, out, err = powershell(script, timeout=120)
    if "UAC_CANCELLED" in out or code == 1223:
        return False, "Administrator permission was declined - nothing was changed."
    return code == 0, (err or out).strip()


def apply(if_index: int, servers: list[str]) -> dict:
    if not IS_WINDOWS:
        return {"ok": False, "error": "DNS changes are only supported on Windows."}
    try:
        servers = _validate(servers)
        idx = int(if_index)
    except (ValueError, TypeError) as exc:
        return {"ok": False, "error": f"Invalid input: {exc}"}
    cache.invalidate("adapters")
    adapter = next((a for a in netdiag.adapters() if a.get("if_index") == idx), None)
    if not adapter:
        return {"ok": False, "error": "Adapter not found."}
    before = adapter_dns_state(adapter)
    key = f"dns.{idx}"
    store.remember(key, f"DNS servers ({adapter['name']})", before, "Automatic" if before["mode"] == "auto" else ", ".join(before["servers"]))
    if servers:
        addrs = ",".join(f"'{s}'" for s in servers)  # validated IPv4 literals only
        cmd = f"$ErrorActionPreference='Stop'; Set-DnsClientServerAddress -InterfaceIndex {idx} -ServerAddresses {addrs}; Clear-DnsClientCache"
    else:
        cmd = f"$ErrorActionPreference='Stop'; Set-DnsClientServerAddress -InterfaceIndex {idx} -ResetServerAddresses; Clear-DnsClientCache"
    ok, msg = _run_elevated(cmd)
    cache.invalidate("adapters")
    adapter = next((a for a in netdiag.adapters() if a.get("if_index") == idx), adapter)
    after = adapter_dns_state(adapter)
    verified = (after["servers"][: len(servers)] == servers) if servers else after["mode"] == "auto"
    label_to = "Automatic" if not servers else ", ".join(servers)
    if not ok or not verified:
        if store.original(key) and before == after:
            store.forget(key)
        store.log(key, f"DNS servers ({adapter['name']})", ", ".join(before["servers"]) or "Automatic", label_to, "failed", msg or "verification failed")
        return {"ok": False, "error": msg or "DNS did not change (verification failed).", "before": before, "after": after}
    store.log(key, f"DNS servers ({adapter['name']})", "Automatic" if before["mode"] == "auto" else ", ".join(before["servers"]), label_to, "applied", "verified")
    return {"ok": True, "before": before, "after": after}


def restore(if_index: int) -> dict:
    key = f"dns.{int(if_index)}"
    orig = store.original(key)
    if not orig:
        return {"ok": False, "error": "No saved original for this adapter."}
    snap = orig["value"]
    res = apply(int(if_index), snap["servers"] if snap["mode"] == "static" else [])
    if res.get("ok"):
        store.forget(key)
        store.log(key, orig["label"], None, orig.get("display"), "restored", "", action="restore")
    return res
