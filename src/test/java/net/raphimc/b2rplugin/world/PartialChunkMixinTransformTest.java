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
package net.raphimc.b2rplugin.world;

import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Checks the redirect against the Beta2Release translator on the test classpath. */
public final class PartialChunkMixinTransformTest {

    private PartialChunkMixinTransformTest() {
    }

    public static void main(final String[] args) throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerChunkDataTranslator");
        final String name = "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerChunkDataTranslator";
        final byte[] transformed = manager.transform(name, provider.getClass(name));
        if (transformed == null) {
            throw new AssertionError("Chunk translator was not transformed");
        }
        final ClassNode target = new ClassNode();
        new ClassReader(transformed).accept(target, 0);
        boolean redirected = false;
        for (final MethodNode method : target.methods) {
            if (!method.name.equals("translate") || !method.desc.startsWith("(Lcom/github/steveice10/mc/protocol/packet/ingame/server/world/ServerChunkDataPacket;")) {
                continue;
            }
            for (final AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call) {
                    if (call.owner.equals("com/github/dirtpowered/betatorelease/network/session/Session") && call.name.equals("sendPacket")) {
                        throw new AssertionError("An original sendPacket call was not redirected");
                    }
                    if (call.owner.equals(target.name) && helperExtractsSections(target, call)) {
                        redirected = true;
                    }
                }
            }
        }
        if (!redirected) {
            throw new AssertionError("Partial chunk redirect was not installed");
        }
        System.out.println("Partial chunk mixin transformation tests passed");
    }

    private static boolean helperExtractsSections(final ClassNode target, final MethodInsnNode call) {
        for (final MethodNode helper : target.methods) {
            if (!helper.name.equals(call.name) || !helper.desc.equals(call.desc)) {
                continue;
            }
            for (final AbstractInsnNode instruction : helper.instructions) {
                if (instruction instanceof MethodInsnNode inner
                        && inner.owner.equals("net/raphimc/b2rplugin/world/PartialChunkSections") && inner.name.equals("extract")) {
                    return true;
                }
            }
        }
        return false;
    }

}
