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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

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
        sparseAndDenseStorage(type, storage, set, get, loaded);
        randomizedUpdates(type, set, get, loaded);
        if (!(storage instanceof ClearableBlockStorage clearable)) {
            throw new AssertionError("Transformed block storage lacks its cleanup interface");
        }
        clearable.b2rClearChunks();
        if (Boolean.TRUE.equals(loaded.invoke(storage, -1, 0)) || Boolean.TRUE.equals(loaded.invoke(storage, 100, 0))) {
            throw new AssertionError("Bulk cache cleanup retained loaded chunks");
        }
        System.out.println("Block storage mixin integration and memory-layout tests passed");
    }

    private static void sparseAndDenseStorage(final Class<?> type, final Object storage, final Method set, final Method get, final Method loaded) throws Exception {
        final Field chunksField = type.getDeclaredField("blockStorage");
        chunksField.setAccessible(true);
        final Map<?, ?> chunks = (Map<?, ?>) chunksField.get(storage);
        final Field sparse = AdaptiveBlockChunk.class.getDeclaredField("sparse");
        final Field dense = AdaptiveBlockChunk.class.getDeclaredField("dense");
        sparse.setAccessible(true);
        dense.setAccessible(true);
        for (int chunk = 100; chunk < 612; chunk++) {
            set.invoke(storage, chunk * 16, 0, 0, 1, 0);
            if (!Boolean.TRUE.equals(loaded.invoke(storage, chunk, 0))) {
                throw new AssertionError("Uncached empty column was not marked loaded");
            }
            final Object value = chunks.get((long) chunk);
            if (!(value instanceof AdaptiveBlockChunk) || sparse.get(value) != null || dense.get(value) != null) {
                throw new AssertionError("Empty column allocated block arrays");
            }
        }
        final int baseX = 32;
        for (int i = 0; i < 1024; i++) {
            set.invoke(storage, baseX + (i & 15), i >> 8, i >> 4 & 15, 64, i & 15);
        }
        final Object promoted = chunks.get(2L);
        if (!(dense.get(promoted) instanceof short[]) || sparse.get(promoted) != null) {
            throw new AssertionError("Dense cached blocks did not use bounded storage");
        }
        for (int i = 0; i < 1024; i++) {
            final Block block = block(get, storage, baseX + (i & 15), i >> 8, i >> 4 & 15);
            if (block.getBlockId() != 64 || block.getBlockData() != (i & 15)) {
                throw new AssertionError("Promotion lost cached block or metadata: " + i);
            }
        }
        for (int i = 0; i < 768; i++) {
            set.invoke(storage, baseX + (i & 15), i >> 8, i >> 4 & 15, 1, 0);
        }
        if (dense.get(promoted) != null || !(sparse.get(promoted) instanceof Map<?, ?> entries) || entries.size() != 256) {
            throw new AssertionError("Formerly dense cache did not release its array after clearing blocks");
        }
        for (int i = 0; i < 1024; i++) {
            final Block block = block(get, storage, baseX + (i & 15), i >> 8, i >> 4 & 15);
            if (block.getBlockId() != (i < 768 ? 0 : 64) || block.getBlockData() != (i < 768 ? 0 : i & 15)) {
                throw new AssertionError("Cache demotion changed block " + i);
            }
        }
        for (int i = 768; i < 1024; i++) {
            set.invoke(storage, baseX + (i & 15), i >> 8, i >> 4 & 15, 1, 0);
        }
        if (sparse.get(promoted) != null || dense.get(promoted) != null) {
            throw new AssertionError("Empty loaded cache retained its block storage");
        }
        type.getMethod("removeChunk", int.class, int.class).invoke(storage, 2, 0);
        if (Boolean.TRUE.equals(loaded.invoke(storage, 2, 0))) {
            throw new AssertionError("Unloaded dense column remained registered");
        }
        set.invoke(storage, baseX, 0, 0, 0, 0);
        final Object fresh = chunks.get(2L);
        if (fresh == promoted || dense.get(fresh) != null || sparse.get(fresh) != null) {
            throw new AssertionError("Reloaded empty column retained old storage");
        }
    }

    private static void randomizedUpdates(final Class<?> type, final Method set, final Method get, final Method loaded) throws Exception {
        final Object storage = type.getConstructor().newInstance();
        final Map<String, Integer> expected = new HashMap<>();
        final Random random = new Random(0xB2A1);
        final int[] ids = {0, 1, 64, 71, 96, 167};
        for (int i = 0; i < 20000; i++) {
            final int x = random.nextInt(64) - 32;
            final int z = random.nextInt(64) - 32;
            final int y = random.nextInt(130) - 1;
            final int id = ids[random.nextInt(ids.length)];
            final int data = random.nextInt(32);
            set.invoke(storage, x, y, z, id, data);
            if (y < 0 || y >= 128) {
                continue;
            }
            final String key = x + ":" + y + ":" + z;
            final int packed = BlockCachePolicy.isCacheable(id) ? id << 4 | data & 15 : 0;
            expected.put(key, packed);
            final Block actual = block(get, storage, x, y, z);
            if (actual.getBlockId() != packed >>> 4 || actual.getBlockData() != (packed & 15)
                    || !Boolean.TRUE.equals(loaded.invoke(storage, x >> 4, z >> 4))) {
                throw new AssertionError("Randomized cache mismatch at " + key);
            }
        }
        for (final Map.Entry<String, Integer> entry : expected.entrySet()) {
            final String[] parts = entry.getKey().split(":");
            final Block actual = block(get, storage, Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
            if (actual.getBlockId() != entry.getValue() >>> 4 || actual.getBlockData() != (entry.getValue() & 15)) {
                throw new AssertionError("Randomized retained state mismatch at " + entry.getKey());
            }
        }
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
