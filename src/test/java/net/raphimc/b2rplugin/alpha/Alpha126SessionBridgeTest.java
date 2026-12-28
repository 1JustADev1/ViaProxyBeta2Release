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

import com.github.dirtpowered.betaprotocollib.model.Packet;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufInputStream;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.MessageToMessageEncoder;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.util.ReferenceCountUtil;
import net.raphimc.b2rplugin.ClientProtocolDetector;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public final class Alpha126SessionBridgeTest {

    private Alpha126SessionBridgeTest() {
    }

    public static void main(final String[] args) throws IOException {
        handshakeAndGameplay();
        loginGating();
        unsupportedVersion();
        initialAlpha();
        strictVersionRejectsAlpha14();
        onlineModeRejectsAlpha13();
        alphaProtocol1();
        alphaProtocol2();
        alphaProtocol3();
        alphaProtocol4();
        alphaProtocol5();
        alphaProtocol5Session();
        windowStateTransitions();
        objectSpawnLifecycle();
        suppressedSpawnReusesId();
        localPlayerIdRemainsProtected();
        entityMetadata();
        explosionHeightFiltering();
        betaUnaffected(false);
        betaUnaffected(true);
        System.out.println("Experimental Alpha session bridge tests passed");
    }

    private static void handshakeAndGameplay() throws IOException {
        final AtomicReference<String> selected = new AtomicReference<>("other");
        final EmbeddedChannel channel = channel(true, selected);
        final byte[] handshake = alphaText(2, "Player");
        for (int i = 0; i < handshake.length; i++) {
            channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {handshake[i]}));
            if (i < handshake.length - 1 && channel.readInbound() != null) {
                throw new AssertionError("Incomplete handshake reached Beta");
            }
        }
        if (!selected.get().equals("alpha")) {
            throw new AssertionError("Alpha route not selected");
        }
        assertBytes(betaText(2, "Player"), channel.readInbound());
        channel.writeOutbound(Unpooled.wrappedBuffer(betaText(2, "-")));
        assertBytes(alphaText(2, "-"), channel.readOutbound());

        final byte[] login = alphaLogin(6);
        channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(login, 0, 7)));
        if (channel.readInbound() != null) {
            throw new AssertionError("Incomplete login reached Beta");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(login, 7, login.length)));
        final ByteBuf betaLogin = channel.readInbound();
        if (betaLogin == null || betaLogin.readUnsignedByte() != 1 || betaLogin.readInt() != 6) {
            throw new AssertionError("Alpha version was lost or rewritten");
        }
        betaLogin.release();
        final ByteBuf loginResponse = Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(77).writeByte(-1);
        channel.writeOutbound(loginResponse);
        final ByteBuf alphaLogin = channel.readOutbound();
        try (DataInputStream data = new DataInputStream(new ByteBufInputStream(alphaLogin))) {
            if (data.readUnsignedByte() != 1 || data.readInt() != 123 || !data.readUTF().equals("") || !data.readUTF().equals("")
                    || data.readLong() != 77 || data.readByte() != -1 || data.available() != 0) {
                throw new AssertionError("Wrong Alpha login response");
            }
        } finally {
            alphaLogin.release();
        }
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(3, "Hello")));
        assertBytes(betaText(3, "Hello"), channel.readInbound());
        channel.writeOutbound(Unpooled.wrappedBuffer(betaText(3, "Hello")));
        assertBytes(alphaText(3, "Hello"), channel.readOutbound());
        // Beta2Release's actual encoder emits both bytes and its Packet object.
        channel.writeOutbound(new FakeBetaPacket());
        assertBytes(alphaText(3, "Encoded"), channel.readOutbound());
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unencoded Beta packet leaked to the socket");
        }

        final byte[] move = new byte[42];
        move[0] = 0x0D;
        move[41] = 1;
        channel.writeInbound(Unpooled.wrappedBuffer(move.clone()));
        assertBytes(move, channel.readInbound());
        channel.writeOutbound(Unpooled.wrappedBuffer(move.clone()));
        assertBytes(move, channel.readOutbound());
        channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {9}));
        assertBytes(new byte[] {9, (byte) 0xFF}, channel.readInbound());
        channel.writeOutbound(Unpooled.wrappedBuffer(new byte[] {8, 0, 25}));
        assertBytes(new byte[] {8, 20}, channel.readOutbound());

        final ByteBuf block = Unpooled.buffer().writeByte(0x35).writeInt(1).writeByte(64).writeInt(2).writeByte(21).writeByte(3);
        channel.writeOutbound(block);
        final ByteBuf actual = channel.readOutbound();
        final byte[] expected = new byte[] {0x35, 0, 0, 0, 1, 64, 0, 0, 0, 2, 16, 0};
        assertBytes(expected, actual);

        // Alpha 3 is finish; Alpha 2 is abort, not Beta's finish action 2.
        for (final int status : new int[] {0, 3}) {
            final byte[] digging = {0x0E, (byte) status, 0, 0, 0, 1, 64, 0, 0, 0, 2, 5};
            for (final byte b : digging) {
                channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {b}));
            }
            digging[1] = (byte) (status == 3 ? 2 : 0);
            assertBytes(digging, channel.readInbound());
        }
        for (final int status : new int[] {1, 2}) {
            channel.writeInbound(Unpooled.buffer().writeByte(0x0E).writeByte(status).writeZero(10));
            if (channel.readInbound() != null) {
                throw new AssertionError("Alpha progress/abort became a Beta finish");
            }
        }
        final ByteBuf droppedDigging = Unpooled.wrappedBuffer(new byte[] {0x0E, 4, 0, 0, 0, 1, 64, 0, 0, 0, 2, 5});
        channel.writeInbound(droppedDigging);
        if (channel.readInbound() != null || droppedDigging.refCnt() != 0) {
            throw new AssertionError("Unsupported drop action was forwarded or leaked");
        }
        for (final byte[] invalid : new byte[][] {
                {0x0E, 0, 0, 0, 0, 1, (byte) 128, 0, 0, 0, 2, 0},
                {0x0E, 3, 0, 0, 0, 1, 64, 0, 0, 0, 2, 6},
                {0x12, 0, 0, 0, 0, 3}}) {
            channel.writeInbound(Unpooled.wrappedBuffer(invalid));
            if (channel.readInbound() != null) {
                throw new AssertionError("Invalid or unsupported action was forwarded");
            }
        }
        final byte[] swing = {0x12, 0, 0, 0, 0, 1};
        channel.writeInbound(Unpooled.wrappedBuffer(swing.clone()));
        assertBytes(swing, channel.readInbound());
        for (int type = 104; type <= 105; type++) {
            channel.writeInbound(Unpooled.buffer().writeByte(0x12).writeInt(123).writeByte(type));
            assertBytes(new byte[] {0x13, 0, 0, 0, 123, (byte) (type == 104 ? 1 : 2)}, channel.readInbound());
            channel.writeInbound(Unpooled.buffer().writeByte(0x12).writeInt(456).writeByte(type));
            if (channel.readInbound() != null) {
                throw new AssertionError("Sneaking with a different entity ID was forwarded");
            }
        }
        // Unsupported inventory packets remain suppressed.
        final ByteBuf droppedInventory = Unpooled.wrappedBuffer(new byte[] {0x68, 0, 0, 0});
        channel.writeOutbound(droppedInventory);
        if (channel.readOutbound() != null || droppedInventory.refCnt() != 0) {
            throw new AssertionError("Unsupported inventory was forwarded or leaked");
        }
        inventory(channel);
        entities(channel);
        for (final int invalidId : new int[] {0, 128, 255}) {
            channel.writeOutbound(Unpooled.buffer().writeByte(0x64).writeByte(invalidId));
            channel.runPendingTasks();
            if (channel.readInbound() != null || channel.readOutbound() != null) {
                throw new AssertionError("Unsupported window ID was auto-closed or exposed: " + invalidId);
            }
        }
        channel.finishAndReleaseAll();
    }

    private static void inventory(final EmbeddedChannel channel) {
        final ByteBuf beta = Unpooled.buffer().writeByte(0x68).writeByte(0).writeShort(45);
        for (int i = 0; i < 45; i++) {
            if (i == 36) {
                beta.writeShort(1).writeByte(10).writeShort(0);
            } else {
                beta.writeShort(-1);
            }
        }
        channel.writeOutbound(beta);
        final ByteBuf combined = channel.readOutbound();
        if (combined == null) {
            throw new AssertionError("No Alpha inventory projection");
        }
        final EmbeddedChannel framer = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.CLIENTBOUND));
        framer.writeInbound(combined);
        final ByteBuf main = framer.readInbound();
        if (main == null || main.readUnsignedByte() != 5 || main.readInt() != -1 || main.readShort() != 37
                || main.readShort() != 1 || main.readUnsignedByte() != 10 || main.readShort() != 0) {
            throw new AssertionError("Wrong inventory projection");
        }
        main.release();
        final ByteBuf craft = framer.readInbound();
        final ByteBuf armor = framer.readInbound();
        if (craft == null || armor == null || framer.readInbound() != null) {
            throw new AssertionError("Wrong number of inventory frames");
        }
        craft.release();
        armor.release();
        framer.finishAndReleaseAll();

        final byte[] selected = {0x10, 0, 0, 0, 0, 0, 1};
        final byte[] place = {0x0F, 0, 1, 0, 0, 0, 5, 64, 0, 0, 0, 6, 1};
        channel.writeInbound(Unpooled.wrappedBuffer(selected.clone()));
        assertBytes(new byte[] {0x10, 0, 0}, channel.readInbound());
        channel.writeInbound(Unpooled.wrappedBuffer(place.clone()));
        assertBytes(new byte[] {0x10, 0, 0, 0x0F, 0, 0, 0, 5, 64, 0, 0, 0, 6, 1, 0, 1, 10, 0, 0}, channel.readInbound());

        // Duplicate IDs cannot identify a slot; never guess which is selected.
        channel.writeOutbound(Unpooled.buffer().writeByte(0x67).writeByte(0).writeShort(37).writeShort(1).writeByte(1).writeShort(0));
        ((ByteBuf) channel.readOutbound()).release();
        channel.writeInbound(Unpooled.wrappedBuffer(place.clone()));
        if (channel.readInbound() != null) {
            throw new AssertionError("Ambiguous hotbar item was used");
        }
        channel.writeOutbound(Unpooled.buffer().writeByte(0x67).writeByte(0).writeShort(37).writeShort(-1));
        ((ByteBuf) channel.readOutbound()).release();
        channel.writeInbound(Unpooled.wrappedBuffer(place.clone()));
        assertBytes(new byte[] {0x10, 0, 0, 0x0F, 0, 0, 0, 5, 64, 0, 0, 0, 6, 1, 0, 1, 10, 0, 0}, channel.readInbound());

        channel.writeOutbound(Unpooled.wrappedBuffer(new byte[] {0x64, 5}));
        channel.runPendingTasks();
        assertBytes(new byte[] {0x65, 5}, channel.readInbound());
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unsupported window was sent to Alpha");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(selected.clone()));
        if (channel.readInbound() != null) {
            throw new AssertionError("Closing a window restored a stale snapshot");
        }
        channel.writeOutbound(Unpooled.buffer().writeByte(0x67).writeByte(0).writeShort(37).writeShort(-1));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Partial update after a window replayed a stale inventory group");
        }
        snapshot(channel);
        channel.writeInbound(Unpooled.wrappedBuffer(selected.clone()));
        assertBytes(new byte[] {0x10, 0, 0}, channel.readInbound());

        // Identical Alpha inventory reports do not disable the trusted view.
        channel.writeInbound(alphaInventory(10));
        if (channel.readInbound() != null || channel.readOutbound() != null) {
            throw new AssertionError("Unchanged inventory report was forwarded or corrected");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(selected.clone()));
        assertBytes(new byte[] {0x10, 0, 0}, channel.readInbound());

        // Changed Alpha inventory reports are not synchronized to the server;
        // return the last known server group directly in Alpha format instead.
        channel.writeInbound(alphaInventory(9));
        final ByteBuf expectedCorrection = alphaInventory(10);
        final byte[] expectedInventory = new byte[expectedCorrection.readableBytes()];
        expectedCorrection.readBytes(expectedInventory);
        expectedCorrection.release();
        assertBytes(expectedInventory, channel.readOutbound());
        if (channel.readInbound() != null) {
            throw new AssertionError("Inventory edit was forwarded to Beta");
        }
        channel.writeInbound(Unpooled.buffer().writeByte(5).writeInt(-1).writeShort(0));
        channel.writeInbound(Unpooled.wrappedBuffer(selected.clone()));
        channel.writeInbound(Unpooled.wrappedBuffer(place.clone()));
        if (channel.readInbound() != null) {
            throw new AssertionError("Stale inventory was used after a client edit");
        }

        // Respawn resets the Alpha client's inventory. Never resurrect stale
        // cached slots when a partial update arrives afterwards.
        channel.writeOutbound(Unpooled.wrappedBuffer(new byte[] {0x09, 0}));
        assertBytes(new byte[] {0x09}, channel.readOutbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(0x67).writeByte(0).writeShort(37).writeShort(-1));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Partial update after respawn invented an inventory group");
        }
    }

    private static ByteBuf alphaInventory(final int amount) {
        final ByteBuf packet = Unpooled.buffer().writeByte(5).writeInt(-1).writeShort(37)
            .writeShort(1).writeByte(amount).writeShort(0);
        for (int slot = 1; slot < 37; slot++) {
            packet.writeShort(-1);
        }
        return packet;
    }

    private static void snapshot(final EmbeddedChannel channel) {
        final ByteBuf beta = Unpooled.buffer().writeByte(0x68).writeByte(0).writeShort(45);
        for (int i = 0; i < 45; i++) {
            if (i == 36) {
                beta.writeShort(1).writeByte(10).writeShort(0);
            } else {
                beta.writeShort(-1);
            }
        }
        channel.writeOutbound(beta);
        final ByteBuf displayed = channel.readOutbound();
        if (displayed == null) {
            throw new AssertionError("Missing projected inventory");
        }
        displayed.release();
    }

    private static void entities(final EmbeddedChannel channel) {
        // Unknown targets and updates are suppressed until the entity is visible.
        final byte[] attack = {0x07, 0, 0, 0, 0, 0, 0, 1, (byte) 0xC8, 1};
        channel.writeInbound(Unpooled.wrappedBuffer(attack.clone()));
        if (channel.readInbound() != null) {
            throw new AssertionError("Attack on an unknown entity was forwarded");
        }
        final ByteBuf unknownMove = Unpooled.buffer().writeByte(0x1F).writeInt(456).writeZero(3);
        channel.writeOutbound(unknownMove);
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unknown entity update was forwarded");
        }
        final ByteBuf spawn = Unpooled.buffer().writeByte(0x14).writeInt(456).writeShort(3)
            .writeChar('B').writeChar('o').writeChar('b').writeZero(14).writeShort(351);
        channel.writeOutbound(spawn);
        final ByteBuf shown = channel.readOutbound();
        if (shown == null || shown.readUnsignedByte() != 0x14 || shown.readInt() != 456 || shown.readUnsignedShort() != 3
                || shown.readByte() != 'B' || shown.readByte() != 'o' || shown.readByte() != 'b' || shown.readableBytes() != 16
                || shown.getShort(shown.writerIndex() - 2) != 0) {
            throw new AssertionError("Player spawn was not translated");
        }
        shown.release();
        channel.writeOutbound(Unpooled.buffer().writeByte(5).writeInt(456).writeShort(0).writeShort(1).writeShort(0));
        assertBytes(new byte[] {0x10, 0, 0, 1, (byte) 0xC8, 0, 1}, channel.readOutbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(5).writeInt(456).writeShort(0).writeShort(351).writeShort(0));
        assertBytes(new byte[] {0x10, 0, 0, 1, (byte) 0xC8, 0, 0}, channel.readOutbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(5).writeInt(456).writeShort(1).writeShort(1).writeShort(0));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unsupported equipment slot was forwarded");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(attack.clone()));
        assertBytes(attack, channel.readInbound());
        final byte[] invalidAttack = attack.clone();
        invalidAttack[9] = 2;
        channel.writeInbound(Unpooled.wrappedBuffer(invalidAttack));
        if (channel.readInbound() != null) {
            throw new AssertionError("Invalid entity action was forwarded");
        }
        final byte[] move = {0x1F, 0, 0, 1, (byte) 0xC8, 1, 2, 3};
        channel.writeOutbound(Unpooled.wrappedBuffer(move.clone()));
        assertBytes(move, channel.readOutbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(0x1D).writeInt(456));
        assertBytes(new byte[] {0x1D, 0, 0, 1, (byte) 0xC8}, channel.readOutbound());
        channel.writeInbound(Unpooled.wrappedBuffer(attack.clone()));
        if (channel.readInbound() != null) {
            throw new AssertionError("Attack on a removed entity was forwarded");
        }
        channel.writeOutbound(Unpooled.wrappedBuffer(move.clone()));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Removed entity update was forwarded");
        }
        final ByteBuf itemSpawn = Unpooled.buffer().writeByte(0x15).writeInt(900).writeShort(1).writeByte(2).writeShort(7)
            .writeInt(32).writeInt(64).writeInt(96).writeByte(1).writeByte(2).writeByte(3);
        channel.writeOutbound(itemSpawn);
        final ByteBuf item = channel.readOutbound();
        if (item == null || item.readableBytes() != 23 || item.readUnsignedByte() != 0x15 || item.readInt() != 900
                || item.readShort() != 1 || item.readByte() != 2 || item.readInt() != 32 || item.readInt() != 64
                || item.readInt() != 96 || item.readByte() != 1 || item.readByte() != 2 || item.readByte() != 3) {
            throw new AssertionError("Dropped item was not translated");
        }
        item.release();
        channel.writeInbound(Unpooled.buffer().writeByte(7).writeInt(0).writeInt(900).writeByte(1));
        if (channel.readInbound() != null) {
            throw new AssertionError("Dropped item was treated as an attack target");
        }
        channel.writeOutbound(Unpooled.buffer().writeByte(0x16).writeInt(900).writeInt(123));
        assertBytes(new byte[] {0x16, 0, 0, 3, (byte) 0x84, 0, 0, 0, 123}, channel.readOutbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(0x15).writeInt(901).writeShort(1).writeByte(1).writeShort(0).writeZero(15));
        ((ByteBuf) channel.readOutbound()).release();
        channel.writeOutbound(Unpooled.buffer().writeByte(0x16).writeInt(901).writeInt(999));
        assertBytes(new byte[] {0x1D, 0, 0, 3, (byte) 0x85}, channel.readOutbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(0x15).writeInt(902).writeShort(351).writeByte(1).writeShort(0).writeZero(15));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unsupported dropped item reached Alpha");
        }
        final ByteBuf zombie = Unpooled.buffer().writeByte(0x18).writeInt(554).writeByte(54).writeZero(14).writeByte(127);
        channel.writeOutbound(zombie);
        final ByteBuf shownMob = channel.readOutbound();
        if (shownMob == null || shownMob.readableBytes() != 20 || shownMob.getUnsignedByte(shownMob.readerIndex() + 5) != 54) {
            throw new AssertionError("Supported mob was not translated");
        }
        shownMob.release();
        // Alpha's equipment and swing handlers cast the target to a player.
        channel.writeOutbound(Unpooled.buffer().writeByte(5).writeInt(554).writeShort(0).writeShort(1).writeShort(0));
        channel.writeOutbound(Unpooled.buffer().writeByte(0x12).writeInt(554).writeByte(1));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Player-only packet was forwarded to an Alpha mob");
        }
        channel.writeOutbound(Unpooled.buffer().writeByte(0x12).writeInt(554).writeByte(2));
        assertBytes(new byte[] {0x12, 0, 0, 2, 42, 2}, channel.readOutbound());
        // Reusing a player ID for a mob must discard the old player type.
        channel.writeOutbound(Unpooled.buffer().writeByte(0x18).writeInt(456).writeByte(54).writeZero(14).writeByte(127));
        ((ByteBuf) channel.readOutbound()).release();
        channel.writeOutbound(Unpooled.buffer().writeByte(5).writeInt(456).writeShort(0).writeShort(1).writeShort(0));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Reused player ID retained its player type");
        }
        // A dropped item cannot be the collector: Alpha casts the collector to a mob.
        channel.writeOutbound(Unpooled.buffer().writeByte(0x15).writeInt(903).writeShort(1).writeByte(1).writeShort(0).writeZero(15));
        ((ByteBuf) channel.readOutbound()).release();
        channel.writeOutbound(Unpooled.buffer().writeByte(0x15).writeInt(904).writeShort(1).writeByte(1).writeShort(0).writeZero(15));
        ((ByteBuf) channel.readOutbound()).release();
        channel.writeOutbound(Unpooled.buffer().writeByte(0x16).writeInt(903).writeInt(904));
        assertBytes(new byte[] {0x1D, 0, 0, 3, (byte) 0x87}, channel.readOutbound());
        final ByteBuf wolf = Unpooled.buffer().writeByte(0x18).writeInt(555).writeByte(95).writeZero(14).writeByte(127);
        channel.writeOutbound(wolf);
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unsupported mob reached Alpha");
        }
        final byte[] mobAttack = {0x07, 0, 0, 0, 0, 0, 0, 2, 42, 1}; // 554
        channel.writeInbound(Unpooled.wrappedBuffer(mobAttack.clone()));
        assertBytes(mobAttack, channel.readInbound());
        channel.writeOutbound(Unpooled.wrappedBuffer(new byte[] {0x09, 0}));
        assertBytes(new byte[] {0x09}, channel.readOutbound());
        channel.writeInbound(Unpooled.wrappedBuffer(mobAttack.clone()));
        if (channel.readInbound() != null) {
            throw new AssertionError("Attack on a pre-respawn entity was forwarded");
        }
    }

    private static void loginGating() throws IOException {
        final EmbeddedChannel channel = channel(true, new AtomicReference<>("other"));
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(2, "Player")));
        assertBytes(betaText(2, "Player"), channel.readInbound());
        // Several frames in one read must not reach the Beta session before
        // the protocol version is verified, including chat and commands.
        final ByteBuf report = alphaInventory(10);
        final ByteBuf premature = Unpooled.buffer().writeBytes(alphaText(3, "/test"))
            .writeBytes(new byte[] {0x12, 0, 0, 0, 0, 1}).writeBytes(report);
        report.release();
        channel.writeInbound(premature);
        if (channel.readInbound() != null || channel.readOutbound() != null) {
            throw new AssertionError("Gameplay reached Beta before Alpha login");
        }
        channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {0}));
        assertBytes(new byte[] {0}, channel.readInbound());

        channel.writeInbound(Unpooled.buffer().writeBytes(alphaLogin(6)).writeBytes(alphaText(3, "early")));
        final ByteBuf login = channel.readInbound();
        if (login == null || login.readUnsignedByte() != 1 || login.readInt() != 6) {
            throw new AssertionError("Valid login did not reach Beta");
        }
        login.release();
        if (channel.readInbound() != null) {
            throw new AssertionError("Gameplay reached Beta before its login response");
        }
        channel.writeOutbound(Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0));
        final ByteBuf response = channel.readOutbound();
        response.release();
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(3, "ready")));
        assertBytes(betaText(3, "ready"), channel.readInbound());
        channel.writeInbound(Unpooled.buffer().writeBytes(alphaText(2, "Player")).writeBytes(alphaLogin(6)));
        if (channel.readInbound() != null) {
            throw new AssertionError("Duplicate handshake or login reached Beta");
        }
        channel.finishAndReleaseAll();
    }

    private static void unsupportedVersion() throws IOException {
        final AtomicReference<String> selected = new AtomicReference<>("other");
        final EmbeddedChannel channel = channel(true, selected);
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(2, "Player")));
        final ByteBuf handshake = channel.readInbound();
        handshake.release();
        channel.writeInbound(Unpooled.buffer().writeBytes(alphaLogin(11)).writeBytes(alphaText(3, "must not pass")));
        if (channel.readInbound() != null) {
            throw new AssertionError("Wrong protocol version was forwarded");
        }
        final ByteBuf kick = channel.readOutbound();
        try (DataInputStream data = new DataInputStream(new ByteBufInputStream(kick))) {
            if (data.readUnsignedByte() != 0xFF || !data.readUTF().contains("protocol 1-6, 13 or 14")) {
                throw new AssertionError("Wrong protocol rejection");
            }
        } finally {
            kick.release();
        }
        if (channel.isOpen()) {
            throw new AssertionError("Wrong protocol connection remained open");
        }
        channel.finishAndReleaseAll();
    }

    private static void initialAlpha() throws IOException {
        for (final int version : new int[] {13, 14}) {
            final AtomicReference<String> selected = new AtomicReference<>("other");
            final EmbeddedChannel channel = channel(true, selected);
            if (version == 14) {
                channel.writeInbound(Unpooled.wrappedBuffer(alphaText(2, "Player")));
                assertBytes(betaText(2, "Player"), channel.readInbound());
                channel.writeOutbound(Unpooled.wrappedBuffer(betaText(2, "-")));
                assertBytes(alphaText(2, "-"), channel.readOutbound());
            }
            final byte[] login = alphaLogin(version);
            for (final byte b : Arrays.copyOf(login, login.length - 9)) {
                channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {b}));
            }
            if (!"alpha".equals(selected.get())) {
                throw new AssertionError("Initial Alpha did not reach the Alpha route");
            }
            if (version == 13) {
                assertBytes(betaText(2, "Player"), channel.readInbound());
            }
            final ByteBuf decoded = channel.readInbound();
            if (decoded == null || decoded.readUnsignedByte() != 1 || decoded.readInt() != version) {
                throw new AssertionError("Initial Alpha login was not preserved");
            }
            decoded.release();
            if (version == 13) {
                channel.writeOutbound(Unpooled.wrappedBuffer(betaText(2, "-")));
                if (channel.readOutbound() != null) {
                    throw new AssertionError("Handshake leaked to Alpha 1.0.15");
                }
            }
            channel.writeOutbound(Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0));
            final ByteBuf response = channel.readOutbound();
            try (DataInputStream data = new DataInputStream(new ByteBufInputStream(response))) {
                if (data.readUnsignedByte() != 1 || data.readInt() != 123 || !data.readUTF().isEmpty()
                        || !data.readUTF().isEmpty() || data.available() != 0) {
                    throw new AssertionError("Wrong initial Alpha login response");
                }
            } finally {
                response.release();
            }
            channel.writeOutbound(Unpooled.buffer().writeByte(4).writeLong(123));
            if (channel.readOutbound() != null) {
                throw new AssertionError("Time packet leaked to initial Alpha");
            }
            channel.writeInbound(Unpooled.wrappedBuffer(alphaText(3, "connected")));
            assertBytes(betaText(3, "connected"), channel.readInbound());
            channel.finishAndReleaseAll();
        }
    }

    private static void strictVersionRejectsAlpha14() throws IOException {
        final EmbeddedChannel channel = new EmbeddedChannel(new ClientProtocolDetector(true, ch -> {
            throw new AssertionError("Alpha handshake routed to Beta");
        }, ch -> {
            installFakeBeta(ch.pipeline());
            Alpha126SessionBridge.install(ch.pipeline(), true);
        }));
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(2, "Player")));
        assertBytes(betaText(2, "Player"), channel.readInbound());
        final byte[] login = alphaLogin(14);
        channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOf(login, login.length - 9)));
        if (channel.readInbound() != null) {
            throw new AssertionError("Strict version checking allowed Alpha with the Beta protocol number");
        }
        final ByteBuf kick = channel.readOutbound();
        if (kick == null || kick.getUnsignedByte(kick.readerIndex()) != 255 || channel.isOpen()) {
            throw new AssertionError("Strict version checking did not reject Alpha 1.0.16");
        }
        kick.release();
        channel.finishAndReleaseAll();
    }

    private static void onlineModeRejectsAlpha13() throws IOException {
        final EmbeddedChannel channel = new EmbeddedChannel(new ClientProtocolDetector(true, ch -> {
            throw new AssertionError("Initial Alpha was routed to Beta");
        }, ch -> {
            installFakeBeta(ch.pipeline());
            Alpha126SessionBridge.install(ch.pipeline(), false, true);
        }));
        final byte[] login = alphaLogin(13);
        channel.writeInbound(Unpooled.buffer().writeBytes(login, 0, login.length - 9)
            .writeBytes(alphaText(3, "must not reach backend")));
        if (channel.readInbound() != null) {
            throw new AssertionError("Online-mode Alpha 1.0.15 reached the Beta session");
        }
        final ByteBuf kick = channel.readOutbound();
        try (DataInputStream data = new DataInputStream(new ByteBufInputStream(kick))) {
            if (data.readUnsignedByte() != 255 || !data.readUTF().contains("online mode")) {
                throw new AssertionError("Wrong online-mode rejection for Alpha 1.0.15");
            }
        } finally {
            kick.release();
        }
        if (channel.isOpen()) {
            throw new AssertionError("Online-mode Alpha 1.0.15 was not disconnected");
        }
        channel.finishAndReleaseAll();
    }

    private static void alphaProtocol1() throws IOException {
        final EmbeddedChannel channel = channel(true, new AtomicReference<>("other"));
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(2, "Player")));
        assertBytes(betaText(2, "Player"), channel.readInbound());
        final byte[] login = alphaLogin(1);
        channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOf(login, login.length - 9)));
        final ByteBuf betaLogin = channel.readInbound();
        if (betaLogin == null || betaLogin.getInt(betaLogin.readerIndex() + 1) != 1) {
            throw new AssertionError("Protocol 1 short login was not forwarded");
        }
        betaLogin.release();
        channel.writeOutbound(Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0));
        final ByteBuf response = channel.readOutbound();
        try (DataInputStream data = new DataInputStream(new ByteBufInputStream(response))) {
            if (data.readUnsignedByte() != 1 || data.readInt() != 123 || !data.readUTF().isEmpty()
                    || !data.readUTF().isEmpty() || data.available() != 0) {
                throw new AssertionError("Incorrect protocol 1 login response");
            }
        } finally {
            response.release();
        }
        channel.writeOutbound(Unpooled.buffer().writeByte(6).writeZero(12));
        channel.writeOutbound(Unpooled.buffer().writeByte(0x18).writeInt(42).writeByte(54).writeZero(14).writeByte(127));
        final ByteBuf inventory = Unpooled.buffer().writeByte(0x68).writeByte(0).writeShort(45);
        for (int i = 0; i < 45; i++) {
            inventory.writeShort(-1);
        }
        channel.writeOutbound(inventory);
        if (channel.readOutbound() != null) {
            throw new AssertionError("Protocol 1 received unsupported spawn, mob or inventory data");
        }
        channel.writeInbound(Unpooled.buffer().writeByte(0x10).writeInt(0).writeShort(1));
        channel.writeInbound(Unpooled.buffer().writeByte(0x0F).writeShort(1).writeInt(1).writeByte(64).writeInt(2).writeByte(1));
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(3, "aligned")));
        assertBytes(betaText(3, "aligned"), channel.readInbound());
        if (channel.readInbound() != null) {
            throw new AssertionError("Protocol 1 item use was forwarded without a trusted inventory");
        }
        channel.finishAndReleaseAll();
    }

    private static void alphaProtocol2() throws IOException {
        final EmbeddedChannel channel = channel(true, new AtomicReference<>("other"));
        final byte[] full = alphaLogin(2);
        final byte[] shortLogin = Arrays.copyOf(full, full.length - 9);
        channel.writeInbound(Unpooled.buffer().writeBytes(alphaText(2, "Player")).writeBytes(shortLogin).writeByte(0));
        assertBytes(betaText(2, "Player"), channel.readInbound());
        final ByteBuf decoded = channel.readInbound();
        if (decoded == null || decoded.getInt(decoded.readerIndex() + 1) != 2
                || decoded.getLong(decoded.writerIndex() - 9) != 0 || decoded.getByte(decoded.writerIndex() - 1) != 0) {
            throw new AssertionError("Protocol 2 short login did not gain the Beta tail");
        }
        decoded.release();
        assertBytes(new byte[] {0}, channel.readInbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(77).writeByte(0));
        final ByteBuf login = channel.readOutbound();
        try (DataInputStream data = new DataInputStream(new ByteBufInputStream(login))) {
            if (data.readUnsignedByte() != 1 || data.readInt() != 123 || !data.readUTF().isEmpty()
                    || !data.readUTF().isEmpty() || data.available() != 0) {
                throw new AssertionError("Protocol 2 login response contains an invalid tail");
            }
        } finally {
            login.release();
        }
        channel.writeOutbound(Unpooled.buffer().writeByte(0x35).writeInt(1).writeByte(64).writeInt(2).writeByte(89).writeByte(0));
        assertBytes(new byte[] {0x35, 0, 0, 0, 1, 64, 0, 0, 0, 2, 1, 0}, channel.readOutbound());
        channel.finishAndReleaseAll();
        if (!Alpha126InventoryView.isAlphaItemFor(1, 2) || Alpha126InventoryView.isAlphaItemFor(89, 2)
                || Alpha126InventoryView.isAlphaItemFor(350, 2) || !Alpha126InventoryView.isAlphaItemFor(350, 3)) {
            throw new AssertionError("Wrong pre-Halloween item filter");
        }
        final EmbeddedChannel nether = channel(true, new AtomicReference<>("other"));
        nether.writeInbound(Unpooled.wrappedBuffer(alphaText(2, "Player")));
        assertBytes(betaText(2, "Player"), nether.readInbound());
        nether.writeInbound(Unpooled.wrappedBuffer(shortLogin));
        final ByteBuf betaLogin = nether.readInbound();
        betaLogin.release();
        nether.writeOutbound(Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(-1));
        final ByteBuf kick = nether.readOutbound();
        if (kick == null || kick.getUnsignedByte(kick.readerIndex()) != 255 || nether.isOpen()) {
            throw new AssertionError("Protocol 2 accepted a world outside the overworld");
        }
        kick.release();
        nether.finishAndReleaseAll();
    }

    private static void alphaProtocol3() throws IOException {
        final Alpha126GameplayBridge bridge = new Alpha126GameplayBridge();
        final ByteBuf login = Unpooled.wrappedBuffer(alphaLogin(3));
        final ByteBuf converted = bridge.toBeta(login);
        converted.release();
        login.release();
        final ByteBuf response = Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0);
        bridge.toAlpha(response).release();
        response.release();
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x1C).writeInt(123).writeZero(6));
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x27).writeInt(123).writeInt(45));
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x26).writeInt(123).writeByte(1));
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x12).writeInt(123).writeByte(2));
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x28).writeInt(123).writeByte(0).writeByte(1).writeByte(127));
        assertSuppressed(bridge, Unpooled.buffer().writeByte(8).writeShort(20));
        // The old client uses 91 for chicken, not sheep.
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x18).writeInt(10).writeByte(91).writeZero(14).writeByte(127));
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x18).writeInt(14).writeByte(92).writeZero(14).writeByte(127));
        final ByteBuf chicken = Unpooled.buffer().writeByte(0x18).writeInt(11).writeByte(93).writeZero(14).writeByte(127);
        final ByteBuf translatedChicken = bridge.toAlpha(chicken);
        if (translatedChicken == null || translatedChicken.getUnsignedByte(translatedChicken.readerIndex() + 5) != 91) {
            throw new AssertionError("Protocol 3 chicken ID was not translated");
        }
        translatedChicken.release();
        chicken.release();
        final ByteBuf zombie = Unpooled.buffer().writeByte(0x18).writeInt(13).writeByte(54).writeZero(14)
            .writeByte(0).writeByte(1).writeByte(127);
        final ByteBuf translatedZombie = bridge.toAlpha(zombie);
        if (translatedZombie == null || translatedZombie.readableBytes() != 20) {
            throw new AssertionError("Old Alpha mob spawn included an unsafe metadata animation");
        }
        translatedZombie.release();
        zombie.release();
        final ByteBuf boat = Unpooled.buffer().writeByte(0x17).writeInt(12).writeByte(1)
            .writeInt(1).writeInt(2).writeInt(3).writeInt(4).writeShort(100).writeShort(200).writeShort(300);
        final ByteBuf translatedBoat = bridge.toAlpha(boat);
        if (translatedBoat == null || translatedBoat.readableBytes() != 18) {
            throw new AssertionError("Protocol 3 boat contained an unsupported velocity packet");
        }
        translatedBoat.release();
        boat.release();
        for (final int type : new int[] {50, 60, 61, 90}) {
            assertSuppressed(bridge, Unpooled.buffer().writeByte(0x17).writeInt(20 + type).writeByte(type).writeZero(16));
        }
        final ByteBuf respawn = Unpooled.buffer().writeByte(9);
        if (bridge.toBeta(respawn) != null) {
            throw new AssertionError("Protocol 3 has no serverbound respawn");
        }
        respawn.release();
    }

    private static void alphaProtocol4() throws IOException {
        final EmbeddedChannel channel = channel(true, new AtomicReference<>("other"));
        // Handshake, login and a short interaction can be coalesced. The
        // interaction is gated before the login response, while the next
        // keepalive proves that the framer did not consume its first byte.
        channel.writeInbound(Unpooled.buffer().writeBytes(alphaText(2, "Player"))
            .writeBytes(alphaLogin(4)).writeByte(7).writeInt(123).writeInt(456).writeByte(0));
        assertBytes(betaText(2, "Player"), channel.readInbound());
        final ByteBuf login = channel.readInbound();
        if (login == null || login.getInt(login.readerIndex() + 1) != 4) {
            throw new AssertionError("Protocol 4 login did not reach Beta");
        }
        login.release();
        assertBytes(new byte[] {0}, channel.readInbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0));
        final ByteBuf response = channel.readOutbound();
        response.release();
        // A duplicate login must not change the framing of later packets.
        channel.writeInbound(Unpooled.buffer().writeBytes(alphaLogin(6))
            .writeByte(7).writeInt(123).writeInt(456).writeBytes(alphaText(3, "still aligned")));
        assertBytes(betaText(3, "still aligned"), channel.readInbound());
        if (channel.readInbound() != null) {
            throw new AssertionError("Ambiguous protocol 4 interaction was forwarded");
        }
        channel.writeOutbound(Unpooled.buffer().writeByte(8).writeShort(20));
        channel.writeOutbound(Unpooled.buffer().writeByte(0x26).writeInt(123).writeByte(2));
        if (channel.readOutbound() != null) {
            throw new AssertionError("Unsupported protocol 4 health or entity event leaked");
        }
        channel.writeOutbound(Unpooled.buffer().writeByte(0x1C).writeInt(123).writeShort(100).writeShort(-100).writeShort(0));
        assertBytes(new byte[] {0x1C, 0, 0, 0, 123, 1, (byte) 0x90, (byte) 0xFE, 0x70, 0, 0}, channel.readOutbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(8).writeShort(0));
        final ByteBuf kick = channel.readOutbound();
        try (DataInputStream data = new DataInputStream(new ByteBufInputStream(kick))) {
            if (data.readUnsignedByte() != 255 || !data.readUTF().contains("death or respawn")) {
                throw new AssertionError("Protocol 4 death was not explained");
            }
        } finally {
            kick.release();
        }
        if (channel.isOpen()) {
            throw new AssertionError("Dead protocol 4 client was left connected");
        }
        channel.finishAndReleaseAll();

        final EmbeddedChannel respawnChannel = channel(true, new AtomicReference<>("other"));
        respawnChannel.writeInbound(Unpooled.wrappedBuffer(alphaText(2, "Player")));
        assertBytes(betaText(2, "Player"), respawnChannel.readInbound());
        respawnChannel.writeInbound(Unpooled.wrappedBuffer(alphaLogin(4)));
        final ByteBuf login2 = respawnChannel.readInbound();
        login2.release();
        respawnChannel.writeOutbound(Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0));
        final ByteBuf response2 = respawnChannel.readOutbound();
        response2.release();
        respawnChannel.writeOutbound(Unpooled.buffer().writeByte(9).writeByte(-1));
        final ByteBuf respawnKick = respawnChannel.readOutbound();
        if (respawnKick == null || respawnKick.getUnsignedByte(respawnKick.readerIndex()) != 255 || respawnChannel.isOpen()) {
            throw new AssertionError("Protocol 4 respawn did not disconnect safely");
        }
        respawnKick.release();
        respawnChannel.finishAndReleaseAll();
    }

    private static void alphaProtocol5() throws IOException {
        final Alpha126GameplayBridge bridge = new Alpha126GameplayBridge();
        final ByteBuf login = Unpooled.wrappedBuffer(alphaLogin(5));
        final ByteBuf converted = bridge.toBeta(login);
        if (converted == null || converted.getInt(converted.readerIndex() + 1) != 5) {
            throw new AssertionError("Alpha protocol 5 login was not forwarded unchanged");
        }
        login.release();
        converted.release();
        final ByteBuf response = Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0);
        bridge.toAlpha(response).release();
        response.release();

        for (final int velocity : new int[] {Short.MIN_VALUE, -8193, -8192, -100, 0, 100, 8191, 8192, Short.MAX_VALUE}) {
            final ByteBuf input = Unpooled.buffer().writeByte(0x1C).writeInt(123)
                .writeShort(velocity).writeShort(velocity).writeShort(velocity);
            final ByteBuf output = bridge.toAlpha(input);
            final int expected = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, velocity * 4));
            if (output == null || output.readUnsignedByte() != 0x1C || output.readInt() != 123
                    || output.readShort() != expected || output.readShort() != expected || output.readShort() != expected
                    || output.isReadable()) {
                throw new AssertionError("Wrong protocol 5 velocity for " + velocity);
            }
            output.release();
            input.release();
        }
        final ByteBuf object = Unpooled.buffer().writeByte(0x17).writeInt(42).writeByte(60)
            .writeInt(1).writeInt(2).writeInt(3).writeInt(7).writeShort(100).writeShort(-100).writeShort(9000);
        final ByteBuf spawned = bridge.toAlpha(object);
        if (spawned == null || spawned.readableBytes() != 29 || spawned.getUnsignedByte(18) != 0x1C
                || spawned.getInt(19) != 42 || spawned.getShort(23) != 400
                || spawned.getShort(25) != -400 || spawned.getShort(27) != Short.MAX_VALUE) {
            throw new AssertionError("Wrong protocol 5 object velocity");
        }
        spawned.release();
        object.release();
        final ByteBuf explosion = Unpooled.buffer().writeByte(0x3C).writeDouble(-1.9).writeDouble(64.5).writeDouble(1.9)
            .writeFloat(3).writeInt(3).writeByte(2).writeByte(0).writeByte(-2)
            .writeByte(0).writeByte(63).writeByte(0).writeByte(0).writeByte(64).writeByte(0);
        final ByteBuf changes = bridge.toAlpha(explosion);
        if (changes == null || changes.readableBytes() != 24
                || changes.readUnsignedByte() != 0x35 || changes.readInt() != 1 || changes.readUnsignedByte() != 64
                || changes.readInt() != -1 || changes.readShort() != 0
                || changes.readUnsignedByte() != 0x35 || changes.readInt() != -1 || changes.readUnsignedByte() != 127
                || changes.readInt() != 1 || changes.readShort() != 0 || changes.isReadable()) {
            throw new AssertionError("Protocol 5 explosion did not become visible block removals");
        }
        changes.release();
        explosion.release();
        final ByteBuf large = Unpooled.buffer().writeByte(0x3C).writeDouble(0).writeDouble(64).writeDouble(0)
            .writeFloat(1).writeInt(65536).writeZero(65536 * 3);
        try {
            try {
                bridge.toAlpha(large);
                throw new AssertionError("Unbounded explosion expansion was accepted");
            } catch (final TooLongFrameException expected) {
                // The older protocol would expand each record to a block packet.
            }
        } finally {
            large.release();
        }
    }

    private static void alphaProtocol5Session() throws IOException {
        final EmbeddedChannel channel = channel(true, new AtomicReference<>("other"));
        channel.writeInbound(Unpooled.wrappedBuffer(alphaText(2, "Player")));
        assertBytes(betaText(2, "Player"), channel.readInbound());
        channel.writeInbound(Unpooled.wrappedBuffer(alphaLogin(5)));
        final ByteBuf betaLogin = channel.readInbound();
        if (betaLogin == null || betaLogin.getInt(betaLogin.readerIndex() + 1) != 5) {
            throw new AssertionError("Protocol 5 did not reach the session");
        }
        betaLogin.release();
        channel.writeOutbound(Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0));
        final ByteBuf response = channel.readOutbound();
        response.release();
        channel.writeOutbound(Unpooled.buffer().writeByte(0x1C).writeInt(123).writeShort(100).writeShort(-100).writeShort(0));
        assertBytes(new byte[] {0x1C, 0, 0, 0, 123, 1, (byte) 0x90, (byte) 0xFE, 0x70, 0, 0}, channel.readOutbound());
        channel.writeOutbound(Unpooled.buffer().writeByte(0x3C).writeDouble(1).writeDouble(64).writeDouble(2)
            .writeFloat(1).writeInt(2).writeZero(3).writeByte(1).writeByte(0).writeByte(0));
        final EmbeddedChannel framer = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.CLIENTBOUND));
        framer.writeInbound((ByteBuf) channel.readOutbound());
        assertBytes(new byte[] {0x35, 0, 0, 0, 1, 64, 0, 0, 0, 2, 0, 0}, framer.readInbound());
        assertBytes(new byte[] {0x35, 0, 0, 0, 2, 64, 0, 0, 0, 2, 0, 0}, framer.readInbound());
        if (framer.readInbound() != null || channel.readOutbound() != null) {
            throw new AssertionError("Unexpected protocol 5 explosion output");
        }
        framer.finishAndReleaseAll();
        channel.finishAndReleaseAll();
    }

    private static void windowStateTransitions() {
        final Alpha126GameplayBridge bridge = new Alpha126GameplayBridge();
        final ByteBuf first = Unpooled.wrappedBuffer(new byte[] {0x64, 5});
        final ByteBuf second = Unpooled.wrappedBuffer(new byte[] {0x64, 6});
        try {
            if (bridge.toAlpha(first) != null) {
                throw new AssertionError("Unsupported window was exposed");
            }
            final long firstGeneration = bridge.windowGeneration();
            bridge.toAlpha(second);
            final long secondGeneration = bridge.windowGeneration();
            if (bridge.closeSuppressedWindow(5, firstGeneration) || !bridge.closeSuppressedWindow(6, secondGeneration)
                    || bridge.closeSuppressedWindow(6, secondGeneration)) {
                throw new AssertionError("Delayed close applied to the wrong window");
            }
            bridge.toAlpha(first);
            final long staleGeneration = bridge.windowGeneration();
            bridge.toAlpha(first); // Servers can reuse the same window ID.
            final long currentGeneration = bridge.windowGeneration();
            if (bridge.closeSuppressedWindow(5, staleGeneration) || !bridge.closeSuppressedWindow(5, currentGeneration)) {
                throw new AssertionError("Stale delayed close applied to a reused window ID");
            }
            bridge.toAlpha(first);
            final long closingGeneration = bridge.windowGeneration();
            final ByteBuf serverClose = Unpooled.wrappedBuffer(new byte[] {0x65, 5});
            try {
                if (bridge.toAlpha(serverClose) != null || bridge.closeSuppressedWindow(5, closingGeneration)) {
                    throw new AssertionError("Already closed window was closed again");
                }
                bridge.toAlpha(first);
                if (bridge.closeSuppressedWindow(5, closingGeneration)) {
                    throw new AssertionError("Old close applied after server reopened the same window ID");
                }
            } finally {
                serverClose.release();
            }
        } finally {
            first.release();
            second.release();
        }
    }

    private static void betaUnaffected(final boolean experimentalAlpha) {
        final AtomicReference<String> selected = new AtomicReference<>("other");
        final EmbeddedChannel channel = channel(experimentalAlpha, selected);
        final byte[] beta = {2, 0, 1, 0, 'A'};
        channel.writeInbound(Unpooled.wrappedBuffer(beta.clone()));
        if (!selected.get().equals("beta") || channel.pipeline().get("alpha-framer") != null) {
            throw new AssertionError("Alpha bridge affected Beta by default");
        }
        assertBytes(beta, channel.readInbound());
        channel.finishAndReleaseAll();
    }

    private static void localPlayerIdRemainsProtected() {
        final Alpha126GameplayBridge bridge = new Alpha126GameplayBridge();
        final ByteBuf login = Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0);
        bridge.toAlpha(login).release();
        login.release();
        for (int round = 0; round < 2; round++) {
            assertSuppressed(bridge, Unpooled.buffer().writeByte(0x14).writeInt(123).writeShort(1).writeChar('X').writeZero(16));
            assertSuppressed(bridge, Unpooled.buffer().writeByte(0x15).writeInt(123).writeShort(1).writeByte(1)
                .writeShort(0).writeZero(15));
            assertSuppressed(bridge, Unpooled.buffer().writeByte(0x17).writeInt(123).writeByte(1).writeZero(16));
            assertSuppressed(bridge, Unpooled.buffer().writeByte(0x18).writeInt(123).writeByte(54).writeZero(14).writeByte(127));
            assertSuppressed(bridge, Unpooled.buffer().writeByte(0x1D).writeInt(123));

            final ByteBuf animation = Unpooled.buffer().writeByte(0x12).writeInt(123).writeByte(1);
            final ByteBuf shown = bridge.toAlpha(animation);
            if (shown == null) {
                throw new AssertionError("Local player was removed or lost its player type");
            }
            shown.release();
            animation.release();
            final ByteBuf interaction = Unpooled.buffer().writeByte(7).writeInt(123).writeInt(123).writeByte(0);
            if (bridge.toBeta(interaction) != null) {
                throw new AssertionError("Local player became an interactable remote entity");
            }
            interaction.release();
            final ByteBuf respawn = Unpooled.buffer().writeByte(9).writeByte(0);
            bridge.toAlpha(respawn).release();
            respawn.release();
        }
        final ByteBuf nextLogin = Unpooled.buffer().writeByte(1).writeInt(124).writeShort(0).writeLong(0).writeByte(0);
        bridge.toAlpha(nextLogin).release();
        nextLogin.release();
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x17).writeInt(124).writeByte(1).writeZero(16));
        final ByteBuf oldId = Unpooled.buffer().writeByte(0x17).writeInt(123).writeByte(1).writeZero(16);
        final ByteBuf shownOldId = bridge.toAlpha(oldId);
        if (shownOldId == null) {
            throw new AssertionError("Previous local ID remained reserved after a new login");
        }
        shownOldId.release();
        oldId.release();
    }

    private static void assertSuppressed(final Alpha126GameplayBridge bridge, final ByteBuf input) {
        try {
            final ByteBuf output = bridge.toAlpha(input);
            if (output != null) {
                output.release();
                throw new AssertionError("Suppressed packet reached Alpha");
            }
        } finally {
            input.release();
        }
    }

    private static void suppressedSpawnReusesId() {
        final Alpha126GameplayBridge bridge = new Alpha126GameplayBridge();
        for (int kind = 0; kind < 3; kind++) {
            final int entityId = 800 + kind;
            final ByteBuf boat = Unpooled.buffer().writeByte(0x17).writeInt(entityId).writeByte(1).writeZero(16);
            bridge.toAlpha(boat).release();
            boat.release();
            final ByteBuf unsupported = switch (kind) {
                case 0 -> Unpooled.buffer().writeByte(0x17).writeInt(entityId).writeByte(62).writeZero(16);
                case 1 -> Unpooled.buffer().writeByte(0x18).writeInt(entityId).writeByte(95).writeZero(14).writeByte(127);
                default -> Unpooled.buffer().writeByte(0x15).writeInt(entityId).writeShort(351).writeByte(1)
                    .writeShort(0).writeZero(15);
            };
            final ByteBuf removed = bridge.toAlpha(unsupported);
            assertBytes(new byte[] {0x1D, 0, 0, 3, (byte) (0x20 + kind)}, removed);
            unsupported.release();
            final ByteBuf interaction = Unpooled.buffer().writeByte(7).writeInt(123).writeInt(entityId).writeByte(0);
            if (bridge.toBeta(interaction) != null) {
                throw new AssertionError("Reused unsupported entity remained targetable");
            }
            interaction.release();
            final ByteBuf update = Unpooled.buffer().writeByte(0x1F).writeInt(entityId).writeZero(3);
            if (bridge.toAlpha(update) != null) {
                throw new AssertionError("Reused unsupported entity remained visible");
            }
            update.release();
        }
    }

    private static void objectSpawnLifecycle() {
        final Alpha126GameplayBridge bridge = new Alpha126GameplayBridge();
        final int[] supported = {1, 10, 11, 12, 50, 60, 61, 90};
        for (int type = 0; type < 256; type++) {
            boolean allowed = false;
            for (final int candidate : supported) {
                allowed |= type == candidate;
            }
            final ByteBuf input = Unpooled.buffer().writeByte(0x17).writeInt(1000 + type).writeByte(type).writeZero(16);
            final ByteBuf output = bridge.toAlpha(input);
            if ((output != null) != allowed) {
                throw new AssertionError("Incorrect object-type filter: " + type);
            }
            if (output != null) {
                output.release();
            }
            input.release();
        }
        for (final int type : supported) {
            final ByteBuf beta = Unpooled.buffer().writeByte(0x17).writeInt(42).writeByte(type).writeInt(1).writeInt(2).writeInt(3).writeInt(0);
            final ByteBuf alpha = bridge.toAlpha(beta);
            if (alpha == null || alpha.readableBytes() != 18 || alpha.getUnsignedByte(alpha.readerIndex() + 5) != type
                    || beta.readerIndex() != 0) {
                throw new AssertionError("Supported object was not translated: " + type);
            }
            alpha.release();
            beta.release();
        }
        final ByteBuf offset = Unpooled.buffer().writeByte(99).writeByte(0x17).writeInt(41).writeByte(60)
            .writeInt(1).writeInt(2).writeInt(3).writeInt(123).writeShort(-1).writeShort(2).writeShort(-3);
        offset.readByte();
        final ByteBuf translated = bridge.toAlpha(offset);
        if (offset.readerIndex() != 1 || translated == null || translated.readableBytes() != 29
                || translated.getUnsignedByte(translated.readerIndex() + 18) != 0x1C
                || translated.getShort(translated.readerIndex() + 23) != -1) {
            throw new AssertionError("Offset object packet or velocity was translated incorrectly");
        }
        translated.release();
        offset.release();
        final ByteBuf boat = Unpooled.buffer().writeByte(0x17).writeInt(42).writeByte(1).writeZero(16);
        bridge.toAlpha(boat).release();
        boat.release();
        final ByteBuf interact = Unpooled.buffer().writeByte(7).writeInt(123).writeInt(42).writeByte(0);
        final ByteBuf vehicleInteraction = bridge.toBeta(interact);
        if (vehicleInteraction == null) {
            throw new AssertionError("Visible vehicle could not be targeted");
        }
        vehicleInteraction.release();
        final ByteBuf arrow = Unpooled.buffer().writeByte(0x17).writeInt(42).writeByte(60).writeZero(16);
        bridge.toAlpha(arrow).release();
        arrow.release();
        if (bridge.toBeta(interact) != null) {
            throw new AssertionError("Reused vehicle ID retained its vehicle type");
        }
        interact.release();
        final ByteBuf equipment = Unpooled.buffer().writeByte(5).writeInt(42).writeShort(0).writeShort(1).writeShort(0);
        if (bridge.toAlpha(equipment) != null) {
            throw new AssertionError("Object was treated as a player");
        }
        equipment.release();
        final ByteBuf malformed = Unpooled.buffer().writeByte(0x17).writeInt(42).writeByte(60).writeZero(12).writeInt(1).writeZero(5);
        try {
            final ByteBuf result = bridge.toAlpha(malformed);
            if (result != null) {
                result.release();
            }
            throw new AssertionError("Truncated object velocity was accepted");
        } catch (final CorruptedFrameException expected) {
            // No partial spawn may be emitted.
        } finally {
            malformed.release();
        }
        final ByteBuf destroy = Unpooled.buffer().writeByte(0x1D).writeInt(42);
        final ByteBuf shownDestroy = bridge.toAlpha(destroy);
        if (shownDestroy == null) {
            throw new AssertionError("Visible object was not removed");
        }
        shownDestroy.release();
        destroy.release();
        final ByteBuf move = Unpooled.buffer().writeByte(0x1F).writeInt(42).writeZero(3);
        if (bridge.toAlpha(move) != null) {
            throw new AssertionError("Removed object remained visible");
        }
        move.release();
        // Giant, ghast and zombie pigman are present in Alpha 1.2.6 even
        // though later Beta-only mob IDs must remain suppressed.
        for (final int type : new int[] {53, 56, 57}) {
            final ByteBuf mob = Unpooled.buffer().writeByte(0x18).writeInt(100 + type).writeByte(type).writeZero(14).writeByte(127);
            final ByteBuf shown = bridge.toAlpha(mob);
            if (shown == null || shown.readableBytes() != 20 || shown.getUnsignedByte(shown.readerIndex() + 5) != type) {
                throw new AssertionError("Alpha mob was not translated: " + type);
            }
            shown.release();
            mob.release();
        }
        final ByteBuf squid = Unpooled.buffer().writeByte(0x18).writeInt(194).writeByte(94).writeZero(14).writeByte(127);
        if (bridge.toAlpha(squid) != null) {
            throw new AssertionError("Beta-only squid reached Alpha");
        }
        squid.release();
    }

    private static void entityMetadata() {
        final Alpha126GameplayBridge bridge = new Alpha126GameplayBridge();
        final ByteBuf login = Unpooled.buffer().writeByte(1).writeInt(123).writeShort(0).writeLong(0).writeByte(0);
        bridge.toAlpha(login).release();
        login.release();
        final ByteBuf spawn = Unpooled.buffer().writeByte(0x14).writeInt(456).writeShort(1).writeChar('P').writeZero(16);
        bridge.toAlpha(spawn).release();
        spawn.release();
        for (int flags = 0; flags < 4; flags++) {
            // Exercise all Beta metadata value types, including empty and
            // non-empty items, plus a nonzero reader index.
            final ByteBuf packet = Unpooled.buffer().writeByte(99).writeByte(0x28).writeInt(456)
                .writeByte(0x21).writeShort(42).writeByte(0x42).writeInt(9).writeByte(0x63).writeFloat(1)
                .writeByte(0x84).writeShort(2).writeChar('O').writeChar('K')
                .writeByte(0xA5).writeShort(-1).writeByte(0xA6).writeShort(1).writeByte(2).writeShort(3)
                .writeByte(0xC7).writeZero(12).writeByte(0).writeByte(flags).writeByte(127);
            packet.readByte();
            final int reader = packet.readerIndex();
            final ByteBuf result = bridge.toAlpha(packet);
            if (packet.readerIndex() != reader) {
                throw new AssertionError("Metadata consumed its input");
            }
            assertBytes(new byte[] {0x12, 0, 0, 1, (byte) 0xC8, (byte) ((flags & 1) != 0 ? 102 : 103),
                0x12, 0, 0, 1, (byte) 0xC8, (byte) ((flags & 2) != 0 ? 104 : 105)}, result);
            packet.release();
        }
        final ByteBuf duplicate = Unpooled.buffer().writeByte(0x28).writeInt(456)
            .writeByte(0).writeByte(2).writeByte(0).writeByte(1).writeByte(127);
        assertBytes(new byte[] {0x12, 0, 0, 1, (byte) 0xC8, 102, 0x12, 0, 0, 1, (byte) 0xC8, 104}, bridge.toAlpha(duplicate));
        duplicate.release();
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x28).writeInt(456).writeByte(1).writeByte(0).writeByte(127));
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x28).writeInt(999).writeByte(0).writeByte(3).writeByte(127));
        final ByteBuf local = Unpooled.buffer().writeByte(0x28).writeInt(123).writeByte(0).writeByte(3).writeByte(127);
        assertBytes(new byte[] {0x12, 0, 0, 0, 123, 102}, bridge.toAlpha(local));
        local.release();
        for (final ByteBuf invalid : new ByteBuf[] {
                Unpooled.buffer().writeByte(0x28).writeInt(456).writeByte(0),
                Unpooled.buffer().writeByte(0x28).writeInt(456).writeByte(0x84).writeShort(-1).writeByte(127),
                Unpooled.buffer().writeByte(0x28).writeInt(456).writeByte(0xE0).writeByte(127),
                Unpooled.buffer().writeByte(0x28).writeInt(456).writeByte(127).writeByte(0)}) {
            try {
                bridge.toAlpha(invalid);
                throw new AssertionError("Malformed metadata was accepted");
            } catch (final CorruptedFrameException expected) {
                // Invalid input must not generate partial output.
            } finally {
                invalid.release();
            }
        }
        final ByteBuf destroy = Unpooled.buffer().writeByte(0x1D).writeInt(456);
        bridge.toAlpha(destroy).release();
        destroy.release();
        assertSuppressed(bridge, Unpooled.buffer().writeByte(0x28).writeInt(456).writeByte(0).writeByte(3).writeByte(127));
    }

    private static void explosionHeightFiltering() {
        final Alpha126GameplayBridge bridge = new Alpha126GameplayBridge();
        for (final double center : new double[] {-0.75, 0, 127.75, 128, -200, 300}) {
            final ByteBuf input = Unpooled.buffer().writeByte(99).writeByte(0x3C)
                .writeDouble(-3.5).writeDouble(center).writeDouble(8.5).writeFloat(4).writeInt(256);
            for (int offset = -128; offset <= 127; offset++) {
                input.writeByte(offset).writeByte(offset).writeByte(-offset);
            }
            input.readByte();
            final int originalReader = input.readerIndex();
            final ByteBuf result = bridge.toAlpha(input);
            if (result == null || input.readerIndex() != originalReader) {
                throw new AssertionError("Explosion was lost or consumed its input");
            }
            try {
                if (result.readUnsignedByte() != 0x3C || result.readDouble() != -3.5
                        || result.readDouble() != center || result.readDouble() != 8.5 || result.readFloat() != 4) {
                    throw new AssertionError("Explosion header changed");
                }
                int expectedCount = 0;
                for (int offset = -128; offset <= 127; offset++) {
                    final long y = (long) (int) center + offset;
                    if (y >= 0 && y < 128) {
                        expectedCount++;
                    }
                }
                if (result.readInt() != expectedCount) {
                    throw new AssertionError("Wrong visible explosion count for " + center);
                }
                for (int offset = -128; offset <= 127; offset++) {
                    final long y = (long) (int) center + offset;
                    if (y >= 0 && y < 128 && (result.readByte() != (byte) offset
                            || result.readByte() != (byte) offset || result.readByte() != (byte) -offset)) {
                        throw new AssertionError("Wrong visible explosion record for " + center);
                    }
                }
                if (result.isReadable()) {
                    throw new AssertionError("Unexpected trailing explosion bytes");
                }
            } finally {
                result.release();
                input.release();
            }
        }
        for (int field = 0; field < 5; field++) {
            final ByteBuf invalid = Unpooled.buffer().writeByte(0x3C)
                .writeDouble(field == 0 ? Double.NaN : 0).writeDouble(field == 1 ? Double.POSITIVE_INFINITY : 0)
                .writeDouble(field == 2 ? Double.NEGATIVE_INFINITY : 0)
                .writeFloat(field == 3 ? Float.NaN : field == 4 ? 0 : 1).writeInt(0);
            try {
                if (bridge.toAlpha(invalid) != null) {
                    throw new AssertionError("Invalid explosion was forwarded");
                }
            } finally {
                invalid.release();
            }
        }
        final ByteBuf truncated = Unpooled.buffer().writeByte(0x3C).writeZero(28).writeInt(1).writeZero(2);
        try {
            try {
                bridge.toAlpha(truncated);
                throw new AssertionError("Truncated explosion was accepted");
            } catch (final CorruptedFrameException expected) {
                // The declared count must match the available records.
            }
        } finally {
            truncated.release();
        }
    }

    private static EmbeddedChannel channel(final boolean alphaEnabled, final AtomicReference<String> selected) {
        return new EmbeddedChannel(new ClientProtocolDetector(alphaEnabled, ch -> {
            selected.set("beta");
            installFakeBeta(ch.pipeline());
        }, ch -> {
            selected.set("alpha");
            installFakeBeta(ch.pipeline());
            Alpha126SessionBridge.install(ch.pipeline());
        }));
    }

    private static void installFakeBeta(final ChannelPipeline pipeline) {
        // The real Beta2Release dependency cannot be downloaded in this sandbox.
        pipeline.addFirst("b2r-decoder", new ChannelInboundHandlerAdapter());
        pipeline.addAfter("b2r-decoder", "b2r-encoder", new FakeBetaEncoder());
    }

    private static void assertBytes(final byte[] expected, final ByteBuf actual) {
        if (actual == null) {
            throw new AssertionError("Missing packet " + (expected[0] & 255));
        }
        try {
            final byte[] data = new byte[actual.readableBytes()];
            actual.readBytes(data);
            if (!Arrays.equals(expected, data)) {
                throw new AssertionError("Unexpected packet bytes " + Arrays.toString(data));
            }
        } finally {
            actual.release();
        }
    }

    private static byte[] alphaText(final int id, final String text) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(id);
            out.writeUTF(text);
        }
        return bytes.toByteArray();
    }

    private static byte[] betaText(final int id, final String text) {
        final ByteBuf data = Unpooled.buffer().writeByte(id).writeShort(text.length());
        for (int i = 0; i < text.length(); i++) {
            data.writeChar(text.charAt(i));
        }
        final byte[] bytes = new byte[data.readableBytes()];
        data.readBytes(bytes);
        data.release();
        return bytes;
    }

    private static byte[] alphaLogin(final int protocol) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(1);
            out.writeInt(protocol);
            out.writeUTF("Player");
            out.writeUTF("");
            out.writeLong(0);
            out.writeByte(0);
        }
        return bytes.toByteArray();
    }

    private static final class FakeBetaPacket extends Packet<Object> {

        @Override
        public Class<Object> getPacketClass() {
            return Object.class;
        }

    }

    private static final class FakeBetaEncoder extends MessageToMessageEncoder<Object> {

        @Override
        protected void encode(final ChannelHandlerContext ctx, final Object message, final List<Object> output) {
            if (message instanceof FakeBetaPacket) {
                output.add(Unpooled.wrappedBuffer(betaText(3, "Encoded")));
                output.add(message);
            } else {
                output.add(ReferenceCountUtil.retain(message));
            }
        }

    }

}
