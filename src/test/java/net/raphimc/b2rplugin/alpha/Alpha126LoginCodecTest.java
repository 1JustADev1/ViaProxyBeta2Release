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
import io.netty.buffer.ByteBufInputStream;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

public final class Alpha126LoginCodecTest {

    private Alpha126LoginCodecTest() {
    }

    public static void main(final String[] args) throws IOException {
        for (final int id : new int[] {0x02, 0x03, 0xFF}) {
            final byte[] alpha = alphaStringPacket(id, "Test \u0000 Ё");
            final ByteBuf input = Unpooled.wrappedBuffer(alpha);
            final EmbeddedChannel framer = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.SERVERBOUND));
            framer.writeInbound(input);
            final ByteBuf frame = framer.readInbound();
            final int originalIndex = frame.readerIndex();
            final ByteBuf beta = Alpha126LoginCodec.toBeta(frame);
            if (frame.readerIndex() != originalIndex) {
                throw new AssertionError("Conversion consumed the source");
            }
            final ByteBuf back = Alpha126LoginCodec.toAlpha(beta);
            assertBytes(alpha, back);
            frame.release();
            beta.release();
            back.release();
            framer.finishAndReleaseAll();
        }
        for (final int id : new int[] {0x03, 0xFF}) {
            assertAlphaText(id, "Hello §aGreen§r!", "Hello Green!");
            assertAlphaText(id, "§a", "");
            assertAlphaText(id, "Text§", "Text");
            assertAlphaText(id, "§a§b§c", "");
            assertAlphaText(id, "A§§B§zC", "ABC");
            for (int position = 0; position < 100; position++) {
                final String before = "x".repeat(position);
                // A chat line break can occur immediately after any code.
                assertAlphaText(id, before + "§a" + "x".repeat(100), before + "x".repeat(100));
            }
        }
        assertAlphaText(0x02, "server§a", "server§a");
        final byte[] originalChat = alphaStringPacket(0x03, "Hello §aServer");
        final ByteBuf serverbound = Unpooled.wrappedBuffer(originalChat);
        final ByteBuf unchanged = Alpha126LoginCodec.toBeta(serverbound);
        assertBetaText(unchanged, 0x03, "Hello §aServer");
        serverbound.release();
        unchanged.release();

        final ByteBuf alphaLogin = Unpooled.wrappedBuffer(alphaLogin());
        final ByteBuf betaLogin = Alpha126LoginCodec.toBeta(alphaLogin);
        final ByteBuf betaCheck = betaLogin.duplicate();
        if (betaCheck.readUnsignedByte() != 1 || betaCheck.readInt() != 6 || betaCheck.readUnsignedShort() != 6) {
            throw new AssertionError("Wrong Beta login header");
        }
        final StringBuilder name = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            name.append(betaCheck.readChar());
        }
        if (!name.toString().equals("Player") || betaCheck.readLong() != 12345 || betaCheck.readByte() != -1 || betaCheck.isReadable()) {
            throw new AssertionError("Wrong Beta login fields");
        }
        final ByteBuf back = Alpha126LoginCodec.toAlpha(betaLogin);
        try (DataInputStream decoded = new DataInputStream(new ByteBufInputStream(back.duplicate()))) {
            if (decoded.readUnsignedByte() != 1 || decoded.readInt() != 6 || !decoded.readUTF().equals("Player")
                    || !decoded.readUTF().equals("") || decoded.readLong() != 12345 || decoded.readByte() != -1 || decoded.available() != 0) {
                throw new AssertionError("Wrong Alpha login fields");
            }
        }
        alphaLogin.release();
        betaLogin.release();
        back.release();
        rejects(new byte[] {2, 0, 3, 'a'});
        rejects(new byte[] {2, 0, 1, 'a', 99});
        rejects(new byte[] {4});
        System.out.println("Alpha 1.2.6 login/chat codec tests passed");
    }

    private static void assertAlphaText(final int id, final String text, final String expected) throws IOException {
        final ByteBuf beta = Unpooled.buffer().writeByte(id).writeShort(text.length());
        for (int i = 0; i < text.length(); i++) {
            beta.writeChar(text.charAt(i));
        }
        final ByteBuf alpha = Alpha126LoginCodec.toAlpha(beta);
        try (DataInputStream decoded = new DataInputStream(new ByteBufInputStream(alpha.duplicate()))) {
            if (decoded.readUnsignedByte() != id || !decoded.readUTF().equals(expected) || decoded.available() != 0) {
                throw new AssertionError("Wrong Alpha text conversion for packet " + id);
            }
        } finally {
            beta.release();
            alpha.release();
        }
    }

    private static void assertBetaText(final ByteBuf beta, final int id, final String expected) {
        final ByteBuf input = beta.duplicate();
        if (input.readUnsignedByte() != id || input.readShort() != expected.length()) {
            throw new AssertionError("Wrong Beta string header");
        }
        for (int i = 0; i < expected.length(); i++) {
            if (input.readChar() != expected.charAt(i)) {
                throw new AssertionError("Serverbound text changed");
            }
        }
        if (input.isReadable()) {
            throw new AssertionError("Unexpected trailing Beta string data");
        }
    }

    private static void rejects(final byte[] data) {
        final ByteBuf input = Unpooled.wrappedBuffer(data);
        try {
            final ByteBuf result = Alpha126LoginCodec.toBeta(input);
            result.release();
            throw new AssertionError("Invalid packet accepted");
        } catch (final CorruptedFrameException expected) {
            // Expected.
        } finally {
            input.release();
        }
    }

    private static void assertBytes(final byte[] expected, final ByteBuf actual) {
        final byte[] bytes = new byte[actual.readableBytes()];
        actual.getBytes(actual.readerIndex(), bytes);
        if (!Arrays.equals(expected, bytes)) {
            throw new AssertionError("Wire data changed during round trip");
        }
    }

    private static byte[] alphaStringPacket(final int id, final String text) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(id);
        out.writeUTF(text);
        return bytes.toByteArray();
    }

    private static byte[] alphaLogin() throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(1);
        out.writeInt(6);
        out.writeUTF("Player");
        out.writeUTF("password");
        out.writeLong(12345);
        out.writeByte(-1);
        return bytes.toByteArray();
    }

}
