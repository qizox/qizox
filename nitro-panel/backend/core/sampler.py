"""Background sampler: collects a live snapshot every second, keeps a short in-memory
timeline for the dashboard and writes a sample to local history every 2 seconds."""
from __future__ import annotations

import threading
import time
from collections import deque

import psutil

from . import sensors
from .gpu import monitor as gpu_monitor
from .history import History
from .netdiag import latency
from .util import log

TIMELINE_LEN = 300  # 5 minutes at 1 Hz


class Sampler:
    def __init__(self):
        self.cpu = sensors.CpuMonitor()
        self.temp = sensors.CpuTempMonitor()
        self.disk = sensors.DiskMonitor()
        self.net = sensors.NetMonitor()
        self.history: History | None = None
        self.lock = threading.Lock()
        self.snapshot: dict = {}
        self.timeline: deque = deque(maxlen=TIMELINE_LEN)
        self.record_enabled = True
        self._stop = threading.Event()
        self._threads: list[threading.Thread] = []
        self._tick = 0
        self._partitions: list[dict] = []

    def start(self, history: History):
        self.history = history
        self._collect()  # synchronous first sample so the first API call has data
        for target, name in ((self._loop, "sampler"), (self._slow_loop, "sampler-slow")):
            t = threading.Thread(target=target, name=name, daemon=True)
            t.start()
            self._threads.append(t)

    def stop(self):
        self._stop.set()

    def _slow_loop(self):
        """Temperature probing can involve PowerShell; keep it off the 1 Hz loop."""
        while not self._stop.is_set():
            try:
                self.temp.refresh()
            except Exception as exc:
                log.debug("temp refresh failed: %s", exc)
            self._stop.wait(3)

    def _loop(self):
        while not self._stop.is_set():
            t0 = time.time()
            try:
                self._collect()
            except Exception as exc:  # keep sampling even if one source breaks
                log.exception("sampler error: %s", exc)
            self._stop.wait(max(0.1, 1.0 - (time.time() - t0)))

    def _collect(self):
        self._tick += 1
        cpu = self.cpu.read()
        mem = sensors.memory()
        net = self.net.read()
        if self._tick % 5 == 1 or not self._partitions:
            self._partitions = self.disk.partitions()
        disk = {"partitions": self._partitions, **self.disk.rates()}
        gpus = gpu_monitor.read()
        temp = self.temp.snapshot()
        lat = latency.snapshot()
        boot = psutil.boot_time()
        now = time.time()
        primary = _primary_gpu(gpus)
        snap = {
            "ts": now,
            "cpu": {**cpu, "temp_c": temp["temp_c"], "temp_source": temp["source"], "temp_note": temp["note"]},
            "memory": mem,
            "gpus": gpus,
            "gpu_status": gpu_monitor.status(),
            "disk": disk,
            "network": net,
            "latency": {k: v for k, v in lat.items() if k != "series"},
            "uptime_s": now - boot,
            "boot_time": boot,
            "battery": sensors.battery(),
        }
        point = {
            "ts": now,
            "cpu": cpu["usage"],
            "ram": mem["percent"],
            "gpu": primary.get("util") if primary else None,
            "vram": (100.0 * primary["vram_used"] / primary["vram_total"]) if primary and primary.get("vram_used") is not None and primary.get("vram_total") else None,
            "gpu_temp": primary.get("temp_c") if primary else None,
            "cpu_temp": temp["temp_c"],
            "net_up": net.get("up_bps"),
            "net_down": net.get("down_bps"),
            "ping": lat.get("last_ms"),
            "disk_read": disk.get("read_bps"),
            "disk_write": disk.get("write_bps"),
        }
        with self.lock:
            self.snapshot = snap
            self.timeline.append(point)
        if self.history and self.record_enabled and self._tick % 2 == 0:
            self.history.add(point)

    def get(self) -> dict:
        with self.lock:
            return dict(self.snapshot)

    def get_timeline(self, seconds: int = 300) -> list[dict]:
        with self.lock:
            cutoff = time.time() - seconds
            return [p for p in self.timeline if p["ts"] >= cutoff]


def _primary_gpu(gpus: list[dict]) -> dict | None:
    """Prefer a discrete GPU (NVIDIA/AMD with most VRAM) for headline numbers."""
    if not gpus:
        return None
    return sorted(gpus, key=lambda g: (g.get("vendor") == "NVIDIA", g.get("util") is not None, g.get("vram_total") or 0), reverse=True)[0]


sampler = Sampler()
