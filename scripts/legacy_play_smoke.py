#!/usr/bin/env python3
"""Test a synthetic legacy join, movement and chat through ViaProxy to 1.20.4.

Requires the optional Node dependencies in scripts/play_mock. Both the mock
backend and ViaProxy bind to loopback, and both are stopped after the test.
This exercises selected packets only; it is not a full client or game server.
"""

import argparse
import math
from pathlib import Path
import re
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import zlib

from legacy_login_smoke import ANSI, alpha_string, beta_string, connect_when_ready, handshake, legacy_message, login, next_packet_id, read_exact, require


def start_capture(command, directory, trigger, lines, ready):
    process = subprocess.Popen(command, cwd=directory, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                               text=True, encoding="utf-8", errors="replace", bufsize=1)

    def collect():
        for line in process.stdout:
            clean = ANSI.sub("", line).rstrip()
            lines.append(clean)
            if trigger(clean):
                ready.set()

    reader = threading.Thread(target=collect, daemon=True)
    reader.start()
    return process, reader


def stop(process, reader):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=8)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=8)
    reader.join(timeout=2)
    process.stdout.close()


def read_empty_string(client):
    require(read_exact(client, 2) == b"\x00\x00", "Unexpected player name in legacy login response")


def check_play(process, proxy_port, beta, alpha_protocol=6, beta_protocol=14):
    with connect_when_ready(proxy_port, process) as client:
        if beta or alpha_protocol != 13:
            handshake(client, beta)
        login(client, beta, beta_protocol if beta else alpha_protocol)
        require(next_packet_id(client) == 0x01, "Legacy login response was not received")
        entity_id = struct.unpack(">i", read_exact(client, 4))[0]
        require(entity_id == 42, "Wrong player entity ID")
        read_empty_string(client)
        if not beta:
            read_empty_string(client)  # Alpha's extra password field.
        if beta or alpha_protocol not in (1, 2, 13, 14):
            seed, dimension = struct.unpack(">qb", read_exact(client, 9))
            require(seed != 0 and dimension == 0, "Wrong world seed or dimension")

        require(next_packet_id(client) == 0x0D, "Initial legacy position was not received")
        x, y, stance, z, yaw, pitch, on_ground = struct.unpack(">ddddff?", read_exact(client, 41))
        require(x == 0 and z == 0 and math.isclose(y, 66.62, abs_tol=0.001)
                and math.isclose(stance, y, abs_tol=0.001) and yaw == 0 and pitch == 0 and not on_ground,
                "Incorrect initial position")

        # The mock replies only if it sees these exact values in a modern
        # serverbound movement packet. Its Russian chat exercises the reverse path.
        client.sendall(b"\x0b" + struct.pack(">dddd?", 12.5, 71, 72.62, -3, True))
        packet_id, message = legacy_message(client, beta)
        require((packet_id, message) == (3, "Privet, chay!"), f"Movement or translated chat did not arrive: {packet_id:#x} {message!r}")
        string = beta_string if beta else alpha_string
        client.sendall(b"\x03" + string("hello modern"))
        require(legacy_message(client, beta) == (3, "chat-ok"), "Serverbound chat did not arrive")

        if beta:
            actions = b"\x13" + struct.pack(">iB", 42, 1) + b"\x13" + struct.pack(">iB", 42, 2)
        else:
            # Alpha must not be able to perform another entity's sneak action.
            client.sendall(b"\x12" + struct.pack(">iB", 43, 104) + b"\x03" + string("sneak barrier"))
            require(legacy_message(client, beta) == (3, "sneak-safe"), "Foreign entity action was forwarded")
            actions = b"\x12" + struct.pack(">iB", 42, 104) + b"\x12" + struct.pack(">iB", 42, 105)
        if not beta and alpha_protocol == 4:
            # 1.2.2 interaction has only two entity IDs and no action byte.
            # It must be dropped without consuming the following chat frame.
            client.sendall(b"\x07" + struct.pack(">ii", 42, 43) + b"\x03" + string("interaction barrier"))
            require(legacy_message(client, beta) == (3, "interaction-safe"), "Short interaction was forwarded or misframed")
        client.sendall(actions)
        require(legacy_message(client, beta) == (3, "sneak-ok"), "Sneak transitions did not arrive")

        start = b"\x0e" + struct.pack(">BiBiB", 0, 1, 64, 2, 5)
        finish = b"\x0e" + struct.pack(">BiBiB", 2 if beta else 3, 1, 64, 2, 5)
        if beta:
            client.sendall(start + finish)
        else:
            progress = b"\x0e" + struct.pack(">BiBiB", 1, 1, 64, 2, 5)
            abort = b"\x0e" + struct.pack(">BiBiB", 2, 1, 64, 2, 5)
            client.sendall(start + progress + abort + b"\x03" + string("dig barrier"))
            require(legacy_message(client, beta) == (3, "dig-safe"), "An aborted dig was forwarded as a finish")
            client.sendall(finish)
        require(legacy_message(client, beta) == (3, "dig-ok"), "Dig transitions did not arrive")

        client.sendall(b"\x03" + string("world please"))
        require(next_packet_id(client) == 0x32, "Chunk allocation packet was not received")
        require(struct.unpack(">ii?", read_exact(client, 9)) == (0, 0, True), "Incorrect chunk allocation")
        require(next_packet_id(client) == 0x33, "Full chunk packet was not received")
        chunk_x, chunk_y, chunk_z, width, height, depth, compressed_length = struct.unpack(">ihiBBBi", read_exact(client, 17))
        require((chunk_x, chunk_y, chunk_z, width, height, depth) == (0, 0, 0, 15, 127, 15), "Incorrect chunk bounds")
        require(0 < compressed_length <= 1024 * 1024, "Incorrect compressed chunk length")
        decompressor = zlib.decompressobj()
        chunk = decompressor.decompress(read_exact(client, compressed_length), 81921)
        require(decompressor.eof and not decompressor.unused_data and len(chunk) == 81920
                and chunk[:32768] == bytes(32768), "Incorrect all-air chunk data")
        require(next_packet_id(client) == 0x35, "Block update was not received")
        require(struct.unpack(">iBiBB", read_exact(client, 11)) == (1, 64, 2, 1, 0), "Incorrect stone block update")
        client.sendall(b"\x03" + string("multi please"))
        require(next_packet_id(client) == 0x34, "Multi-block update was not received")
        chunk_x, chunk_z, count = struct.unpack(">iiH", read_exact(client, 10))
        payload = read_exact(client, count * 4)
        coordinates = struct.unpack(">" + "H" * count, payload[:count * 2])
        ids = payload[count * 2:count * 3]
        require((chunk_x, chunk_z, count) == (0, 0, 2) and coordinates == (0x2240, 0x3240) and ids == bytes((64, 1)),
                f"Incorrect multi-block records: {coordinates} {ids}")
        require(legacy_message(client, beta) == (3, "multi-ok"), "Multi-block barrier was not received")
        client.sendall(b"\x03" + string("high please"))
        require(legacy_message(client, beta) == (3, "high-ok"), "Out-of-height block update was not filtered")
        label = f"Beta-format protocol {beta_protocol} (synthetic)" if beta else f"Alpha protocol {alpha_protocol}"
        print(f"{label} join, movement, chat, sneak, dig and world passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--viaproxy", required=True, type=Path, help="Path to ViaProxy JAR")
    parser.add_argument("--plugin", required=True, type=Path, help="Path to packaged plugin JAR")
    parser.add_argument("--java", default="java", help="Java 21+ executable")
    parser.add_argument("--node", default="node", help="Node.js 22+ executable")
    args = parser.parse_args()
    java = shutil.which(args.java)
    node = shutil.which(args.node)
    if java is None or node is None:
        parser.error("Java or Node executable was not found")
    viaproxy = args.viaproxy.resolve(strict=True)
    plugin = args.plugin.resolve(strict=True)
    mock_dir = Path(__file__).resolve().parent / "play_mock"
    if not (mock_dir / "node_modules" / "minecraft-protocol").is_dir():
        parser.error("Install the optional backend with: npm ci --prefix scripts/play_mock --ignore-scripts")
    via_lines, mock_lines = [], []
    via_ready, mock_ready = threading.Event(), threading.Event()

    with tempfile.TemporaryDirectory(prefix="b2r-play-smoke-") as directory:
        root = Path(directory)
        plugins = root / "plugins"
        plugins.mkdir()
        shutil.copyfile(plugin, plugins / "plugin-under-test.jar")
        language = plugins / "Beta2Release" / "lang"
        language.mkdir(parents=True)
        (language / "en_us.lang").write_text("# intentionally empty test language\n", encoding="utf-8")
        (root / "viabedrock.yml").write_text("translate-resource-packs: false\n", encoding="utf-8")
        mock, mock_reader = start_capture([node, str(mock_dir / "server.js")], root,
                                          lambda line: line.startswith("LISTEN "), mock_lines, mock_ready)
        via, via_reader = None, None
        try:
            require(mock_ready.wait(20), "Mock backend did not start within 20 seconds")
            match = next((re.fullmatch(r"LISTEN (\d+)", line) for line in mock_lines if line.startswith("LISTEN ")), None)
            require(match is not None, "Mock backend did not report its port")
            backend_port = int(match.group(1))
            with socket.socket() as reservation:
                reservation.bind(("127.0.0.1", 0))
                proxy_port = reservation.getsockname()[1]
            command = [java, "-Djava.awt.headless=true", "-Db2r.experimentalAlpha=true", "-jar", str(viaproxy),
                       "cli", "--bind-address", f"127.0.0.1:{proxy_port}", "--backend-address", f"127.0.0.1:{backend_port}",
                       "--backend-version", "1.20.4"]
            via, via_reader = start_capture(command, root, lambda line: "Binding proxy server to " in line,
                                            via_lines, via_ready)
            require(via_ready.wait(45), "ViaProxy did not start within 45 seconds")
            check_play(via, proxy_port, False, 13)
            check_play(via, proxy_port, False, 14)
            check_play(via, proxy_port, False, 1)
            check_play(via, proxy_port, False, 2)
            check_play(via, proxy_port, False, 3)
            check_play(via, proxy_port, False, 4)
            check_play(via, proxy_port, False, 5)
            check_play(via, proxy_port, False, 6)
            check_play(via, proxy_port, True, beta_protocol=13)
            check_play(via, proxy_port, True)
        except Exception:
            print("\nLast ViaProxy log lines:\n" + "\n".join(via_lines[-80:]), file=sys.stderr)
            print("\nMock backend log:\n" + "\n".join(mock_lines[-80:]), file=sys.stderr)
            raise
        finally:
            if via is not None:
                stop(via, via_reader)
            stop(mock, mock_reader)


if __name__ == "__main__":
    main()
