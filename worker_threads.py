"""Keep worker QThreads alive until they finish, and stop them at exit.

Qt aborts the whole process (qFatal, no Python traceback) when a QThread
object is destroyed while its thread is still running. That happens when the
last Python reference to a running worker goes away (a second search replaces
the first, say), or when the app tears down with a worker still busy. Every
worker is registered here, which holds a reference until its thread has
really finished, so neither can happen.
"""

from __future__ import annotations

import time
from typing import Callable

from PySide6.QtCore import QThread

_LIVE: set[QThread] = set()
_CANCEL: dict[QThread, Callable[[], None]] = {}


def track(thread: QThread, cancel: Callable[[], None] | None = None) -> QThread:
    """Hold thread until it finishes; cancel, if given, is how to ask it to stop."""
    _LIVE.add(thread)
    if cancel is not None:
        _CANCEL[thread] = cancel
    thread.finished.connect(lambda t=thread: _forget(t))
    return thread


def _forget(thread: QThread) -> None:
    _LIVE.discard(thread)
    _CANCEL.pop(thread, None)


def running() -> list[QThread]:
    alive = []
    for thread in list(_LIVE):
        try:
            if thread.isRunning():
                alive.append(thread)
        except RuntimeError:        # the C++ side is already gone
            _forget(thread)
    return alive


def stop_all(timeout_ms: int = 3000) -> bool:
    """Ask every worker to stop and wait for them, sharing one time budget.

    Returns True when none is left running. Workers blocked in a network call
    cannot be interrupted; the caller then has to leave without destroying
    them (see main()).
    """
    for thread in running():
        cancel = _CANCEL.get(thread)
        if cancel is not None:
            try:
                cancel()
            except Exception:       # stopping must not stop the shutdown
                pass
    deadline = time.monotonic() + timeout_ms / 1000
    for thread in running():
        left = int((deadline - time.monotonic()) * 1000)
        if left <= 0:
            break
        thread.wait(left)
    return not running()
