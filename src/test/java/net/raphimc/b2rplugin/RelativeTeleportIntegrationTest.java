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

import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3PlayerLookMovePacketData;
import com.github.dirtpowered.betaprotocollib.utils.Location;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.dirtpowered.betatorelease.proxy.ModernClient;
import com.github.steveice10.mc.protocol.data.game.entity.player.PositionElement;
import com.github.steveice10.mc.protocol.packet.ingame.client.player.ClientPlayerPositionRotationPacket;
import com.github.steveice10.mc.protocol.packet.ingame.client.world.ClientTeleportConfirmPacket;
import com.github.steveice10.packetlib.packet.Packet;
import com.github.steveice10.mc.protocol.packet.ingame.server.entity.player.ServerPlayerPositionRotationPacket;
import io.netty.channel.embedded.EmbeddedChannel;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Exercises actual transformed position translation, including all relative flag combinations. */
public final class RelativeTeleportIntegrationTest {

    private static final String TARGET = "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerPlayerPositionRotationTranslator";
    private static final double EYE_HEIGHT = 1.6200000047683716D;

    private RelativeTeleportIntegrationTest() {
    }

    public static void main(final String[] args) throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerPlayerPositionRotationTranslator");
        final byte[] bytes = manager.transform(TARGET, provider.getClass(TARGET));
        if (bytes == null) {
            throw new AssertionError("Position translator was not transformed");
        }
        final Class<?> type = new TranslatorLoader().define(bytes);
        final Object translator = type.getConstructor().newInstance();
        final Method translate = type.getMethod("translate", ServerPlayerPositionRotationPacket.class, Session.class);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final RecordingSession session = new RecordingSession(channel);
        session.setLoggedIn(true);
        final PositionElement[] elements = PositionElement.values();
        for (int mask = 0; mask < 1 << elements.length; mask++) {
            session.getBetaPlayer().updateLocation(10, 64, -20, 30, -10);
            final List<PositionElement> relative = new ArrayList<>();
            for (int bit = 0; bit < elements.length; bit++) {
                if ((mask & 1 << bit) != 0) {
                    relative.add(elements[bit]);
                }
            }
            final ServerPlayerPositionRotationPacket packet = new ServerPlayerPositionRotationPacket(2, 3, 4, 5, 6, 123,
                relative.toArray(new PositionElement[0]));
            translate.invoke(translator, packet, session);
            final V1_7_3PlayerLookMovePacketData result = channel.readOutbound();
            if (result == null || channel.readOutbound() != null) {
                throw new AssertionError("Expected one legacy teleport for mask " + mask);
            }
            final double x = 2 + (relative.contains(PositionElement.X) ? 10 : 0);
            final double y = 3 + (relative.contains(PositionElement.Y) ? 64 : 0);
            final double z = 4 + (relative.contains(PositionElement.Z) ? -20 : 0);
            final float yaw = 5 + (relative.contains(PositionElement.YAW) ? 30 : 0);
            final float pitch = 6 + (relative.contains(PositionElement.PITCH) ? -10 : 0);
            final Location cached = session.getBetaPlayer().getLocation();
            if (session.modern.packets.size() != 2
                    || !(session.modern.packets.get(0) instanceof ClientPlayerPositionRotationPacket ack)
                    || !close(ack.getX(), x) || !close(ack.getY(), y) || !close(ack.getZ(), z)
                    || !close(ack.getYaw(), yaw) || !close(ack.getPitch(), pitch)
                    || !(session.modern.packets.get(1) instanceof ClientTeleportConfirmPacket)) {
                throw new AssertionError("Modern teleport acknowledgement was wrong for mask " + mask);
            }
            session.modern.packets.clear();
            if (!close(result.getX(), x) || !close(result.getY(), y + EYE_HEIGHT)
                    || !close(result.getStance(), y + EYE_HEIGHT) || !close(result.getZ(), z)
                    || !close(result.getYaw(), yaw) || !close(result.getPitch(), pitch)
                    || !close(cached.getX(), x) || !close(cached.getY(), y) || !close(cached.getZ(), z)
                    || !close(cached.getYaw(), yaw) || !close(cached.getPitch(), pitch)) {
                throw new AssertionError("Wrong translated or cached teleport for mask " + mask);
            }
        }
        // A relative teleport immediately following an absolute teleport must
        // use the cached feet coordinate even before the client sends movement.
        translate.invoke(translator, new ServerPlayerPositionRotationPacket(10, 64, 20, 0, 0, 1), session);
        channel.readOutbound();
        translate.invoke(translator, new ServerPlayerPositionRotationPacket(0, 2, 0, 0, 0, 2, PositionElement.Y), session);
        final V1_7_3PlayerLookMovePacketData second = channel.readOutbound();
        if (!close(second.getY(), 66 + EYE_HEIGHT) || !close(session.getBetaPlayer().getLocation().getY(), 66)) {
            throw new AssertionError("Consecutive teleport accumulated eye height");
        }
        channel.finishAndReleaseAll();
        System.out.println("Relative teleport integration tests passed (32 masks)");
    }

    private static boolean close(final double actual, final double expected) {
        return Math.abs(actual - expected) < 0.000001;
    }

    private static final class RecordingSession extends Session {

        private final RecordingModernClient modern;

        private RecordingSession(final EmbeddedChannel channel) {
            super(null, channel, null, null);
            this.modern = new RecordingModernClient(this);
        }

        @Override
        public ModernClient getModernClient() {
            return this.modern;
        }

    }

    private static final class RecordingModernClient extends ModernClient {

        private final List<Packet> packets = new ArrayList<>();

        private RecordingModernClient(final Session session) {
            super(session);
        }

        @Override
        public void sendModernPacket(final Packet packet) {
            this.packets.add(packet);
        }

    }

    private static final class TranslatorLoader extends ClassLoader {

        private TranslatorLoader() {
            super(RelativeTeleportIntegrationTest.class.getClassLoader());
        }

        private Class<?> define(final byte[] bytes) {
            return defineClass(TARGET, bytes, 0, bytes.length);
        }

    }

}
