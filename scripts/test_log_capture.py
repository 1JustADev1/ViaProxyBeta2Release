#!/usr/bin/env python3
"""Regression tests for bounded stress-test log capture."""

from concurrent.futures import ThreadPoolExecutor
import unittest
from unittest.mock import patch

from legacy_play_smoke import CaptureLog, open_stress_world


class CaptureLogTest(unittest.TestCase):
    def test_bounded_tail_and_sticky_diagnostics(self):
        log = CaptureLog(3)
        log.append("old LEAK: direct buffer")
        log.append("old IllegalReferenceCountException")
        log.append("old ConcurrentModificationException")
        log.append("old ClosedChannelException")
        for i in range(10000):
            log.append(f"ordinary {i}")
        self.assertEqual(list(log), ["ordinary 9997", "ordinary 9998", "ordinary 9999"])
        self.assertEqual(log.tail(2), ["ordinary 9998", "ordinary 9999"])
        self.assertEqual(log.tail(0), [])
        self.assertEqual(log.issues(*CaptureLog.ISSUE_MARKERS), [
            "old LEAK: direct buffer", "old IllegalReferenceCountException", "old ConcurrentModificationException",
            "old ClosedChannelException"
        ])
        log.append("new LEAK: second buffer")
        self.assertEqual(log.issues("LEAK:"), ["old LEAK: direct buffer"])

    def test_concurrent_writes(self):
        log = CaptureLog(10)

        def writer(worker):
            for i in range(2000):
                log.append(f"worker {worker}: {i}")
            if worker == 3:
                log.append("LEAK: from writer")

        with ThreadPoolExecutor(max_workers=8) as pool:
            list(pool.map(writer, range(8)))
        self.assertEqual(len(list(log)), 10)
        self.assertEqual(log.issues("LEAK:"), ["LEAK: from writer"])

    def test_diagnostics_do_not_hide_original_failure_or_keep_socket(self):
        class Client:
            closed = False

            def close(self):
                self.closed = True

        client = Client()

        def fail_diagnostics(error):
            self.assertIsInstance(error, TimeoutError)
            raise RuntimeError("diagnostic failure")

        with patch("legacy_play_smoke.connect_when_ready", return_value=client), \
                patch("legacy_play_smoke.handshake", side_effect=TimeoutError("original timeout")), \
                patch("sys.stderr"):
            with self.assertRaisesRegex(TimeoutError, "original timeout"):
                open_stress_world(None, 0, on_error=fail_diagnostics)
        self.assertTrue(client.closed)

    def test_invalid_capacity(self):
        with self.assertRaises(ValueError):
            CaptureLog(0)


if __name__ == "__main__":
    unittest.main()
