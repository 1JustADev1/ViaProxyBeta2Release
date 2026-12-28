#!/usr/bin/env python3
"""Regression tests for bounded stress-test log capture."""

from concurrent.futures import ThreadPoolExecutor
import socket
import unittest
from unittest.mock import patch
import zlib

from legacy_login_smoke import read_frame, varint
from legacy_play_smoke import CaptureLog, check_native_112_compression, open_stress_world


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

    def test_native_112_login_compression(self):
        for compressed in (False, True):
            with self.subTest(compressed=compressed):
                client, server = socket.socketpair()
                client.settimeout(2)
                server.settimeout(2)

                def mock():
                    with server:
                        self.assertTrue(read_frame(server).startswith(b"\x00" + varint(340)))
                        self.assertTrue(read_frame(server).startswith(b"\x00"))
                        packet = b"\x03" + varint(256)
                        data = b"\x02" + (b"a" * 300 if compressed else b"ok")
                        login = (varint(len(data)) + zlib.compress(data)) if compressed else (b"\x00" + data)
                        server.sendall(varint(len(packet)) + packet + varint(len(login)) + login)

                with ThreadPoolExecutor(max_workers=1) as pool, patch("legacy_play_smoke.connect_when_ready", return_value=client):
                    future = pool.submit(mock)
                    check_native_112_compression(None, 12345)
                    future.result()

    def test_invalid_capacity(self):
        with self.assertRaises(ValueError):
            CaptureLog(0)


if __name__ == "__main__":
    unittest.main()
