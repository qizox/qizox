"""Tweak framework: every change is backed up, verified by reading it back, and logged."""
from __future__ import annotations

from typing import Any

from .backup import store


class TweakError(Exception):
    pass


class Tweak:
    id: str = ""
    name: str = ""
    category: str = "Windows"
    description: str = ""
    tradeoff: str = ""
    where: str = ""          # where the user can see/change it manually
    requires_admin: bool = False

    # --- to implement -------------------------------------------------------
    def supported(self) -> tuple[bool, str | None]:
        return True, None

    def snapshot(self) -> Any:
        """Raw, exactly-restorable current state."""
        raise NotImplementedError

    def restore_snapshot(self, snap: Any) -> None:
        raise NotImplementedError

    def current(self) -> Any:
        """Logical current value (comparable with option values)."""
        raise NotImplementedError

    def set(self, value: Any) -> None:
        raise NotImplementedError

    def options(self) -> list[dict]:
        return [{"value": True, "label": "On"}, {"value": False, "label": "Off"}]

    def display(self, value: Any) -> str:
        for o in self.options():
            if o["value"] == value:
                return o["label"]
        return "Unknown" if value is None else str(value)

    # --- shared behaviour ---------------------------------------------------
    def state(self) -> dict:
        ok, reason = self.supported()
        d = {
            "id": self.id,
            "name": self.name,
            "category": self.category,
            "description": self.description,
            "tradeoff": self.tradeoff,
            "where": self.where,
            "requires_admin": self.requires_admin,
            "supported": ok,
            "reason": reason,
            "value": None,
            "display": None,
            "options": [],
            "modified": store.original(self.id) is not None,
        }
        if not ok:
            return d
        try:
            v = self.current()
            d.update(value=v, display=self.display(v), options=self.options())
        except Exception as exc:
            d.update(supported=False, reason=f"Could not read current value: {exc}")
        orig = store.original(self.id)
        if orig:
            d["original_display"] = orig.get("display")
        return d

    def apply(self, value: Any) -> dict:
        ok, reason = self.supported()
        if not ok:
            store.log(self.id, self.name, None, value, "skipped", reason or "unsupported")
            return {"id": self.id, "name": self.name, "status": "unsupported", "detail": reason}
        valid = [o["value"] for o in self.options()]
        if valid and value not in valid:
            return {"id": self.id, "name": self.name, "status": "failed", "detail": f"Invalid value {value!r}"}
        before = self.current()
        if before == value:
            return {"id": self.id, "name": self.name, "status": "unchanged", "detail": f"Already {self.display(value)}", "before": self.display(before), "after": self.display(value)}
        store.remember(self.id, self.name, self.snapshot(), self.display(before))
        try:
            self.set(value)
        except Exception as exc:
            store.log(self.id, self.name, self.display(before), self.display(value), "failed", str(exc))
            # nothing changed -> do not keep a stale original
            if self.current() == before:
                self._forget_if_unchanged(before)
            return {"id": self.id, "name": self.name, "status": "failed", "detail": str(exc)}
        after = self.current()
        if after != value:
            store.log(self.id, self.name, self.display(before), self.display(value), "failed", f"Verification failed: reads back as {self.display(after)}")
            return {"id": self.id, "name": self.name, "status": "failed", "detail": f"Setting did not stick (reads back as {self.display(after)})."}
        store.log(self.id, self.name, self.display(before), self.display(after), "applied", "verified by read-back")
        return {"id": self.id, "name": self.name, "status": "applied", "before": self.display(before), "after": self.display(after)}

    def _forget_if_unchanged(self, before):
        orig = store.original(self.id)
        if orig and orig.get("display") == self.display(before):
            store.forget(self.id)

    def restore(self) -> dict:
        orig = store.original(self.id)
        if not orig:
            return {"id": self.id, "name": self.name, "status": "unchanged", "detail": "Nothing to restore"}
        before = self.display(self.current()) if self.supported()[0] else None
        try:
            self.restore_snapshot(orig["value"])
        except Exception as exc:
            store.log(self.id, self.name, before, orig.get("display"), "failed", str(exc), action="restore")
            return {"id": self.id, "name": self.name, "status": "failed", "detail": str(exc)}
        store.forget(self.id)
        after = self.display(self.current())
        store.log(self.id, self.name, before, after, "restored", "original value restored", action="restore")
        return {"id": self.id, "name": self.name, "status": "restored", "before": before, "after": after}
