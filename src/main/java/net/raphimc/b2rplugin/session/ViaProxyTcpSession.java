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

import com.github.steveice10.packetlib.Client;
import com.github.steveice10.packetlib.packet.Packet;
import com.github.steveice10.packetlib.tcp.TcpPacketCodec;
import com.github.steveice10.packetlib.tcp.TcpPacketEncryptor;
import com.github.steveice10.packetlib.tcp.TcpPacketSizer;
import com.github.steveice10.packetlib.tcp.TcpSession;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;

public class ViaProxyTcpSession extends TcpSession {

    private final Client client;
    private final Channel viaProxyClientChannel;
    private EmbeddedChannel embeddedChannel;

    public ViaProxyTcpSession(final Client client, final Channel viaProxyClientChannel) {
        super(client.getHost(), client.getPort(), client.getPacketProtocol());
        this.client = client;
        this.viaProxyClientChannel = viaProxyClientChannel;
    }

    @Override
    public void connect(final boolean wait) {
        this.embeddedChannel = new EmbeddedChannel();
        synchronized (this.embeddedChannel) {
            linkChannels(this.embeddedChannel, this.viaProxyClientChannel);
            if (!this.viaProxyClientChannel.isActive() || !this.embeddedChannel.isOpen()) {
                this.embeddedChannel.close();
                return;
            }

            try {
                this.getPacketProtocol().newClientSession(this.client, this);
                if (!this.viaProxyClientChannel.isActive() || !this.embeddedChannel.isOpen()) {
                    this.embeddedChannel.close();
                    return;
                }
                final ChannelPipeline pipeline = this.embeddedChannel.pipeline();
                this.refreshReadTimeoutHandler(this.embeddedChannel);
                this.refreshWriteTimeoutHandler(this.embeddedChannel);
                pipeline.addLast("encryption", new TcpPacketEncryptor(this));
                pipeline.addLast("sizer", new TcpPacketSizer(this));
                pipeline.addLast("codec", new TcpPacketCodec(this));
                pipeline.addLast("manager", this);
                // Do not expose an empty embedded pipeline to fast backend writes. A
                // packet arriving during setup would otherwise be queued as raw bytes
                // instead of being decoded and could silently lose the login response.
                this.viaProxyClientChannel.pipeline().addAfter("b2r-user_session", "mcpl-pipeline", new ModernInboundBridge(this.embeddedChannel));
                this.channelActive(pipeline.firstContext());
            } catch (final Exception e) {
                this.embeddedChannel.close();
                throw new IllegalStateException("Could not initialize embedded backend session", e);
            }
        }
    }

    /** Close both sides and release any embedded packets left queued on disconnect. */
    static void linkChannels(final EmbeddedChannel target, final Channel client) {
        target.closeFuture().addListener(future -> {
            try {
                synchronized (target) {
                    target.finishAndReleaseAll();
                }
            } finally {
                client.close();
            }
        });
        client.closeFuture().addListener(future -> {
            synchronized (target) {
                target.close();
            }
        });
    }

    @Override
    public void send(final Packet packet) {
        // EmbeddedChannel and its queues/event loop are not thread-safe. The
        // packet worker and ViaProxy's Netty event loop can both access it.
        synchronized (this.embeddedChannel) {
            super.send(packet);
            ByteBuf data;
            while ((data = this.embeddedChannel.readOutbound()) != null) {
                try {
                    forwardToClient(this.viaProxyClientChannel, data);
                } catch (final Throwable e) {
                    this.exceptionCaught(null, e);
                }
            }
        }
    }

    /** Transfer a packet to ViaProxy, or release it if the pipeline is already gone. */
    static void forwardToClient(final Channel client, final ByteBuf data) {
        final ChannelHandlerContext context = client.pipeline().context("mcpl-pipeline");
        if (!client.isActive() || context == null) {
            data.release();
            return;
        }
        context.fireChannelRead(data);
    }

    /** Drops late backend frames after the corresponding embedded session has closed. */
    static final class ModernInboundBridge extends ChannelDuplexHandler {

        private final EmbeddedChannel target;

        ModernInboundBridge(final EmbeddedChannel target) {
            this.target = target;
        }

        @Override
        public void write(final ChannelHandlerContext ctx, final Object msg, final ChannelPromise promise) {
            synchronized (this.target) {
                if (!this.target.isOpen()) {
                    ReferenceCountUtil.release(msg);
                    promise.trySuccess();
                    return;
                }
                this.target.writeOneInbound(msg, promise);
            }
        }

    }

}
