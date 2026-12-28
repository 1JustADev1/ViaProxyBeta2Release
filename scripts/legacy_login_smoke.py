#!/usr/bin/env python3
"""Exercise legacy login through a supplied ViaProxy/plugin JAR using a mock backend.

This is an optional network integration smoke test, not a game server or client.
Both listening sockets are restricted to loopback. ViaProxy and the plugin run
in an isolated temporary directory and are stopped even if a check fails.
"""

import argparse
import json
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

from log_capture import CaptureLog


NAME = "LegacySmoke"
KICK = "Mock backend disconnect"
ANSI = re.compile(r"\x1b\[[0-9;]*m")


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def varint(value):
    result = bytearray()
    while value > 127:
        result.append((value & 0x7f) | 0x80)
        value >>= 7
    result.append(value)
    return bytes(result)


def read_exact(sock, length):
    result = bytearray()
    while len(result) < length:
        chunk = sock.recv(length - len(result))
        if not chunk:
            raise AssertionError(f"Connection closed after {len(result)} of {length} bytes")
        result.extend(chunk)
    return bytes(result)


def read_varint(sock):
    result = 0
    for shift in range(0, 35, 7):
        byte = read_exact(sock, 1)[0]
        result |= (byte & 0x7f) << shift
        if not byte & 0x80:
            return result
    raise AssertionError("Oversized VarInt")


def read_frame(sock):
    length = read_varint(sock)
    if length > 1024 * 1024:
        raise AssertionError("Unexpected backend packet length")
    return read_exact(sock, length)


def buffer_varint(data, offset=0):
    result = 0
    for shift in range(0, 35, 7):
        if offset >= len(data):
            raise AssertionError("Truncated VarInt")
        byte = data[offset]
        offset += 1
        result |= (byte & 0x7f) << shift
        if not byte & 0x80:
            return result, offset
    raise AssertionError("Oversized VarInt")


def alpha_string(text):
    # The test strings are ASCII, for which Java's modified UTF-8 is identical.
    encoded = text.encode("ascii")
    return struct.pack(">H", len(encoded)) + encoded


def beta_string(text):
    return struct.pack(">H", len(text)) + text.encode("utf-16-be")


def next_packet_id(sock):
    while True:
        packet_id = read_exact(sock, 1)[0]
        if packet_id != 0:
            return packet_id
        # Both tested legacy protocols use a single-byte keepalive packet.
        sock.sendall(b"\x00")


def legacy_message(sock, beta):
    packet_id = next_packet_id(sock)
    length = struct.unpack(">H", read_exact(sock, 2))[0]
    if length > 1024:
        raise AssertionError("Unexpected legacy string length")
    data = read_exact(sock, length * (2 if beta else 1))
    return packet_id, data.decode("utf-16-be" if beta else "utf-8")


def send_fragmented(sock, data):
    for byte in data:
        sock.sendall(bytes([byte]))


def connect_when_ready(port, process):
    deadline = time.monotonic() + 10
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise AssertionError("ViaProxy exited before accepting connections")
        try:
            connection = socket.create_connection(("127.0.0.1", port), timeout=1)
            connection.settimeout(8)
            return connection
        except ConnectionRefusedError:
            time.sleep(0.05)
    raise AssertionError("ViaProxy did not bind its loopback port")


def handshake(sock, beta, name=None):
    string = beta_string if beta else alpha_string
    send_fragmented(sock, b"\x02" + string(NAME if name is None else name))
    require(legacy_message(sock, beta) == (2, "-"), "Unexpected offline handshake response")


def login(sock, beta, version, extra=b"", name=None):
    string = beta_string if beta else alpha_string
    password = b"" if beta else alpha_string("")
    packet = b"\x01" + struct.pack(">i", version) + string(NAME if name is None else name) + password
    if beta or version not in (1, 2, 13, 14):
        packet += struct.pack(">qB", 0, 0)
    # Keep the final byte and any extra packet in one write to exercise coalescing.
    send_fragmented(sock, packet[:-1])
    sock.sendall(packet[-1:] + extra)


def assert_backend_handshake(connection, backend_port):
    handshake_packet = read_frame(connection)
    packet_id, offset = buffer_varint(handshake_packet)
    protocol, offset = buffer_varint(handshake_packet, offset)
    hostname_length, offset = buffer_varint(handshake_packet, offset)
    hostname = handshake_packet[offset:offset + hostname_length]
    offset += hostname_length
    if offset + 2 > len(handshake_packet):
        raise AssertionError("Truncated backend handshake")
    port = struct.unpack(">H", handshake_packet[offset:offset + 2])[0]
    state, offset = buffer_varint(handshake_packet, offset + 2)
    require((packet_id, protocol, hostname, port, state, offset) == (
        0, 765, b"127.0.0.1", backend_port, 2, len(handshake_packet)
    ), "Incorrect 1.20.4 backend handshake")

    login_packet = read_frame(connection)
    packet_id, offset = buffer_varint(login_packet)
    username_length, offset = buffer_varint(login_packet, offset)
    username = login_packet[offset:offset + username_length].decode("utf-8")
    require((packet_id, username) == (0, NAME), "Incorrect backend login start")


def mock_disconnect(connection):
    message = json.dumps({"text": KICK}, separators=(",", ":")).encode("utf-8")
    packet = b"\x00" + varint(len(message)) + message
    connection.sendall(varint(len(packet)) + packet)


def run_checks(process, proxy_port, backend, backend_port):
    for version in (7, 11):
        with connect_when_ready(proxy_port, process) as client:
            handshake(client, False)
            login(client, False, version, b"\x03" + alpha_string("pre-login chat"))
            require(legacy_message(client, False) == (
                255, "Experimental bridge requires Alpha protocol 1-6, 13 or 14"
            ), "Unsupported Alpha version was not rejected")
            require(client.recv(1) == b"", "Unsupported Alpha connection remained open")
    backend.settimeout(0.5)
    try:
        unexpected, _ = backend.accept()
    except socket.timeout:
        pass
    else:
        unexpected.close()
        raise AssertionError("Unsupported Alpha version reached the backend")
    backend.settimeout(8)

    for beta, version in ((False, 13), (False, 14), (False, 1), (False, 2), (False, 3), (False, 4), (False, 5), (False, 6), (True, 13), (True, 14)):
        with connect_when_ready(proxy_port, process) as client:
            if beta or version != 13:
                handshake(client, beta)
            login(client, beta, version)
            with backend.accept()[0] as upstream:
                upstream.settimeout(8)
                assert_backend_handshake(upstream, backend_port)
                mock_disconnect(upstream)
                require(legacy_message(client, beta) == (255, KICK), "Disconnect did not reach legacy client")
        label = f"Beta-format protocol {version} (synthetic)" if beta else f"Alpha protocol {version}"
        print(f"{label} login and disconnect passed")
    print("Unsupported Alpha protocol was rejected before backend connection")


def run_restricted_checks(process, proxy_port, backend, backend_port, online_mode):
    if online_mode:
        with connect_when_ready(proxy_port, process) as client:
            login(client, False, 13)
            packet_id, message = legacy_message(client, False)
            require(packet_id == 255 and "online mode" in message, "Alpha 1.0.15 was not rejected in online mode")
            require(client.recv(1) == b"", "Online-mode rejection did not close the socket")
    else:
        for version in (13, 14):
            with connect_when_ready(proxy_port, process) as client:
                if version != 13:
                    handshake(client, False)
                login(client, False, version)
                packet_id, message = legacy_message(client, False)
                require(packet_id == 255, f"Strict version check accepted Alpha protocol {version}: {message!r}")
                require(client.recv(1) == b"", "Strict version rejection did not close the socket")
        with connect_when_ready(proxy_port, process) as client:
            handshake(client, True)
            login(client, True, 13)
            packet_id, message = legacy_message(client, True)
            require(packet_id == 255 and "version" in message.lower(), "Strict version check accepted Beta protocol 13")
            require(client.recv(1) == b"", "Strict Beta version rejection did not close the socket")
    backend.settimeout(0.5)
    try:
        unexpected, _ = backend.accept()
    except socket.timeout:
        pass
    else:
        unexpected.close()
        raise AssertionError("Rejected Alpha connection reached the backend")
    if not online_mode:
        backend.settimeout(8)
        with connect_when_ready(proxy_port, process) as client:
            handshake(client, True)
            login(client, True, 14)
            with backend.accept()[0] as upstream:
                upstream.settimeout(8)
                assert_backend_handshake(upstream, backend_port)
                mock_disconnect(upstream)
                require(legacy_message(client, True) == (255, KICK), "Strict check broke Beta 1.7.3")
    print("Online-mode Alpha 1.0.15 rejected before backend" if online_mode else
          "Strict version check rejects Alpha 13/14 and Beta 13, and still allows Beta 1.7.3")


def heap_session_counts(jcmd, pid):
    result = subprocess.run([jcmd, str(pid), "GC.class_histogram"], capture_output=True, text=True, timeout=60, check=True)
    names = ("net.raphimc.b2rplugin.session.ViaProxyBetaSession",
             "net.raphimc.b2rplugin.alpha.Alpha126GameplayBridge")
    counts = {name: 0 for name in names}
    for line in result.stdout.splitlines():
        match = re.match(r"\s*\d+:\s+(\d+)\s+\d+\s+(\S+)", line)
        if match:
            name = match.group(2).split("/")[0]
            if name in counts:
                counts[name] += int(match.group(1))
    return counts


def disconnect_stress(process, proxy_port, backend, backend_port, count, jcmd, lines):
    def run_batch(size, offset):
        for i in range(offset, offset + size):
            with connect_when_ready(proxy_port, process) as client:
                if i % 5 == 0:
                    # Leave a fragmented detector prefix behind on close.
                    client.sendall(b"\x02\x00")
                    continue
                beta = i % 3 == 0
                version = 14 if beta else (13 if i % 3 == 1 else 6)
                if beta or version != 13:
                    handshake(client, beta)
                login(client, beta, version)
                with backend.accept()[0] as upstream:
                    upstream.settimeout(8)
                    assert_backend_handshake(upstream, backend_port)
                    if i % 2:
                        mock_disconnect(upstream)
                        require(legacy_message(client, beta) == (255, KICK), "Stress disconnect was not forwarded")
                    # Other iterations close the client first, after backend login.
    run_batch(12, 0)
    time.sleep(2)
    before = heap_session_counts(jcmd, process.pid) if jcmd else None
    run_batch(count, 12)
    time.sleep(2)
    if jcmd:
        after = heap_session_counts(jcmd, process.pid)
        print(f"Live session/bridge objects after GC: before={before}, after={after}")
        require(all(after[name] <= before[name] + 3 for name in before), "Live session objects grew during disconnect stress")
    require(not lines.issues("LEAK:"), "Netty reported a buffer leak")
    unexpected = lines.issues("IllegalReferenceCountException", "ClosedChannelException")
    require(not unexpected, f"Disconnect stress logged unexpected channel errors: {unexpected[:3]}")
    print(f"Disconnect stress passed: {count + 12} sessions, including incomplete and abrupt disconnects")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--viaproxy", required=True, type=Path, help="Path to ViaProxy JAR")
    parser.add_argument("--plugin", required=True, type=Path, help="Path to packaged plugin JAR")
    parser.add_argument("--java", default="java", help="Java 21+ executable")
    parser.add_argument("--language-file", type=Path, help="Optional existing en_us.lang for startup verification")
    parser.add_argument("--jcmd", help="Optional JDK jcmd executable for live-session heap counts after GC")
    parser.add_argument("--disconnect-stress", type=int, default=0, metavar="COUNT", help="Repeat login and interrupted-disconnect checks")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--strict-version-check", action="store_true", help="Test strict Beta version enforcement")
    modes.add_argument("--online-mode", action="store_true", help="Test fail-closed Alpha 1.0.15 authentication")
    args = parser.parse_args()
    if args.disconnect_stress < 0 or args.disconnect_stress > 5000:
        parser.error("--disconnect-stress must be between 0 and 5000")
    if args.disconnect_stress and (args.online_mode or args.strict_version_check):
        parser.error("--disconnect-stress cannot be combined with restrictive login modes")
    if args.jcmd and not args.disconnect_stress:
        parser.error("--jcmd requires --disconnect-stress")
    jcmd = shutil.which(args.jcmd) if args.jcmd else None
    if args.jcmd and not jcmd:
        parser.error("jcmd executable was not found")
    viaproxy = args.viaproxy.resolve(strict=True)
    plugin = args.plugin.resolve(strict=True)
    java = shutil.which(args.java)
    if java is None:
        parser.error("Java executable was not found")
    lines = CaptureLog()
    ready = threading.Event()
    translations_loaded = threading.Event()

    with tempfile.TemporaryDirectory(prefix="b2r-via-smoke-") as directory:
        root = Path(directory)
        plugins = root / "plugins"
        plugins.mkdir()
        shutil.copyfile(plugin, plugins / "plugin-under-test.jar")
        language = plugins / "Beta2Release" / "lang"
        language.mkdir(parents=True)
        # Prevent network downloads. Optionally verify startup with real translations.
        if args.language_file:
            shutil.copyfile(args.language_file.resolve(strict=True), language / "en_us.lang")
        else:
            (language / "en_us.lang").write_text("# intentionally empty test language\n", encoding="utf-8")
        if args.strict_version_check or args.online_mode:
            config = plugins / "Beta2Release" / "config.toml"
            config.write_text("world-seed = \"-1849830396072973239\"\nlocale = \"en_US\"\n"
                              f"strict-version-check = {str(args.strict_version_check).lower()}\n"
                              f"online-mode = {str(args.online_mode).lower()}\n"
                              "render-distance = 4\nskip-title-messages = false\n", encoding="utf-8")
        # A Java-only test does not need ViaBedrock's resource pack HTTP server.
        (root / "viabedrock.yml").write_text("translate-resource-packs: false\n", encoding="utf-8")
        with socket.socket() as backend, socket.socket() as reservation:
            backend.bind(("127.0.0.1", 0))
            backend.listen(5)
            backend.settimeout(8)
            backend_port = backend.getsockname()[1]
            reservation.bind(("127.0.0.1", 0))
            proxy_port = reservation.getsockname()[1]
            reservation.close()
            command = [java, "-Djava.awt.headless=true", "-Db2r.experimentalAlpha=true",
                       "-Dio.netty.leakDetection.level=paranoid", "-jar", str(viaproxy),
                       "cli", "--bind-address", f"127.0.0.1:{proxy_port}", "--backend-address", f"127.0.0.1:{backend_port}",
                       "--backend-version", "1.20.4"]
            process = subprocess.Popen(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                       text=True, encoding="utf-8", errors="replace", bufsize=1)

            def collect_output():
                for line in process.stdout:
                    clean = ANSI.sub("", line).rstrip()
                    lines.append(clean)
                    if re.search(r"Loaded [1-9][0-9]* translations from en_us\.lang", clean):
                        translations_loaded.set()
                    if "Binding proxy server to " in line:
                        ready.set()

            reader = threading.Thread(target=collect_output, daemon=True)
            reader.start()
            try:
                if not ready.wait(45):
                    raise AssertionError("ViaProxy did not start within 45 seconds")
                if args.language_file:
                    require(translations_loaded.is_set(), "ViaProxy did not load translations from the supplied language file")
                    print("Non-empty English translation file loaded successfully")
                if args.disconnect_stress:
                    disconnect_stress(process, proxy_port, backend, backend_port, args.disconnect_stress, jcmd, lines)
                elif args.strict_version_check or args.online_mode:
                    run_restricted_checks(process, proxy_port, backend, backend_port, args.online_mode)
                else:
                    run_checks(process, proxy_port, backend, backend_port)
            except Exception:
                print("\nLast ViaProxy log lines:", file=sys.stderr)
                print("\n".join(lines.tail(80)), file=sys.stderr)
                print("\nFirst detected ViaProxy issues:\n" + "\n".join(lines.issues(*CaptureLog.ISSUE_MARKERS)), file=sys.stderr)
                raise
            finally:
                process.terminate()
                try:
                    process.wait(timeout=8)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=8)
                reader.join(timeout=2)
                process.stdout.close()


if __name__ == "__main__":
    main()
