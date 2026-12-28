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
package net.raphimc.b2rplugin;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.ReferenceCountUtil;

import java.util.Objects;
import java.util.function.Consumer;

/** Detects the old handshake without losing fragmented TCP reads. */
public final class ClientProtocolDetector extends ChannelInboundHandlerAdapter {

    private final boolean alphaEnabled;
    private final Consumer<Channel> betaInstaller;
    private final Consumer<Channel> alphaInstaller;
    private CompositeByteBuf pending;

    static boolean experimentalAlphaEnabled() {
        return Boolean.parseBoolean(System.getProperty("b2r.experimentalAlpha", "true"));
    }

    public ClientProtocolDetector(final boolean alphaEnabled, final Consumer<Channel> betaInstaller, final Consumer<Channel> alphaInstaller) {
        this.alphaEnabled = alphaEnabled;
        this.betaInstaller = Objects.requireNonNull(betaInstaller, "betaInstaller");
        this.alphaInstaller = Objects.requireNonNull(alphaInstaller, "alphaInstaller");
    }

    @Override
    public void channelRead(final ChannelHandlerContext ctx, final Object message) {
        if (!(message instanceof ByteBuf data)) {
            ctx.fireChannelRead(message);
            return;
        }
        if (!data.isReadable()) {
            data.release();
            return;
        }
        if (this.pending == null) {
            this.pending = ctx.alloc().compositeBuffer();
        }
        this.pending.addComponent(true, data); // Ownership transfers to pending.
        final Route route = this.route();
        if (route == Route.WAIT) {
            return;
        }

        ByteBuf buffered = this.pending;
        this.pending = null;
        try {
            ctx.pipeline().remove(this);
            if (route == Route.BETA) {
                this.betaInstaller.accept(ctx.channel());
            } else if (route == Route.ALPHA) {
                this.alphaInstaller.accept(ctx.channel());
            }
            // We were added first, so replay from the head after installing handlers.
            ctx.pipeline().fireChannelRead(buffered);
            buffered = null;
        } finally {
            ReferenceCountUtil.safeRelease(buffered);
        }
    }

    private Route route() {
        final int start = this.pending.readerIndex();
        final int available = this.pending.readableBytes();
        if (available < 2) {
            return Route.WAIT;
        }
        if (this.alphaEnabled && this.pending.getUnsignedByte(start) == 1) {
            // Alpha 1.0.15 starts directly with a login, without handshake.
            // Only claim the exact five-byte initial protocol signature.
            if (available < 5) {
                for (int i = 1; i < available; i++) {
                    if (this.pending.getUnsignedByte(start + i) != 0) {
                        return Route.OTHER;
                    }
                }
                return Route.WAIT;
            }
            return this.pending.getInt(start + 1) == 13 ? Route.ALPHA : Route.OTHER;
        }
        if (this.pending.getUnsignedByte(start) != 2 || this.pending.getUnsignedByte(start + 1) != 0) {
            return Route.OTHER;
        }
        if (!this.alphaEnabled) {
            return Route.BETA;
        }
        if (available < 3) {
            return Route.WAIT;
        }
        final int length = this.pending.getUnsignedByte(start + 2);
        if (length == 0 || length > 16) {
            return Route.BETA;
        }
        // Reject as soon as an already-received byte proves that this is
        // not an Alpha username; do not wait for the rest of the name.
        for (int i = 0; i < Math.min(length, available - 3); i++) {
            if (!isUsernameByte(this.pending.getUnsignedByte(start + 3 + i))) {
                return Route.BETA;
            }
        }
        if (available < 3 + length) {
            return Route.WAIT;
        }
        // The handshake encoding is shared by older Beta clients; the protocol
        // must still be verified from the subsequent login packet.
        return Route.ALPHA;
    }

    private static boolean isUsernameByte(final int character) {
        return character >= 'a' && character <= 'z' || character >= 'A' && character <= 'Z'
            || character >= '0' && character <= '9' || character == '_';
    }

    @Override
    public void handlerRemoved(final ChannelHandlerContext ctx) {
        ReferenceCountUtil.safeRelease(this.pending);
        this.pending = null;
    }

    private enum Route {
        WAIT,
        OTHER,
        BETA,
        ALPHA
    }

}
