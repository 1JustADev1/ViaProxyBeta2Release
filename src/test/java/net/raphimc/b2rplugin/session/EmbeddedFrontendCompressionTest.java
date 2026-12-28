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

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.raphimc.netminecraft.constants.MCPipeline;
import net.raphimc.netminecraft.packet.impl.login.C2SLoginAcknowledgedPacket;
import net.raphimc.netminecraft.packet.impl.login.S2CLoginCompressionPacket;
import net.raphimc.netminecraft.packet.impl.login.S2CLoginGameProfilePacket;
import net.raphimc.netminecraft.packet.impl.play.S2CPlaySetCompressionPacket;
import net.raphimc.viaproxy.proxy.packethandler.CompressionPacketHandler;
import net.raphimc.viaproxy.proxy.packethandler.PacketHandler;
import net.raphimc.viaproxy.proxy.session.ProxyConnection;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** Verifies the workaround stays scoped to the in-process frontend. */
public final class EmbeddedFrontendCompressionTest {

    private EmbeddedFrontendCompressionTest() {
    }

    public static void main(final String[] args) throws Exception {
        final EmbeddedChannel frontend = new EmbeddedChannel();
        final EmbeddedChannel backend = new EmbeddedChannel();
        final EmbeddedChannel target = new EmbeddedChannel();
        try {
            final ProxyConnection connection = new ProxyConnection(null, frontend);
            connection.setClientVersion(ProtocolVersion.v1_12_2);
            final CompressionPacketHandler original = new CompressionPacketHandler(connection);
            final PacketHandler first = new PacketHandler(connection) {
                // Unrelated preceding handler.
            };
            final PacketHandler last = new PacketHandler(connection) {
                // Unrelated following handler.
            };
            connection.getPacketHandlers().add(first);
            connection.getPacketHandlers().add(original);
            connection.getPacketHandlers().add(last);
            if (EmbeddedFrontendCompression.install(connection) || connection.getPacketHandlers().get(1) != original) {
                throw new AssertionError("Ordinary frontend was changed");
            }
            frontend.pipeline().addLast("mcpl-pipeline", new ChannelDuplexHandler());
            if (EmbeddedFrontendCompression.install(connection) || connection.getPacketHandlers().get(1) != original) {
                throw new AssertionError("Unrelated pipeline handler was changed");
            }
            frontend.pipeline().replace("mcpl-pipeline", "mcpl-pipeline", new ViaProxyTcpSession.ModernInboundBridge(target));
            connection.setClientVersion(ProtocolVersion.v1_8);
            if (EmbeddedFrontendCompression.install(connection) || connection.getPacketHandlers().get(1) != original) {
                throw new AssertionError("Non-1.12.2 frontend was changed");
            }
            connection.setClientVersion(ProtocolVersion.v1_12_2);
            final CompressionPacketHandler custom = new CompressionPacketHandler(connection) {
                // Stand-in for another plugin's custom implementation.
            };
            connection.getPacketHandlers().set(1, custom);
            if (EmbeddedFrontendCompression.install(connection) || connection.getPacketHandlers().get(1) != custom) {
                throw new AssertionError("Another plugin's compression handler was replaced");
            }
            connection.getPacketHandlers().set(1, original);
            final Field future = connection.getClass().getSuperclass().getDeclaredField("channelFuture");
            future.setAccessible(true);
            future.set(connection, backend.newSucceededFuture());
            frontend.attr(MCPipeline.COMPRESSION_THRESHOLD_ATTRIBUTE_KEY).set(-1);
            if (!EmbeddedFrontendCompression.install(connection) || connection.getPacketHandlers().get(0) != first
                    || connection.getPacketHandlers().get(2) != last) {
                throw new AssertionError("Embedded frontend handler was not replaced in place");
            }
            final CompressionPacketHandler installed = (CompressionPacketHandler) connection.getPacketHandlers().get(1);
            if (installed == original || EmbeddedFrontendCompression.install(connection)
                    || connection.getPacketHandlers().get(1) != installed) {
                throw new AssertionError("Installation was not selective and idempotent");
            }
            final List<ChannelFutureListener> listeners = new ArrayList<>();
            if (!installed.handleP2S(new S2CLoginGameProfilePacket(), listeners) || !listeners.isEmpty()
                    || frontend.attr(MCPipeline.COMPRESSION_THRESHOLD_ATTRIBUTE_KEY).get() != -1 || !backend.config().isAutoRead()) {
                throw new AssertionError("Embedded login negotiated frontend compression or paused backend reads");
            }
            if (installed.handleP2S(new S2CLoginCompressionPacket(128), listeners)
                    || backend.attr(MCPipeline.COMPRESSION_THRESHOLD_ATTRIBUTE_KEY).get() != 128) {
                throw new AssertionError("Backend compression negotiation was not delegated");
            }
            if (installed.handleP2S(new S2CPlaySetCompressionPacket(512), listeners)
                    || backend.attr(MCPipeline.COMPRESSION_THRESHOLD_ATTRIBUTE_KEY).get() != 512) {
                throw new AssertionError("Backend play compression was not delegated");
            }
            if (!installed.handleC2P(new C2SLoginAcknowledgedPacket(), listeners)) {
                throw new AssertionError("Other clientbound handling was not delegated");
            }
        } finally {
            frontend.finishAndReleaseAll();
            backend.finishAndReleaseAll();
            target.finishAndReleaseAll();
        }
        System.out.println("Embedded frontend compression scope and backend negotiation tests passed");
    }

}
