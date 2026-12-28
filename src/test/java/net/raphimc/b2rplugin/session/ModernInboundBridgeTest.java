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

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.embedded.EmbeddedChannel;

/** Exercises normal and late backend writes around embedded-session closure. */
public final class ModernInboundBridgeTest {

    private ModernInboundBridgeTest() {
    }

    public static void main(final String[] args) {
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
        System.out.println("Modern inbound bridge closure test passed");
    }

}
