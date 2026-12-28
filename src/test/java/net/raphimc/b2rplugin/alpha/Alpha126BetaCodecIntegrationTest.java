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

import com.github.dirtpowered.betaprotocollib.BetaLib;
import com.github.dirtpowered.betaprotocollib.data.BetaItemStack;
import com.github.dirtpowered.betaprotocollib.data.WatchableObject;
import com.github.dirtpowered.betaprotocollib.data.version.MinecraftVersion;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3AnimationPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3AttachEntityPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3BlockChangePacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3BlockDigPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3BlockItemSwitchPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3BlockPlacePacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3ChatPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3CloseWindowPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3CollectPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3EntityActionPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3EntityEquipmentPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3EntityMetadataPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3HandshakePacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3LoginPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3MapChunkPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3MobSpawnPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3MultiBlockChangePacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3NamedEntitySpawnPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3OpenWindowPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3PickupSpawnPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3UseEntityPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3VehicleSpawnPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3WindowItemsPacketData;
import com.github.dirtpowered.betatorelease.network.codec.PacketDecoder;
import com.github.dirtpowered.betatorelease.network.codec.PacketEncoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import net.raphimc.b2rplugin.ClientProtocolDetector;
import net.raphimc.b2rplugin.world.PartialChunkSections;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Exercises the bridge around the actual Beta2Release packet encoder/decoder. */
public final class Alpha126BetaCodecIntegrationTest {

    private Alpha126BetaCodecIntegrationTest() {
    }

    public static void main(final String[] args) throws IOException, DataFormatException {
        // Beta2Release's TranslatorRegistry initializes this version, even
        // though both versions use the same Beta 1.7 packet registry upstream.
        BetaLib.inject(args.length == 0 ? MinecraftVersion.B_1_6_6 : MinecraftVersion.valueOf(args[0]));
        final EmbeddedChannel channel = new EmbeddedChannel(new ClientProtocolDetector(true, ch -> {
            throw new AssertionError("Alpha handshake was routed to Beta");
        }, ch -> {
            ch.pipeline().addFirst("b2r-decoder", new PacketDecoder());
            ch.pipeline().addAfter("b2r-decoder", "b2r-encoder", new PacketEncoder());
            Alpha126SessionBridge.install(ch.pipeline());
        }));
        final byte[] handshake = alphaText(2, "Player");
        channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(handshake, 0, 2)));
        channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(handshake, 2, handshake.length)));
        final V1_7_3HandshakePacketData decoded = channel.readInbound();
        if (decoded == null || !decoded.getPlayerName().equals("Player")) {
            throw new AssertionError("Beta decoder did not receive the Alpha handshake");
        }
        channel.writeOutbound(new V1_7_3HandshakePacketData("-"));
        assertBytes(alphaText(2, "-"), channel.readOutbound());
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unencoded Beta packet leaked to the socket");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(3, "/early")));
        if (channel.readInbound() != null) {
            throw new AssertionError("Unverified chat reached the Beta decoder");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(alphaLogin()));
        final V1_7_3LoginPacketData login = channel.readInbound();
        if (login == null || login.getEntityId() != 6 || !login.getPlayerName().equals("Player")) {
            throw new AssertionError("Beta decoder did not receive the original Alpha login");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(3, "too soon")));
        if (channel.readInbound() != null) {
            throw new AssertionError("Premature chat reached the Beta decoder before the login response");
        }
        channel.writeOutbound(new V1_7_3LoginPacketData(123, "", 0L, 0));
        final ByteBuf alphaLogin = channel.readOutbound();
        if (alphaLogin == null || alphaLogin.readUnsignedByte() != 1 || alphaLogin.readInt() != 123) {
            throw new AssertionError("Alpha login response not emitted");
        }
        alphaLogin.release();
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(3, "Hello")));
        final V1_7_3ChatPacketData incoming = channel.readInbound();
        if (incoming == null || !incoming.getMessage().equals("Hello")) {
            throw new AssertionError("Beta decoder did not receive chat");
        }
        channel.writeOutbound(new V1_7_3ChatPacketData("Hi"));
        assertBytes(alphaText(3, "Hi"), channel.readOutbound());
        channel.writeOutbound(new V1_7_3ChatPacketData("Hello §aGreen§r!§b"));
        assertBytes(alphaText(3, "Hello Green!"), channel.readOutbound());
        channel.writeOutbound(new V1_7_3BlockChangePacketData(1, 64, 2, 21, 3));
        assertBytes(new byte[] {0x35, 0, 0, 0, 1, 64, 0, 0, 0, 2, 16, 0}, channel.readOutbound());
        blockHeightsThroughBetaEncoder(channel);
        chunkThroughBetaEncoder(channel);
        partialSectionsThroughBetaEncoder(channel);
        crossChunkThroughBetaEncoder(channel);
        channel.writeOutbound(new V1_7_3NamedEntitySpawnPacketData(456, "Bob", 1, 2, 3, (byte) 4, (byte) 5, 0));
        final ByteBuf player = channel.readOutbound();
        if (player == null || player.readUnsignedByte() != 0x14 || player.readInt() != 456
                || player.readUnsignedShort() != 3 || player.readByte() != 'B' || player.readByte() != 'o' || player.readByte() != 'b') {
            throw new AssertionError("Named Beta entity was not sent to Alpha");
        }
        player.release();
        objectSpawnsThroughBetaEncoder(channel);
        channel.writeOutbound(new V1_7_3MobSpawnPacketData(704, (byte) 56, 1, 2, 3, (byte) 4, (byte) 5,
            List.of(new WatchableObject(0, 0, (byte) 1))));
        assertBytes(new byte[] {0x18, 0, 0, 2, (byte) 0xC0, 56, 0, 0, 0, 1,
            0, 0, 0, 2, 0, 0, 0, 3, 4, 5, 0x12, 0, 0, 2, (byte) 0xC0, 102}, channel.readOutbound());
        // Beta2Release emits two watchables with index 0 when both flags are set.
        channel.writeOutbound(new V1_7_3EntityMetadataPacketData(456,
            List.of(new WatchableObject(0, 0, (byte) 2), new WatchableObject(0, 0, (byte) 1))));
        assertBytes(new byte[] {0x12, 0, 0, 1, (byte) 0xC8, 102, 0x12, 0, 0, 1, (byte) 0xC8, 104}, channel.readOutbound());
        channel.writeOutbound(new V1_7_3EntityMetadataPacketData(456, List.of(new WatchableObject(0, 0, (byte) 0))));
        assertBytes(new byte[] {0x12, 0, 0, 1, (byte) 0xC8, 103, 0x12, 0, 0, 1, (byte) 0xC8, 105}, channel.readOutbound());
        channel.writeOutbound(new V1_7_3EntityEquipmentPacketData(456, 0, 1, 0));
        assertBytes(new byte[] {0x10, 0, 0, 1, (byte) 0xC8, 0, 1}, channel.readOutbound());
        channel.writeOutbound(new V1_7_3PickupSpawnPacketData(900, 32, 64, 96, 1, 2, 3, new BetaItemStack(1, 2, 7)));
        assertBytes(new byte[] {0x15, 0, 0, 3, (byte) 0x84, 0, 1, 2, 0, 0, 0, 32,
            0, 0, 0, 64, 0, 0, 0, 96, 1, 2, 3}, channel.readOutbound());
        channel.writeOutbound(new V1_7_3CollectPacketData(900, 456));
        assertBytes(new byte[] {0x16, 0, 0, 3, (byte) 0x84, 0, 0, 1, (byte) 0xC8}, channel.readOutbound());
        channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {0x07, 0, 0, 0, 0, 0, 0, 1, (byte) 0xC8, 1}));
        final V1_7_3UseEntityPacketData attack = channel.readInbound();
        if (attack == null || attack.getTargetEntityId() != 456 || !attack.isLeftClick()) {
            throw new AssertionError("Alpha attack did not reach the Beta decoder");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {0x0E, 2, 0, 0, 0, 1, 64, 0, 0, 0, 2, 5}));
        if (channel.readInbound() != null) {
            throw new AssertionError("Alpha abort was decoded as a Beta finish");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {0x0E, 3, 0, 0, 0, 1, 64, 0, 0, 0, 2, 5}));
        final V1_7_3BlockDigPacketData dig = channel.readInbound();
        if (dig == null || dig.getStatus() != 2 || dig.getX() != 1 || dig.getY() != 64 || dig.getZ() != 2 || dig.getFace() != 5) {
            throw new AssertionError("Alpha finish did not decode as a Beta finish");
        }
        for (int type = 104; type <= 105; type++) {
            channel.writeInbound(Unpooled.buffer().writeByte(0x12).writeInt(123).writeByte(type));
            final V1_7_3EntityActionPacketData action = channel.readInbound();
            if (action == null || action.getEntityId() != 123 || action.getState() != (type == 104 ? 1 : 2)) {
                throw new AssertionError("Alpha sneaking did not decode as a Beta entity action");
            }
        }
        channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {0x12, 0, 0, 0, 0, 1}));
        final V1_7_3AnimationPacketData swing = channel.readInbound();
        if (swing == null || swing.getAnimate() != 1) {
            throw new AssertionError("Alpha hand swing did not reach the Beta decoder");
        }
        final BetaItemStack[] items = new BetaItemStack[45];
        items[39] = new BetaItemStack(35, 8, 14);
        channel.writeOutbound(new V1_7_3WindowItemsPacketData(0, items));
        final ByteBuf displayedInventory = channel.readOutbound();
        if (displayedInventory == null) {
            throw new AssertionError("Alpha inventory was not emitted");
        }
        displayedInventory.release();
        channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {0x0F, 0, 35, 0, 0, 0, 5, 64, 0, 0, 0, 6, 1}));
        final V1_7_3BlockItemSwitchPacketData selected = channel.readInbound();
        final V1_7_3BlockPlacePacketData placed = channel.readInbound();
        if (selected == null || selected.getSlot() != 3 || placed == null || placed.getX() != 5
                || placed.getY() != 64 || placed.getZ() != 6 || placed.getDirection() != 1
                || placed.getBetaItemStack() == null || placed.getBetaItemStack().getBlockId() != 35
                || placed.getBetaItemStack().getAmount() != 8 || placed.getBetaItemStack().getData() != 14) {
            throw new AssertionError("Alpha placement did not decode as a Beta slot change followed by placement");
        }
        channel.writeInbound(alphaInventory(8));
        if (channel.readInbound() != null || channel.readOutbound() != null) {
            throw new AssertionError("Unchanged Alpha inventory report escaped the bridge");
        }
        final ByteBuf expectedCorrection = alphaInventory(8);
        final byte[] expectedInventory = new byte[expectedCorrection.readableBytes()];
        expectedCorrection.readBytes(expectedInventory);
        expectedCorrection.release();
        channel.writeInbound(alphaInventory(4));
        assertBytes(expectedInventory, channel.readOutbound());
        if (channel.readInbound() != null) {
            throw new AssertionError("Unsupported Alpha inventory edit reached the Beta decoder");
        }
        channel.writeOutbound(new V1_7_3OpenWindowPacketData(5, 0, "Chest", 27));
        channel.runPendingTasks();
        final V1_7_3CloseWindowPacketData closed = channel.readInbound();
        if (closed == null || closed.getWindowId() != 5) {
            throw new AssertionError("Suppressed window was not closed through the Beta decoder");
        }
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unexpected extra outbound data");
        }
        reusedWindowIdThroughBetaDecoder(channel);
        channel.finishAndReleaseAll();
        betaHandshakeStillWorks(false);
        betaHandshakeStillWorks(true);
        System.out.println("Alpha/Beta2Release codec integration tests passed");
    }

    private static void objectSpawnsThroughBetaEncoder(final EmbeddedChannel channel) {
        channel.writeOutbound(new V1_7_3VehicleSpawnPacketData(700, 1, 32, 64, 96, 0, 0, 0, 0));
        assertBytes(new byte[] {0x17, 0, 0, 2, (byte) 0xBC, 1, 0, 0, 0, 32,
            0, 0, 0, 64, 0, 0, 0, 96}, channel.readOutbound());
        channel.writeInbound(Unpooled.buffer().writeByte(7).writeInt(123).writeInt(700).writeByte(0));
        final V1_7_3UseEntityPacketData interact = channel.readInbound();
        if (interact == null || interact.getTargetEntityId() != 700 || interact.isLeftClick()) {
            throw new AssertionError("Visible vehicle interaction did not reach Beta");
        }
        channel.writeOutbound(new V1_7_3AttachEntityPacketData(123, 700));
        assertBytes(new byte[] {0x27, 0, 0, 0, 123, 0, 0, 2, (byte) 0xBC}, channel.readOutbound());
        channel.writeOutbound(new V1_7_3AttachEntityPacketData(123, -1));
        assertBytes(new byte[] {0x27, 0, 0, 0, 123, -1, -1, -1, -1}, channel.readOutbound());
        channel.writeOutbound(new V1_7_3AttachEntityPacketData(123, 999));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unknown vehicle attachment was forwarded");
        }
        // An unsupported entity reusing an existing ID must remove the old
        // visible boat, otherwise the client can still interact with a ghost.
        channel.writeOutbound(new V1_7_3VehicleSpawnPacketData(700, 62, 1, 2, 3, 0, 0, 0, 0));
        assertBytes(new byte[] {0x1D, 0, 0, 2, (byte) 0xBC}, channel.readOutbound());
        channel.writeInbound(Unpooled.buffer().writeByte(7).writeInt(123).writeInt(700).writeByte(0));
        if (channel.readInbound() != null) {
            throw new AssertionError("Unsupported replacement left a targetable ghost");
        }
        // Neither supported nor unsupported spawns may reuse the local ID.
        channel.writeOutbound(new V1_7_3VehicleSpawnPacketData(123, 62, 1, 2, 3, 0, 0, 0, 0));
        channel.writeOutbound(new V1_7_3VehicleSpawnPacketData(123, 1, 1, 2, 3, 0, 0, 0, 0));
        channel.writeOutbound(new V1_7_3MobSpawnPacketData(123, (byte) 54, 1, 2, 3, (byte) 0, (byte) 0, List.of()));
        channel.writeOutbound(new V1_7_3PickupSpawnPacketData(123, 0, 0, 0, 0, 0, 0, new BetaItemStack(1, 1, 0)));
        channel.writeOutbound(new V1_7_3NamedEntitySpawnPacketData(123, "Bob", 1, 2, 3, (byte) 0, (byte) 0, 0));
        if (channel.readOutbound() != null) {
            throw new AssertionError("A spawn reused the local player ID");
        }
        channel.writeOutbound(new V1_7_3AnimationPacketData(123, 1));
        assertBytes(new byte[] {0x12, 0, 0, 0, 123, 1}, channel.readOutbound());
        channel.writeOutbound(new V1_7_3VehicleSpawnPacketData(701, 60, 1, 2, 3, 123, -456, 789, 456));
        final ByteBuf combined = channel.readOutbound();
        final EmbeddedChannel framer = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.CLIENTBOUND));
        framer.writeInbound(combined);
        assertBytes(new byte[] {0x17, 0, 0, 2, (byte) 0xBD, 60, 0, 0, 0, 1,
            0, 0, 0, 2, 0, 0, 0, 3}, framer.readInbound());
        assertBytes(new byte[] {0x1C, 0, 0, 2, (byte) 0xBD, 0, 123, (byte) 0xFE, 0x38, 3, 0x15}, framer.readInbound());
        if (framer.readInbound() != null) {
            throw new AssertionError("Unexpected Alpha object packet");
        }
        framer.finishAndReleaseAll();
        channel.writeInbound(Unpooled.buffer().writeByte(7).writeInt(123).writeInt(701).writeByte(1));
        if (channel.readInbound() != null) {
            throw new AssertionError("Projectile interaction should be suppressed");
        }
        channel.writeOutbound(new V1_7_3VehicleSpawnPacketData(702, 62, 1, 2, 3, 0, 0, 0, 0));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unknown Alpha object type was forwarded");
        }
        channel.writeOutbound(new V1_7_3PickupSpawnPacketData(703, 0, 0, 0, 0, 0, 0, new BetaItemStack(1, 1, 0)));
        ((ByteBuf) channel.readOutbound()).release();
        channel.writeOutbound(new V1_7_3CollectPacketData(703, 700));
        assertBytes(new byte[] {0x1D, 0, 0, 2, (byte) 0xBF}, channel.readOutbound());
    }

    private static ByteBuf alphaInventory(final int amount) {
        final ByteBuf packet = Unpooled.buffer().writeByte(5).writeInt(-1).writeShort(37);
        for (int slot = 0; slot < 37; slot++) {
            if (slot == 3) {
                // Beta wool damage 14 is displayed as Alpha wool damage 0.
                packet.writeShort(35).writeByte(amount).writeShort(0);
            } else {
                packet.writeShort(-1);
            }
        }
        return packet;
    }

    private static void reusedWindowIdThroughBetaDecoder(final EmbeddedChannel channel) {
        final AtomicBoolean oldCloseRan = new AtomicBoolean();
        final AtomicInteger closeCount = new AtomicInteger();
        channel.pipeline().addLast("window-close-probe", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(final ChannelHandlerContext ctx, final Object message) {
                if (message instanceof V1_7_3CloseWindowPacketData) {
                    closeCount.incrementAndGet();
                }
                ctx.fireChannelRead(message);
            }
        });
        channel.eventLoop().execute(() -> {
            channel.pipeline().write(new V1_7_3OpenWindowPacketData(5, 0, "First", 27));
            // This runs between the two deferred close tasks. Do not call
            // readInbound here: EmbeddedChannel runs pending tasks there.
            channel.eventLoop().execute(() -> oldCloseRan.set(closeCount.get() != 0));
            channel.pipeline().write(new V1_7_3OpenWindowPacketData(5, 0, "Second", 27));
        });
        channel.runPendingTasks();
        final V1_7_3CloseWindowPacketData closed = channel.readInbound();
        if (oldCloseRan.get() || closed == null || closed.getWindowId() != 5
                || channel.readInbound() != null || channel.readOutbound() != null) {
            throw new AssertionError("A deferred close was applied to a later window with the same ID");
        }
    }

    private static void blockHeightsThroughBetaEncoder(final EmbeddedChannel channel) {
        channel.writeOutbound(new V1_7_3BlockChangePacketData(1, 200, 2, 21, 3));
        if (channel.readOutbound() != null || !channel.isActive()) {
            throw new AssertionError("Out-of-height block update closed the connection or reached Alpha");
        }
        channel.writeOutbound(new V1_7_3MultiBlockChangePacketData(-7, 9,
            new short[] {0x1000, 0x2080, 0x307F, 0x40FF}, new byte[] {21, 96, 1, 21}, new byte[] {3, 5, 7, 8}, 4));
        assertBytes(new byte[] {0x34, -1, -1, -1, -7, 0, 0, 0, 9, 0, 2,
            0x10, 0, 0x30, 0x7F, 16, 1, 0, 7}, channel.readOutbound());
        channel.writeOutbound(new V1_7_3MultiBlockChangePacketData(1, 2,
            new short[] {(short) 0xFF80, (short) 0xFFFF}, new byte[] {1, 1}, new byte[] {0, 0}, 2));
        if (channel.readOutbound() != null || !channel.isActive()) {
            throw new AssertionError("Invisible block updates closed the connection or reached Alpha");
        }
        final int count = 65535;
        final short[] positions = new short[count];
        final byte[] blocks = new byte[count];
        final byte[] metadata = new byte[count];
        Arrays.fill(positions, (short) 0x007F);
        Arrays.fill(blocks, (byte) 21);
        positions[0] = (short) 0x0080;
        channel.writeOutbound(new V1_7_3MultiBlockChangePacketData(-3, 4, positions, blocks, metadata, count));
        final ByteBuf large = channel.readOutbound();
        try {
            if (large == null || large.readUnsignedByte() != 0x34 || large.readInt() != -3 || large.readInt() != 4
                    || large.readUnsignedShort() != count - 1 || large.readableBytes() != (count - 1) * 4
                    || large.getUnsignedShort(large.readerIndex()) != 0x007F
                    || large.getUnsignedByte(large.readerIndex() + (count - 1) * 2) != 16) {
                throw new AssertionError("Large Beta multi-block update was not translated correctly");
            }
        } finally {
            if (large != null) {
                large.release();
            }
        }
    }

    private static void chunkThroughBetaEncoder(final EmbeddedChannel channel) throws DataFormatException {
        final int blocks = 16 * 128 * 16;
        final byte[] raw = new byte[blocks * 5 / 2];
        raw[0] = 21; // Lapis ore is displayed as coal ore in Alpha.
        raw[blocks] = 3;
        raw[blocks * 3 / 2] = 7; // Preserve lighting.
        channel.writeOutbound(new V1_7_3MapChunkPacketData(-16, 0, 32, 16, 128, 16, raw));
        final ByteBuf packet = channel.readOutbound();
        if (packet == null) {
            throw new AssertionError("Missing Alpha chunk");
        }
        try {
            if (packet.readUnsignedByte() != 0x33 || packet.readInt() != -16 || packet.readShort() != 0
                    || packet.readInt() != 32 || packet.readUnsignedByte() != 15
                    || packet.readUnsignedByte() != 127 || packet.readUnsignedByte() != 15) {
                throw new AssertionError("Wrong Alpha chunk header");
            }
            final int size = packet.readInt();
            if (size != packet.readableBytes()) {
                throw new AssertionError("Wrong Alpha compressed chunk length");
            }
            final byte[] compressed = new byte[size];
            packet.readBytes(compressed);
            final byte[] decoded = new byte[raw.length + 1];
            final Inflater inflater = new Inflater();
            try {
                inflater.setInput(compressed);
                final int length = inflater.inflate(decoded);
                if (length != raw.length || !inflater.finished() || decoded[0] != 16
                        || (decoded[blocks] & 15) != 0 || decoded[blocks * 3 / 2] != 7) {
                    throw new AssertionError("Beta chunk did not survive Alpha translation");
                }
            } finally {
                inflater.end();
            }
        } finally {
            packet.release();
        }
    }

    private static void partialSectionsThroughBetaEncoder(final EmbeddedChannel channel) throws DataFormatException {
        final byte[] full = new byte[16 * 128 * 16 * 5 / 2];
        Arrays.fill(full, 0, 32768, (byte) 1);
        for (int i = 32768; i < full.length; i++) {
            full[i] = (byte) (i * 37 + i / 4096);
        }
        for (int section = 0; section < 8; section++) {
            final byte[] raw = PartialChunkSections.extract(full, section);
            channel.writeOutbound(new V1_7_3MapChunkPacketData(-32, section * 16, 48, 16, 16, 16, raw));
            final ByteBuf packet = channel.readOutbound();
            if (packet == null) {
                throw new AssertionError("Missing Alpha partial section");
            }
            try {
                if (packet.readUnsignedByte() != 0x33 || packet.readInt() != -32 || packet.readShort() != section * 16
                        || packet.readInt() != 48 || packet.readUnsignedByte() != 15
                        || packet.readUnsignedByte() != 15 || packet.readUnsignedByte() != 15) {
                    throw new AssertionError("Incorrect Alpha section header");
                }
                final byte[] compressed = new byte[packet.readInt()];
                packet.readBytes(compressed);
                final byte[] decoded = new byte[raw.length + 1];
                final Inflater inflater = new Inflater();
                try {
                    inflater.setInput(compressed);
                    final int length = inflater.inflate(decoded);
                    if (length != raw.length || !inflater.finished() || packet.isReadable()
                            || !Arrays.equals(raw, Arrays.copyOf(decoded, raw.length))) {
                        throw new AssertionError("Partial section data was changed");
                    }
                } finally {
                    inflater.end();
                }
            } finally {
                packet.release();
            }
        }
    }

    private static void crossChunkThroughBetaEncoder(final EmbeddedChannel channel) throws DataFormatException {
        final byte[] raw = new byte[20]; // four chunks, two blocks per chunk
        final byte[] expected = new byte[raw.length];
        for (int segment = 0; segment < 4; segment++) {
            final int offset = segment * 5;
            raw[offset] = 21;
            raw[offset + 1] = 1;
            raw[offset + 2] = (byte) 0xA3;
            raw[offset + 3] = (byte) (0x30 + segment);
            raw[offset + 4] = (byte) (0x70 + segment);
            expected[offset] = 16;
            expected[offset + 1] = 1;
            expected[offset + 2] = (byte) 0xA0;
            expected[offset + 3] = raw[offset + 3];
            expected[offset + 4] = raw[offset + 4];
        }
        channel.writeOutbound(new V1_7_3MapChunkPacketData(-1, 0, 15, 2, 2, 2, raw));
        final ByteBuf packet = channel.readOutbound();
        if (packet == null) {
            throw new AssertionError("Missing cross-chunk update");
        }
        try {
            if (packet.readUnsignedByte() != 0x33 || packet.readInt() != -1 || packet.readShort() != 0
                    || packet.readInt() != 15 || packet.readUnsignedByte() != 1
                    || packet.readUnsignedByte() != 1 || packet.readUnsignedByte() != 1) {
                throw new AssertionError("Cross-chunk header was corrupted");
            }
            final byte[] compressed = new byte[packet.readInt()];
            packet.readBytes(compressed);
            final byte[] result = new byte[raw.length + 1];
            final Inflater inflater = new Inflater();
            try {
                inflater.setInput(compressed);
                final int length = inflater.inflate(result);
                if (length != raw.length || !inflater.finished() || packet.isReadable()
                        || !Arrays.equals(expected, Arrays.copyOf(result, raw.length))) {
                    throw new AssertionError("Cross-chunk Beta packet was corrupted");
                }
            } finally {
                inflater.end();
            }
        } finally {
            packet.release();
        }
    }

    private static void betaHandshakeStillWorks(final boolean experimentalAlpha) {
        final EmbeddedChannel channel = new EmbeddedChannel(new ClientProtocolDetector(experimentalAlpha, ch -> {
            ch.pipeline().addFirst("b2r-decoder", new PacketDecoder());
            ch.pipeline().addAfter("b2r-decoder", "b2r-encoder", new PacketEncoder());
        }, ch -> {
            throw new AssertionError("Beta handshake was routed to Alpha");
        }));
        final byte[] handshake = {2, 0, 3, 0, 'B', 0, 'o', 0, 'b'};
        for (final byte b : handshake) {
            channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {b}));
        }
        final V1_7_3HandshakePacketData decoded = channel.readInbound();
        if (decoded == null || !decoded.getPlayerName().equals("Bob") || channel.pipeline().get("alpha-framer") != null) {
            throw new AssertionError("Fragmented Beta handshake was not preserved");
        }
        channel.finishAndReleaseAll();
    }

    private static void assertBytes(final byte[] expected, final ByteBuf buffer) {
        if (buffer == null) {
            throw new AssertionError("Missing Alpha packet");
        }
        try {
            final byte[] actual = new byte[buffer.readableBytes()];
            buffer.readBytes(actual);
            if (!Arrays.equals(expected, actual)) {
                throw new AssertionError("Unexpected Alpha packet " + Arrays.toString(actual));
            }
        } finally {
            buffer.release();
        }
    }

    private static byte[] alphaText(final int id, final String text) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream stream = new DataOutputStream(bytes)) {
            stream.writeByte(id);
            stream.writeUTF(text);
        }
        return bytes.toByteArray();
    }

    private static byte[] alphaLogin() throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream stream = new DataOutputStream(bytes)) {
            stream.writeByte(1);
            stream.writeInt(6);
            stream.writeUTF("Player");
            stream.writeUTF("");
            stream.writeLong(0);
            stream.writeByte(0);
        }
        return bytes.toByteArray();
    }

}
