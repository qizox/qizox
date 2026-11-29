"""Local performance history (SQLite in the user's data folder). Never leaves the machine."""
from __future__ import annotations

import sqlite3
import threading
import time
from pathlib import Path

from .util import data_dir

SCHEMA = """
CREATE TABLE IF NOT EXISTS sessions (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    started REAL NOT NULL,
    ended REAL,
    label TEXT,
    notes TEXT
);
CREATE TABLE IF NOT EXISTS samples (
    session_id INTEGER NOT NULL,
    ts REAL NOT NULL,
    cpu REAL, gpu REAL, ram REAL, vram REAL,
    cpu_temp REAL, gpu_temp REAL,
    net_up REAL, net_down REAL, ping REAL
);
CREATE INDEX IF NOT EXISTS idx_samples_session_ts ON samples(session_id, ts);
"""

METRICS = ["cpu", "gpu", "ram", "vram", "cpu_temp", "gpu_temp", "net_up", "net_down", "ping"]


class History:
    def __init__(self, path: Path | None = None):
        self.path = path or (data_dir() / "history.db")
        self.lock = threading.Lock()
        self.conn = sqlite3.connect(str(self.path), check_same_thread=False)
        self.conn.executescript(SCHEMA)
        self.conn.commit()
        self.session_id: int | None = None
        self._buffer: list[tuple] = []

    def start_session(self, label: str | None = None) -> int:
        with self.lock:
            now = time.time()
            if self.session_id is not None:
                self._flush_locked()
                self.conn.execute("UPDATE sessions SET ended=? WHERE id=?", (now, self.session_id))
            cur = self.conn.execute("INSERT INTO sessions(started, label) VALUES (?, ?)", (now, label or time.strftime("Session %Y-%m-%d %H:%M")))
            self.session_id = cur.lastrowid
            self.conn.commit()
            return self.session_id

    def end_session(self):
        with self.lock:
            if self.session_id is not None:
                self._flush_locked()
                self.conn.execute("UPDATE sessions SET ended=? WHERE id=?", (time.time(), self.session_id))
                self.conn.commit()

    def add(self, row: dict):
        if self.session_id is None:
            return
        with self.lock:
            self._buffer.append((self.session_id, row.get("ts", time.time()), *[row.get(m) for m in METRICS]))
            if len(self._buffer) >= 15:
                self._flush_locked()

    def _flush_locked(self):
        if not self._buffer:
            return
        self.conn.executemany(f"INSERT INTO samples(session_id, ts, {', '.join(METRICS)}) VALUES (?, ?, {', '.join('?' * len(METRICS))})", self._buffer)
        self.conn.execute("UPDATE sessions SET ended=? WHERE id=?", (self._buffer[-1][1], self.session_id))
        self.conn.commit()
        self._buffer.clear()

    def flush(self):
        with self.lock:
            self._flush_locked()

    def sessions(self, limit: int = 200) -> list[dict]:
        self.flush()
        with self.lock:
            rows = self.conn.execute(
                f"""SELECT s.id, s.started, s.ended, s.label, s.notes, COUNT(x.ts),
                    {', '.join(f'AVG(x.{m}), MAX(x.{m})' for m in ('cpu', 'gpu', 'ram', 'gpu_temp', 'cpu_temp', 'ping'))}
                    FROM sessions s LEFT JOIN samples x ON x.session_id = s.id
                    GROUP BY s.id ORDER BY s.id DESC LIMIT ?""",
                (limit,),
            ).fetchall()
        out = []
        for r in rows:
            d = {"id": r[0], "started": r[1], "ended": r[2], "label": r[3], "notes": r[4], "samples": r[5], "current": r[0] == self.session_id}
            i = 6
            for m in ("cpu", "gpu", "ram", "gpu_temp", "cpu_temp", "ping"):
                d[f"{m}_avg"] = round(r[i], 1) if r[i] is not None else None
                d[f"{m}_max"] = round(r[i + 1], 1) if r[i + 1] is not None else None
                i += 2
            out.append(d)
        return out

    def series(self, session_id: int, max_points: int = 600) -> dict:
        self.flush()
        with self.lock:
            rows = self.conn.execute(f"SELECT ts, {', '.join(METRICS)} FROM samples WHERE session_id=? ORDER BY ts", (session_id,)).fetchall()
        if not rows:
            return {"session_id": session_id, "ts": [], **{m: [] for m in METRICS}, "stats": {}}
        # Downsample by averaging buckets so long sessions stay responsive
        step = max(1, len(rows) // max_points)
        buckets = [rows[i:i + step] for i in range(0, len(rows), step)]
        res = {"session_id": session_id, "ts": [], **{m: [] for m in METRICS}}
        for b in buckets:
            res["ts"].append(b[0][0])
            for j, m in enumerate(METRICS, start=1):
                vals = [r[j] for r in b if r[j] is not None]
                res[m].append(round(sum(vals) / len(vals), 2) if vals else None)
        stats = {}
        for j, m in enumerate(METRICS, start=1):
            vals = sorted(r[j] for r in rows if r[j] is not None)
            if vals:
                stats[m] = {
                    "avg": round(sum(vals) / len(vals), 1),
                    "min": round(vals[0], 1),
                    "max": round(vals[-1], 1),
                    "p95": round(vals[min(len(vals) - 1, int(0.95 * len(vals)))], 1),
                }
        res["stats"] = stats
        res["duration_s"] = rows[-1][0] - rows[0][0]
        return res

    def rename(self, session_id: int, label: str, notes: str | None = None):
        with self.lock:
            self.conn.execute("UPDATE sessions SET label=?, notes=COALESCE(?, notes) WHERE id=?", (label[:120], notes, session_id))
            self.conn.commit()

    def delete_session(self, session_id: int) -> bool:
        """User-initiated deletion of a recorded history session (not the active one)."""
        if session_id == self.session_id:
            return False
        with self.lock:
            self.conn.execute("DELETE FROM samples WHERE session_id=?", (session_id,))
            self.conn.execute("DELETE FROM sessions WHERE id=?", (session_id,))
            self.conn.commit()
        return True

    def prune(self, keep_days: int = 60):
        cutoff = time.time() - keep_days * 86400
        with self.lock:
            old = [r[0] for r in self.conn.execute("SELECT id FROM sessions WHERE COALESCE(ended, started) < ?", (cutoff,))]
            for sid in old:
                if sid != self.session_id:
                    self.conn.execute("DELETE FROM samples WHERE session_id=?", (sid,))
                    self.conn.execute("DELETE FROM sessions WHERE id=?", (sid,))
            # Remove empty sessions from crashes / instant restarts
            self.conn.execute("DELETE FROM sessions WHERE id != ? AND id NOT IN (SELECT DISTINCT session_id FROM samples)", (self.session_id or -1,))
            self.conn.commit()
