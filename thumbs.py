"""Asynchronous keyframe thumbnail extraction with disk + memory cache."""
from __future__ import annotations

import hashlib
import queue
import subprocess
import threading
from pathlib import Path

from PySide6.QtCore import QObject, QStandardPaths, Signal
from PySide6.QtGui import QImage, QPixmap

import media


def _cache_dir():
    base = Path(QStandardPaths.writableLocation(QStandardPaths.AppLocalDataLocation)) / "thumbs"
    base.mkdir(parents=True, exist_ok=True)
    return base


class _Bridge(QObject):
    done = Signal(str, object)


def _key(path, time, w, h):
    try:
        st = Path(path).stat()
        tag = f"{st.st_size}:{st.st_mtime_ns}"
    except OSError:
        tag = "missing"
    return f"{Path(path).resolve()}|{tag}|{float(time):.3f}|{w}|{h}"


class ThumbService(QObject):
    def __init__(self, parent=None):
        super().__init__(parent)
        self._cache = {}
        self._failed = set()
        self._pending = {}
        self._queue = queue.Queue()
        self._stop = False
        self._bridge = _Bridge()
        self._bridge.done.connect(self._on_done)
        self._thread = threading.Thread(target=self._worker, name="hoopcut-thumbs", daemon=True)
        self._thread.start()

    def _file_for(self, key):
        return _cache_dir() / (hashlib.sha1(key.encode("utf-8")).hexdigest() + ".jpg")

    def peek(self, path, time, w, h):
        key = _key(path, time, w, h)
        return self._cache.get(key)

    def request(self, path, time, w, h, callback):
        if not path:
            callback(None)
            return
        key = _key(path, time, w, h)
        if key in self._cache:
            callback(self._cache[key])
            return
        if key in self._failed:
            callback(None)
            return
        if key not in self._pending:
            self._pending[key] = []
            self._queue.put((key, str(path), float(time), int(w), int(h)))
        self._pending[key].append(callback)

    def _worker(self):
        while not self._stop:
            try:
                item = self._queue.get(timeout=0.2)
            except queue.Empty:
                continue
            if item is None:
                continue
            key, path, t, w, h = item
            image = None
            try:
                file = self._file_for(key)
                if file.is_file() and file.stat().st_size > 0:
                    candidate = QImage(str(file))
                    if not candidate.isNull():
                        image = candidate
                if image is None:
                    cmd = [media._tool("ffmpeg"), "-hide_banner", "-nostdin", "-v", "error", "-y",
                           "-ss", f"{max(0.0, t):.3f}", "-i", path, "-frames:v", "1",
                           "-vf", f"scale={w}:{h}:force_original_aspect_ratio=increase,crop={w}:{h}",
                           "-q:v", "4", "-f", "image2", str(file)]
                    result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL,
                                            creationflags=media._FLAGS, timeout=40)
                    if result.returncode == 0 and file.is_file() and file.stat().st_size > 0:
                        candidate = QImage(str(file))
                        if not candidate.isNull():
                            image = candidate
            except Exception:
                image = None
            self._bridge.done.emit(key, image)

    def _on_done(self, key, image):
        callbacks = self._pending.pop(key, [])
        if image is None or (hasattr(image, "isNull") and image.isNull()):
            self._failed.add(key)
            for cb in callbacks:
                try:
                    cb(None)
                except RuntimeError:
                    pass
            return
        pix = QPixmap.fromImage(image)
        self._cache[key] = pix
        for cb in callbacks:
            try:
                cb(pix)
            except RuntimeError:
                pass

    def shutdown(self):
        self._stop = True
        try:
            self._queue.put_nowait(None)
        except Exception:
            pass
