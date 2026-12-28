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
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3PlayerPositionPacketData;
import com.github.dirtpowered.betaprotocollib.utils.Location;
import com.github.dirtpowered.betatorelease.network.session.Session;
import io.netty.channel.embedded.EmbeddedChannel;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;

import java.lang.reflect.Method;

/** Exercises the transformed upstream movement handlers at and below Y zero. */
public final class MovementHeightIntegrationTest {

    private static final String PREFIX = "com.github.dirtpowered.betatorelease.proxy.translator.serverbound.";

    private MovementHeightIntegrationTest() {
    }

    public static void main(final String[] args) throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinPlayerPositionPacketHandler");
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinPlayerLookMovePacketHandler");
        final Class<?> positionType = new HandlerLoader().define(PREFIX + "PlayerPositionPacketHandler",
            manager.transform(PREFIX + "PlayerPositionPacketHandler", provider.getClass(PREFIX + "PlayerPositionPacketHandler")));
        final Class<?> lookType = new HandlerLoader().define(PREFIX + "PlayerLookMovePacketHandler",
            manager.transform(PREFIX + "PlayerLookMovePacketHandler", provider.getClass(PREFIX + "PlayerLookMovePacketHandler")));
        final Method position = positionType.getMethod("handlePacket", Session.class, V1_7_3PlayerPositionPacketData.class);
        final Method look = lookType.getMethod("handlePacket", Session.class, V1_7_3PlayerLookMovePacketData.class);
        final Object positionHandler = positionType.getConstructor().newInstance();
        final Object lookHandler = lookType.getConstructor().newInstance();
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Session session = new Session(null, channel, null, null);
        session.setLoggedIn(true);
        for (final double y : new double[] {64, 0, -60}) {
            session.getBetaPlayer().updateLocation(10, 11, 12, 30, 40);
            position.invoke(positionHandler, session, new V1_7_3PlayerPositionPacketData(1, y, 3, y + 1.62, true));
            check(session, 1, y, 3, 30, 40, true);
            session.getBetaPlayer().updateLocation(10, 11, 12, 30, 40);
            look.invoke(lookHandler, session, new V1_7_3PlayerLookMovePacketData(4, y, y + 1.62, 6, 45, 15, true));
            check(session, 4, y, 6, 45, 15, true);
        }
        session.getBetaPlayer().updateLocation(10, 11, 12, 30, 40);
        session.getBetaPlayer().setOnGround(false);
        position.invoke(positionHandler, session, new V1_7_3PlayerPositionPacketData(1, -999, 3, -999, true));
        check(session, 10, 11, 12, 30, 40, false);
        look.invoke(lookHandler, session, new V1_7_3PlayerLookMovePacketData(1, -999, -999, 3, 45, 15, true));
        check(session, 10, 11, 12, 30, 40, false);
        session.setLoggedIn(false);
        position.invoke(positionHandler, session, new V1_7_3PlayerPositionPacketData(1, 0, 3, 1.62, true));
        look.invoke(lookHandler, session, new V1_7_3PlayerLookMovePacketData(1, 0, 1.62, 3, 45, 15, true));
        check(session, 10, 11, 12, 30, 40, false);
        channel.finishAndReleaseAll();
        System.out.println("Movement height integration tests passed");
    }

    private static void check(final Session session, final double x, final double y, final double z, final float yaw, final float pitch, final boolean onGround) {
        final Location location = session.getBetaPlayer().getLocation();
        if (location.getX() != x || location.getY() != y || location.getZ() != z
                || location.getYaw() != yaw || location.getPitch() != pitch || session.getBetaPlayer().isOnGround() != onGround) {
            throw new AssertionError("Unexpected cached movement at " + y);
        }
    }

    private static final class HandlerLoader extends ClassLoader {

        private HandlerLoader() {
            super(MovementHeightIntegrationTest.class.getClassLoader());
        }

        private Class<?> define(final String name, final byte[] bytes) {
            if (bytes == null) {
                throw new AssertionError("Movement handler was not transformed: " + name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }

    }

}
