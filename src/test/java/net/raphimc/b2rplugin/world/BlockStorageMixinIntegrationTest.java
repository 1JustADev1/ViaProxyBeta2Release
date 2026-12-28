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

import com.github.dirtpowered.betatorelease.data.chunk.Block;
import com.github.dirtpowered.betatorelease.utils.Utils;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;

import java.lang.reflect.Method;

/** Runs the transformed upstream block cache, including its nested chunk class. */
public final class BlockStorageMixinIntegrationTest {

    private static final String TARGET = "com.github.dirtpowered.betatorelease.data.chunk.BlockStorage";

    private BlockStorageMixinIntegrationTest() {
    }

    public static void main(final String[] args) throws Exception {
        for (int id = -2; id <= 512; id++) {
            if (BlockCachePolicy.isCacheable(id) != Utils.isAllowedCacheBlock(id)) {
                throw new AssertionError("Cacheability differs from Beta2Release for block " + id);
            }
        }
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinBlockStorage");
        final byte[] bytes = manager.transform(TARGET, provider.getClass(TARGET));
        if (bytes == null) {
            throw new AssertionError("Block storage was not transformed");
        }
        final Class<?> type = new StorageLoader(provider, bytes).loadClass(TARGET);
        final Object storage = type.getConstructor().newInstance();
        final Method set = type.getMethod("setBlockAt", int.class, int.class, int.class, int.class, int.class);
        final Method get = type.getMethod("getBlockAt", int.class, int.class, int.class);
        final Method loaded = type.getMethod("isChunkLoaded", int.class, int.class);

        set.invoke(storage, -1, 63, 2, 64, 3);
        if (block(get, storage, -1, 63, 2).getBlockId() != 64) {
            throw new AssertionError("Cacheable block was not stored");
        }
        set.invoke(storage, -1, 63, 2, 1, 0);
        if (block(get, storage, -1, 63, 2).getBlockId() != 0 || !loaded.invoke(storage, -1, 0).equals(true)) {
            throw new AssertionError("Non-cacheable replacement left a stale door or unloaded the chunk");
        }
        set.invoke(storage, -1, 0, 2, 64, 1);
        set.invoke(storage, -1, 256, 2, 0, 0);
        set.invoke(storage, -1, 128, 2, 64, 1);
        set.invoke(storage, -1, -1, 2, 64, 1);
        if (block(get, storage, -1, 0, 2).getBlockId() != 64) {
            throw new AssertionError("Out-of-height write modified a lower block");
        }
        if (block(get, storage, -1, 128, 2).getBlockId() != 0
                || block(get, storage, -1, -1, 2).getBlockId() != 0
                || block(get, storage, -1, 256, 2).getBlockId() != 0) {
            throw new AssertionError("Out-of-height read did not return air");
        }
        set.invoke(storage, -1, 127, 2, 71, 2);
        if (block(get, storage, -1, 127, 2).getBlockId() != 71) {
            throw new AssertionError("Highest supported cache layer was not stored");
        }
        System.out.println("Block storage mixin integration tests passed");
    }

    private static Block block(final Method get, final Object storage, final int x, final int y, final int z) throws Exception {
        return (Block) get.invoke(storage, x, y, z);
    }

    private static final class StorageLoader extends ClassLoader {

        private final BasicClassProvider provider;
        private final byte[] bytes;

        private StorageLoader(final BasicClassProvider provider, final byte[] bytes) {
            super(BlockStorageMixinIntegrationTest.class.getClassLoader());
            this.provider = provider;
            this.bytes = bytes;
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            if (!name.equals(TARGET) && !name.startsWith(TARGET + "$")) {
                return super.loadClass(name, resolve);
            }
            synchronized (this.getClassLoadingLock(name)) {
                Class<?> result = this.findLoadedClass(name);
                if (result == null) {
                    final byte[] classBytes = name.equals(TARGET) ? this.bytes : this.provider.getClass(name);
                    result = this.defineClass(name, classBytes, 0, classBytes.length);
                }
                if (resolve) {
                    this.resolveClass(result);
                }
                return result;
            }
        }

    }

}
