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

import com.github.dirtpowered.betatorelease.utils.Utils;

/** Mirrors Beta2Release's cacheable-block policy without a stream per block. */
public final class BlockCachePolicy {

    private static final boolean[] CACHEABLE = new boolean[256];

    static {
        for (int id = 0; id < CACHEABLE.length; id++) {
            CACHEABLE[id] = Utils.isAllowedCacheBlock(id);
        }
    }

    private BlockCachePolicy() {
    }

    public static boolean isCacheable(final int blockId) {
        return blockId >= 0 && blockId < CACHEABLE.length ? CACHEABLE[blockId] : Utils.isAllowedCacheBlock(blockId);
    }

}
