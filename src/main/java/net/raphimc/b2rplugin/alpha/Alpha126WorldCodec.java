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
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.TooLongFrameException;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** Converts complete Beta 1.7.3 world packets to Alpha-safe block IDs. */
public final class Alpha126WorldCodec {

    private static final int MAX_COMPRESSED_LENGTH = 2 * 1024 * 1024;

    private Alpha126WorldCodec() {
    }

    /**
     * Rewrites a clientbound 0x33, 0x34 or 0x35 packet. The caller owns the
     * returned buffer, or null when every block update is outside Alpha's
     * height range. The input's reader index is left unchanged. This is used
     * by the experimental Alpha bridge, not the normal Beta path.
     */
    public static ByteBuf toAlpha(final ByteBuf betaPacket) {
        return toAlpha(betaPacket, 6);
    }

    static ByteBuf toAlpha(final ByteBuf betaPacket, final int protocol) {
        final ByteBuf input = betaPacket.duplicate();
        final ByteBuf result = Unpooled.buffer();
        try {
            final int id = input.readUnsignedByte();
            result.writeByte(id);
            final boolean keep = switch (id) {
                case 0x33 -> {
                    rewriteChunk(input, result, protocol);
                    yield true;
                }
                case 0x34 -> rewriteMultiBlockChange(input, result, protocol);
                case 0x35 -> rewriteBlockChange(input, result, protocol);
                default -> throw new CorruptedFrameException("Not a supported Beta world packet: " + id);
            };
            if (input.isReadable()) {
                throw new CorruptedFrameException("Unexpected trailing world packet data");
            }
            if (!keep) {
                result.release();
                return null;
            }
            return result;
        } catch (final IndexOutOfBoundsException e) {
            result.release();
            throw new CorruptedFrameException("Incomplete Beta world packet", e);
        } catch (final RuntimeException e) {
            result.release();
            throw e;
        }
    }

    private static boolean rewriteBlockChange(final ByteBuf input, final ByteBuf output, final int protocol) {
        final int x = input.readInt();
        final int y = input.readUnsignedByte();
        final int z = input.readInt();
        final int mapped = Alpha126BlockMapping.mapForProtocol(input.readUnsignedByte(), input.readUnsignedByte() & 15, protocol);
        if (y >= 128) {
            return false;
        }
        output.writeInt(x).writeByte(y).writeInt(z);
        output.writeByte(mapped >>> 4).writeByte(mapped & 15);
        return true;
    }

    private static boolean rewriteMultiBlockChange(final ByteBuf input, final ByteBuf output, final int protocol) {
        final int x = input.readInt();
        final int z = input.readInt();
        final int count = input.readUnsignedShort();
        if (input.readableBytes() != count * 4) {
            throw new CorruptedFrameException("Invalid block change array length");
        }
        final int positions = input.readerIndex();
        final int blocks = positions + count * 2;
        final int metadata = blocks + count;
        int kept = 0;
        for (int i = 0; i < count; i++) {
            if ((input.getUnsignedShort(positions + i * 2) & 255) < 128) {
                kept++;
            }
        }
        // Both Beta and Alpha read the count as an unsigned short.
        input.skipBytes(count * 4);
        if (kept == 0) {
            return false;
        }
        output.writeInt(x).writeInt(z).writeShort(kept);
        for (int i = 0; i < count; i++) {
            final int position = input.getUnsignedShort(positions + i * 2);
            if ((position & 255) < 128) {
                output.writeShort(position);
            }
        }
        final int blockOutput = output.writerIndex();
        output.writeZero(kept * 2);
        int index = 0;
        for (int i = 0; i < count; i++) {
            if ((input.getUnsignedShort(positions + i * 2) & 255) < 128) {
                final int mapped = Alpha126BlockMapping.mapForProtocol(input.getUnsignedByte(blocks + i), input.getUnsignedByte(metadata + i) & 15, protocol);
                output.setByte(blockOutput + index, mapped >>> 4);
                output.setByte(blockOutput + kept + index, mapped & 15);
                index++;
            }
        }
        return true;
    }

    private static void rewriteChunk(final ByteBuf input, final ByteBuf output, final int protocol) {
        final int x = input.readInt();
        final int y = input.readShort();
        final int z = input.readInt();
        output.writeInt(x).writeShort(y).writeInt(z);
        final int sizeX = input.readUnsignedByte() + 1;
        final int sizeY = input.readUnsignedByte() + 1;
        final int sizeZ = input.readUnsignedByte() + 1;
        if (sizeX > 16 || sizeY > 128 || sizeZ > 16 || y < 0 || y + sizeY > 128
                || (long) x + sizeX > Integer.MAX_VALUE || (long) z + sizeZ > Integer.MAX_VALUE) {
            throw new CorruptedFrameException("Invalid Alpha chunk dimensions");
        }
        // Alpha copies metadata and light as whole vertical pairs, using
        // floor(sizeY / 2) per X/Z column and starting at floor(y / 2).
        // An odd start or height cannot be rewritten safely without the
        // neighboring block state, even when the total volume is even.
        if ((y & 1) != 0 || (sizeY & 1) != 0) {
            throw new CorruptedFrameException("Unaligned Alpha chunk height");
        }
        final int blocks = sizeX * sizeY * sizeZ;
        output.writeByte(sizeX - 1);
        output.writeByte(sizeY - 1);
        output.writeByte(sizeZ - 1);
        final int compressedLength = input.readInt();
        if (compressedLength < 0 || compressedLength != input.readableBytes()) {
            throw new CorruptedFrameException("Invalid compressed chunk length");
        }
        if (compressedLength > MAX_COMPRESSED_LENGTH) {
            throw new TooLongFrameException("Compressed chunk exceeds the size limit");
        }
        final byte[] compressed = new byte[compressedLength];
        input.readBytes(compressed);
        final byte[] data = decompress(compressed, blocks * 5 / 2);
        final boolean changed = rewriteChunkSegments(data, x, z, sizeX, sizeY, sizeZ, protocol);
        // Most air/stone terrain is already valid for Alpha. The original
        // zlib stream was fully validated above, so avoid recompressing it.
        final byte[] encoded = changed ? compress(data) : compressed;
        output.writeInt(encoded.length);
        output.writeBytes(encoded);
    }

    /** Rewrite each chunk's block and metadata arrays; leave both light arrays unchanged. */
    private static boolean rewriteChunkSegments(final byte[] data, final int x, final int z, final int sizeX, final int sizeY, final int sizeZ, final int protocol) {
        boolean changed = false;
        int offset = 0;
        int remainingX = sizeX;
        int widthX = Math.min(remainingX, 16 - (x & 15));
        while (remainingX > 0) {
            int remainingZ = sizeZ;
            int widthZ = Math.min(remainingZ, 16 - (z & 15));
            while (remainingZ > 0) {
                final int blocks = widthX * sizeY * widthZ;
                for (int i = 0; i < blocks; i++) {
                    final int metadataIndex = offset + blocks + i / 2;
                    final int shift = (i & 1) * 4;
                    final int oldData = data[metadataIndex] >>> shift & 15;
                    final int blockId = data[offset + i] & 255;
                    final int mapped = Alpha126BlockMapping.mapForProtocol(blockId, oldData, protocol);
                    changed |= mapped != (blockId << 4 | oldData);
                    data[offset + i] = (byte) (mapped >>> 4);
                    data[metadataIndex] = (byte) ((data[metadataIndex] & ~(15 << shift)) | ((mapped & 15) << shift));
                }
                offset += blocks * 5 / 2;
                remainingZ -= widthZ;
                widthZ = Math.min(remainingZ, 16);
            }
            remainingX -= widthX;
            widthX = Math.min(remainingX, 16);
        }
        return changed;
    }

    private static byte[] decompress(final byte[] compressed, final int expected) {
        final Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            // One extra byte detects an inflated payload larger than declared.
            final byte[] bytes = new byte[expected + 1];
            int count = 0;
            while (!inflater.finished()) {
                if (count == bytes.length) {
                    throw new CorruptedFrameException("Inflated chunk exceeds its dimensions");
                }
                final int read = inflater.inflate(bytes, count, bytes.length - count);
                count += read;
                if (read == 0 && !inflater.finished()) {
                    throw new CorruptedFrameException("Truncated or invalid compressed chunk");
                }
            }
            if (count != expected || inflater.getRemaining() != 0) {
                throw new CorruptedFrameException("Chunk data length does not match its dimensions");
            }
            return Arrays.copyOf(bytes, expected);
        } catch (final DataFormatException e) {
            throw new CorruptedFrameException("Invalid compressed chunk", e);
        } finally {
            inflater.end();
        }
    }

    private static byte[] compress(final byte[] data) {
        final Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(data);
            deflater.finish();
            final ByteArrayOutputStream output = new ByteArrayOutputStream();
            final byte[] buffer = new byte[4096];
            while (!deflater.finished()) {
                final int count = deflater.deflate(buffer);
                if (count == 0) {
                    throw new CorruptedFrameException("Failed to compress Alpha chunk");
                }
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        } finally {
            deflater.end();
        }
    }

}
