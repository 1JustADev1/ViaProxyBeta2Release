/*
 * This file is part of ViaProxyBeta2Release - https://github.com/ViaVersionAddons/ViaProxyBeta2Release
 * Copyright (C) 2024-2026 RK_01/RaphiMC and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package net.raphimc.b2rplugin.alpha;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class Alpha126PacketDecoderTest {

    private Alpha126PacketDecoderTest() {
    }

    public static void main(final String[] args) throws IOException {
        final List<byte[]> common = new ArrayList<>();
        for (final int[] packet : new int[][] {
            {0x00, 1}, {0x09, 1}, {0x0A, 2}, {0x0B, 34}, {0x0C, 10}, {0x0D, 42},
            {0x10, 7}, {0x12, 6}, {0x15, 23}
        }) {
            common.add(fixed(packet[0], packet[1]));
        }
        common.add(login());
        common.add(utfPacket(0x02, "Player"));
        common.add(utfPacket(0x03, "Hi\u0000!"));
        common.add(utfPacket(0xFF, "Bye"));
        common.add(inventory());
        common.add(shortSized(0x3B, 10, 3));

        final List<byte[]> serverbound = new ArrayList<>(common);
        for (final int[] packet : new int[][] {{0x07, 10}, {0x0E, 12}, {0x0F, 13}}) {
            serverbound.add(fixed(packet[0], packet[1]));
        }
        final List<byte[]> clientbound = new ArrayList<>(common);
        for (final int[] packet : new int[][] {
            {0x04, 9}, {0x06, 13}, {0x08, 2}, {0x11, 6}, {0x16, 9}, {0x17, 18}, {0x18, 20},
            {0x1C, 11}, {0x1D, 5}, {0x1E, 5}, {0x1F, 8}, {0x20, 7}, {0x21, 10}, {0x22, 19},
            {0x26, 6}, {0x27, 9}, {0x32, 10}, {0x35, 12}
        }) {
            clientbound.add(fixed(packet[0], packet[1]));
        }
        clientbound.add(namedPlayer());
        clientbound.add(intSized(0x33, 13, 7, 1));
        clientbound.add(shortSized(0x34, 8, 3, 4));
        clientbound.add(intSized(0x3C, 28, 3, 3));
        exercise(Alpha126PacketDecoder.Direction.SERVERBOUND, serverbound);
        exercise(Alpha126PacketDecoder.Direction.CLIENTBOUND, clientbound);
        rejects(Alpha126PacketDecoder.Direction.SERVERBOUND, new byte[] {0x04});
        rejects(Alpha126PacketDecoder.Direction.CLIENTBOUND, new byte[] {(byte) 0xFE});
        rejects(Alpha126PacketDecoder.Direction.SERVERBOUND, new byte[] {0x05, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF});
        rejects(Alpha126PacketDecoder.Direction.SERVERBOUND, new byte[] {0x05, 0, 0, 0, 0, 1, 1});
        largeUnsignedBlockCounts();
        rejects(Alpha126PacketDecoder.Direction.CLIENTBOUND, intSizedHeader(0x33, 13, -1));
        rejects(Alpha126PacketDecoder.Direction.CLIENTBOUND, intSizedHeader(0x3C, 28, Integer.MAX_VALUE));
        System.out.println("Alpha 1.2.6 packet framing tests passed");
    }

    private static void largeUnsignedBlockCounts() throws IOException {
        for (final int count : new int[] {32767, 32768, 65535}) {
            final byte[] packet = shortSized(0x34, 8, count, 4);
            // Avoid a quadratic all-splits test on these 128–256 KiB frames.
            for (final int split : new int[] {1, 9, 10, 11, packet.length / 2, packet.length - 1}) {
                final EmbeddedChannel channel = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.CLIENTBOUND));
                channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(packet, 0, split)));
                if (channel.readInbound() != null) {
                    throw new AssertionError("Large block change frame was emitted early");
                }
                channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(packet, split, packet.length)));
                assertPacket(packet, channel.readInbound());
                channel.finishAndReleaseAll();
            }
        }
    }

    private static void exercise(final Alpha126PacketDecoder.Direction direction, final List<byte[]> packets) {
        // Every packet is checked at every possible TCP split, including the first byte.
        for (final byte[] packet : packets) {
            for (int split = 1; split < packet.length; split++) {
                final EmbeddedChannel channel = new EmbeddedChannel(new Alpha126PacketDecoder(direction));
                channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(packet, 0, split)));
                if (channel.readInbound() != null) {
                    throw new AssertionError("Early frame for packet " + (packet[0] & 255));
                }
                channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(packet, split, packet.length)));
                assertPacket(packet, channel.readInbound());
                if (channel.readInbound() != null) {
                    throw new AssertionError("Unexpected extra frame");
                }
                channel.finishAndReleaseAll();
            }
        }
        // A fragmented connection may deliver more than two TCP reads per packet.
        for (final byte[] packet : packets) {
            final EmbeddedChannel fragmented = new EmbeddedChannel(new Alpha126PacketDecoder(direction));
            for (int i = 0; i < packet.length; i++) {
                fragmented.writeInbound(Unpooled.wrappedBuffer(new byte[] {packet[i]}));
                if (i < packet.length - 1 && fragmented.readInbound() != null) {
                    throw new AssertionError("Early frame during byte-by-byte delivery");
                }
            }
            assertPacket(packet, fragmented.readInbound());
            fragmented.finishAndReleaseAll();
        }
        // Also check multiple packets in one read, including single-byte packets.
        final ByteBuf combined = Unpooled.buffer();
        packets.forEach(combined::writeBytes);
        final EmbeddedChannel channel = new EmbeddedChannel(new Alpha126PacketDecoder(direction));
        channel.writeInbound(combined);
        for (final byte[] packet : packets) {
            assertPacket(packet, channel.readInbound());
        }
        if (channel.readInbound() != null) {
            throw new AssertionError("Unexpected extra frame in combined stream");
        }
        channel.finishAndReleaseAll();
    }

    private static void assertPacket(final byte[] expected, final ByteBuf actual) {
        if (actual == null) {
            throw new AssertionError("Missing frame for packet " + (expected[0] & 255));
        }
        try {
            final byte[] data = new byte[actual.readableBytes()];
            actual.readBytes(data);
            if (!Arrays.equals(expected, data)) {
                throw new AssertionError("Frame bytes changed for packet " + (expected[0] & 255));
            }
        } finally {
            actual.release();
        }
    }

    private static void rejects(final Alpha126PacketDecoder.Direction direction, final byte[] data) {
        final EmbeddedChannel channel = new EmbeddedChannel(new Alpha126PacketDecoder(direction));
        try {
            channel.writeInbound(Unpooled.wrappedBuffer(data));
            throw new AssertionError("Malformed packet was accepted");
        } catch (final DecoderException expected) {
            // Expected.
        } finally {
            try {
                channel.finishAndReleaseAll();
            } catch (final DecoderException ignored) {
                // The invalid bytes can be decoded again during close.
            }
        }
    }

    private static byte[] fixed(final int id, final int length) {
        final byte[] bytes = new byte[length];
        bytes[0] = (byte) id;
        return bytes;
    }

    private static byte[] utfPacket(final int id, final String text) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(id);
        out.writeUTF(text);
        return bytes.toByteArray();
    }

    private static byte[] login() throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(1);
        out.writeInt(6);
        out.writeUTF("Player");
        out.writeUTF("password");
        out.writeLong(0);
        out.writeByte(0);
        return bytes.toByteArray();
    }

    private static byte[] namedPlayer() throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(0x14);
        out.writeInt(1);
        out.writeUTF("Player");
        out.write(new byte[16]);
        return bytes.toByteArray();
    }

    private static byte[] inventory() throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(0x05);
        out.writeInt(-1);
        out.writeShort(2);
        out.writeShort(-1);
        out.writeShort(1);
        out.writeByte(64);
        out.writeShort(0);
        return bytes.toByteArray();
    }

    private static byte[] shortSized(final int id, final int prefix, final int count) throws IOException {
        return shortSized(id, prefix, count, 1);
    }

    private static byte[] shortSized(final int id, final int prefix, final int count, final int multiplier) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(id);
        out.write(new byte[prefix]);
        out.writeShort(count);
        out.write(new byte[count * multiplier]);
        return bytes.toByteArray();
    }

    private static byte[] intSizedHeader(final int id, final int prefix, final int count) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(id);
        out.write(new byte[prefix]);
        out.writeInt(count);
        return bytes.toByteArray();
    }

    private static byte[] intSized(final int id, final int prefix, final int count, final int multiplier) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(intSizedHeader(id, prefix, count));
        bytes.write(new byte[count * multiplier]);
        return bytes.toByteArray();
    }

}
