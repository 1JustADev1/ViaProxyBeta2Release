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
package net.raphimc.b2rplugin.mixins;

import com.github.dirtpowered.betatorelease.data.chunk.Block;
import com.github.dirtpowered.betatorelease.data.chunk.BlockStorage;
import net.raphimc.b2rplugin.world.AdaptiveBlockChunk;
import net.raphimc.b2rplugin.world.BlockCachePolicy;
import net.raphimc.b2rplugin.world.ClearableBlockStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import java.util.Map;

/** Retains loaded-chunk semantics without allocating dense arrays for every column. */
@Mixin(BlockStorage.class)
public abstract class MixinBlockStorage implements ClearableBlockStorage {

    // The upstream field is a Map at runtime; all methods that access its
    // private ChunkPart values are replaced together below.
    @Shadow
    @Final
    private Map<Long, AdaptiveBlockChunk> blockStorage;

    @Override
    public void b2rClearChunks() {
        this.blockStorage.clear();
    }

    private static long chunkKey(final int chunkX, final int chunkZ) {
        return ((long) chunkX & 0xFFFFFFFFL) | (((long) chunkZ & 0xFFFFFFFFL) << 32);
    }

    private static int blockIndex(final int x, final int y, final int z) {
        return (y * 16 + (z & 15)) * 16 + (x & 15);
    }

    @Overwrite
    public boolean isChunkLoaded(final int chunkX, final int chunkZ) {
        return this.blockStorage.containsKey(chunkKey(chunkX, chunkZ));
    }

    @Overwrite
    public void removeChunk(final int chunkX, final int chunkZ) {
        this.blockStorage.remove(chunkKey(chunkX, chunkZ));
    }

    @Overwrite
    public Block getBlockAt(final int x, final int y, final int z) {
        if (y < 0 || y >= 128) {
            return new Block(x, y, z, 0, 0);
        }
        final AdaptiveBlockChunk chunk = this.blockStorage.get(chunkKey(x >> 4, z >> 4));
        if (chunk == null) {
            return new Block(x, y, z, 0, 0);
        }
        final int packed = chunk.get(blockIndex(x, y, z));
        return new Block(x & 15, y, z & 15, packed >>> 4, packed & 15);
    }

    @Overwrite
    public void setBlockAt(final int x, final int y, final int z, final int blockId, final int data) {
        if (y < 0 || y >= 128) {
            return;
        }
        // A loaded all-air column must still be represented, even when no
        // blocks need caching. Non-cacheable replacements clear stale data.
        final AdaptiveBlockChunk chunk = this.blockStorage.computeIfAbsent(chunkKey(x >> 4, z >> 4), key -> new AdaptiveBlockChunk());
        final int packed = BlockCachePolicy.isCacheable(blockId) ? blockId << 4 | data & 15 : 0;
        chunk.set(blockIndex(x, y, z), packed);
    }

}
