"""Network diagnostics: latency / jitter / packet loss, gateway, adapters, Wi-Fi, DNS timing,
traceroute and an optional user-started throughput test.

Nothing here alters the network. Latency is measured, never "reduced".
"""
from __future__ import annotations

import random
import re
import socket
import statistics
import struct
import threading
import time
import urllib.request
from collections import deque

import psutil

from .sensors import is_virtual_nic
from .util import IS_WINDOWS, as_list, cache, log, powershell_json, run
from .winapi import icmp_ping

PUBLIC_TARGETS = [
    {"host": "1.1.1.1", "label": "Cloudflare DNS (anycast)"},
    {"host": "8.8.8.8", "label": "Google DNS (anycast)"},
    {"host": "9.9.9.9", "label": "Quad9 DNS (anycast)"},
]


def stats_from_samples(samples: list[float | None]) -> dict:
    """samples: RTT in ms or None for lost packets."""
    sent = len(samples)
    ok = [s for s in samples if s is not None]
    lost = sent - len(ok)
    res = {
        "sent": sent,
        "received": len(ok),
        "loss_pct": round(100.0 * lost / sent, 1) if sent else None,
        "min_ms": round(min(ok), 1) if ok else None,
        "max_ms": round(max(ok), 1) if ok else None,
        "avg_ms": round(sum(ok) / len(ok), 1) if ok else None,
        "median_ms": round(statistics.median(ok), 1) if ok else None,
        "jitter_ms": None,
        "p95_ms": None,
    }
    if len(ok) >= 2:
        diffs = [abs(ok[i] - ok[i - 1]) for i in range(1, len(ok))]
        res["jitter_ms"] = round(sum(diffs) / len(diffs), 1)  # RFC 3550-style mean deviation between consecutive packets
    if len(ok) >= 5:
        srt = sorted(ok)
        res["p95_ms"] = round(srt[min(len(srt) - 1, int(0.95 * len(srt)))], 1)
    return res


class LatencyMonitor:
    """Continuous lightweight ping (1 small ICMP echo every 2 s) for the dashboard."""

    def __init__(self, host: str = "1.1.1.1", interval: float = 2.0, window: int = 60):
        self.host = host
        self.interval = interval
        self.samples: deque = deque(maxlen=window)
        self.method = None
        self.last_error = None
        self.enabled = True
        self._lock = threading.Lock()
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._loop, name="latency", daemon=True)

    def start(self):
        if not self._thread.is_alive():
            self._thread.start()

    def stop(self):
        self._stop.set()

    def set_target(self, host: str):
        with self._lock:
            self.host = host.strip() or "1.1.1.1"
            self.samples.clear()

    def _loop(self):
        while not self._stop.is_set():
            if self.enabled:
                host = self.host
                r = icmp_ping(host, 1000)
                with self._lock:
                    if host == self.host:
                        self.samples.append((time.time(), r["rtt_ms"] if r["ok"] else None))
                        self.method = r.get("method")
                        self.last_error = r.get("error")
            self._stop.wait(self.interval)

    def snapshot(self) -> dict:
        with self._lock:
            vals = [v for _, v in self.samples]
            series = [[t, v] for t, v in self.samples]
            host, method, err = self.host, self.method, self.last_error
        st = stats_from_samples(vals)
        st.update(host=host, method=method, last_error=err, last_ms=vals[-1] if vals else None, series=series, enabled=self.enabled)
        return st


latency = LatencyMonitor()


def ping_test(host: str, count: int = 20, interval: float = 0.25, timeout_ms: int = 1000) -> dict:
    count = max(1, min(200, int(count)))
    samples = []
    method = None
    ip = None
    err = None
    for i in range(count):
        r = icmp_ping(host, timeout_ms)
        samples.append(r["rtt_ms"] if r["ok"] else None)
        method = r.get("method") or method
        ip = r.get("ip") or ip
        if not r["ok"]:
            err = r.get("error")
            if err == "DNS lookup failed":
                break
        if i < count - 1:
            time.sleep(interval)
    res = stats_from_samples(samples)
    res.update(host=host, ip=ip, method=method, samples=samples, last_error=err)
    return res


# ---------------------------------------------------------------------------
# Gateway / adapters / Wi-Fi
# ---------------------------------------------------------------------------
def default_gateway() -> dict | None:
    def _get():
        if IS_WINDOWS:
            d = powershell_json(
                "Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue | Sort-Object RouteMetric,InterfaceMetric | Select-Object -First 1 NextHop,InterfaceAlias,InterfaceIndex | ConvertTo-Json -Compress",
                timeout=15,
            )
            if d and d.get("NextHop") and d["NextHop"] != "0.0.0.0":
                return {"ip": d["NextHop"], "interface": d.get("InterfaceAlias"), "if_index": d.get("InterfaceIndex")}
            code, out, _ = run(["route", "print", "-4", "0.0.0.0"], timeout=10)
            m = re.search(r"^\s*0\.0\.0\.0\s+0\.0\.0\.0\s+(\d+\.\d+\.\d+\.\d+)", out, re.M)
            return {"ip": m.group(1), "interface": None, "if_index": None} if m else None
        try:
            with open("/proc/net/route", encoding="utf-8") as f:
                for line in f.readlines()[1:]:
                    p = line.split()
                    if p[1] == "00000000" and int(p[3], 16) & 2:
                        ip = socket.inet_ntoa(struct.pack("<L", int(p[2], 16)))
                        return {"ip": ip, "interface": p[0], "if_index": None}
        except OSError:
            pass
        return None

    return cache.get("gateway", 60, _get)


def adapters() -> list[dict]:
    def _get():
        addrs = psutil.net_if_addrs()
        stats = psutil.net_if_stats()
        info = {}
        if IS_WINDOWS:
            for a in as_list(powershell_json(
                "Get-NetAdapter | Select-Object Name,InterfaceDescription,@{n='Status';e={\"$($_.Status)\"}},LinkSpeed,MacAddress,InterfaceIndex,"
                "@{n='PhysicalMediaType';e={\"$($_.PhysicalMediaType)\"}},@{n='Guid';e={\"$($_.InterfaceGuid)\"}},Virtual,HardwareInterface | ConvertTo-Json -Compress",
                timeout=20,
            )):
                info[a.get("Name")] = a
            dns = {}
            for d in as_list(powershell_json(
                "Get-DnsClientServerAddress -AddressFamily IPv4 | Select-Object InterfaceAlias,InterfaceIndex,ServerAddresses | ConvertTo-Json -Compress",
                timeout=15,
            )):
                dns[d.get("InterfaceAlias")] = as_list(d.get("ServerAddresses"))
        else:
            dns = {}
        out = []
        for name, st in stats.items():
            ipv4 = [a.address for a in addrs.get(name, []) if a.family == socket.AF_INET]
            ipv6 = [a.address for a in addrs.get(name, []) if a.family == socket.AF_INET6 and not a.address.startswith("fe80")]
            meta = info.get(name, {})
            media = meta.get("PhysicalMediaType") or ""
            kind = "Wi-Fi" if ("802.11" in media or "wi-fi" in name.lower() or "wlan" in name.lower() or name.lower().startswith("wl")) else (
                "Ethernet" if ("802.3" in media or "ethernet" in name.lower() or name.lower().startswith(("eth", "en"))) else "Other")
            virtual = bool(meta.get("Virtual")) or (meta.get("HardwareInterface") is False) or is_virtual_nic(name)
            out.append({
                "name": name,
                "description": meta.get("InterfaceDescription"),
                "up": st.isup,
                "speed_mbps": st.speed or None,
                "link_speed": meta.get("LinkSpeed"),
                "mtu": st.mtu,
                "kind": kind,
                "virtual": virtual,
                "mac": meta.get("MacAddress"),
                "ipv4": ipv4,
                "ipv6": ipv6,
                "dns": dns.get(name, []),
                "if_index": meta.get("InterfaceIndex"),
                "guid": meta.get("Guid"),
            })
        out.sort(key=lambda a: (a["virtual"], not a["up"], not a["ipv4"]))
        return out

    return cache.get("adapters", 20, _get)


def wifi_info() -> dict | None:
    if not IS_WINDOWS:
        return None
    code, out, _ = run(["netsh", "wlan", "show", "interfaces"], timeout=8)
    if code != 0 or not out.strip():
        return None
    info = {}
    for line in out.splitlines():
        if ":" not in line:
            continue
        k, v = line.split(":", 1)
        k, v = k.strip().lower(), v.strip()
        if k == "ssid":
            info["ssid"] = v
        elif k == "signal" or v.endswith("%"):
            m = re.match(r"(\d+)\s*%", v)
            if m:
                info["signal_pct"] = int(m.group(1))
        elif k.startswith("radio type"):
            info["radio"] = v
        elif k == "channel":
            info["channel"] = v
        elif k.startswith("receive rate"):
            info["rx_mbps"] = _num(v)
        elif k.startswith("transmit rate"):
            info["tx_mbps"] = _num(v)
        elif k == "state":
            info["state"] = v
        elif k == "band":
            info["band"] = v
        elif k == "rssi":
            info["rssi"] = v
    return info if info.get("ssid") or info.get("signal_pct") is not None else None


def _num(v: str):
    m = re.search(r"[\d.]+", v)
    return float(m.group(0)) if m else None


# ---------------------------------------------------------------------------
# DNS timing
# ---------------------------------------------------------------------------
def _dns_query_packet(name: str) -> tuple[int, bytes]:
    qid = random.randint(0, 0xFFFF)
    header = struct.pack(">HHHHHH", qid, 0x0100, 1, 0, 0, 0)  # recursion desired
    q = b"".join(bytes([len(p)]) + p.encode("ascii") for p in name.strip(".").split(".")) + b"\x00"
    return qid, header + q + struct.pack(">HH", 1, 1)  # A record, IN


def dns_query_time(server: str, name: str, timeout: float = 1.5) -> float | None:
    """Send one raw DNS query over UDP to `server` and time the response (ms)."""
    qid, pkt = _dns_query_packet(name)
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(timeout)
    try:
        start = time.perf_counter()
        s.sendto(pkt, (server, 53))
        while True:
            data, _ = s.recvfrom(2048)
            if len(data) >= 2 and struct.unpack(">H", data[:2])[0] == qid:
                return (time.perf_counter() - start) * 1000
    except OSError:
        return None
    finally:
        s.close()


DNS_TEST_NAMES = ["epicgames.com", "fortnite.com", "microsoft.com", "cloudflare.com", "wikipedia.org"]


def dns_benchmark(servers: list[dict]) -> list[dict]:
    """servers: [{ip, label}]. Uncached + cached timings (median of attempts)."""
    results = []
    for srv in servers:
        times = []
        for name in DNS_TEST_NAMES:
            t = dns_query_time(srv["ip"], name)
            times.append(t)
        ok = [t for t in times if t is not None]
        cached = [dns_query_time(srv["ip"], DNS_TEST_NAMES[0]) for _ in range(3)]
        cached_ok = [t for t in cached if t is not None]
        results.append({
            **srv,
            "median_ms": round(statistics.median(ok), 1) if ok else None,
            "cached_ms": round(statistics.median(cached_ok), 1) if cached_ok else None,
            "failures": len(times) - len(ok),
            "queries": len(times),
        })
    return results


def system_resolver_time(name: str = "www.epicgames.com") -> float | None:
    start = time.perf_counter()
    try:
        socket.getaddrinfo(name, 443)
        return round((time.perf_counter() - start) * 1000, 1)
    except OSError:
        return None


# ---------------------------------------------------------------------------
# Traceroute
# ---------------------------------------------------------------------------
def traceroute(host: str, max_hops: int = 20) -> dict:
    if IS_WINDOWS:
        code, out, err = run(["tracert", "-d", "-h", str(max_hops), "-w", "800", host], timeout=max_hops * 3 * 1 + 20)
    else:
        code, out, err = run(["traceroute", "-n", "-m", str(max_hops), "-w", "1", host], timeout=max_hops * 3 + 20)
    hops = parse_traceroute(out)
    return {"host": host, "hops": hops, "raw": out.strip() or err.strip(), "ok": bool(hops)}


def parse_traceroute(text: str) -> list[dict]:
    hops = []
    for line in text.splitlines():
        m = re.match(r"^\s*(\d+)\s+(.*)$", line)
        if not m:
            continue
        rest = m.group(2)
        times = [float(x) for x in re.findall(r"<?(\d+(?:\.\d+)?)\s*ms", rest)]
        ipm = re.findall(r"(\d+\.\d+\.\d+\.\d+)", rest)
        hops.append({
            "hop": int(m.group(1)),
            "ip": ipm[-1] if ipm else None,
            "times_ms": times,
            "avg_ms": round(sum(times) / len(times), 1) if times else None,
            "timeouts": rest.count("*"),
        })
    return hops


# ---------------------------------------------------------------------------
# Throughput test (user-initiated only; contacts speed.cloudflare.com)
# ---------------------------------------------------------------------------
class SpeedTest:
    def __init__(self):
        self.lock = threading.Lock()
        self.state = {"running": False}

    def start(self, download_mb: int = 25, upload_mb: int = 10) -> dict:
        with self.lock:
            if self.state.get("running"):
                return self.state
            self.state = {"running": True, "phase": "idle-latency", "started": time.time()}
        threading.Thread(target=self._run, args=(download_mb, upload_mb), daemon=True).start()
        return self.state

    def _set(self, **kw):
        with self.lock:
            self.state.update(kw)

    def _loaded_pinger(self, stop: threading.Event, out: list):
        while not stop.is_set():
            r = icmp_ping("1.1.1.1", 1000)
            out.append(r["rtt_ms"] if r["ok"] else None)
            stop.wait(0.3)

    def _run(self, dl_mb: int, ul_mb: int):
        try:
            idle = ping_test("1.1.1.1", count=10, interval=0.2)
            self._set(idle=idle, phase="download")
            # Download with concurrent latency sampling (bufferbloat indicator)
            stop = threading.Event()
            loaded: list = []
            t = threading.Thread(target=self._loaded_pinger, args=(stop, loaded), daemon=True)
            t.start()
            nbytes = int(dl_mb * 1e6)
            req = urllib.request.Request(f"https://speed.cloudflare.com/__down?bytes={nbytes}", headers={"User-Agent": "NitroPanel-speedtest"})
            start = time.perf_counter()
            got = 0
            with urllib.request.urlopen(req, timeout=30) as r:
                while True:
                    chunk = r.read(256 * 1024)
                    if not chunk:
                        break
                    got += len(chunk)
                    el = time.perf_counter() - start
                    if el > 0:
                        self._set(download_mbps_live=round(got * 8 / el / 1e6, 1), download_progress=got / nbytes)
                    if el > 25:
                        break
            dl_time = time.perf_counter() - start
            stop.set()
            t.join(timeout=2)
            download = round(got * 8 / dl_time / 1e6, 1) if dl_time > 0 else None
            self._set(download_mbps=download, loaded_download=stats_from_samples(loaded), phase="upload")
            # Upload
            data = b"0" * int(ul_mb * 1e6)
            req = urllib.request.Request("https://speed.cloudflare.com/__up", data=data, method="POST",
                                         headers={"User-Agent": "NitroPanel-speedtest", "Content-Type": "application/octet-stream"})
            stop = threading.Event()
            loaded_up: list = []
            t = threading.Thread(target=self._loaded_pinger, args=(stop, loaded_up), daemon=True)
            t.start()
            start = time.perf_counter()
            with urllib.request.urlopen(req, timeout=60) as r:
                r.read()
            ul_time = time.perf_counter() - start
            stop.set()
            t.join(timeout=2)
            upload = round(len(data) * 8 / ul_time / 1e6, 1) if ul_time > 0 else None
            idle_avg = idle.get("avg_ms")
            ld = stats_from_samples(loaded).get("avg_ms")
            lu = stats_from_samples(loaded_up).get("avg_ms")
            grade = None
            worst = max([x for x in (ld, lu) if x is not None], default=None)
            if idle_avg is not None and worst is not None:
                inc = worst - idle_avg
                grade = "A" if inc < 5 else "B" if inc < 30 else "C" if inc < 60 else "D" if inc < 200 else "F"
                self._set(bufferbloat_ms=round(inc, 1))
            self._set(upload_mbps=upload, loaded_upload=stats_from_samples(loaded_up), bufferbloat_grade=grade,
                      phase="done", running=False, finished=time.time())
        except Exception as exc:
            self._set(running=False, phase="error", error=f"{type(exc).__name__}: {exc}"[:300])

    def snapshot(self) -> dict:
        with self.lock:
            return dict(self.state)


speedtest = SpeedTest()


# ---------------------------------------------------------------------------
# Analysis
# ---------------------------------------------------------------------------
def analyze(gateway_stats: dict | None, internet_stats: dict | None, wifi: dict | None, adapters_list: list[dict]) -> list[dict]:
    """Turn measurements into findings. Each finding: {level: ok|info|warn|bad, title, detail}."""
    f = []
    active = [a for a in adapters_list if a["up"] and a["ipv4"] and not a["virtual"]]
    kinds = {a["kind"] for a in active}
    if "Wi-Fi" in kinds and "Ethernet" not in kinds:
        f.append({"level": "warn", "title": "Connected over Wi-Fi",
                  "detail": "Wi-Fi adds latency spikes and packet loss from interference. A wired Ethernet connection is the single most reliable way to get stable ping."})
    elif "Ethernet" in kinds:
        f.append({"level": "ok", "title": "Wired Ethernet connection", "detail": "Ethernet is the best connection type for consistent latency."})
    if wifi and wifi.get("signal_pct") is not None:
        s = wifi["signal_pct"]
        if s < 60:
            f.append({"level": "bad", "title": f"Weak Wi-Fi signal ({s}%)", "detail": "Move closer to the router, remove obstructions, or use the 5 GHz/6 GHz band. Weak signal causes retransmissions (jitter and loss)."})
        elif s < 80:
            f.append({"level": "warn", "title": f"Moderate Wi-Fi signal ({s}%)", "detail": "Signal is usable but not ideal for competitive gaming."})
    if gateway_stats and gateway_stats.get("received"):
        g = gateway_stats
        if (g.get("avg_ms") or 0) > 10 or (g.get("jitter_ms") or 0) > 5:
            f.append({"level": "bad", "title": "High latency to your router",
                      "detail": f"Router round-trip is {g.get('avg_ms')} ms avg / {g.get('jitter_ms')} ms jitter. Healthy wired LANs are under 2 ms. The bottleneck is inside your home network (Wi-Fi, powerline adapter, overloaded router)."})
        else:
            f.append({"level": "ok", "title": "Local network is healthy", "detail": f"Router latency {g.get('avg_ms')} ms."})
        if (g.get("loss_pct") or 0) > 0:
            f.append({"level": "bad", "title": f"Packet loss to router ({g['loss_pct']}%)", "detail": "Loss inside your own network - check cables, Wi-Fi signal and router load."})
    elif gateway_stats:
        f.append({"level": "info", "title": "Router did not answer pings", "detail": "Some routers block ICMP. This is not necessarily a problem."})
    if internet_stats and internet_stats.get("received"):
        i = internet_stats
        loss = i.get("loss_pct") or 0
        if loss >= 2:
            f.append({"level": "bad", "title": f"Packet loss to the internet ({loss}%)", "detail": "Loss beyond your router usually points to your ISP or line quality. Contact your ISP with a diagnostics report if it persists."})
        elif loss > 0:
            f.append({"level": "warn", "title": f"Minor packet loss ({loss}%)", "detail": "Occasional loss can cause rubber-banding. Re-test to see if it persists."})
        if (i.get("jitter_ms") or 0) > 10:
            f.append({"level": "warn", "title": f"High jitter ({i['jitter_ms']} ms)", "detail": "Unstable latency. Common causes: Wi-Fi, other devices downloading/streaming, bufferbloat on the router (enable SQM/QoS if your router supports it)."})
        g_avg = (gateway_stats or {}).get("avg_ms") or 0
        if i.get("avg_ms") and i["avg_ms"] - g_avg > 40:
            f.append({"level": "info", "title": "High ISP-side latency",
                      "detail": "Most of your latency is beyond your router (ISP routing / distance). No software setting can shorten that path; choosing the closest game server region matters most."})
    elif internet_stats:
        f.append({"level": "bad", "title": "No replies from internet test host", "detail": internet_stats.get("last_error") or "Check your connection or firewall."})
    return f
