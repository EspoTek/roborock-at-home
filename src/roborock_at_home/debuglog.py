"""Verbose debugging: a file of everything the robots report, for working out
afterwards what a robot or its dock did before something went wrong.

While it is on, the backend reads every robot's status every couple of
seconds and reports, through `Sink.robot_debug`, the robot's full raw status
once and then every field that changes, each message the robot pushes on its
own, and each read that fails. The Hub hands those to `DebugLog.record`.

It also turns on the full DEBUG log of python-roborock and of this app
(every message sent to and received from a robot, every reconnect, the MQTT
session) and writes it as plain text to `debug-library.log`, rotated by the
standard library's RotatingFileHandler and written from a QueueListener
thread.

Files in the data directory:

- `debug.json` holds `{"since": <unix time>}` while debugging is on. It is
  absent when debugging has never been turned on or was turned off, and that
  absence is what "off" means.
- `debug.jsonl` is the log, one JSON object per line, oldest first. Past
  `MAX_BYTES` it becomes `debug.jsonl.1` (replacing the one before), so the
  log never takes more than twice that on disk.
- `debug-library.log`, with `.1` to `.{LIBRARY_BACKUPS}` behind it, each at
  most `LIBRARY_MAX_BYTES`.

Lines are written in batches from a worker thread: the data directory can sit
on a slow disk, and a write must never hold up the event loop.
"""

from __future__ import annotations

import asyncio
import json
import logging
import logging.handlers
import os
import queue
import time
from collections.abc import Callable
from pathlib import Path

from .config import atomic_write

#: Size at which the log is rotated. At one status change every two seconds
#: from two robots (far more than a docked robot produces) this is days.
MAX_BYTES = 50 * 2**20
#: The library log: measured at about 410 kB a minute with two robots read
#: every two seconds (590 MB a day), so 31 files of 100 MB hold about five
#: days, long enough to look back at a problem noticed a few days late.
LIBRARY_MAX_BYTES = 100 * 2**20
LIBRARY_BACKUPS = 30
#: Loggers whose DEBUG output goes to the library log.
LIBRARY_LOGGERS = ("roborock", "roborock_at_home")
#: Lines wait this long in memory before they are written, so a burst of
#: changes is one write.
FLUSH_DELAY_S = 2.0
#: How far back `tail` reads at most, so a request never reads the whole log.
TAIL_READ_MAX = 24 * 2**20


class DebugLog:
    def __init__(self, data_dir: Path, clock: Callable[[], float] = time.time) -> None:
        self.path = data_dir / "debug.jsonl"
        self.old_path = data_dir / "debug.jsonl.1"
        self._state_file = data_dir / "debug.json"
        self.library_path = data_dir / "debug-library.log"
        self._listener: logging.handlers.QueueListener | None = None
        self._queue_handler: logging.handlers.QueueHandler | None = None
        self._saved_levels: dict[str, int] = {}
        self._clock = clock
        #: When debugging was turned on; None while it is off.
        self.since: float | None = None
        self._pending: list[bytes] = []
        self._flush_task: asyncio.Task[None] | None = None
        self._lock = asyncio.Lock()

    @property
    def on(self) -> bool:
        return self.since is not None

    def load(self) -> None:
        try:
            data = json.loads(self._state_file.read_bytes())
        except FileNotFoundError:
            self.since = None  # never turned on, or turned off: see the module docstring
            return
        self.since = float(data["since"])
        self._start_library_log()

    def _start_library_log(self) -> None:
        if self._listener is not None:
            return
        file_handler = logging.handlers.RotatingFileHandler(
            self.library_path, maxBytes=LIBRARY_MAX_BYTES, backupCount=LIBRARY_BACKUPS, encoding="utf-8"
        )
        os.chmod(self.library_path, 0o600)
        # UTC, said so, whatever zone the machine is in.
        formatter = logging.Formatter("%(asctime)s.%(msecs)03dZ %(levelname)s %(name)s: %(message)s", "%Y-%m-%dT%H:%M:%S")
        formatter.converter = time.gmtime
        file_handler.setFormatter(formatter)
        records: queue.SimpleQueue[logging.LogRecord] = queue.SimpleQueue()
        self._queue_handler = logging.handlers.QueueHandler(records)
        self._listener = logging.handlers.QueueListener(records, file_handler)
        self._listener.start()
        for name in LIBRARY_LOGGERS:
            logger = logging.getLogger(name)
            self._saved_levels[name] = logger.level
            logger.setLevel(logging.DEBUG)
            logger.addHandler(self._queue_handler)

    def _stop_library_log(self) -> None:
        if self._listener is None:
            return
        assert self._queue_handler is not None
        for name in LIBRARY_LOGGERS:
            logger = logging.getLogger(name)
            logger.removeHandler(self._queue_handler)
            logger.setLevel(self._saved_levels.pop(name))
        self._listener.stop()  # writes what is queued, then closes the file
        for handler in self._listener.handlers:
            handler.close()
        self._listener = None
        self._queue_handler = None

    async def set_on(self, on: bool) -> None:
        """Turn debugging on or off, writing a marker line either way."""
        if on == self.on:
            return
        now = self._clock()
        if on:
            self.since = now
            await asyncio.to_thread(atomic_write, self._state_file, json.dumps({"since": now}).encode())
            self._start_library_log()
            self.record(None, "debug_on", {"text": "Verbose debugging turned on"})
        else:
            self.record(None, "debug_off", {"text": "Verbose debugging turned off"})
            self.since = None
            await asyncio.to_thread(self._state_file.unlink)
            await asyncio.to_thread(self._stop_library_log)
        await self.flush()

    def record(self, robot_id: str | None, kind: str, data: dict) -> None:
        """Add one line. Cheap and synchronous; the write happens shortly after."""
        entry = {"ts": round(self._clock(), 3), "robot": robot_id, "kind": kind, **data}
        self._pending.append(json.dumps(entry, separators=(",", ":")).encode() + b"\n")
        if self._flush_task is None or self._flush_task.done():
            self._flush_task = asyncio.get_running_loop().create_task(self._flush_later(), name="debug-flush")

    async def _flush_later(self) -> None:
        await asyncio.sleep(FLUSH_DELAY_S)
        await self.flush()

    async def flush(self) -> None:
        async with self._lock:
            if not self._pending:
                return
            lines, self._pending = self._pending, []
            await asyncio.to_thread(self._append, b"".join(lines))

    async def stop(self) -> None:
        if self._flush_task is not None:
            self._flush_task.cancel()
            self._flush_task = None
        await self.flush()
        await asyncio.to_thread(self._stop_library_log)

    def _append(self, data: bytes) -> None:
        try:
            size = self.path.stat().st_size
        except FileNotFoundError:
            size = 0
        if size and size + len(data) > MAX_BYTES:
            os.replace(self.path, self.old_path)
        fd = os.open(self.path, os.O_WRONLY | os.O_APPEND | os.O_CREAT, 0o600)
        try:
            os.write(fd, data)
        finally:
            os.close(fd)

    # -- reading -------------------------------------------------------

    async def tail(self, limit: int) -> list[dict]:
        """The newest `limit` entries, newest first, including those not yet
        written."""
        pending = [json.loads(line) for line in self._pending]
        need = limit - len(pending)
        written = await asyncio.to_thread(self._read_tail, need) if need > 0 else []
        return (written + pending)[::-1][:limit]

    def _read_tail(self, limit: int) -> list[dict]:
        try:
            with open(self.path, "rb") as f:
                end = f.seek(0, os.SEEK_END)
                start = max(0, end - TAIL_READ_MAX)
                f.seek(start)
                data = f.read()
        except FileNotFoundError:
            return []  # nothing recorded yet
        lines = data.split(b"\n")
        if start > 0:
            lines = lines[1:]  # the first may be cut in half
        return [json.loads(line) for line in lines[-limit - 1 :] if line][-limit:]

    def size(self) -> int:
        """Bytes on disk of the event log, both files."""
        return sum(p.stat().st_size for p in self.files())

    def files(self) -> list[Path]:
        """The event log files that exist, oldest first."""
        return [p for p in (self.old_path, self.path) if p.exists()]

    def library_files(self) -> list[Path]:
        """The library log files that exist, oldest first."""
        rotated = [self.library_path.with_name(f"{self.library_path.name}.{i}") for i in range(LIBRARY_BACKUPS, 0, -1)]
        return [p for p in (*rotated, self.library_path) if p.exists()]

    def library_size(self) -> int:
        return sum(p.stat().st_size for p in self.library_files())
