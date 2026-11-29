"""Backup & change log for every setting NITRO PANEL changes.

* The FIRST time a setting is changed, its original value is stored in `originals`.
  Later changes never overwrite that original, so "Restore all" always returns to the
  state the PC was in before NITRO PANEL touched it.
* Every change (and restore) is appended to the change log with before/after values.
"""
from __future__ import annotations

import threading
import time
from typing import Any

from ..core.util import data_dir, read_json, write_json


class BackupStore:
    def __init__(self, path=None):
        self.path = path or (data_dir() / "backups.json")
        self.lock = threading.RLock()
        self.data = read_json(self.path, {"originals": {}, "log": []})
        self.data.setdefault("originals", {})
        self.data.setdefault("log", [])

    def _save(self):
        write_json(self.path, self.data)

    def remember(self, key: str, label: str, original: Any, display: str | None = None, meta: dict | None = None) -> None:
        with self.lock:
            if key not in self.data["originals"]:
                self.data["originals"][key] = {
                    "label": label,
                    "value": original,
                    "display": display,
                    "captured": time.time(),
                    "meta": meta or {},
                }
                self._save()

    def original(self, key: str) -> dict | None:
        with self.lock:
            return self.data["originals"].get(key)

    def forget(self, key: str) -> None:
        with self.lock:
            if self.data["originals"].pop(key, None) is not None:
                self._save()

    def originals(self) -> dict:
        with self.lock:
            return dict(self.data["originals"])

    def log(self, key: str, label: str, before: Any, after: Any, status: str, detail: str = "", action: str = "apply") -> dict:
        entry = {
            "ts": time.time(),
            "key": key,
            "label": label,
            "before": before,
            "after": after,
            "status": status,  # applied | failed | restored | skipped
            "detail": detail,
            "action": action,
        }
        with self.lock:
            self.data["log"].append(entry)
            self.data["log"] = self.data["log"][-1000:]
            self._save()
        return entry

    def entries(self, limit: int = 300) -> list[dict]:
        with self.lock:
            return list(reversed(self.data["log"][-limit:]))


store = BackupStore()
