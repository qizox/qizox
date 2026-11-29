"""Storage analyser. Read-only: it walks folders the user chose and reports sizes.
It never deletes, moves or modifies anything."""
from __future__ import annotations

import heapq
import itertools
import os
import stat
import string
import threading
import time
import uuid

import psutil

from .util import IS_WINDOWS, powershell

FILE_ATTRIBUTE_REPARSE_POINT = 0x400
TOP_FILES = 300


class Node:
    __slots__ = ("name", "parent", "size", "files", "own", "children", "errors")

    def __init__(self, name: str, parent: "Node | None"):
        self.name = name
        self.parent = parent
        self.size = 0      # total bytes including subfolders
        self.own = 0       # bytes of files directly inside
        self.files = 0     # file count including subfolders
        self.children: list[Node] = []
        self.errors = 0

    def path(self, root_path: str) -> str:
        parts = []
        n = self
        while n.parent is not None:
            parts.append(n.name)
            n = n.parent
        return os.path.join(root_path, *reversed(parts)) if parts else root_path


class ScanJob:
    def __init__(self, root: str):
        self.id = uuid.uuid4().hex[:12]
        self.root_path = os.path.abspath(root)
        self.root = Node(self.root_path, None)
        self.started = time.time()
        self.finished: float | None = None
        self.done = False
        self.cancelled = False
        self.error: str | None = None
        self.files = 0
        self.dirs = 0
        self.bytes = 0
        self.skipped = 0
        self.current = ""
        self.top_files: list[tuple[int, int, str]] = []  # min-heap (size, seq, path)
        self.ext: dict[str, list[int]] = {}
        self._seq = itertools.count()
        self._index: dict[str, Node] = {}

    def run(self):
        try:
            self._walk()
        except Exception as exc:
            self.error = str(exc)
        self.done = True
        self.finished = time.time()

    def _walk(self):
        stack: list[tuple[Node, str]] = [(self.root, self.root_path)]
        self._index[os.path.normcase(self.root_path)] = self.root
        order: list[Node] = []
        while stack:
            if self.cancelled:
                break
            node, path = stack.pop()
            order.append(node)
            self.dirs += 1
            if self.dirs % 200 == 0:
                self.current = path
            try:
                with os.scandir(path) as it:
                    for e in it:
                        try:
                            if e.is_symlink() or _is_reparse(e):
                                continue  # avoid double counting & loops (junctions, OneDrive placeholders links)
                            if e.is_dir(follow_symlinks=False):
                                child = Node(e.name, node)
                                node.children.append(child)
                                self._index[os.path.normcase(e.path)] = child
                                stack.append((child, e.path))
                            elif e.is_file(follow_symlinks=False):
                                sz = e.stat(follow_symlinks=False).st_size
                                node.own += sz
                                node.files += 1
                                self.files += 1
                                self.bytes += sz
                                ext = os.path.splitext(e.name)[1].lower() or "(none)"
                                agg = self.ext.setdefault(ext, [0, 0])
                                agg[0] += sz
                                agg[1] += 1
                                item = (sz, next(self._seq), e.path)
                                if len(self.top_files) < TOP_FILES:
                                    heapq.heappush(self.top_files, item)
                                elif sz > self.top_files[0][0]:
                                    heapq.heapreplace(self.top_files, item)
                        except OSError:
                            self.skipped += 1
            except (PermissionError, FileNotFoundError, NotADirectoryError, OSError):
                node.errors += 1
                self.skipped += 1
        # Post-order accumulation (children appear after parents in `order`)
        for n in reversed(order):
            n.size += n.own
            if n.parent is not None:
                n.parent.size += n.size
                n.parent.files += n.files

    def progress(self) -> dict:
        return {
            "id": self.id,
            "root": self.root_path,
            "done": self.done,
            "cancelled": self.cancelled,
            "error": self.error,
            "files": self.files,
            "dirs": self.dirs,
            "bytes": self.bytes,
            "skipped": self.skipped,
            "current": self.current,
            "elapsed": (self.finished or time.time()) - self.started,
        }

    def node(self, path: str | None, limit: int = 200) -> dict:
        if not self.done:
            return {"error": "Scan still running"}
        n = self._index.get(os.path.normcase(os.path.abspath(path))) if path else self.root
        if n is None:
            return {"error": "Folder not part of this scan"}
        npath = n.path(self.root_path)
        children = sorted(n.children, key=lambda c: c.size, reverse=True)
        folders = [{"name": c.name, "path": os.path.join(npath, c.name), "size": c.size, "files": c.files, "type": "folder",
                    "denied": c.errors > 0} for c in children[:limit]]
        files = []
        try:
            with os.scandir(npath) as it:
                for e in it:
                    try:
                        if e.is_file(follow_symlinks=False) and not e.is_symlink():
                            st = e.stat(follow_symlinks=False)
                            files.append({"name": e.name, "path": e.path, "size": st.st_size, "type": "file", "modified": st.st_mtime})
                    except OSError:
                        pass
        except OSError:
            pass
        files.sort(key=lambda f: f["size"], reverse=True)
        crumbs = []
        x = n
        while x is not None:
            crumbs.append({"name": x.name if x.parent else self.root_path, "path": x.path(self.root_path)})
            x = x.parent
        return {
            "path": npath,
            "size": n.size,
            "files_total": n.files,
            "own": n.own,
            "folders": folders,
            "folder_count": len(n.children),
            "files": files[:limit],
            "file_count": len(files),
            "breadcrumbs": list(reversed(crumbs)),
        }

    def summary(self) -> dict:
        top_files = sorted(self.top_files, reverse=True)
        top_files_out = []
        for sz, _, p in top_files[:100]:
            try:
                mt = os.path.getmtime(p)
            except OSError:
                mt = None
            top_files_out.append({"path": p, "name": os.path.basename(p), "size": sz, "modified": mt})
        # Largest folders by total size (depth <= 4, excluding the root) and by own content anywhere
        by_total, by_own = [], []
        stack = [(self.root, 0)]
        while stack:
            n, d = stack.pop()
            if n is not self.root and d <= 4:
                by_total.append(n)
            if n is not self.root:
                by_own.append(n)
            for c in n.children:
                stack.append((c, d + 1))
        by_total = heapq.nlargest(50, by_total, key=lambda n: n.size)
        by_own = heapq.nlargest(50, by_own, key=lambda n: n.own)
        exts = sorted(({"ext": k, "size": v[0], "count": v[1]} for k, v in self.ext.items()), key=lambda e: e["size"], reverse=True)[:25]
        return {
            **self.progress(),
            "top_files": top_files_out,
            "top_folders": [{"path": n.path(self.root_path), "size": n.size, "files": n.files} for n in by_total],
            "top_folders_own": [{"path": n.path(self.root_path), "size": n.own, "files": n.files} for n in by_own],
            "extensions": exts,
        }


def _is_reparse(entry: os.DirEntry) -> bool:
    if not IS_WINDOWS:
        return False
    try:
        if hasattr(entry, "is_junction") and entry.is_junction():
            return True
        attrs = entry.stat(follow_symlinks=False).st_file_attributes
        return bool(attrs & FILE_ATTRIBUTE_REPARSE_POINT)
    except (OSError, AttributeError):
        return False


class StorageService:
    def __init__(self):
        self.jobs: dict[str, ScanJob] = {}
        self.lock = threading.Lock()

    def start(self, path: str) -> dict:
        path = os.path.expandvars(os.path.expanduser(path.strip().strip('"')))
        if IS_WINDOWS and len(path) == 2 and path[1] == ":":
            path += "\\"
        if not os.path.isdir(path):
            return {"error": f"Folder not found: {path}"}
        job = ScanJob(path)
        with self.lock:
            # keep memory bounded: only the last 3 scans are retained
            for old in list(self.jobs)[:-2]:
                self.jobs.pop(old, None)
            self.jobs[job.id] = job
        threading.Thread(target=job.run, name=f"scan-{job.id}", daemon=True).start()
        return job.progress()

    def get(self, job_id: str) -> ScanJob | None:
        return self.jobs.get(job_id)

    def cancel(self, job_id: str) -> bool:
        job = self.jobs.get(job_id)
        if job:
            job.cancelled = True
            return True
        return False


def roots() -> list[dict]:
    out = []
    for p in psutil.disk_partitions(all=False):
        if "cdrom" in p.opts or not p.fstype:
            continue
        try:
            u = psutil.disk_usage(p.mountpoint)
        except OSError:
            continue
        out.append({"path": p.mountpoint, "label": p.device, "total": u.total, "free": u.free, "used": u.used})
    home = os.path.expanduser("~")
    quick = [{"path": home, "label": "User folder"}]
    for name in ("Downloads", "Documents", "Videos", "Desktop"):
        p = os.path.join(home, name)
        if os.path.isdir(p):
            quick.append({"path": p, "label": name})
    if IS_WINDOWS:
        la = os.environ.get("LOCALAPPDATA")
        if la:
            quick.append({"path": la, "label": "AppData\\Local"})
    return [*out, *[{**q, "quick": True} for q in quick]]


def list_dir(path: str) -> dict:
    path = os.path.abspath(os.path.expanduser(path))
    if not os.path.isdir(path):
        return {"error": "Not a folder", "path": path}
    dirs = []
    try:
        with os.scandir(path) as it:
            for e in it:
                try:
                    if e.is_dir(follow_symlinks=False) and not e.name.startswith("$"):
                        dirs.append(e.name)
                except OSError:
                    pass
    except PermissionError:
        return {"error": "Access denied", "path": path}
    parent = os.path.dirname(path.rstrip("\\/")) if os.path.dirname(path.rstrip("\\/")) != path else None
    return {"path": path, "parent": parent if parent and parent != path else None, "dirs": sorted(dirs, key=str.lower)}


def native_pick_folder() -> dict:
    """Windows folder picker dialog (runs locally via PowerShell + WinForms)."""
    if not IS_WINDOWS:
        return {"ok": False, "error": "Native folder picker is only available on Windows. Type a path instead."}
    script = (
        "Add-Type -AssemblyName System.Windows.Forms;"
        "$f = New-Object System.Windows.Forms.FolderBrowserDialog;"
        "$f.Description = 'Choose a folder for NITRO PANEL to analyse (read-only)';"
        "$f.ShowNewFolderButton = $false;"
        "$o = New-Object System.Windows.Forms.Form -Property @{TopMost=$true; ShowInTaskbar=$false; Opacity=0};"
        "$o.Show(); $o.Activate();"
        "if ($f.ShowDialog($o) -eq [System.Windows.Forms.DialogResult]::OK) { Write-Output $f.SelectedPath };"
        "$o.Close()"
    )
    code, out, err = powershell(script, timeout=600)
    path = out.strip().splitlines()[-1] if out.strip() else ""
    if path and os.path.isdir(path):
        return {"ok": True, "path": path}
    return {"ok": False, "cancelled": True}


service = StorageService()
