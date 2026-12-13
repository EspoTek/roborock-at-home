"""The verbose debugging log file."""

from __future__ import annotations

import json
import logging
from pathlib import Path

import pytest

from roborock_at_home import debuglog
from roborock_at_home.debuglog import DebugLog


class Clock:
    def __init__(self) -> None:
        self.now = 1_797_156_000.0

    def __call__(self) -> float:
        return self.now


async def test_on_off_survives_a_restart(tmp_path: Path) -> None:
    clock = Clock()
    log = DebugLog(tmp_path, clock)
    log.load()
    assert not log.on
    await log.set_on(True)
    await log.stop()  # the app stopping
    again = DebugLog(tmp_path, clock)
    again.load()
    assert again.on and again.since == clock.now
    await again.set_on(False)
    third = DebugLog(tmp_path, clock)
    third.load()
    assert not third.on
    kinds = [json.loads(line)["kind"] for line in (tmp_path / "debug.jsonl").read_text().splitlines()]
    assert kinds == ["debug_on", "debug_off"]


async def test_tail_is_newest_first_and_includes_unwritten(tmp_path: Path) -> None:
    clock = Clock()
    log = DebugLog(tmp_path, clock)
    for i in range(5):
        clock.now += 1
        log.record("r1", "change", {"text": str(i)})
    await log.flush()
    clock.now += 1
    log.record("r1", "change", {"text": "5"})  # still in memory
    assert [e["text"] for e in await log.tail(3)] == ["5", "4", "3"]
    assert [e["text"] for e in await log.tail(100)] == ["5", "4", "3", "2", "1", "0"]
    await log.stop()
    assert len((tmp_path / "debug.jsonl").read_text().splitlines()) == 6


async def test_rotates_past_the_cap(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(debuglog, "MAX_BYTES", 300)
    log = DebugLog(tmp_path, Clock())
    for i in range(20):
        log.record("r1", "change", {"text": f"entry {i}"})
        await log.flush()
    assert (tmp_path / "debug.jsonl.1").exists()
    assert log.size() <= 2 * 300 + 100
    assert [e["text"] for e in await log.tail(1)] == ["entry 19"]
    assert [p.name for p in log.files()] == ["debug.jsonl.1", "debug.jsonl"]


async def test_library_debug_log_only_while_on(tmp_path: Path) -> None:
    log = DebugLog(tmp_path, Clock())
    lib = logging.getLogger("roborock.devices.device")
    await log.set_on(True)
    lib.debug("Received message from device: %s", "hello")
    logging.getLogger("roborock_at_home.hub").debug("ours too")
    await log.set_on(False)
    lib.debug("after: not recorded")
    text = (tmp_path / "debug-library.log").read_text()
    assert "DEBUG roborock.devices.device: Received message from device: hello" in text
    assert "ours too" in text and "after" not in text
    assert logging.getLogger("roborock").level == logging.NOTSET  # put back
    assert log.library_files() == [tmp_path / "debug-library.log"] and log.library_size() == len(text.encode())


async def test_library_log_resumes_after_a_restart(tmp_path: Path) -> None:
    log = DebugLog(tmp_path, Clock())
    await log.set_on(True)
    await log.stop()
    again = DebugLog(tmp_path, Clock())
    again.load()
    logging.getLogger("roborock").debug("after restart")
    await again.stop()
    assert "after restart" in (tmp_path / "debug-library.log").read_text()
