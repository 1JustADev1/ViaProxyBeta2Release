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

import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/** Detects startup mixin incompatibilities with the Beta2Release dependency. */
public final class StartupMixinTransformTest {

    private StartupMixinTransformTest() {
    }

    public static void main(final String[] args) throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        final String[][] mappings = {
            {"MixinBlockMappings", "com.github.dirtpowered.betatorelease.data.remap.BlockMappings"},
            {"MixinBlockStorage", "com.github.dirtpowered.betatorelease.data.chunk.BlockStorage"},
            {"MixinPlayerPositionPacketHandler", "com.github.dirtpowered.betatorelease.proxy.translator.serverbound.PlayerPositionPacketHandler"},
            {"MixinPlayerLookMovePacketHandler", "com.github.dirtpowered.betatorelease.proxy.translator.serverbound.PlayerLookMovePacketHandler"},
            {"MixinConfiguration", "com.github.dirtpowered.betatorelease.configuration.Configuration"},
            {"MixinLangStorage", "com.github.dirtpowered.betatorelease.data.lang.LangStorage"},
            {"MixinModernClient", "com.github.dirtpowered.betatorelease.proxy.ModernClient"},
            {"MixinServer", "com.github.dirtpowered.betatorelease.Server"},
            {"MixinMain", "com.github.dirtpowered.betatorelease.Main"},
            {"MixinServerChunkDataTranslator", "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerChunkDataTranslator"},
            {"MixinServerBlockChangeTranslator", "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerBlockChangeTranslator"},
            {"MixinServerMultiBlockChangeTranslator", "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerMultiBlockChangeTranslator"},
            {"MixinServerRespawnTranslator", "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerRespawnTranslator"},
            {"MixinServerPlayerListEntryTranslator", "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerPlayerListEntryTranslator"},
            {"MixinServerSpawnPlayerTranslator", "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerSpawnPlayerTranslator"},
            {"MixinServerPlayerPositionRotationTranslator", "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerPlayerPositionRotationTranslator"},
            {"MixinServerChatTranslator", "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerChatTranslator"},
            {"MixinServerTitleTranslator", "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerTitleTranslator"}
        };
        for (final String[] mapping : mappings) {
            manager.addTransformer("net.raphimc.b2rplugin.mixins." + mapping[0]);
        }
        for (final String[] mapping : mappings) {
            final byte[] transformed = manager.transform(mapping[1], provider.getClass(mapping[1]));
            if (transformed == null) {
                throw new AssertionError("Missing transformation for " + mapping[1]);
            }
            final ClassNode target = new ClassNode();
            new ClassReader(transformed).accept(target, 0);
            if (!target.name.equals(mapping[1].replace('.', '/'))) {
                throw new AssertionError("Incorrect transformed class for " + mapping[0]);
            }
        }
        System.out.println("All startup mixin transformations passed");
    }

}
