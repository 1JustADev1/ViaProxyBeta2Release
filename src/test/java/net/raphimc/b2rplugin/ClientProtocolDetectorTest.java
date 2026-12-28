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
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

public final class ClientProtocolDetectorTest {

    private ClientProtocolDetectorTest() {
    }

    public static void main(final String[] args) {
        defaultAndOverride();
        final byte[] alpha = {2, 0, 4, 'T', 'e', 's', 't', 1, 2};
        final byte[] beta = {2, 0, 4, 0, 'T', 0, 'e', 0, 's', 0, 't'};
        final byte[] modern = {6, 0, 1, 2, 3, 4, 5};
        testAllSplits(true, alpha, "alpha");
        testAllSplits(false, alpha, "beta");
        testAllSplits(true, beta, "beta");
        testAllSplits(false, beta, "beta");
        testAllSplits(true, modern, "other");
        final byte[] noHandshake = {1, 0, 0, 0, 13, 0, 4, 'T', 'e', 's', 't', 0, 0};
        testAllSplits(true, noHandshake, "alpha");
        testAllSplits(false, noHandshake, "other");
        testAllSplits(true, new byte[] {1, 0, 0, 0, 14}, "other");
        byteByByte(noHandshake, "alpha");
        testAllSplits(true, new byte[] {2, 1, 2, 3}, "other");
        testAllSplits(true, new byte[] {2, 0, 2, 'A', 0, 'B'}, "beta");
        testAllSplits(true, new byte[] {2, 0, 0}, "beta");
        byteByByte(alpha, "alpha");
        byteByByte(beta, "beta");
        earlyInvalidUsername();
        releaseOnClose();
        releaseOnHandlerRemoval();
        releaseOnInstallerFailure();
        System.out.println("Legacy client detection tests passed");
    }

    private static void defaultAndOverride() {
        final String key = "b2r.experimentalAlpha";
        final String previous = System.getProperty(key);
        try {
            System.clearProperty(key);
            if (!ClientProtocolDetector.experimentalAlphaEnabled()) {
                throw new AssertionError("Experimental Alpha should be enabled by default");
            }
            System.setProperty(key, "false");
            if (ClientProtocolDetector.experimentalAlphaEnabled()) {
                throw new AssertionError("Explicit false did not disable experimental Alpha");
            }
            System.setProperty(key, "true");
            if (!ClientProtocolDetector.experimentalAlphaEnabled()) {
                throw new AssertionError("Explicit true did not enable experimental Alpha");
            }
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
        }
    }

    private static void testAllSplits(final boolean enabled, final byte[] packet, final String expected) {
        for (int split = 0; split <= packet.length; split++) {
            final AtomicReference<String> selected = new AtomicReference<>("other");
            final EmbeddedChannel channel = channel(enabled, selected);
            if (split > 0) {
                // Non-zero readerIndex catches accidental absolute-index reads.
                final ByteBuf first = Unpooled.buffer().writeByte(42).writeBytes(packet, 0, split);
                first.readByte();
                channel.writeInbound(first);
            }
            if (split < packet.length) {
                channel.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(packet, split, packet.length)));
            }
            if (!selected.get().equals(expected)) {
                throw new AssertionError("Wrong route: " + selected.get() + ", expected " + expected);
            }
            final ByteBuf combined = Unpooled.buffer();
            ByteBuf next;
            while ((next = channel.readInbound()) != null) {
                combined.writeBytes(next);
                next.release();
            }
            final byte[] actual = new byte[combined.readableBytes()];
            combined.readBytes(actual);
            combined.release();
            channel.finishAndReleaseAll();
            if (!Arrays.equals(packet, actual)) {
                throw new AssertionError("Bytes lost at split " + split);
            }
        }
    }

    private static void byteByByte(final byte[] packet, final String expected) {
        final AtomicReference<String> selected = new AtomicReference<>("other");
        final EmbeddedChannel channel = channel(true, selected);
        for (final byte b : packet) {
            channel.writeInbound(Unpooled.wrappedBuffer(new byte[] {b}));
        }
        if (!expected.equals(selected.get())) {
            throw new AssertionError("Wrong byte-by-byte route");
        }
        final ByteBuf combined = Unpooled.buffer();
        ByteBuf next;
        while ((next = channel.readInbound()) != null) {
            combined.writeBytes(next);
            next.release();
        }
        final byte[] actual = new byte[combined.readableBytes()];
        combined.readBytes(actual);
        combined.release();
        channel.finishAndReleaseAll();
        if (!Arrays.equals(packet, actual)) {
            throw new AssertionError("Bytes lost during byte-by-byte delivery");
        }
    }

    private static void earlyInvalidUsername() {
        final AtomicReference<String> selected = new AtomicReference<>("other");
        final EmbeddedChannel channel = channel(true, selected);
        final byte[] prefix = {2, 0, 16, 'A', 0};
        channel.writeInbound(Unpooled.wrappedBuffer(prefix));
        if (!"beta".equals(selected.get())) {
            throw new AssertionError("Invalid username prefix should immediately select the Beta path");
        }
        final ByteBuf replay = channel.readInbound();
        final byte[] actual = new byte[replay.readableBytes()];
        replay.readBytes(actual);
        replay.release();
        if (!Arrays.equals(prefix, actual)) {
            throw new AssertionError("Early fallback did not preserve the buffered prefix");
        }
        channel.finishAndReleaseAll();
    }

    private static void releaseOnClose() {
        final EmbeddedChannel channel = channel(true, new AtomicReference<>("other"));
        final ByteBuf data = Unpooled.wrappedBuffer(new byte[] {2});
        channel.writeInbound(data);
        channel.finishAndReleaseAll();
        if (data.refCnt() != 0) {
            throw new AssertionError("Incomplete handshake was not released");
        }
    }

    private static void releaseOnHandlerRemoval() {
        final ClientProtocolDetector detector = new ClientProtocolDetector(true, ch -> { }, ch -> { });
        final EmbeddedChannel channel = new EmbeddedChannel(detector);
        final ByteBuf data = Unpooled.wrappedBuffer(new byte[] {2});
        channel.writeInbound(data);
        channel.pipeline().remove(detector);
        if (data.refCnt() != 0) {
            throw new AssertionError("Removed detector retained an incomplete handshake");
        }
        channel.finishAndReleaseAll();
    }

    private static void releaseOnInstallerFailure() {
        final EmbeddedChannel channel = new EmbeddedChannel(new ClientProtocolDetector(true, ch -> { }, ch -> {
            throw new IllegalStateException("injected installer failure");
        }));
        final ByteBuf first = Unpooled.wrappedBuffer(new byte[] {2, 0});
        final ByteBuf second = Unpooled.wrappedBuffer(new byte[] {1, 'A'});
        channel.writeInbound(first);
        try {
            channel.writeInbound(second);
            throw new AssertionError("Installer failure was swallowed");
        } catch (final IllegalStateException expected) {
            if (!"injected installer failure".equals(expected.getMessage())) {
                throw expected;
            }
        } finally {
            channel.finishAndReleaseAll();
        }
        if (first.refCnt() != 0 || second.refCnt() != 0) {
            throw new AssertionError("Installer failure retained buffered handshake data");
        }
    }

    private static EmbeddedChannel channel(final boolean enabled, final AtomicReference<String> selected) {
        return new EmbeddedChannel(new ClientProtocolDetector(enabled, ch -> selected.set("beta"), ch -> selected.set("alpha")));
    }

}
