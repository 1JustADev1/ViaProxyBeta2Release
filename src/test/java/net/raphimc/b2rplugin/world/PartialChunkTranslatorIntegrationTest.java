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
package net.raphimc.b2rplugin.world;

import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3MapChunkPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3PreChunkPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3UpdateSignPacketData;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.steveice10.mc.protocol.data.game.chunk.Chunk;
import com.github.steveice10.mc.protocol.data.game.chunk.Column;
import com.github.steveice10.mc.protocol.data.game.world.block.BlockState;
import com.github.steveice10.mc.protocol.packet.ingame.server.world.ServerChunkDataPacket;
import com.github.steveice10.opennbt.tag.builtin.CompoundTag;
import com.github.steveice10.opennbt.tag.builtin.IntTag;
import com.github.steveice10.opennbt.tag.builtin.StringTag;
import io.netty.channel.embedded.EmbeddedChannel;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;

import java.lang.reflect.Method;

/** Exercises the transformed upstream translator with real chunk, session and packet classes. */
public final class PartialChunkTranslatorIntegrationTest {

    private static final String TRANSLATOR = "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerChunkDataTranslator";

    private PartialChunkTranslatorIntegrationTest() {
    }

    public static void main(final String[] args) throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerChunkDataTranslator");
        final byte[] bytes = manager.transform(TRANSLATOR, provider.getClass(TRANSLATOR));
        if (bytes == null) {
            throw new AssertionError("Chunk translator was not transformed");
        }
        final Object translator = new TranslatorLoader().define(bytes).getConstructor().newInstance();
        final Method translate = translator.getClass().getMethod("translate", ServerChunkDataPacket.class, Session.class);
        final Chunk[] sections = new Chunk[16];
        for (int i = 0; i < 8; i++) {
            sections[i] = createSection(i, true);
        }
        sections[8] = createSection(0, true); // Above the Beta height limit.

        for (int mask = 0; mask < 256; mask++) {
            final Chunk[] selected = new Chunk[16];
            for (int i = 0; i < 8; i++) {
                if ((mask & (1 << i)) != 0) {
                    selected[i] = sections[i];
                }
            }
            selected[8] = sections[8];
            final EmbeddedChannel channel = translate(translator, translate, selected, false);
            for (int i = 0; i < 8; i++) {
                if (selected[i] != null) {
                    final Object packet = channel.readOutbound();
                    if (!(packet instanceof V1_7_3MapChunkPacketData chunk)) {
                        throw new AssertionError("Missing section " + i + " for mask " + mask);
                    }
                    checkSection(chunk, i, i, i, 15 - i);
                }
            }
            if (channel.readOutbound() != null) {
                throw new AssertionError("Unexpected partial chunk packet for mask " + mask);
            }
            channel.finishAndReleaseAll();
        }

        final EmbeddedChannel full = translate(translator, translate, sections, true);
        if (!(full.readOutbound() instanceof V1_7_3PreChunkPacketData)) {
            throw new AssertionError("Full chunk did not allocate the column");
        }
        final Object fullPacket = full.readOutbound();
        if (!(fullPacket instanceof V1_7_3MapChunkPacketData chunk) || chunk.getYSize() != 128
                || chunk.getY() != 0 || full.readOutbound() != null) {
            throw new AssertionError("Full chunk packet changed");
        }
        full.finishAndReleaseAll();

        // Partial updates must not discard cached doors in absent sections,
        // while full replacements must clear stale entries and remain loaded
        // even if every section is absent (an all-air column).
        final EmbeddedChannel cacheChannel = new EmbeddedChannel();
        final Session cacheSession = new Session(null, cacheChannel, null, null);
        cacheSession.getBlockStorage().setBlockAt(-31, 49, 49, 64, 3);
        final Chunk[] partialSections = new Chunk[16];
        partialSections[0] = sections[0];
        translate.invoke(translator, new ServerChunkDataPacket(new Column(-2, 3, partialSections, null, new CompoundTag[0])), cacheSession);
        if (cacheSession.getBlockStorage().getBlockAt(-31, 49, 49).getBlockId() != 64) {
            throw new AssertionError("Partial column cleared cached blocks in an absent section");
        }
        final Column emptyFull = new Column(-2, 3, new Chunk[16], new byte[256], new CompoundTag[0]);
        translate.invoke(translator, new ServerChunkDataPacket(emptyFull), cacheSession);
        if (!cacheSession.getBlockStorage().isChunkLoaded(-2, 3)
                || cacheSession.getBlockStorage().getBlockAt(-31, 49, 49).getBlockId() != 0) {
            throw new AssertionError("Full replacement did not clear and allocate the cached column");
        }
        cacheSession.getBlockStorage().removeChunk(-2, 3);
        translate.invoke(translator, new ServerChunkDataPacket(emptyFull), cacheSession);
        if (!cacheSession.getBlockStorage().isChunkLoaded(-2, 3)) {
            throw new AssertionError("All-air full column was not marked loaded");
        }
        cacheChannel.finishAndReleaseAll();

        final Chunk[] noSky = new Chunk[16];
        noSky[3] = createSection(3, false);
        final EmbeddedChannel nether = translate(translator, translate, noSky, false);
        checkSection((V1_7_3MapChunkPacketData) nether.readOutbound(), 3, 3, 3, 15);
        if (nether.readOutbound() != null) {
            throw new AssertionError("Unexpected no-skylight packet");
        }
        nether.finishAndReleaseAll();

        final Chunk[] signSections = new Chunk[16];
        signSections[3] = new Chunk(true);
        signSections[3].getBlocks().set(1, 1, 1, new BlockState(63, 0));
        final CompoundTag sign = new CompoundTag("");
        sign.put(new IntTag("x", -31));
        sign.put(new IntTag("y", 49));
        sign.put(new IntTag("z", 49));
        for (int i = 1; i <= 4; i++) {
            sign.put(new StringTag("Text" + i, "{\"text\":\"line " + i + "\"}"));
        }
        final EmbeddedChannel signChannel = new EmbeddedChannel();
        final Session signSession = new Session(null, signChannel, null, null);
        final Column signColumn = new Column(-2, 3, signSections, null, new CompoundTag[] {sign});
        translate.invoke(translator, new ServerChunkDataPacket(signColumn), signSession);
        if (!(signChannel.readOutbound() instanceof V1_7_3MapChunkPacketData)
                || !(signChannel.readOutbound() instanceof V1_7_3UpdateSignPacketData)
                || signChannel.readOutbound() != null) {
            throw new AssertionError("Partial chunk redirect swallowed a sign update");
        }
        signChannel.finishAndReleaseAll();
        System.out.println("Transformed chunk translator integration tests passed (256 section masks)");
    }

    private static Chunk createSection(final int value, final boolean skylight) {
        final Chunk chunk = new Chunk(skylight);
        final BlockState block = new BlockState(1, value);
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    chunk.getBlocks().set(x, y, z, block);
                    chunk.getBlockLight().set(x, y, z, value);
                    if (skylight) {
                        chunk.getSkyLight().set(x, y, z, 15 - value);
                    }
                }
            }
        }
        return chunk;
    }

    private static EmbeddedChannel translate(final Object translator, final Method translate, final Chunk[] sections, final boolean full) throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Session session = new Session(null, channel, null, null);
        final Column column = new Column(-2, 3, sections, full ? new byte[256] : null, new CompoundTag[0]);
        translate.invoke(translator, new ServerChunkDataPacket(column), session);
        return channel;
    }

    private static void checkSection(final V1_7_3MapChunkPacketData packet, final int section, final int metadata, final int blockLight, final int skyLight) {
        if (packet == null || packet.getX() != -32 || packet.getZ() != 48 || packet.getY() != section * 16
                || packet.getXSize() != 16 || packet.getYSize() != 16 || packet.getZSize() != 16) {
            throw new AssertionError("Incorrect section header " + section);
        }
        final byte[] bytes = packet.getChunk();
        if (bytes.length != 10240) {
            throw new AssertionError("Incorrect section payload length");
        }
        for (int i = 0; i < 4096; i++) {
            if ((bytes[i] & 0xFF) != 1) {
                throw new AssertionError("Incorrect block at " + i);
            }
        }
        final int[] nibbles = {metadata, blockLight, skyLight};
        for (int plane = 0; plane < nibbles.length; plane++) {
            for (int i = 0; i < 2048; i++) {
                if ((bytes[4096 + plane * 2048 + i] & 0xFF) != nibbles[plane] * 17) {
                    throw new AssertionError("Incorrect nibble plane " + plane + " at " + i);
                }
            }
        }
    }

    private static final class TranslatorLoader extends ClassLoader {

        private TranslatorLoader() {
            super(PartialChunkTranslatorIntegrationTest.class.getClassLoader());
        }

        private Class<?> define(final byte[] bytes) {
            return defineClass(TRANSLATOR, bytes, 0, bytes.length);
        }

    }

}
