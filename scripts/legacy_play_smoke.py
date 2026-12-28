#!/usr/bin/env python3
"""Test a synthetic legacy join, movement and chat through ViaProxy to 1.20.4.

Requires the optional Node dependencies in scripts/play_mock. Both the mock
backend and ViaProxy bind to loopback, and both are stopped after the test.
This exercises selected packets only; it is not a full client or game server.
"""

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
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
import time
import traceback
import zlib

from legacy_login_smoke import ANSI, alpha_string, beta_string, buffer_varint, connect_when_ready, handshake, legacy_message, login, next_packet_id, read_exact, read_frame, require, varint
from log_capture import CaptureLog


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


def check_native_112_compression(process, proxy_port):
    """An ordinary 1.12.2 client must retain ViaProxy's compression setting."""
    def text(value):
        encoded = value.encode("utf-8")
        return varint(len(encoded)) + encoded

    def frame(payload):
        return varint(len(payload)) + payload

    with connect_when_ready(proxy_port, process) as client:
        handshake_packet = b"\x00" + varint(340) + text("127.0.0.1") + struct.pack(">H", proxy_port) + b"\x02"
        client.sendall(frame(handshake_packet) + frame(b"\x00" + text("ModernSmoke")))
        packet = read_frame(client)
        packet_id, offset = buffer_varint(packet)
        threshold, offset = buffer_varint(packet, offset)
        require(packet_id == 3 and threshold == 256 and offset == len(packet),
                f"Native 1.12.2 frontend did not negotiate its configured compression: {packet!r}")
        payload = read_frame(client)
        uncompressed_length, offset = buffer_varint(payload)
        if uncompressed_length:
            require(uncompressed_length <= 1024 * 1024, "Oversized native 1.12.2 login packet")
            decompressor = zlib.decompressobj()
            data = decompressor.decompress(payload[offset:], uncompressed_length + 1)
            require(decompressor.eof and not decompressor.unused_data and not decompressor.unconsumed_tail
                    and len(data) == uncompressed_length, "Invalid compressed native 1.12.2 login packet")
        else:
            data = payload[offset:]
        packet_id, _ = buffer_varint(data)
        require(packet_id == 2, f"Native 1.12.2 login did not succeed: packet {packet_id}")
    print("Native 1.12.2 frontend compression and login passed")


STRESS_NAMES = ("net.raphimc.b2rplugin.session.ViaProxyBetaSession",
                "net.raphimc.b2rplugin.session.SessionPlayerCache",
                "net.raphimc.b2rplugin.world.AdaptiveBlockChunk",
                "com.github.dirtpowered.betatorelease.data.entity.EntityPlayer",
                "net.raphimc.b2rplugin.alpha.Alpha126GameplayBridge")


def stress_histogram(process, jcmd):
    result = subprocess.run([jcmd, str(process.pid), "GC.class_histogram"], capture_output=True,
                            text=True, timeout=90, check=True)
    counts = dict.fromkeys(STRESS_NAMES, 0)
    total_bytes = None
    for line in result.stdout.splitlines():
        match = re.match(r"\s*\d+:\s+(\d+)\s+\d+\s+(\S+)", line)
        if match and match.group(2).split("/")[0] in counts:
            counts[match.group(2).split("/")[0]] += int(match.group(1))
        total = re.match(r"\s*Total\s+\d+\s+(\d+)", line)
        if total:
            total_bytes = int(total.group(1))
    require(total_bytes is not None, "Heap histogram has no total")
    return counts, total_bytes


def open_stress_world(process, proxy_port, name="LegacySmoke", beta=True, protocol=14, on_error=None):
    client = connect_when_ready(proxy_port, process)
    try:
        if beta or protocol != 13:
            handshake(client, beta, name)
        login(client, beta, protocol, name=name)
        require(next_packet_id(client) == 1, "Stress login missing")
        read_exact(client, 4)
        read_empty_string(client)
        if not beta:
            read_empty_string(client)
        if beta or protocol not in (1, 2, 13, 14):
            read_exact(client, 9)
        require(next_packet_id(client) == 0x0D, "Stress position missing")
        read_exact(client, 41)
        string = beta_string if beta else alpha_string
        client.sendall(b"\x03" + string("stress world"))
        for x in range(16):
            require(next_packet_id(client) == 0x32, "Stress chunk allocation missing")
            require(struct.unpack(">ii?", read_exact(client, 9)) == (x, 0, True), "Wrong stress chunk allocation")
            require(next_packet_id(client) == 0x33, "Stress chunk missing")
            header = read_exact(client, 17)
            chunk_x, _, chunk_z, _, _, _, compressed_length = struct.unpack(">ihiBBBi", header)
            require((chunk_x, chunk_z) == (x * 16, 0) and 0 < compressed_length <= 1024 * 1024,
                    "Invalid stress chunk")
            read_exact(client, compressed_length)
        require(legacy_message(client, beta) == (3, "players-ok"), "Stress player list barrier missing")
        return client
    except BaseException as error:
        try:
            if on_error is not None:
                try:
                    on_error(error)
                except Exception as diagnostic_error:
                    print(f"SOAK diagnostics failed: {diagnostic_error!r}", file=sys.stderr, flush=True)
        finally:
            client.close()
        raise


def world_stress(process, proxy_port, count, jcmd, via_lines):
    time.sleep(2)
    before, _ = stress_histogram(process, jcmd)
    client = open_stress_world(process, proxy_port)
    try:
        live, _ = stress_histogram(process, jcmd)
        require(live[STRESS_NAMES[0]] >= before[STRESS_NAMES[0]] + 1 and live[STRESS_NAMES[1]] >= before[STRESS_NAMES[1]] + 1
                and live[STRESS_NAMES[2]] >= before[STRESS_NAMES[2]] + 16 and live[STRESS_NAMES[3]] >= before[STRESS_NAMES[3]] + 64,
                f"Stress session did not retain the expected live world and tab list: {before}, {live}")
    finally:
        client.close()
    for _ in range(count):
        with open_stress_world(process, proxy_port):
            pass
    time.sleep(3)
    after, _ = stress_histogram(process, jcmd)
    print(f"Loaded-world heap objects after GC: before={before}, live={live}, after={after}")
    require(all(after[name] <= before[name] + 3 for name in STRESS_NAMES), "World/session objects grew after disconnect stress")
    require(not via_lines.issues("LEAK:", "IllegalReferenceCountException"),
            "Netty leak or invalid reference count reported")
    print(f"Loaded-world disconnect stress passed: {count + 1} sessions with 16 chunks and 64 player-list entries each")


def soak_stress(process, proxy_port, seconds, clients, sample_seconds, jcmd, via_lines):
    # Each batch is fully drained before sampling, making post-GC comparisons
    # meaningful even though the sessions within a batch overlap in time.
    def sample(label, sessions, start):
        time.sleep(2)  # allow channel-close callbacks to complete
        counts, heap_bytes = stress_histogram(process, jcmd)
        status = {}
        for line in Path(f"/proc/{process.pid}/status").read_text().splitlines():
            if line.startswith(("VmRSS:", "Threads:")):
                key, value = line.split(":", 1)
                status[key] = int(value.strip().split()[0])
        native = subprocess.run([jcmd, str(process.pid), "VM.native_memory", "summary", "scale=KB"],
                                capture_output=True, text=True, timeout=60, check=True)
        native_total = re.search(r"Total: reserved=\d+KB, committed=(\d+)KB", native.stdout)
        require(native_total is not None, "Native memory tracking summary unavailable")
        snapshot = {"phase": label, "elapsed_s": round(time.monotonic() - start, 1), "sessions": sessions,
                    "heap_live_bytes": heap_bytes, "rss_kib": status.get("VmRSS"), "threads": status.get("Threads"),
                    "native_committed_kib": int(native_total.group(1)), "classes": counts}
        print("SOAK " + json.dumps(snapshot, sort_keys=True), flush=True)
        return snapshot

    dump_started = threading.Event()
    dump_lock = threading.Lock()

    def diagnose_timeout(error, name):
        if not isinstance(error, TimeoutError):
            return
        with dump_lock:
            if dump_started.is_set():
                return
            dump_started.set()
        try:
            result = subprocess.run([jcmd, str(process.pid), "Thread.print"], capture_output=True,
                                    text=True, timeout=15, check=False)
            print(f"SOAK thread dump for {name} (jcmd exit {result.returncode}):\n"
                  f"{result.stdout}{result.stderr}", file=sys.stderr, flush=True)
        except (OSError, subprocess.SubprocessError) as dump_error:
            print(f"SOAK thread dump failed: {dump_error!r}", file=sys.stderr, flush=True)

    def session(worker, sequence, ready, release):
        # Rotate through all implemented Alpha protocol numbers as well as
        # Beta 1.7.3 and the synthetic Beta-format protocol 13 probe.
        layouts = ((True, 14), (False, 13), (False, 14), (False, 1), (False, 2),
                   (False, 3), (False, 4), (False, 5), (False, 6), (True, 13))
        beta, protocol = layouts[(worker + sequence * clients) % len(layouts)]
        name = f"Soak{worker:02d}{sequence % 100000:05d}"
        try:
            with open_stress_world(process, proxy_port, name, beta, protocol,
                                   on_error=lambda error: diagnose_timeout(error, name)):
                ready.wait(timeout=60)
                require(release.wait(60), "Soak batch release timed out")
        except BaseException as error:
            print(f"SOAK worker {name} protocol {'Beta' if beta else 'Alpha'} {protocol}: {error!r}", file=sys.stderr, flush=True)
            if not isinstance(error, threading.BrokenBarrierError):
                traceback.print_exc()
            ready.abort()
            raise

    start = time.monotonic()
    baseline = sample("baseline", 0, start)

    def drained_sample(label, sessions):
        # Disconnect callbacks can still be queued on a busy Netty event loop.
        # Retry, but never accept persistent session/cache objects as noise.
        for attempt in range(3):
            result = sample(label if attempt == 0 else f"{label}-retry{attempt}", sessions, start)
            if all(result["classes"][name] <= baseline["classes"][name] for name in STRESS_NAMES):
                return result
        raise AssertionError(f"Session/world cache objects remained after drained soak: {result['classes']}")

    sessions = 0
    next_sample = start + sample_seconds
    with ThreadPoolExecutor(max_workers=clients) as pool:
        while time.monotonic() - start < seconds:
            ready = threading.Barrier(clients + 1)
            release = threading.Event()
            futures = [pool.submit(session, worker, sessions // clients, ready, release) for worker in range(clients)]
            try:
                ready.wait(timeout=60)
                if sessions == 0:
                    live, _ = stress_histogram(process, jcmd)
                    require(live[STRESS_NAMES[0]] >= baseline["classes"][STRESS_NAMES[0]] + clients
                            and live[STRESS_NAMES[2]] >= baseline["classes"][STRESS_NAMES[2]] + clients * 16
                            and live[STRESS_NAMES[3]] >= baseline["classes"][STRESS_NAMES[3]] + clients * 64,
                            f"Concurrent soak worlds were not all active: {live}")
                    print("SOAK live=" + json.dumps(live, sort_keys=True), flush=True)
            finally:
                release.set()
            for future in futures:
                future.result()
            sessions += clients
            if time.monotonic() >= next_sample:
                drained_sample("drained", sessions)
                next_sample = time.monotonic() + sample_seconds
    final = drained_sample("final", sessions)
    require(sessions >= clients, "Soak ended without completing a concurrent batch")
    require(not via_lines.issues("LEAK:", "IllegalReferenceCountException", "ConcurrentModificationException"),
            "Leak, invalid reference count, or concurrent modification in soak logs")
    print(f"Mixed Alpha/Beta soak passed: {sessions} sessions in {final['elapsed_s']} seconds, {clients} concurrent clients", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--viaproxy", required=True, type=Path, help="Path to ViaProxy JAR")
    parser.add_argument("--plugin", required=True, type=Path, help="Path to packaged plugin JAR")
    parser.add_argument("--java", default="java", help="Java 21+ executable")
    parser.add_argument("--node", default="node", help="Node.js 22+ executable")
    parser.add_argument("--world-stress", type=int, default=0, help="Run additional loaded-world disconnect cycles")
    parser.add_argument("--soak-seconds", type=int, default=0, help="Run a timed concurrent mixed Alpha/Beta soak")
    parser.add_argument("--soak-clients", type=int, default=6, help="Simultaneous clients per soak batch (1–16)")
    parser.add_argument("--soak-sample-seconds", type=int, default=30, help="Minimum interval between drained heap samples")
    parser.add_argument("--jcmd", help="JDK jcmd executable, required for world-stress and soak tests")
    args = parser.parse_args()
    if (args.world_stress < 0 or args.soak_seconds < 0 or not 1 <= args.soak_clients <= 16
            or args.soak_sample_seconds < 5 or (args.world_stress or args.soak_seconds) and not args.jcmd):
        parser.error("Stress durations/counts must be nonnegative, clients 1–16, sample interval at least 5s, and --jcmd supplied")
    java = shutil.which(args.java)
    node = shutil.which(args.node)
    if java is None or node is None:
        parser.error("Java or Node executable was not found")
    viaproxy = args.viaproxy.resolve(strict=True)
    plugin = args.plugin.resolve(strict=True)
    mock_dir = Path(__file__).resolve().parent / "play_mock"
    if not (mock_dir / "node_modules" / "minecraft-protocol").is_dir():
        parser.error("Install the optional backend with: npm ci --prefix scripts/play_mock --ignore-scripts")
    via_lines, mock_lines = CaptureLog(), CaptureLog()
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
            command = [java, "-XX:NativeMemoryTracking=summary", "-Djava.awt.headless=true", "-Dio.netty.leakDetection.level=paranoid", "-Db2r.experimentalAlpha=true", "-jar", str(viaproxy),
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
            check_native_112_compression(via, proxy_port)
            if args.world_stress:
                world_stress(via, proxy_port, args.world_stress, args.jcmd, via_lines)
            if args.soak_seconds:
                soak_stress(via, proxy_port, args.soak_seconds, args.soak_clients, args.soak_sample_seconds, args.jcmd, via_lines)
        except Exception:
            print("\nFirst detected ViaProxy issues:\n" + "\n".join(via_lines.issues(*CaptureLog.ISSUE_MARKERS)), file=sys.stderr)
            print("\nLast ViaProxy log lines:\n" + "\n".join(via_lines.tail(80)), file=sys.stderr)
            print("\nMock backend log:\n" + "\n".join(mock_lines.tail(80)), file=sys.stderr)
            raise
        finally:
            if via is not None:
                stop(via, via_reader)
            stop(mock, mock_reader)


if __name__ == "__main__":
    main()
