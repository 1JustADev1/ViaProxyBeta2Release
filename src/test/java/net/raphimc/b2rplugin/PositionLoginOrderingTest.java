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

import com.github.dirtpowered.betaprotocollib.model.Packet;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3ChatPacketData;
import com.github.dirtpowered.betatorelease.network.session.Session;
import io.netty.channel.embedded.EmbeddedChannel;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.reflect.Method;

/** Checks that client movement cannot race with the initial position flush. */
public final class PositionLoginOrderingTest {

    private static final String TARGET = "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerPlayerPositionRotationTranslator";
    private static final String HELPER_DESC = "(Lcom/github/dirtpowered/betatorelease/network/session/Session;Lcom/github/dirtpowered/betaprotocollib/model/Packet;)V";

    private PositionLoginOrderingTest() {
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
        final ClassNode target = new ClassNode();
        new ClassReader(bytes).accept(target, 0);
        String helperName = null;
        for (final MethodNode method : target.methods) {
            if (!method.name.equals("translate") || !method.desc.startsWith("(Lcom/github/steveice10/mc/protocol/packet/ingame/server/entity/player/ServerPlayerPositionRotationPacket;")) {
                continue;
            }
            for (final AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.owner.equals(target.name) && call.desc.equals(HELPER_DESC)) {
                    helperName = call.name;
                }
                if (instruction instanceof MethodInsnNode call && call.owner.equals("com/github/dirtpowered/betatorelease/network/session/Session")
                        && call.name.equals("sendPacket")) {
                    throw new AssertionError("Position send was not redirected");
                }
            }
        }
        if (helperName == null) {
            throw new AssertionError("Position translator does not invoke its redirect");
        }

        final Class<?> transformed = new TranslatorLoader().define(bytes);
        final Object instance = transformed.getConstructor().newInstance();
        final Method helper = transformed.getDeclaredMethod(helperName, Session.class, Packet.class);
        helper.setAccessible(true);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final CapturingSession session = new CapturingSession(channel);
        final Packet<?> packet = new V1_7_3ChatPacketData("probe");
        try {
            helper.invoke(instance, session, packet);
            if (!session.loggedInWhenSent || session.sent != packet) {
                throw new AssertionError("Position was sent before login state was visible");
            }
        } finally {
            channel.finishAndReleaseAll();
        }
        System.out.println("Position/login ordering test passed");
    }

    private static final class CapturingSession extends Session {

        private boolean loggedInWhenSent;
        private Packet<?> sent;

        private CapturingSession(final EmbeddedChannel channel) {
            super(null, channel, null, null);
        }

        @Override
        public void sendPacket(final Packet<?> packet) {
            this.loggedInWhenSent = this.isLoggedIn();
            this.sent = packet;
        }

    }

    private static final class TranslatorLoader extends ClassLoader {

        private TranslatorLoader() {
            super(PositionLoginOrderingTest.class.getClassLoader());
        }

        private Class<?> define(final byte[] bytes) {
            return defineClass(TARGET, bytes, 0, bytes.length);
        }

    }

}
