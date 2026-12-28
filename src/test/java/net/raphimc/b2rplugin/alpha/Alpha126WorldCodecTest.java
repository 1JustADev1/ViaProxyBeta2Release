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
import java.util.Arrays;
import java.util.Random;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public final class Alpha126WorldCodecTest {

    private Alpha126WorldCodecTest() {
    }

    public static void main(final String[] args) throws DataFormatException {
        mappingTests();
        singleAndMultipleChanges();
        preHalloweenMapping();
        outOfHeightUpdates();
        randomHeightFiltering();
        chunkTest(16, 128, 16, 17);
        chunkTest(4, 4, 2, 38);
        chunkTest(1, 2, 1, 1337);
        chunkAlignment();
        unchangedChunkCompression();
        exhaustiveConsistency();
        badPackets();
        System.out.println("Alpha 1.2.6 world codec tests passed");
    }

    private static void mappingTests() {
        // Expected values are explicit, rather than produced by the mapping itself.
        for (final int[] example : new int[][] {
            {0, 0, 0, 0}, {1, 7, 1, 7}, {21, 3, 16, 0}, {22, 5, 42, 0},
            {23, 4, 61, 0}, {24, 2, 12, 0}, {25, 1, 5, 0}, {26, 3, 35, 0},
            {27, 9, 66, 0}, {28, 1, 66, 0}, {29, 2, 4, 0}, {30, 4, 0, 0},
            {31, 2, 0, 0}, {32, 1, 0, 0}, {33, 2, 4, 0}, {34, 2, 4, 0},
            {35, 14, 35, 0}, {36, 2, 4, 0}, {6, 2, 6, 0}, {17, 2, 17, 0},
            {18, 8, 18, 0}, {91, 3, 91, 3}, {92, 3, 35, 0}, {93, 4, 55, 0},
            {94, 4, 55, 0}, {95, 4, 54, 0}, {96, 4, 5, 0}, {255, 15, 1, 0}
        }) {
            final int result = Alpha126BlockMapping.map(example[0], example[1]);
            if (result != (example[2] << 4 | example[3])) {
                throw new AssertionError("Wrong replacement for block " + example[0]);
            }
        }
    }

    private static void singleAndMultipleChanges() {
        final ByteBuf block = Unpooled.buffer().writeByte(0x35).writeInt(-42).writeByte(127).writeInt(31).writeByte(21).writeByte(3);
        final ByteBuf alpha = Alpha126WorldCodec.toAlpha(block);
        assertUnchangedReaderIndex(block);
        if (alpha.readUnsignedByte() != 0x35 || alpha.readInt() != -42 || alpha.readUnsignedByte() != 127 || alpha.readInt() != 31
                || alpha.readUnsignedByte() != 16 || alpha.readUnsignedByte() != 0 || alpha.isReadable()) {
            throw new AssertionError("Wrong block change output");
        }
        alpha.release();
        block.release();

        final ByteBuf multi = Unpooled.buffer().writeByte(0x34).writeInt(-9).writeInt(11).writeShort(3)
            .writeShort(0x1234).writeShort(0x5678).writeShort(0xAB4D)
            .writeByte(21).writeByte(1).writeByte(96).writeByte(3).writeByte(7).writeByte(15);
        final ByteBuf result = Alpha126WorldCodec.toAlpha(multi);
        final EmbeddedChannel framer = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.CLIENTBOUND));
        framer.writeInbound(result);
        final ByteBuf frame = framer.readInbound();
        if (frame == null || frame.readUnsignedByte() != 0x34 || frame.readInt() != -9 || frame.readInt() != 11 || frame.readUnsignedShort() != 3
                || frame.readUnsignedShort() != 0x1234 || frame.readUnsignedShort() != 0x5678 || frame.readUnsignedShort() != 0xAB4D
                || frame.readUnsignedByte() != 16 || frame.readUnsignedByte() != 1 || frame.readUnsignedByte() != 5
                || frame.readUnsignedByte() != 0 || frame.readUnsignedByte() != 7 || frame.readUnsignedByte() != 0 || frame.isReadable()) {
            throw new AssertionError("Wrong multi-block output");
        }
        frame.release();
        framer.finishAndReleaseAll();
        multi.release();
    }

    private static void preHalloweenMapping() throws DataFormatException {
        if (Alpha126BlockMapping.mapForProtocol(85, 0, 1) != 16
                || Alpha126BlockMapping.mapForProtocol(85, 0, 2) != 85 << 4) {
            throw new AssertionError("Wrong early Alpha fence fallback");
        }
        for (int id = 86; id <= 91; id++) {
            if (Alpha126BlockMapping.mapForProtocol(id, 3, 2) != 16
                    || Alpha126BlockMapping.mapForProtocol(id, 3, 3) != (id << 4 | 3)) {
                throw new AssertionError("Wrong pre-Halloween block fallback " + id);
            }
        }
        final ByteBuf multi = Unpooled.buffer().writeByte(0x34).writeInt(0).writeInt(0).writeShort(2)
            .writeShort(64).writeShort(65).writeByte(85).writeByte(86).writeByte(0).writeByte(3);
        final ByteBuf result = Alpha126WorldCodec.toAlpha(multi, 2);
        if (result.getUnsignedByte(15) != 85 || result.getUnsignedByte(16) != 1
                || result.getUnsignedByte(17) != 0 || result.getUnsignedByte(18) != 0) {
            throw new AssertionError("Wrong pre-Halloween multi-block fallback");
        }
        result.release();
        multi.release();
        final byte[] data = {(byte) 85, (byte) 86, 0x30, 0, 0};
        final ByteBuf input = chunk(1, 2, 1, compress(data));
        final ByteBuf output = Alpha126WorldCodec.toAlpha(input, 2);
        output.skipBytes(14);
        final byte[] compressed = new byte[output.readInt()];
        output.readBytes(compressed);
        final byte[] decoded = inflate(compressed, 5);
        if (!Arrays.equals(decoded, new byte[] {85, 1, 0, 0, 0})) {
            throw new AssertionError("Wrong pre-Halloween chunk fallback");
        }
        output.release();
        input.release();
    }

    private static void outOfHeightUpdates() {
        for (final int y : new int[] {128, 255}) {
            final ByteBuf input = Unpooled.buffer().writeByte(0x35).writeInt(-3).writeByte(y).writeInt(4).writeByte(1).writeByte(0);
            if (Alpha126WorldCodec.toAlpha(input) != null || input.readerIndex() != 0) {
                throw new AssertionError("An out-of-height block was emitted or consumed");
            }
            input.release();
        }
        final ByteBuf mixed = Unpooled.buffer().writeByte(0x34).writeInt(-7).writeInt(9).writeShort(4)
            .writeShort(0x1000).writeShort(0x2080).writeShort(0x307F).writeShort(0x40FF)
            .writeByte(21).writeByte(96).writeByte(1).writeByte(21)
            .writeByte(3).writeByte(5).writeByte(7).writeByte(8);
        final ByteBuf filtered = Alpha126WorldCodec.toAlpha(mixed);
        if (filtered == null || filtered.readUnsignedByte() != 0x34 || filtered.readInt() != -7 || filtered.readInt() != 9
                || filtered.readUnsignedShort() != 2 || filtered.readUnsignedShort() != 0x1000 || filtered.readUnsignedShort() != 0x307F
                || filtered.readUnsignedByte() != 16 || filtered.readUnsignedByte() != 1
                || filtered.readUnsignedByte() != 0 || filtered.readUnsignedByte() != 7 || filtered.isReadable()) {
            throw new AssertionError("Mixed-height multi-block update was not filtered in order");
        }
        filtered.release();
        mixed.release();

        final ByteBuf empty = Unpooled.buffer().writeByte(0x34).writeZero(8).writeShort(0);
        if (Alpha126WorldCodec.toAlpha(empty) != null) {
            throw new AssertionError("Empty block update was emitted");
        }
        empty.release();

        // Alpha, like Beta, treats this count as unsigned (0 through 65535).
        for (final int count : new int[] {32767, 32768, 65535}) {
            final ByteBuf many = Unpooled.buffer().writeByte(0x34).writeZero(8).writeShort(count);
            for (int i = 0; i < count; i++) {
                many.writeShort(i == 0 ? 128 : 127);
            }
            many.writeZero(count * 2);
            final ByteBuf reduced = Alpha126WorldCodec.toAlpha(many);
            if (reduced == null || reduced.getUnsignedShort(9) != count - 1 || reduced.readableBytes() != 11 + (count - 1) * 4) {
                throw new AssertionError("Large mixed-height update was not filtered");
            }
            reduced.release();
            many.setShort(11, 127);
            final ByteBuf allVisible = Alpha126WorldCodec.toAlpha(many);
            if (allVisible == null || allVisible.getUnsignedShort(9) != count || allVisible.readableBytes() != 11 + count * 4) {
                throw new AssertionError("Unsigned Alpha block count was not preserved: " + count);
            }
            allVisible.release();
            many.release();
        }
    }

    private static void randomHeightFiltering() {
        final Random random = new Random(92017);
        for (int test = 0; test < 500; test++) {
            final int count = random.nextInt(250);
            final int[] positions = new int[count];
            final int[] ids = new int[count];
            final int[] data = new int[count];
            int expected = 0;
            final ByteBuf input = Unpooled.buffer().writeByte(99).writeByte(0x34).writeInt(-3).writeInt(4).writeShort(count);
            for (int i = 0; i < count; i++) {
                positions[i] = random.nextInt(65536);
                expected += (positions[i] & 255) < 128 ? 1 : 0;
                input.writeShort(positions[i]);
            }
            for (int i = 0; i < count; i++) {
                ids[i] = random.nextBoolean() ? 1 : 21;
                input.writeByte(ids[i]);
            }
            for (int i = 0; i < count; i++) {
                data[i] = random.nextInt(16);
                input.writeByte(data[i]);
            }
            input.readerIndex(1);
            final ByteBuf output = Alpha126WorldCodec.toAlpha(input);
            if (input.readerIndex() != 1 || (output == null) != (expected == 0)) {
                throw new AssertionError("Incorrect filtered packet or input index");
            }
            if (output != null) {
                if (output.readUnsignedByte() != 0x34 || output.readInt() != -3 || output.readInt() != 4
                        || output.readUnsignedShort() != expected) {
                    throw new AssertionError("Incorrect filtered packet header");
                }
                for (int i = 0; i < count; i++) {
                    if ((positions[i] & 255) < 128 && output.readUnsignedShort() != positions[i]) {
                        throw new AssertionError("Filtered coordinates changed order");
                    }
                }
                for (int i = 0; i < count; i++) {
                    if ((positions[i] & 255) < 128 && output.readUnsignedByte() != (ids[i] == 21 ? 16 : 1)) {
                        throw new AssertionError("Filtered block IDs became misaligned");
                    }
                }
                for (int i = 0; i < count; i++) {
                    if ((positions[i] & 255) < 128 && output.readUnsignedByte() != (ids[i] == 21 ? 0 : data[i])) {
                        throw new AssertionError("Filtered metadata became misaligned");
                    }
                }
                if (output.isReadable()) {
                    throw new AssertionError("Trailing bytes in filtered block update");
                }
                output.release();
            }
            input.release();
        }
    }

    private static void chunkTest(final int x, final int y, final int z, final int seed) throws DataFormatException {
        final int blocks = x * y * z;
        final byte[] data = new byte[blocks * 5 / 2];
        new Random(seed).nextBytes(data);
        // Use known block IDs/data to validate both halves of metadata bytes.
        for (int i = 0; i < blocks; i++) {
            data[i] = (byte) ((i & 1) == 0 ? 21 : 1);
        }
        final byte[] original = data.clone();
        final byte[] compressed = compress(data);
        final ByteBuf packet = chunk(x, y, z, compressed);
        final ByteBuf result = Alpha126WorldCodec.toAlpha(packet);
        assertUnchangedReaderIndex(packet);
        final EmbeddedChannel framer = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.CLIENTBOUND));
        // Feed output in two chunks to check that the Alpha decoder accepts it.
        final int split = result.readableBytes() / 2;
        framer.writeInbound(result.readRetainedSlice(split));
        if (framer.readInbound() != null) {
            throw new AssertionError("Partial converted chunk was emitted");
        }
        framer.writeInbound(result.readRetainedSlice(result.readableBytes()));
        final ByteBuf output = framer.readInbound();
        if (output == null || output.readUnsignedByte() != 0x33 || output.readInt() != -16 || output.readShort() != 0
                || output.readInt() != 32 || output.readUnsignedByte() != x - 1 || output.readUnsignedByte() != y - 1 || output.readUnsignedByte() != z - 1) {
            throw new AssertionError("Wrong chunk header");
        }
        final byte[] body = new byte[output.readInt()];
        output.readBytes(body);
        if (output.isReadable()) {
            throw new AssertionError("Extra bytes after compressed chunk");
        }
        final byte[] decoded = inflate(body, data.length);
        for (int i = 0; i < blocks; i++) {
            final int expectedId = (i & 1) == 0 ? 16 : 1;
            final int shift = (i & 1) * 4;
            final int oldData = original[blocks + i / 2] >>> shift & 15;
            final int expectedData = (i & 1) == 0 ? 0 : oldData;
            if ((decoded[i] & 255) != expectedId || (decoded[blocks + i / 2] >>> shift & 15) != expectedData) {
                throw new AssertionError("Wrong block/metadata at index " + i);
            }
        }
        // Block light and sky light must not be modified.
        if (!Arrays.equals(Arrays.copyOfRange(original, blocks * 3 / 2, original.length), Arrays.copyOfRange(decoded, blocks * 3 / 2, decoded.length))) {
            throw new AssertionError("Chunk light was modified");
        }
        output.release();
        framer.finishAndReleaseAll();
        result.release();
        packet.release();
    }

    private static void chunkAlignment() throws DataFormatException {
        for (final int edge : new int[] {-17, -1, 15, 31}) {
            crossChunk(edge, 32, 3, 1);
            crossChunk(-16, edge, 1, 3);
            crossChunk(edge, edge, 3, 3);
        }
        // Every alignment, including unequal segments on both axes.
        for (int x = -16; x < 0; x++) {
            for (int z = 0; z < 16; z++) {
                crossChunk(x, z, 16, 16);
            }
        }
        // Even total volume is not enough: Alpha copies metadata/light in
        // vertical pairs for every column, not in pairs across columns.
        rejects(chunk(2, 1, 1, compress(new byte[5])));
        final ByteBuf oddStart = chunk(1, 2, 1, compress(new byte[5]));
        oddStart.setShort(5, 1);
        rejects(oddStart);
        final ByteBuf xOverflow = chunk(1, 2, 1, compress(new byte[5]));
        xOverflow.setInt(1, Integer.MAX_VALUE);
        rejects(xOverflow);
        final ByteBuf zOverflow = chunk(1, 2, 1, compress(new byte[5]));
        zOverflow.setInt(7, Integer.MAX_VALUE);
        rejects(zOverflow);

        // The final pair in a negative-coordinate chunk remains representable.
        final ByteBuf edge = chunk(1, 2, 1, compress(new byte[5]));
        edge.setInt(1, -1).setShort(5, 126).setInt(7, -1);
        final ByteBuf converted = Alpha126WorldCodec.toAlpha(edge);
        if (converted == null || converted.getInt(1) != -1 || converted.getShort(5) != 126 || converted.getInt(7) != -1) {
            throw new AssertionError("Valid edge chunk was rejected or changed");
        }
        converted.release();
        edge.release();
    }

    private static void crossChunk(final int x, final int z, final int sizeX, final int sizeZ) throws DataFormatException {
        // Alpha and Beta process each X/Z chunk segment independently, with
        // block, metadata, block-light and sky-light arrays for each segment.
        final int firstX = Math.min(sizeX, 16 - (x & 15));
        final int firstZ = Math.min(sizeZ, 16 - (z & 15));
        final int[] widthsX = firstX == sizeX ? new int[] {firstX} : new int[] {firstX, sizeX - firstX};
        final int[] widthsZ = firstZ == sizeZ ? new int[] {firstZ} : new int[] {firstZ, sizeZ - firstZ};
        final byte[] raw = new byte[sizeX * sizeZ * 5]; // height = 2
        final byte[] expected = new byte[raw.length];
        int offset = 0;
        int segment = 0;
        for (final int widthX : widthsX) {
            for (final int widthZ : widthsZ) {
                final int count = widthX * widthZ * 2;
                for (int i = 0; i < count; i++) {
                    raw[offset + i] = (byte) ((i & 1) == 0 ? 21 : 1);
                    expected[offset + i] = (byte) ((i & 1) == 0 ? 16 : 1);
                }
                for (int i = 0; i < count / 2; i++) {
                    raw[offset + count + i] = (byte) 0xA3;
                    expected[offset + count + i] = (byte) 0xA0;
                    raw[offset + count * 3 / 2 + i] = expected[offset + count * 3 / 2 + i] = (byte) (0x30 + segment);
                    raw[offset + count * 2 + i] = expected[offset + count * 2 + i] = (byte) (0x70 + segment);
                }
                offset += count * 5 / 2;
                segment++;
            }
        }
        final ByteBuf packet = chunk(sizeX, 2, sizeZ, compress(raw));
        packet.setInt(1, x).setInt(7, z);
        final ByteBuf converted = Alpha126WorldCodec.toAlpha(packet);
        if (converted == null || converted.getInt(1) != x || converted.getInt(7) != z) {
            throw new AssertionError("Cross-chunk header was not preserved");
        }
        converted.skipBytes(14);
        final byte[] compressed = new byte[converted.readInt()];
        converted.readBytes(compressed);
        if (converted.isReadable() || !Arrays.equals(expected, inflate(compressed, raw.length))) {
            throw new AssertionError("Cross-chunk segments were corrupted at " + x + "," + z);
        }
        converted.release();
        packet.release();
    }

    private static void unchangedChunkCompression() throws DataFormatException {
        final byte[] data = new byte[16 * 128 * 16 * 5 / 2];
        Arrays.fill(data, 0, 16 * 128 * 16, (byte) 1);
        final byte[] original = compress(data, Deflater.NO_COMPRESSION);
        if (Arrays.equals(original, compress(data))) {
            throw new AssertionError("Compression fixture does not distinguish passthrough from recompression");
        }
        for (int protocol = 1; protocol <= 6; protocol++) {
            final ByteBuf input = chunk(16, 128, 16, original);
            final ByteBuf output = Alpha126WorldCodec.toAlpha(input, protocol);
            output.skipBytes(14);
            final byte[] compressed = new byte[output.readInt()];
            output.readBytes(compressed);
            if (!Arrays.equals(original, compressed) || output.isReadable()) {
                throw new AssertionError("Unchanged chunk was needlessly recompressed for protocol " + protocol);
            }
            output.release();
            input.release();
        }
        // Alpha 1.1 (protocol 2) must replace a Halloween-only block even
        // when all other blocks can reuse their original representation.
        data[123] = 86;
        final ByteBuf input = chunk(16, 128, 16, compress(data, Deflater.NO_COMPRESSION));
        final ByteBuf output = Alpha126WorldCodec.toAlpha(input, 2);
        output.skipBytes(14);
        final byte[] compressed = new byte[output.readInt()];
        output.readBytes(compressed);
        final byte[] decoded = inflate(compressed, data.length);
        if (decoded[123] != 1 || output.isReadable()) {
            throw new AssertionError("Changed pre-Halloween block was not remapped");
        }
        output.release();
        input.release();
    }

    private static void exhaustiveConsistency() throws DataFormatException {
        // All 256 IDs and 16 metadata values, across all three packet forms.
        final int count = 256 * 16;
        final byte[] chunkData = new byte[count * 5 / 2];
        final ByteBuf multi = Unpooled.buffer().writeByte(0x34).writeInt(0).writeInt(0).writeShort(count);
        for (int i = 0; i < count; i++) {
            multi.writeShort(i & 127);
        }
        for (int i = 0; i < count; i++) {
            final int id = i / 16;
            final int meta = i % 16;
            chunkData[i] = (byte) id;
            final int shift = (i & 1) * 4;
            chunkData[count + i / 2] |= (byte) (meta << shift);
            multi.writeByte(id);
        }
        for (int i = 0; i < count; i++) {
            multi.writeByte(i % 16);
        }
        final ByteBuf multiResult = Alpha126WorldCodec.toAlpha(multi);
        final int multiBlocks = multiResult.readerIndex() + 11 + count * 2;
        final ByteBuf chunkInput = chunk(16, 16, 16, compress(chunkData));
        final ByteBuf chunkResult = Alpha126WorldCodec.toAlpha(chunkInput);
        chunkResult.skipBytes(14);
        final byte[] encoded = new byte[chunkResult.readInt()];
        chunkResult.readBytes(encoded);
        final byte[] decoded = inflate(encoded, chunkData.length);
        for (int i = 0; i < count; i++) {
            final int id = i / 16;
            final int meta = i % 16;
            final ByteBuf single = Unpooled.buffer().writeByte(0x35).writeInt(0).writeByte(0).writeInt(0).writeByte(id).writeByte(meta);
            final ByteBuf singleResult = Alpha126WorldCodec.toAlpha(single);
            final int mappedId = singleResult.getUnsignedByte(10);
            final int mappedData = singleResult.getUnsignedByte(11);
            if (!(mappedId <= 20 || mappedId == 35 || mappedId >= 37 && mappedId <= 91)) {
                throw new AssertionError("Unknown Alpha block emitted: " + mappedId);
            }
            if (multiResult.getUnsignedByte(multiBlocks + i) != mappedId
                    || multiResult.getUnsignedByte(multiBlocks + count + i) != mappedData
                    || (decoded[i] & 255) != mappedId
                    || ((decoded[count + i / 2] >>> ((i & 1) * 4)) & 15) != mappedData) {
                throw new AssertionError("Inconsistent world translation for " + id + ":" + meta);
            }
            singleResult.release();
            single.release();
        }
        multi.release();
        multiResult.release();
        chunkInput.release();
        chunkResult.release();
    }

    private static void badPackets() {
        rejects(Unpooled.wrappedBuffer(new byte[] {0x35}));
        rejects(Unpooled.buffer().writeByte(0x35).writeZero(12)); // trailing data
        rejects(Unpooled.buffer().writeByte(0x35).writeInt(1).writeByte(128).writeInt(1).writeByte(1)); // truncated even if filtered
        rejects(Unpooled.buffer().writeByte(0x35).writeInt(1).writeByte(128).writeInt(1).writeByte(1).writeByte(0).writeByte(0));
        rejects(Unpooled.buffer().writeByte(0x34).writeZero(8).writeShort(1).writeShort(0x0080).writeByte(1));
        rejects(Unpooled.buffer().writeByte(0x34).writeZero(8).writeShort(0xFFFF));
        rejects(Unpooled.buffer().writeByte(0x34).writeZero(8).writeShort(2).writeZero(7));
        rejects(Unpooled.buffer().writeByte(0x33).writeZero(10).writeByte(16).writeByte(0).writeByte(0).writeInt(0));
        rejects(chunk(1, 1, 1, compress(new byte[2]))); // unsupported odd volume
        final ByteBuf belowWorld = chunk(1, 2, 1, compress(new byte[5]));
        belowWorld.setShort(5, -1);
        rejects(belowWorld);
        final ByteBuf aboveWorld = chunk(1, 2, 1, compress(new byte[5]));
        aboveWorld.setShort(5, 127);
        rejects(aboveWorld);
        rejects(chunk(1, 2, 1, new byte[2 * 1024 * 1024 + 1]));
        rejects(chunk(1, 2, 1, new byte[] {1, 2, 3}));
        rejects(chunk(1, 2, 1, compress(new byte[4]))); // too little inflated data
        rejects(chunk(1, 2, 1, compress(new byte[6]))); // too much inflated data
        final byte[] encoded = compress(new byte[5]);
        rejects(chunk(1, 2, 1, Arrays.copyOf(encoded, encoded.length - 1)));
        rejects(chunk(1, 2, 1, Arrays.copyOf(encoded, encoded.length + 1)));
        final ByteBuf negativeLength = chunk(1, 2, 1, new byte[0]);
        negativeLength.setInt(14, -1);
        rejects(negativeLength);
    }

    private static void rejects(final ByteBuf packet) {
        try {
            final ByteBuf result = Alpha126WorldCodec.toAlpha(packet);
            result.release();
            throw new AssertionError("Invalid world packet accepted");
        } catch (final DecoderException expected) {
            // Expected.
        } finally {
            packet.release();
        }
    }

    private static void assertUnchangedReaderIndex(final ByteBuf input) {
        if (input.readerIndex() != 0) {
            throw new AssertionError("Input was consumed");
        }
    }

    private static ByteBuf chunk(final int x, final int y, final int z, final byte[] compressed) {
        return Unpooled.buffer().writeByte(0x33).writeInt(-16).writeShort(0).writeInt(32)
            .writeByte(x - 1).writeByte(y - 1).writeByte(z - 1).writeInt(compressed.length).writeBytes(compressed);
    }

    private static byte[] compress(final byte[] data) {
        return compress(data, Deflater.DEFAULT_COMPRESSION);
    }

    private static byte[] compress(final byte[] data, final int level) {
        final Deflater deflater = new Deflater(level);
        try {
            deflater.setInput(data);
            deflater.finish();
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final byte[] buffer = new byte[1024];
            while (!deflater.finished()) {
                final int count = deflater.deflate(buffer);
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] inflate(final byte[] data, final int expected) throws DataFormatException {
        final Inflater inflater = new Inflater();
        try {
            inflater.setInput(data);
            final byte[] out = new byte[expected];
            final int count = inflater.inflate(out);
            if (count != expected || !inflater.finished()) {
                throw new AssertionError("Invalid output compression");
            }
            return out;
        } finally {
            inflater.end();
        }
    }

}
