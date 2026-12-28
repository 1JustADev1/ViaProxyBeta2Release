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
import com.github.steveice10.mc.protocol.MinecraftProtocol;
import com.github.steveice10.mc.protocol.packet.ingame.client.ClientChatPacket;
import com.github.steveice10.packetlib.Client;
import com.github.steveice10.packetlib.Session;
import com.github.steveice10.packetlib.event.session.ConnectedEvent;
import com.github.steveice10.packetlib.event.session.PacketSendingEvent;
import com.github.steveice10.packetlib.event.session.SessionAdapter;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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

    private static void embeddedPipelineReadyBeforeExposure() {
        final EmbeddedChannel clientChannel = new EmbeddedChannel();
        clientChannel.pipeline().addLast("b2r-user_session", new ChannelInboundHandlerAdapter());
        final boolean[] initialized = {false};
        final MinecraftProtocol protocol = new MinecraftProtocol("OrderingTest") {
            @Override
            public void newClientSession(final Client client, final Session session) {
                if (clientChannel.pipeline().context("mcpl-pipeline") != null) {
                    throw new AssertionError("Backend bridge was exposed before protocol initialization");
                }
                super.newClientSession(client, session);
                initialized[0] = true;
            }
        };
        final Client client = new Client("127.0.0.1", 25565, protocol, new ViaProxyModernSessionFactory(clientChannel));
        final ViaProxyTcpSession session = (ViaProxyTcpSession) client.getSession();
        try {
            session.connect(false);
            if (!initialized[0] || clientChannel.pipeline().context("mcpl-pipeline") == null || !session.isConnected()) {
                throw new AssertionError("Backend session did not finish initialization");
            }
        } finally {
            clientChannel.finishAndReleaseAll();
        }
    }

    private static void connectAfterClientClose() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("b2r-user_session", new ChannelInboundHandlerAdapter());
        channel.close();
        final Client client = new Client("127.0.0.1", 25565, new MinecraftProtocol("ClosedTest"),
            new ViaProxyModernSessionFactory(channel));
        final ViaProxyTcpSession session = (ViaProxyTcpSession) client.getSession();
        final boolean[] connected = {false};
        session.addListener(new SessionAdapter() {
            @Override
            public void connected(final ConnectedEvent event) {
                connected[0] = true;
            }
        });
        try {
            session.connect(false);
            if (session.isConnected() || connected[0]) {
                throw new AssertionError("Closed client started a backend session");
            }
        } finally {
            session.disconnect("test cleanup");
            channel.finishAndReleaseAll();
        }
    }

    private static void clientClosesDuringInitialization() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("b2r-user_session", new ChannelInboundHandlerAdapter());
        final MinecraftProtocol protocol = new MinecraftProtocol("ClosingTest") {
            @Override
            public void newClientSession(final Client client, final Session session) {
                super.newClientSession(client, session);
                channel.close();
            }
        };
        final Client client = new Client("127.0.0.1", 25565, protocol, new ViaProxyModernSessionFactory(channel));
        final ViaProxyTcpSession session = (ViaProxyTcpSession) client.getSession();
        final boolean[] connected = {false};
        session.addListener(new SessionAdapter() {
            @Override
            public void connected(final ConnectedEvent event) {
                connected[0] = true;
            }
        });
        try {
            session.connect(false);
            if (session.isConnected() || connected[0]) {
                throw new AssertionError("Closed client completed backend initialization");
            }
        } finally {
            session.disconnect("test cleanup");
            channel.finishAndReleaseAll();
        }
    }

    private static void initializationFailureClosesClient() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("b2r-user_session", new ChannelInboundHandlerAdapter());
        final MinecraftProtocol protocol = new MinecraftProtocol("FailureTest") {
            @Override
            public void newClientSession(final Client client, final Session session) {
                throw new IllegalArgumentException("injected failure");
            }
        };
        final Client client = new Client("127.0.0.1", 25565, protocol, new ViaProxyModernSessionFactory(channel));
        final ViaProxyTcpSession session = (ViaProxyTcpSession) client.getSession();
        try {
            session.connect(false);
            throw new AssertionError("Backend initialization failure was swallowed");
        } catch (final IllegalStateException expected) {
            if (!(expected.getCause() instanceof IllegalArgumentException) || channel.isOpen() || session.isConnected()) {
                throw new AssertionError("Backend initialization failure did not clean up", expected);
            }
            final Field field = ViaProxyTcpSession.class.getDeclaredField("embeddedChannel");
            field.setAccessible(true);
            if (((EmbeddedChannel) field.get(session)).isOpen()) {
                throw new AssertionError("Embedded channel survived failed initialization");
            }
        } finally {
            session.disconnect("test cleanup");
            channel.finishAndReleaseAll();
        }
    }

    private static void inboundWaitsForEmbeddedMonitor() throws Exception {
        final EmbeddedChannel target = new EmbeddedChannel();
        final EmbeddedChannel channel = new EmbeddedChannel(new ViaProxyTcpSession.ModernInboundBridge(target));
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final ByteBuf frame = Unpooled.buffer().writeByte(12);
        final Thread writer = new Thread(() -> {
            started.countDown();
            channel.writeAndFlush(frame);
            done.countDown();
        });
        synchronized (target) {
            writer.start();
            if (!started.await(5, TimeUnit.SECONDS) || done.await(100, TimeUnit.MILLISECONDS)) {
                throw new AssertionError("Backend write did not wait for the embedded-channel monitor");
            }
        }
        writer.join(5000);
        if (writer.isAlive() || target.readInbound() != frame) {
            throw new AssertionError("Backend write did not complete after monitor release");
        }
        frame.release();
        channel.finishAndReleaseAll();
        target.finishAndReleaseAll();
    }

    private static void sendWaitsForEmbeddedMonitor() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("b2r-user_session", new ChannelInboundHandlerAdapter());
        final Client client = new Client("127.0.0.1", 25565, new MinecraftProtocol("LockTest"),
            new ViaProxyModernSessionFactory(channel));
        final ViaProxyTcpSession session = (ViaProxyTcpSession) client.getSession();
        session.connect(false);
        final Field field = ViaProxyTcpSession.class.getDeclaredField("embeddedChannel");
        field.setAccessible(true);
        final EmbeddedChannel target = (EmbeddedChannel) field.get(session);
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch sent = new CountDownLatch(1);
        session.addListener(new SessionAdapter() {
            @Override
            public void packetSending(final PacketSendingEvent event) {
                event.setCancelled(true);
                sent.countDown();
            }
        });
        final Thread sender = new Thread(() -> {
            started.countDown();
            session.send(new ClientChatPacket("test"));
        });
        synchronized (target) {
            sender.start();
            if (!started.await(5, TimeUnit.SECONDS) || sent.await(100, TimeUnit.MILLISECONDS)) {
                throw new AssertionError("Packet send did not wait for the embedded-channel monitor");
            }
        }
        sender.join(5000);
        if (sender.isAlive() || !sent.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Packet send did not finish after monitor release");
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

    public static void main(final String[] args) throws Exception {
        connectAfterClientClose();
        clientClosesDuringInitialization();
        initializationFailureClosesClient();
        inboundWaitsForEmbeddedMonitor();
        sendWaitsForEmbeddedMonitor();
        kickClosesSession();
        embeddedPipelineReadyBeforeExposure();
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
