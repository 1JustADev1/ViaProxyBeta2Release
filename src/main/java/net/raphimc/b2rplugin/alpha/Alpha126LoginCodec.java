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
import io.netty.buffer.ByteBufOutputStream;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Converts complete Alpha 1.2.6 handshake, login and chat packets to/from the
 * Beta 1.7.3 wire format. Gameplay packets and session/authentication policy
 * require a separate translator; this codec alone does not enable Alpha.
 */
public final class Alpha126LoginCodec {

    private Alpha126LoginCodec() {
    }

    /** The caller owns the returned buffer; the input's reader index is unchanged. */
    public static ByteBuf toBeta(final ByteBuf alphaPacket) {
        return convert(alphaPacket, true, false);
    }

    /** The caller owns the returned buffer; the input's reader index is unchanged. */
    public static ByteBuf toAlpha(final ByteBuf betaPacket) {
        return convert(betaPacket, false, false);
    }

    static ByteBuf toBetaShortLogin(final ByteBuf alphaPacket) {
        return convert(alphaPacket, true, true);
    }

    static ByteBuf toAlphaShortLogin(final ByteBuf betaPacket) {
        return convert(betaPacket, false, true);
    }

    private static ByteBuf convert(final ByteBuf packet, final boolean alphaToBeta, final boolean shortLogin) {
        final ByteBuf source = packet.duplicate();
        final ByteBuf result = Unpooled.buffer();
        try {
            final int id = source.readUnsignedByte();
            result.writeByte(id);
            switch (id) {
                case 0x01 -> {
                    result.writeInt(source.readInt());
                    writeString(result, readString(source, alphaToBeta), !alphaToBeta);
                    if (alphaToBeta) {
                        // Beta 1.7 no longer has the Alpha password field.
                        readString(source, true);
                    } else {
                        writeString(result, "", true);
                    }
                    if (shortLogin && alphaToBeta) {
                        result.writeLong(0).writeByte(0);
                    } else if (shortLogin) {
                        source.readLong();
                        source.readByte();
                    } else {
                        result.writeLong(source.readLong());
                        result.writeByte(source.readByte());
                    }
                }
                case 0x02 -> writeString(result, readString(source, alphaToBeta), !alphaToBeta);
                case 0x03, 0xFF -> {
                    final String text = readString(source, alphaToBeta);
                    writeString(result, alphaToBeta ? text : stripFormatting(text), !alphaToBeta);
                }
                default -> throw new CorruptedFrameException("Not an Alpha/Beta login or chat packet: " + id);
            }
            if (source.isReadable()) {
                throw new CorruptedFrameException("Unexpected trailing packet data");
            }
            return result;
        } catch (final IOException | IndexOutOfBoundsException e) {
            result.release();
            throw new CorruptedFrameException("Invalid or incomplete login/chat packet", e);
        } catch (final RuntimeException e) {
            result.release();
            throw e;
        }
    }

    // Alpha's renderer can index past the end after a formatting code. Chat
    // wrapping can create such an ending even when the original string is safe,
    // so removing only trailing codes is insufficient. Alpha treats every
    // section sign and its following character as a code, even invalid ones.
    private static String stripFormatting(final String text) {
        final StringBuilder plain = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            if (text.charAt(i) == '§') {
                i += Math.min(2, text.length() - i);
            } else {
                plain.append(text.charAt(i++));
            }
        }
        return plain.toString();
    }

    private static String readString(final ByteBuf input, final boolean alpha) throws IOException {
        if (alpha) {
            try (DataInputStream stream = new DataInputStream(new ByteBufInputStream(input))) {
                return stream.readUTF();
            }
        }
        final int length = input.readShort();
        if (length < 0 || input.readableBytes() < length * 2) {
            throw new CorruptedFrameException("Invalid Beta string length: " + length);
        }
        final StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            text.append(input.readChar());
        }
        return text.toString();
    }

    private static void writeString(final ByteBuf output, final String text, final boolean alpha) throws IOException {
        if (alpha) {
            try (DataOutputStream stream = new DataOutputStream(new ByteBufOutputStream(output))) {
                stream.writeUTF(text);
            }
        } else {
            if (text.length() > Short.MAX_VALUE) {
                throw new CorruptedFrameException("Beta string is too long");
            }
            output.writeShort(text.length());
            for (int i = 0; i < text.length(); i++) {
                output.writeChar(text.charAt(i));
            }
        }
    }

}
