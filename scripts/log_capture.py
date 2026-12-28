"""Bounded, thread-safe process output with sticky diagnostics."""

from collections import deque
import threading


class CaptureLog:
    """Keep a bounded log tail without forgetting earlier leak diagnostics."""

    ISSUE_MARKERS = ("LEAK:", "IllegalReferenceCountException", "ConcurrentModificationException", "ClosedChannelException")

    def __init__(self, max_lines=2048):
        if max_lines < 1:
            raise ValueError("max_lines must be positive")
        self._lines = deque(maxlen=max_lines)
        self._first_issues = {}
        self._lock = threading.Lock()

    def append(self, line):
        with self._lock:
            self._lines.append(line)
            for marker in self.ISSUE_MARKERS:
                if marker in line and marker not in self._first_issues:
                    self._first_issues[marker] = line

    def __iter__(self):
        with self._lock:
            return iter(tuple(self._lines))

    def tail(self, count):
        with self._lock:
            return list(self._lines)[-count:] if count > 0 else []

    def issues(self, *markers):
        with self._lock:
            return [self._first_issues[marker] for marker in markers if marker in self._first_issues]
