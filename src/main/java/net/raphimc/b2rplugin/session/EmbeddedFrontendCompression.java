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
import io.netty.channel.ChannelFutureListener;
import net.raphimc.netminecraft.packet.Packet;
import net.raphimc.netminecraft.packet.impl.login.S2CLoginGameProfilePacket;
import net.raphimc.viaproxy.proxy.packethandler.CompressionPacketHandler;
import net.raphimc.viaproxy.proxy.packethandler.PacketHandler;
import net.raphimc.viaproxy.proxy.session.ProxyConnection;

import java.util.List;
import java.util.ListIterator;

/** Avoids unnecessary compression on the in-process 1.12.2 frontend only. */
public final class EmbeddedFrontendCompression {

    private EmbeddedFrontendCompression() {
    }

    public static boolean install(final ProxyConnection connection) {
        if (!(connection.getC2P().pipeline().get("mcpl-pipeline") instanceof ViaProxyTcpSession.ModernInboundBridge)
                || !ProtocolVersion.v1_12_2.equals(connection.getClientVersion())) {
            return false;
        }
        final ListIterator<PacketHandler> handlers = connection.getPacketHandlers().listIterator();
        while (handlers.hasNext()) {
            if (handlers.next().getClass() == CompressionPacketHandler.class) {
                handlers.set(new UncompressedEmbeddedFrontend(connection));
                return true;
            }
        }
        return false;
    }

    private static final class UncompressedEmbeddedFrontend extends CompressionPacketHandler {

        private UncompressedEmbeddedFrontend(final ProxyConnection connection) {
            super(connection);
        }

        @Override
        public boolean handleP2S(final Packet packet, final List<ChannelFutureListener> listeners) {
            if (packet instanceof S2CLoginGameProfilePacket) {
                // There is no network hop here. Avoid ViaProxy's frontend
                // compression negotiation, which can race its login auto-read
                // pause with the acknowledgement on a different event loop.
                return true;
            }
            // Backend compression and every other packet remain ViaProxy's job.
            return super.handleP2S(packet, listeners);
        }

    }

}
