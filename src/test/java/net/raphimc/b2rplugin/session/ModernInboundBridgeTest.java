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
package net.raphimc.b2rplugin.session;

import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3ChatPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3KickDisconnectPacketData;
import com.github.dirtpowered.betatorelease.network.registry.SessionRegistry;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;

/** Exercises normal and late backend writes around embedded-session closure. */
public final class ModernInboundBridgeTest {

    private ModernInboundBridgeTest() {
    }

    private static void pendingBuffersReleasedOnClose(final boolean closeClient) {
        final EmbeddedChannel target = new EmbeddedChannel();
        final EmbeddedChannel client = new EmbeddedChannel();
        ViaProxyTcpSession.linkChannels(target, client);
        final ByteBuf inbound = Unpooled.buffer().writeByte(1);
        final ByteBuf outbound = Unpooled.buffer().writeByte(2);
        target.writeInbound(inbound);
        target.writeOutbound(outbound);
        if (closeClient) {
            client.close();
        } else {
            target.close();
        }
        if (target.isOpen() || client.isOpen() || inbound.refCnt() != 0 || outbound.refCnt() != 0) {
            throw new AssertionError("Queued embedded buffers were not released on close (client=" + closeClient + ")");
        }
        client.finishAndReleaseAll();
        target.finishAndReleaseAll();
    }

    private static void kickClosesSession() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final SessionRegistry registry = new SessionRegistry();
        final ViaProxyBetaSession session = new ViaProxyBetaSession(null, channel, registry, null);
        channel.pipeline().addLast("b2r-user_session", session);
        final V1_7_3ChatPacketData chat = new V1_7_3ChatPacketData("still connected");
        session.sendPacket(chat);
        if (!channel.isOpen() || channel.readOutbound() != chat || !registry.getSessions().contains(session)) {
            throw new AssertionError("Normal packet closed or unregistered the session");
        }
        final V1_7_3KickDisconnectPacketData kick = new V1_7_3KickDisconnectPacketData("test kick");
        session.sendPacket(kick);
        if (channel.isOpen() || channel.readOutbound() != kick || registry.getSessions().contains(session)) {
            throw new AssertionError("Kick did not close and unregister the session after sending");
        }
        channel.finishAndReleaseAll();
    }

    private static void lateOutboundFrameReleased() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ByteBuf missing = Unpooled.buffer().writeByte(3);
        ViaProxyTcpSession.forwardToClient(channel, missing);
        if (missing.refCnt() != 0) {
            throw new AssertionError("Frame retained after pipeline removal");
        }
        channel.pipeline().addLast("mcpl-pipeline", new ChannelInboundHandlerAdapter());
        final ByteBuf live = Unpooled.buffer().writeByte(4);
        ViaProxyTcpSession.forwardToClient(channel, live);
        if (channel.readInbound() != live || live.readUnsignedByte() != 4) {
            throw new AssertionError("Live frame was not delivered to ViaProxy");
        }
        live.release();
        channel.close();
        final ByteBuf closed = Unpooled.buffer().writeByte(5);
        ViaProxyTcpSession.forwardToClient(channel, closed);
        if (closed.refCnt() != 0) {
            throw new AssertionError("Frame retained after ViaProxy channel closure");
        }
        channel.finishAndReleaseAll();
    }

    public static void main(final String[] args) {
        kickClosesSession();
        lateOutboundFrameReleased();
        final EmbeddedChannel target = new EmbeddedChannel();
        final EmbeddedChannel channel = new EmbeddedChannel(new ViaProxyTcpSession.ModernInboundBridge(target));
        final ByteBuf live = Unpooled.buffer().writeByte(42);
        final ChannelFuture delivered = channel.writeAndFlush(live);
        if (!delivered.isSuccess() || target.readInbound() != live || live.readUnsignedByte() != 42) {
            throw new AssertionError("A live backend frame was not delivered intact");
        }
        live.release();
        target.close();
        final ByteBuf late = Unpooled.buffer().writeByte(99);
        final ChannelFuture dropped = channel.writeAndFlush(late);
        if (!dropped.isSuccess() || late.refCnt() != 0) {
            throw new AssertionError("A late backend frame was not released and acknowledged");
        }
        channel.checkException();
        channel.finishAndReleaseAll();
        target.finishAndReleaseAll();
        for (int i = 0; i < 1000; i++) {
            pendingBuffersReleasedOnClose(i % 2 == 0);
        }
        System.out.println("Modern inbound bridge closure and queued-buffer stress tests passed");
    }

}
