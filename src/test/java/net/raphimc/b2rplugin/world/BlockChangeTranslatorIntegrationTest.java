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

import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.MultiBlockChangePacket;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3BlockChangePacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3MultiBlockChangePacketData;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.steveice10.mc.protocol.data.game.entity.metadata.Position;
import com.github.steveice10.mc.protocol.data.game.world.block.BlockChangeRecord;
import com.github.steveice10.mc.protocol.data.game.world.block.BlockState;
import com.github.steveice10.mc.protocol.packet.ingame.server.world.ServerBlockChangePacket;
import com.github.steveice10.mc.protocol.packet.ingame.server.world.ServerMultiBlockChangePacket;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;

/** Exercises transformed real translators and the Beta multi-block wire codec. */
public final class BlockChangeTranslatorIntegrationTest {

    private BlockChangeTranslatorIntegrationTest() {
    }

    public static void main(final String[] args) throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerBlockChangeTranslator");
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerMultiBlockChangeTranslator");
        final String base = "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.";
        final Object single = transformed(manager, provider, base + "ServerBlockChangeTranslator");
        final Object multi = transformed(manager, provider, base + "ServerMultiBlockChangeTranslator");
        final Method singleTranslate = single.getClass().getMethod("translate", ServerBlockChangePacket.class, Session.class);
        final Method multiTranslate = multi.getClass().getMethod("translate", ServerMultiBlockChangePacket.class, Session.class);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Session session = new Session(null, channel, null, null);
        session.getBlockStorage().setBlockAt(0, 0, 0, 0, 0);
        session.getBlockStorage().setBlockAt(-16, 0, 0, 0, 0);

        for (final int y : new int[] {-1, 128, 255, 256}) {
            singleTranslate.invoke(single, new ServerBlockChangePacket(change(1, y, 1, 1, 0)), session);
            if (channel.readOutbound() != null) {
                throw new AssertionError("Out-of-height single update escaped: " + y);
            }
        }
        for (final int y : new int[] {0, 127}) {
            singleTranslate.invoke(single, new ServerBlockChangePacket(change(1, y, 1, 1, 0)), session);
            final V1_7_3BlockChangePacketData result = channel.readOutbound();
            if (result == null || result.getYPosition() != y || result.getType() != 1) {
                throw new AssertionError("Valid single-block update was dropped or changed");
            }
        }
        singleTranslate.invoke(single, new ServerBlockChangePacket(change(100, 64, 1, 1, 0)), session);
        if (channel.readOutbound() != null) {
            throw new AssertionError("Single update in an unloaded chunk escaped");
        }

        final ServerMultiBlockChangePacket input = new ServerMultiBlockChangePacket(
            change(2, 64, 2, 64, 2), change(2, 65, 2, 64, 8), change(3, 64, 2, 1, 0),
            change(1, 128, 1, 1, 0), change(1, 256, 1, 1, 0), change(1, -1, 1, 1, 0),
            change(-1, 10, 1, 1, 0), change(100, 64, 1, 1, 0));
        multiTranslate.invoke(multi, input, session);
        final V1_7_3MultiBlockChangePacketData first = channel.readOutbound();
        final V1_7_3MultiBlockChangePacketData second = channel.readOutbound();
        if (first == null || first.getX() != 0 || first.getZ() != 0 || first.getSize() != 3
                || !Arrays.equals(first.getTypeArray(), new byte[] {64, 64, 1})
                || !Arrays.equals(first.getMetadataArray(), new byte[] {2, 10, 0})
                || !Arrays.equals(first.getCoordinateArray(), new short[] {0x2240, 0x2241, 0x3240})) {
            throw new AssertionError("Door records, metadata or filtering are incorrect");
        }
        if (second == null || second.getX() != -1 || second.getZ() != 0 || second.getSize() != 1
                || second.getCoordinateArray()[0] != (short) 0xF10A || second.getTypeArray()[0] != 1
                || channel.readOutbound() != null) {
            throw new AssertionError("Cross-chunk grouping or unloaded-chunk filtering is incorrect");
        }
        if (session.getBlockStorage().getBlockAt(2, 64, 2).getBlockId() != 64
                || session.getBlockStorage().getBlockAt(2, 65, 2).getBlockId() != 64) {
            throw new AssertionError("Door cache was not updated before encoding");
        }

        final ServerMultiBlockChangePacket empty = new ServerMultiBlockChangePacket(change(0, 0, 0, 1, 0));
        final Field records = ServerMultiBlockChangePacket.class.getDeclaredField("records");
        records.setAccessible(true);
        records.set(empty, new BlockChangeRecord[0]);
        multiTranslate.invoke(multi, empty, session);
        if (channel.readOutbound() != null) {
            throw new AssertionError("Empty change packet produced output");
        }

        final BlockChangeRecord[] large = new BlockChangeRecord[65536];
        Arrays.fill(large, change(1, 64, 1, 1, 0));
        multiTranslate.invoke(multi, new ServerMultiBlockChangePacket(large), session);
        final V1_7_3MultiBlockChangePacketData full = channel.readOutbound();
        final V1_7_3MultiBlockChangePacketData remainder = channel.readOutbound();
        if (full == null || full.getSize() != 65535 || remainder == null || remainder.getSize() != 1
                || channel.readOutbound() != null) {
            throw new AssertionError("Oversized change set was not split at the wire limit");
        }
        final ByteBuf wire = new MultiBlockChangePacket().writePacketData(full);
        try {
            if (wire.getUnsignedShort(wire.readerIndex() + 8) != 65535 || wire.readableBytes() != 10 + 65535 * 4) {
                throw new AssertionError("Large Beta multi-block packet has an invalid wire length");
            }
        } finally {
            wire.release();
        }
        channel.finishAndReleaseAll();
        System.out.println("Single/multi-block translator integration tests passed");
    }

    private static BlockChangeRecord change(final int x, final int y, final int z, final int id, final int data) {
        return new BlockChangeRecord(new Position(x, y, z), new BlockState(id, data));
    }

    private static Object transformed(final TransformerManager manager, final BasicClassProvider provider, final String name) throws Exception {
        final byte[] bytes = manager.transform(name, provider.getClass(name));
        if (bytes == null) {
            throw new AssertionError("Translator was not transformed: " + name);
        }
        return new TranslatorLoader().define(name, bytes).getConstructor().newInstance();
    }

    private static final class TranslatorLoader extends ClassLoader {

        private TranslatorLoader() {
            super(BlockChangeTranslatorIntegrationTest.class.getClassLoader());
        }

        private Class<?> define(final String name, final byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }

    }

}
