#!/usr/bin/env python3
"""Run scripted legacy clients against an isolated vanilla Minecraft 1.20.4 server.

Requires user-supplied server, ViaProxy and packaged plugin JARs. Creates a
throwaway offline-mode world and RCON password; all listeners are loopback-only.
The server's EULA must be accepted explicitly on the command line. This is not
a full Minecraft client and does not test online authentication or rendering.
"""

import argparse
import hashlib
import math
from pathlib import Path
import secrets
import shutil
import socket
import struct
import sys
import tempfile
import threading
import time
import zlib

import legacy_login_smoke as legacy
from legacy_play_smoke import start_capture, stop
from log_capture import CaptureLog


SERVER_SHA1 = "8dd1a28015f51b1803213892b50b7b4fc76e594d"
EYE_HEIGHT = 1.6200000047683716
ACTIVE_ALPHA_PROTOCOL = 6
FIXED_LENGTHS = {
    4: 8, 6: 12, 8: 1, 9: 0, 10: 1, 11: 33, 12: 9, 13: 41, 0x12: 5,
    0x15: 22, 0x16: 8, 0x17: 17, 0x18: 19, 0x1C: 10, 0x1D: 4, 0x1E: 4,
    0x1F: 7, 0x20: 6, 0x21: 9, 0x22: 18, 0x26: 5, 0x27: 8, 0x32: 9, 0x35: 11,
}


def ports(count):
    sockets = []
    try:
        for _ in range(count):
            sock = socket.socket()
            sock.bind(("127.0.0.1", 0))
            sockets.append(sock)
        return [sock.getsockname()[1] for sock in sockets]
    finally:
        for sock in sockets:
            sock.close()


def rcon(port, password, command):
    def send(sock, request_id, kind, value):
        payload = struct.pack("<ii", request_id, kind) + value.encode("utf-8") + b"\0\0"
        sock.sendall(struct.pack("<i", len(payload)) + payload)

    def receive(sock):
        size = struct.unpack("<i", legacy.read_exact(sock, 4))[0]
        legacy.require(10 <= size <= 65536, "Invalid RCON frame")
        payload = legacy.read_exact(sock, size)
        request_id, kind = struct.unpack("<ii", payload[:8])
        legacy.require(payload[-2:] == b"\0\0", "Invalid RCON terminator")
        return request_id, kind, payload[8:-2].decode("utf-8", errors="replace")

    with socket.create_connection(("127.0.0.1", port), timeout=10) as sock:
        send(sock, 1, 3, password)
        legacy.require(receive(sock)[:2] == (1, 2), "RCON authentication failed")
        send(sock, 2, 2, command)
        request_id, _, reply = receive(sock)
        legacy.require(request_id == 2, "Unexpected RCON response")
        return reply


def text(sock, beta):
    length = struct.unpack(">H", legacy.read_exact(sock, 2))[0]
    legacy.require(length <= 4096, "Unexpected legacy string length")
    return legacy.read_exact(sock, length * (2 if beta else 1)).decode("utf-16-be" if beta else "utf-8", errors="replace")


def slot(sock):
    item = struct.unpack(">h", legacy.read_exact(sock, 2))[0]
    return item, legacy.read_exact(sock, 3) if item >= 0 else b""


def beta_metadata(sock):
    """Read Beta 1.7 watcher entries without treating metadata as new packets."""
    entries = []
    seen = set()
    while True:
        header = legacy.read_exact(sock, 1)[0]
        if header == 0x7f:
            return entries
        kind, index = header >> 5, header & 31
        legacy.require(kind <= 6 and index not in seen, "Invalid Beta entity metadata header")
        seen.add(index)
        if kind in (0, 1, 2, 3, 6):
            value = legacy.read_exact(sock, (1, 2, 4, 4, 0, 0, 12)[kind])
        elif kind == 4:
            value = text(sock, True)
        else:
            value = slot(sock)
        entries.append((kind, index, value))


def packet(sock, beta):
    packet_id = legacy.read_exact(sock, 1)[0]
    if not beta and ((ACTIVE_ALPHA_PROTOCOL in (13, 14) and packet_id == 4) or
                     (ACTIVE_ALPHA_PROTOCOL in (1, 13, 14) and packet_id in (5, 6, 0x18)) or
                     (ACTIVE_ALPHA_PROTOCOL in (1, 2, 3, 4, 13, 14) and packet_id in (8, 9, 0x26, 0x3C)) or
                     (ACTIVE_ALPHA_PROTOCOL in (1, 2, 3, 13, 14) and packet_id in (0x1C, 0x27))):
        raise AssertionError(f"Unsupported early Alpha packet {packet_id:#x} was sent")
    if packet_id == 0:
        sock.sendall(b"\0")
        return packet_id, None
    if packet_id in (2, 3, 255):
        return packet_id, text(sock, beta)
    if packet_id == 1:
        entity = struct.unpack(">i", legacy.read_exact(sock, 4))[0]
        text(sock, beta)
        if not beta:
            text(sock, False)
        if beta or ACTIVE_ALPHA_PROTOCOL not in (1, 2, 13, 14):
            legacy.read_exact(sock, 9)
        return packet_id, entity
    if packet_id == 5 and not beta:
        inventory, count = struct.unpack(">ih", legacy.read_exact(sock, 6))
        legacy.require(0 <= count <= 256, "Unexpected Alpha inventory size")
        return packet_id, (inventory, [slot(sock) for _ in range(count)])
    if packet_id == 5:
        return packet_id, legacy.read_exact(sock, 10)
    if packet_id == 8 and beta:
        return packet_id, legacy.read_exact(sock, 2)
    if packet_id == 9 and beta:
        return packet_id, legacy.read_exact(sock, 1)
    if packet_id == 0x33:
        header = legacy.read_exact(sock, 17)
        x, y, z, width, height, depth, compressed = struct.unpack(">ihiBBBi", header)
        legacy.require((width, height, depth) == (15, 127, 15) and 0 < compressed <= 2 * 1024 * 1024,
                       "Unexpected legacy chunk bounds")
        decoder = zlib.decompressobj()
        data = decoder.decompress(legacy.read_exact(sock, compressed), 81921)
        legacy.require(decoder.eof and not decoder.unused_data and len(data) == 81920, "Invalid legacy chunk")
        return packet_id, ((x, y, z), data)
    if packet_id == 0x34:
        header = legacy.read_exact(sock, 10)
        count = struct.unpack(">H", header[8:])[0]
        return packet_id, (header, legacy.read_exact(sock, count * 4))
    if packet_id == 0x67 and beta:
        return packet_id, (legacy.read_exact(sock, 3), slot(sock))
    if packet_id == 0x68 and beta:
        window, count = struct.unpack(">Bh", legacy.read_exact(sock, 3))
        legacy.require(0 <= count <= 256, "Unexpected Beta inventory size")
        return packet_id, (window, [slot(sock) for _ in range(count)])
    if packet_id == 0x65 and beta:
        return packet_id, legacy.read_exact(sock, 1)
    if beta and packet_id == 0x18:
        return packet_id, (legacy.read_exact(sock, 19), beta_metadata(sock))
    if beta and packet_id == 0x28:
        return packet_id, (legacy.read_exact(sock, 4), beta_metadata(sock))
    if beta and packet_id in (0x15, 0x17):
        raise AssertionError(f"Unsupported Beta entity packet {packet_id:#x} in this scripted test")
    if packet_id in FIXED_LENGTHS:
        return packet_id, legacy.read_exact(sock, FIXED_LENGTHS[packet_id])
    raise AssertionError(f"Unexpected legacy packet {packet_id:#x}")


def until(sock, beta, predicate, description):
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        sock.settimeout(max(0.1, deadline - time.monotonic()))
        packet_id, value = packet(sock, beta)
        if packet_id == 255:
            raise AssertionError(f"Server disconnected client: {value}")
        if predicate(packet_id, value):
            return value
    raise AssertionError(f"Timed out waiting for {description}")


def block_update(x, y, z, block):
    return struct.pack(">iBiBB", x, y, z, block, 0)


def wait_server(run, command, expected):
    deadline = time.monotonic() + 5
    result = ""
    while time.monotonic() < deadline:
        result = run(command)
        if expected in result:
            return
        time.sleep(0.2)
    raise AssertionError(f"Server response did not contain {expected!r}: {result!r}")


def check_player(proxy, proxy_port, rcon_port, password, beta, alpha_protocol=6, beta_protocol=14):
    global ACTIVE_ALPHA_PROTOCOL
    ACTIVE_ALPHA_PROTOCOL = alpha_protocol
    legacy.NAME = f"VanillaBeta{beta_protocol}" if beta else f"VanillaAlpha{alpha_protocol}"
    string = legacy.beta_string if beta else legacy.alpha_string
    run = lambda cmd: rcon(rcon_port, password, cmd)
    with legacy.connect_when_ready(proxy_port, proxy) as client:
        if beta or alpha_protocol != 13:
            legacy.handshake(client, beta)
        legacy.login(client, beta, beta_protocol if beta else alpha_protocol)
        entity = until(client, beta, lambda i, _: i == 1, "login")
        position = until(client, beta, lambda i, _: i == 0x0D, "initial position")
        x, eye, stance, z, yaw, pitch, _ = struct.unpack(">ddddff?", position)
        legacy.require(math.isclose(x, .5) and math.isclose(z, .5) and math.isclose(eye, 64 + EYE_HEIGHT)
                       and math.isclose(stance, eye), "Unexpected initial position")
        # Legacy clients answer the server's initial position before moving.
        client.sendall(b"\x0d" + struct.pack(">ddddff?", x, eye - EYE_HEIGHT, eye, z, yaw, pitch, False))
        chunk = until(client, beta, lambda i, v: i == 0x33 and v[0] == (0, 0, 0), "spawn chunk")
        legacy.require(chunk[1][(1 << 11) | (1 << 7) | 63] == 1, "Spawn platform was missing from chunk")

        client.sendall(b"\x0b" + struct.pack(">dddd?", 2.5, 64, 64 + EYE_HEIGHT, 2.5, True))
        client.sendall(b"\x03" + string("hello vanilla"))
        until(client, beta, lambda i, v: i == 3 and "hello vanilla" in v, "chat echo")
        wait_server(run, f"data get entity {legacy.NAME} Pos", "[2.5d, 64.0d, 2.5d]")

        # Reset before each client so the actual server must send a change.
        run("setblock 3 64 2 minecraft:air")
        legacy.require("Changed" in run("setblock 3 64 2 minecraft:stone"), "Could not set stone")
        until(client, beta, lambda i, v: i == 0x35 and v == block_update(3, 64, 2, 1), "stone update")
        # A real client swings while starting to dig; Beta2Release uses this
        # animation to avoid treating the dig as abandoned on the next tick.
        client.sendall(b"\x12" + struct.pack(">iB", entity, 1) + b"\x0e" + struct.pack(">BiBiB", 0, 3, 64, 2, 1))
        until(client, beta, lambda i, v: i == 0x35 and v == block_update(3, 64, 2, 0), "block destruction")
        legacy.require("Test passed" in run("execute if block 3 64 2 minecraft:air"), "Server did not destroy the block")

        if beta or alpha_protocol not in (1, 13, 14):
            run(f"item replace entity {legacy.NAME} hotbar.0 with minecraft:stone 16")
            if beta:
                until(client, beta, lambda i, v: i == 0x67 and v[0] == b"\x00\x00\x24" and v[1][0] == 1, "hotbar")
                client.sendall(b"\x10" + struct.pack(">h", 0))
                client.sendall(b"\x0f" + struct.pack(">iBiBhBh", 3, 63, 2, 1, 1, 16, 0))
            else:
                until(client, beta, lambda i, v: i == 5 and v[0] == -1 and v[1][0][0] == 1, "inventory")
                # Alpha's decompiled client sends zero in this field, not its entity ID.
                client.sendall(b"\x10" + struct.pack(">ih", 0, 1))
                client.sendall(b"\x0f" + struct.pack(">hiBiB", 1, 3, 63, 2, 1))
            until(client, beta, lambda i, v: i == 0x35 and v == block_update(3, 64, 2, 1), "block placement")
            legacy.require("Test passed" in run("execute if block 3 64 2 minecraft:stone"), "Server did not place the block")

        run(f"execute as {legacy.NAME} at @s run tp @s ~1 ~ ~")
        position = until(client, beta, lambda i, _: i == 0x0D, "relative teleport")
        x, eye, stance, z, yaw, pitch, ground = struct.unpack(">ddddff?", position)
        legacy.require(math.isclose(x, 3.5) and math.isclose(z, 2.5) and math.isclose(eye, 64 + EYE_HEIGHT)
                       and math.isclose(stance, eye), "Incorrect relative teleport")
        # Real legacy clients acknowledge the position with feet and eye Y.
        client.sendall(b"\x0d" + struct.pack(">ddddff?", x, eye - EYE_HEIGHT, eye, z, yaw, pitch, ground))
        wait_server(run, f"data get entity {legacy.NAME} Pos", "[3.5d, 64.0d, 2.5d]")

        # Y=0 is valid but the upstream movement cache previously ignored it.
        run(f"tp {legacy.NAME} 3.5 0 2.5")
        position = until(client, beta, lambda i, _: i == 0x0D, "Y=0 teleport")
        x, eye, _, z, yaw, pitch, ground = struct.unpack(">ddddff?", position)
        client.sendall(b"\x0d" + struct.pack(">ddddff?", x, eye - EYE_HEIGHT, eye, z, yaw, pitch, ground))
        # Let the vanilla server advance its teleport/movement bookkeeping tick
        # before sending a new move, as an interactive client naturally would.
        time.sleep(0.25)
        client.sendall(b"\x0b" + struct.pack(">dddd?", 2.5, 0, EYE_HEIGHT, 2.5, False))
        client.sendall(b"\x03" + string("zero barrier"))
        until(client, beta, lambda i, v: i == 3 and "zero barrier" in v, "Y=0 movement barrier")
        wait_server(run, f"data get entity {legacy.NAME} Pos", "[2.5d, 0.0d, 2.5d]")
        run(f"execute as {legacy.NAME} at @s run tp @s ~1 ~ ~")
        position = until(client, beta, lambda i, _: i == 0x0D, "relative Y=0 teleport")
        x, eye, _, z, _, _, _ = struct.unpack(">ddddff?", position)
        legacy.require(math.isclose(x, 3.5) and math.isclose(eye, EYE_HEIGHT) and math.isclose(z, 2.5),
                       "Relative teleport used stale Y=0 movement")
        if not beta and alpha_protocol in (1, 2, 3, 4, 13, 14):
            # This old client has no health or respawn packets. Death must
            # produce a readable disconnect rather than an unknown packet or
            # a silently desynchronized session.
            run("gamerule keepInventory true")
            run(f"kill {legacy.NAME}")
            for _ in range(200):
                packet_id, value = packet(client, beta)
                if packet_id == 255:
                    legacy.require("death or respawn" in value, "Missing early Alpha death explanation")
                    legacy.require(client.recv(1) == b"", "Early Alpha death did not close the socket")
                    break
            else:
                raise AssertionError("Early Alpha death disconnect was not received")
        if beta and beta_protocol == 14:
            # The Beta client replaces its world only when the dimension byte
            # changes. Exercise a real world transition, chunk load and update.
            reply = run(f"execute in minecraft:the_nether run tp {legacy.NAME} 0.5 80 0.5")
            legacy.require("Teleported" in reply, f"Could not enter the Nether: {reply}")
            until(client, True, lambda i, v: i == 9 and v == b"\xff", "Nether respawn")
            until(client, True, lambda i, v: i == 0x33 and v[0] == (0, 0, 0), "Nether chunk")
            run("execute in minecraft:the_nether run setblock 3 80 2 minecraft:air")
            run("execute in minecraft:the_nether run setblock 3 80 2 minecraft:stone")
            until(client, True, lambda i, v: i == 0x35 and v == block_update(3, 80, 2, 1), "Nether block update")
            print("Beta-format protocol 14: real Nether respawn, chunk and block update passed")
        inventory_result = ", inventory, placement" if beta or alpha_protocol not in (1, 13, 14) else " (inventory and placement unsupported)"
        label = f"Beta-format protocol {beta_protocol} (synthetic)" if beta else f"Alpha protocol {alpha_protocol}"
        print(f"{label}: join, chunks, chat, movement, dig{inventory_result}, relative teleport and Y=0 passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server", required=True, type=Path, help="Official Minecraft 1.20.4 server JAR")
    parser.add_argument("--viaproxy", required=True, type=Path, help="ViaProxy JAR")
    parser.add_argument("--plugin", required=True, type=Path, help="Packaged plugin JAR")
    parser.add_argument("--java", default="java", help="Java 21+ executable")
    parser.add_argument("--accept-eula", action="store_true", help="I have read and agree to https://aka.ms/MinecraftEULA")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("Running the official server requires --accept-eula; read https://aka.ms/MinecraftEULA first")
    java = shutil.which(args.java)
    if java is None:
        parser.error("Java executable was not found")
    server = args.server.resolve(strict=True)
    viaproxy = args.viaproxy.resolve(strict=True)
    plugin = args.plugin.resolve(strict=True)
    digest = hashlib.sha1()
    with server.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    legacy.require(digest.hexdigest() == SERVER_SHA1, "Server JAR is not the expected official 1.20.4 JAR")
    server_port, rcon_port, proxy_port = ports(3)
    password = secrets.token_hex(16)
    server_lines, via_lines = CaptureLog(), CaptureLog()
    server_ready, via_ready = threading.Event(), threading.Event()
    with tempfile.TemporaryDirectory(prefix="b2r-vanilla-smoke-") as directory:
        root = Path(directory)
        game = root / "server"
        proxy_root = root / "proxy"
        game.mkdir()
        language = proxy_root / "plugins" / "Beta2Release" / "lang"
        language.mkdir(parents=True)
        shutil.copyfile(plugin, proxy_root / "plugins" / "plugin-under-test.jar")
        (language / "en_us.lang").write_text("chat.type.text=<%s> %s\nmultiplayer.player.joined=%s joined the game\n", encoding="utf-8")
        (proxy_root / "viabedrock.yml").write_text("translate-resource-packs: false\n", encoding="utf-8")
        (game / "eula.txt").write_text("eula=true\n", encoding="utf-8")
        (game / "server.properties").write_text(
            f"server-ip=127.0.0.1\nserver-port={server_port}\nonline-mode=false\nenforce-secure-profile=false\n"
            f"enable-rcon=true\nrcon.port={rcon_port}\nrcon.password={password}\n"
            "level-type=minecraft:flat\ngenerate-structures=false\nview-distance=2\nsimulation-distance=2\n"
            'generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains"}\n'
            "spawn-protection=0\ngamemode=creative\ndifficulty=peaceful\nallow-flight=true\n"
            "spawn-animals=false\nspawn-monsters=false\n", encoding="utf-8")
        server_process = server_reader = via = via_reader = None
        try:
            server_process, server_reader = start_capture(
                [java, "-Xms256M", "-Xmx768M", "-XX:ActiveProcessorCount=2", "-jar", str(server), "nogui"],
                game, lambda line: "RCON running on " in line, server_lines, server_ready)
            legacy.require(server_ready.wait(180), "Vanilla server did not start within 180 seconds")
            run = lambda cmd: rcon(rcon_port, password, cmd)
            legacy.require("Successfully filled" in run("fill -8 63 -8 8 63 8 minecraft:stone"), "Could not create platform")
            run("setworldspawn 0 64 0")
            run("gamerule spawnRadius 0")
            command = [java, "-Xms128M", "-Xmx768M", "-XX:ActiveProcessorCount=2", "-Djava.awt.headless=true",
                       "-Db2r.experimentalAlpha=true", "-jar", str(viaproxy), "cli", "--bind-address", f"127.0.0.1:{proxy_port}",
                       "--backend-address", f"127.0.0.1:{server_port}", "--backend-version", "1.20.4"]
            via, via_reader = start_capture(command, proxy_root, lambda line: "Binding proxy server to " in line, via_lines, via_ready)
            legacy.require(via_ready.wait(60), "ViaProxy did not start within 60 seconds")
            check_player(via, proxy_port, rcon_port, password, False, 13)
            check_player(via, proxy_port, rcon_port, password, False, 14)
            check_player(via, proxy_port, rcon_port, password, False, 1)
            check_player(via, proxy_port, rcon_port, password, False, 2)
            check_player(via, proxy_port, rcon_port, password, False, 3)
            check_player(via, proxy_port, rcon_port, password, False, 4)
            check_player(via, proxy_port, rcon_port, password, False, 5)
            check_player(via, proxy_port, rcon_port, password, False, 6)
            check_player(via, proxy_port, rcon_port, password, True, beta_protocol=13)
            check_player(via, proxy_port, rcon_port, password, True)
        except Exception:
            print("\nFirst detected ViaProxy issues:\n" + "\n".join(via_lines.issues(*CaptureLog.ISSUE_MARKERS)), file=sys.stderr)
            print("\nLast ViaProxy log lines:\n" + "\n".join(via_lines.tail(80)), file=sys.stderr)
            print("\nLast vanilla server log lines:\n" + "\n".join(server_lines.tail(80)), file=sys.stderr)
            raise
        finally:
            if via is not None:
                stop(via, via_reader)
            if server_process is not None:
                stop(server_process, server_reader)


if __name__ == "__main__":
    main()
