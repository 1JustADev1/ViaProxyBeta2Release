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
package net.raphimc.b2rplugin.text;

import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Verifies chat and title redirects against the Beta2Release dependency on the test classpath. */
public final class LegacyChatMixinTransformTest {

    private static final String TRANSLITERATOR = "net/raphimc/b2rplugin/text/LegacyChatTransliterator";

    private LegacyChatMixinTransformTest() {
    }

    public static void main(final String[] args) throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinLangStorage");
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerChatTranslator");
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerTitleTranslator");

        final ClassNode lang = transform(manager, provider, "com.github.dirtpowered.betatorelease.data.lang.LangStorage");
        final ClassNode chat = transform(manager, provider, "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerChatTranslator");
        final ClassNode title = transform(manager, provider, "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerTitleTranslator");
        assertRedirect(lang, "transformText", "transliterateIfInChat");
        assertRedirect(chat, "translate", "enterChat");
        assertRedirect(chat, "translate", "exitChat");
        assertRedirect(title, "translate", "enterChat");
        assertRedirect(title, "translate", "transliterateIfInChat");
        assertRedirect(title, "translate", "exitChat");
        System.out.println("Chat mixin transformation tests passed");
    }

    private static ClassNode transform(final TransformerManager manager, final BasicClassProvider provider, final String name) throws Exception {
        final byte[] bytes = manager.transform(name, provider.getClass(name));
        if (bytes == null) {
            throw new AssertionError("No transformation for " + name);
        }
        final ClassNode result = new ClassNode();
        new ClassReader(bytes).accept(result, 0);
        return result;
    }

    private static void assertRedirect(final ClassNode target, final String sourceMethod, final String transliteratorMethod) {
        for (final MethodNode method : target.methods) {
            if (!method.name.equals(sourceMethod)) {
                continue;
            }
            for (final AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.owner.equals(target.name)) {
                    for (final MethodNode helper : target.methods) {
                        if (helper.name.equals(call.name) && helper.desc.equals(call.desc)
                                && callsTransliterator(helper, transliteratorMethod)) {
                            return;
                        }
                    }
                }
            }
        }
        throw new AssertionError("Missing " + transliteratorMethod + " redirect from " + target.name + "." + sourceMethod);
    }

    private static boolean callsTransliterator(final MethodNode helper, final String name) {
        for (final AbstractInsnNode instruction : helper.instructions) {
            if (instruction instanceof MethodInsnNode call && call.owner.equals(TRANSLITERATOR) && call.name.equals(name)) {
                return true;
            }
        }
        return false;
    }

}
