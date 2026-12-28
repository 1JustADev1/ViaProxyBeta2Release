#!/usr/bin/env python3
"""Framing regressions for the vanilla smoke-test client."""

import socket
import struct
import unittest

from legacy_login_smoke import beta_string
from legacy_vanilla_smoke import packet


class VanillaPacketTest(unittest.TestCase):
    def test_beta_mob_metadata_keeps_next_packet_aligned(self):
        client, server = socket.socketpair()
        try:
            client.settimeout(2)
            header = struct.pack(">ibiiibb", 42, 50, 1, 2, 3, 4, 5)
            metadata = (b"\x00\x01" + b"\x21\x00\x02" + b"\x42\x00\x00\x00\x03" +
                        b"\x63\x3f\x80\x00\x00" + b"\x84" + beta_string("mob") +
                        b"\xa5\xff\xff" + b"\xc6" + struct.pack(">iii", 1, 2, 3) + b"\x7f")
            change = struct.pack(">iBiBB", 3, 80, 2, 1, 0)
            server.sendall(b"\x18" + header + metadata + b"\x35" + change)
            packet_id, (actual_header, entries) = packet(client, True)
            self.assertEqual((packet_id, actual_header), (0x18, header))
            self.assertEqual([entry[0] for entry in entries], list(range(7)))
            self.assertEqual(entries[4][2], "mob")
            self.assertEqual(entries[5][2], (-1, b""))
            self.assertEqual(packet(client, True), (0x35, change))
        finally:
            client.close()
            server.close()

    def test_metadata_update_and_invalid_header(self):
        client, server = socket.socketpair()
        try:
            client.settimeout(2)
            server.sendall(b"\x28\x00\x00\x00\x2a\x00\x03\x7f\x28\x00\x00\x00\x2a\xe0")
            self.assertEqual(packet(client, True), (0x28, (b"\x00\x00\x00\x2a", [(0, 0, b"\x03")])))
            with self.assertRaisesRegex(AssertionError, "Invalid Beta entity metadata"):
                packet(client, True)
        finally:
            client.close()
            server.close()


if __name__ == "__main__":
    unittest.main()
