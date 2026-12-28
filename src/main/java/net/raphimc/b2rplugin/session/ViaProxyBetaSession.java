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

import com.github.dirtpowered.betaprotocollib.model.Packet;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3KickDisconnectPacketData;
import com.github.dirtpowered.betatorelease.Server;
import com.github.dirtpowered.betatorelease.network.registry.SessionRegistry;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.dirtpowered.betatorelease.proxy.translator.registry.BetaToModernRegistry;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import net.raphimc.b2rplugin.world.ClearableBlockStorage;

public class ViaProxyBetaSession extends Session {

    private final Channel channel;
    private final SessionPlayerCache playerCache = new SessionPlayerCache();

    public SessionPlayerCache playerCache() {
        return this.playerCache;
    }

    public ViaProxyBetaSession(final Server server, final Channel channel, final SessionRegistry sessionRegistry, final BetaToModernRegistry betaToModernRegistry) {
        super(server, channel, sessionRegistry, betaToModernRegistry);
        this.channel = channel;
        super.channelActive(this.channel.pipeline().context(this));
    }

    @Override
    public void sendPacket(final Packet packet) {
        if (this.channel.isActive()) {
            final ChannelFuture write = this.channel.pipeline().context("b2r-user_session").writeAndFlush(packet);
            if (packet instanceof V1_7_3KickDisconnectPacketData) {
                // A kick is terminal. Upstream only writes it; a client that
                // ignores the packet otherwise keeps its session registered.
                write.addListener(ChannelFutureListener.CLOSE);
            }
        }
    }

    @Override
    public void channelActive(final ChannelHandlerContext context) {
        context.fireChannelActive();
        super.channelActive(context);
    }

    @Override
    public void channelInactive(final ChannelHandlerContext context) {
        context.fireChannelInactive();
        try {
            super.channelInactive(context);
        } finally {
            this.playerCache.getPlayers().clear();
            this.getEntityCache().getEntities().clear();
            if (this.getBlockStorage() instanceof ClearableBlockStorage storage) {
                storage.b2rClearChunks();
            }
        }
    }

    @Override
    public void exceptionCaught(final ChannelHandlerContext context, final Throwable cause) {
        context.fireExceptionCaught(cause);
        super.exceptionCaught(context, cause);
    }

}
