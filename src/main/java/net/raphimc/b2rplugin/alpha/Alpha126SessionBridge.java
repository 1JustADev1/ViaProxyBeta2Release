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
import io.netty.buffer.ByteBufOutputStream;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.MessageToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.util.ReferenceCountUtil;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;

/** Restricted experimental Alpha protocol 1–6 bridge around the Beta2Release codec. */
public final class Alpha126SessionBridge {

    private Alpha126SessionBridge() {
    }

    public static void install(final ChannelPipeline pipeline) {
        install(pipeline, false);
    }

    public static void install(final ChannelPipeline pipeline, final boolean strictVersionCheck) {
        install(pipeline, strictVersionCheck, false);
    }

    public static void install(final ChannelPipeline pipeline, final boolean strictVersionCheck, final boolean onlineMode) {
        final Alpha126GameplayBridge bridge = new Alpha126GameplayBridge();
        pipeline.addBefore("b2r-decoder", "alpha-framer", new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.SERVERBOUND));
        pipeline.addAfter("alpha-framer", "alpha-inbound", new Inbound(bridge, strictVersionCheck, onlineMode));
        // Outbound events travel backwards: Beta encoder -> this handler -> socket.
        pipeline.addBefore("b2r-encoder", "alpha-outbound", new Outbound(bridge));
    }

    private static final class Inbound extends MessageToMessageDecoder<ByteBuf> {

        private final Alpha126GameplayBridge bridge;
        private final boolean strictVersionCheck;
        private final boolean onlineMode;
        private boolean handshakeForwarded;
        private boolean loginForwarded;
        private boolean rejected;

        private Inbound(final Alpha126GameplayBridge bridge, final boolean strictVersionCheck, final boolean onlineMode) {
            this.bridge = bridge;
            this.strictVersionCheck = strictVersionCheck;
            this.onlineMode = onlineMode;
        }

        @Override
        protected void decode(final ChannelHandlerContext ctx, final ByteBuf input, final List<Object> output) {
            try {
                if (this.rejected) {
                    return;
                }
                final int id = input.getUnsignedByte(input.readerIndex());
                if (id == 0x02) {
                    if (!this.handshakeForwarded) {
                        output.add(this.bridge.toBeta(input));
                        this.handshakeForwarded = true;
                    }
                    return;
                }
                if (id == 0x01) {
                    if (!this.loginForwarded && this.strictVersionCheck) {
                        this.rejected = true;
                        ctx.writeAndFlush(disconnect("Invalid client version, please use Beta 1.7.3"))
                            .addListener(ChannelFutureListener.CLOSE);
                        return;
                    }
                    if (!this.loginForwarded && !this.handshakeForwarded && input.getInt(input.readerIndex() + 1) == 13) {
                        // This client has no way to receive a server ID for
                        // authentication. Never manufacture an offline login
                        // when Beta2Release is configured for online mode.
                        if (this.onlineMode) {
                            this.rejected = true;
                            ctx.writeAndFlush(disconnect("Alpha 1.0.15 cannot authenticate in online mode"))
                                .addListener(ChannelFutureListener.CLOSE);
                            return;
                        }
                        // Beta2Release still needs its normal handshake state.
                        final ByteBuf login = this.bridge.toBeta(input);
                        try {
                            output.add(syntheticHandshake(login));
                            output.add(login);
                            this.handshakeForwarded = true;
                            this.loginForwarded = true;
                        } catch (final RuntimeException e) {
                            login.release();
                            throw e;
                        }
                    } else if (this.handshakeForwarded && !this.loginForwarded) {
                        output.add(this.bridge.toBeta(input));
                        this.loginForwarded = true;
                    }
                    return;
                }
                // Chat, inventory and gameplay must not reach the Beta session
                // before the protocol is checked and the server accepts login.
                if (id != 0x00 && id != 0xFF && (!this.loginForwarded || !this.bridge.hasLoginResponse())) {
                    return;
                }
                if (id == 0x05) {
                    final ByteBuf correction = this.bridge.reconcileInventory(input);
                    if (correction != null) {
                        // This handler is before the Beta encoder and Alpha
                        // outbound bridge, so the correction is already wire-ready.
                        ctx.writeAndFlush(correction).addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
                    }
                    return;
                }
                final ByteBuf converted = this.bridge.toBeta(input);
                if (converted != null) {
                    output.add(converted);
                }
            } catch (final Alpha126GameplayBridge.UnsupportedAlphaVersionException e) {
                // A single TCP read may also contain more frames. Block them
                // immediately instead of waiting for the asynchronous close.
                this.rejected = true;
                // Write from this context, bypassing the Beta outbound encoder.
                ctx.writeAndFlush(disconnect("Experimental bridge requires Alpha protocol 1-6, 13 or 14")).addListener(ChannelFutureListener.CLOSE);
            }
        }

        private static ByteBuf syntheticHandshake(final ByteBuf login) {
            final int start = login.readerIndex();
            final int length = login.getUnsignedShort(start + 5);
            if (length < 1 || length > 16 || login.readableBytes() < 7 + length * 2) {
                throw new CorruptedFrameException("Invalid Alpha 1.0.15 username");
            }
            for (int i = 0; i < length; i++) {
                final char c = login.getChar(start + 7 + i * 2);
                if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_')) {
                    throw new CorruptedFrameException("Invalid Alpha 1.0.15 username");
                }
            }
            return Unpooled.buffer(3 + length * 2).writeByte(2).writeShort(length).writeBytes(login, start + 7, length * 2);
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            ctx.fireExceptionCaught(cause);
            ctx.close();
        }

        private static ByteBuf disconnect(final String message) {
            final ByteBuf packet = Unpooled.buffer().writeByte(0xFF);
            try (DataOutputStream stream = new DataOutputStream(new ByteBufOutputStream(packet))) {
                stream.writeUTF(message);
                return packet;
            } catch (final IOException e) {
                packet.release();
                throw new IllegalStateException("Could not encode disconnect", e);
            }
        }

    }

    private static final class Outbound extends ChannelOutboundHandlerAdapter {

        private final Alpha126GameplayBridge bridge;

        private Outbound(final Alpha126GameplayBridge bridge) {
            this.bridge = bridge;
        }

        @Override
        public void write(final ChannelHandlerContext ctx, final Object message, final ChannelPromise promise) {
            if (message instanceof Packet<?>) {
                // Beta2Release's encoder emits the original packet object in
                // addition to its encoded bytes; it must not reach the socket.
                ReferenceCountUtil.release(message);
                promise.trySuccess();
                return;
            }
            if (!(message instanceof ByteBuf input)) {
                ctx.write(message, promise);
                return;
            }
            final ByteBuf converted;
            final int windowToClose;
            final long windowGeneration;
            final boolean closeOldClient;
            try {
                closeOldClient = this.bridge.closesOldClient(input);
                converted = this.bridge.toAlpha(input);
                windowToClose = input.getUnsignedByte(input.readerIndex()) == 0x64
                    ? input.getUnsignedByte(input.readerIndex() + 1) : -1;
                windowGeneration = this.bridge.windowGeneration();
            } catch (final RuntimeException e) {
                ReferenceCountUtil.release(input);
                promise.tryFailure(e);
                ctx.fireExceptionCaught(e);
                ctx.close();
                return;
            }
            ReferenceCountUtil.release(input);
            if (converted == null) {
                promise.trySuccess();
                if (windowToClose > 0 && windowToClose <= Byte.MAX_VALUE) {
                    // Beta2Release reads window IDs as signed bytes. Avoid
                    // inventing a close for the player window or an ID it
                    // cannot represent without changing its meaning.
                    // Avoid re-entering the Beta session while it is writing
                    // the open-window packet. Inject a Beta close after the
                    // Alpha framer, so it cannot be misread as an Alpha packet.
                    ctx.executor().execute(() -> this.closeUnsupportedWindow(ctx, windowToClose, windowGeneration));
                }
            } else {
                if (closeOldClient) {
                    promise.addListener(ChannelFutureListener.CLOSE);
                }
                ctx.write(converted, promise);
            }
        }

        private void closeUnsupportedWindow(final ChannelHandlerContext ctx, final int windowId, final long generation) {
            final ChannelHandlerContext inbound = ctx.pipeline().context("alpha-inbound");
            if (!ctx.channel().isActive() || inbound == null || !this.bridge.closeSuppressedWindow(windowId, generation)) {
                return;
            }
            inbound.fireChannelRead(Unpooled.buffer(2).writeByte(0x65).writeByte(windowId));
            inbound.fireChannelReadComplete();
        }

    }

}
