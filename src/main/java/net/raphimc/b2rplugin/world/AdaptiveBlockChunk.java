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

import java.util.HashMap;
import java.util.Map;

/** Sparse for ordinary chunks, bounded dense storage for chunks full of cached blocks. */
public final class AdaptiveBlockChunk {

    private static final int PROMOTION_SIZE = 1024;
    private static final int DEMOTION_SIZE = 256;
    private static final int BLOCKS_PER_CHUNK = 16 * 128 * 16;
    private Map<Integer, Integer> sparse;
    private short[] dense;
    private int denseEntries;

    /** Returns (block ID &lt;&lt; 4) | metadata, or zero for uncached blocks. */
    public synchronized int get(final int index) {
        if (this.dense != null) {
            return this.dense[index] & 0xFFFF;
        }
        return this.sparse == null ? 0 : this.sparse.getOrDefault(index, 0);
    }

    public synchronized void set(final int index, final int value) {
        if (this.dense != null) {
            final int previous = this.dense[index] & 0xFFFF;
            this.dense[index] = (short) value;
            if (previous == 0 && value != 0) {
                this.denseEntries++;
            } else if (previous != 0 && value == 0 && --this.denseEntries <= DEMOTION_SIZE) {
                this.demote();
            }
            return;
        }
        if (value == 0) {
            if (this.sparse != null) {
                this.sparse.remove(index);
                if (this.sparse.isEmpty()) {
                    this.sparse = null;
                }
            }
            return;
        }
        if (this.sparse == null) {
            this.sparse = new HashMap<>();
        }
        this.sparse.put(index, value);
        if (this.sparse.size() >= PROMOTION_SIZE) {
            this.dense = new short[BLOCKS_PER_CHUNK];
            this.sparse.forEach((position, block) -> this.dense[position] = (short) (int) block);
            this.denseEntries = this.sparse.size();
            this.sparse = null;
        }
    }

    private void demote() {
        final Map<Integer, Integer> remaining = new HashMap<>();
        for (int i = 0; i < this.dense.length; i++) {
            final int value = this.dense[i] & 0xFFFF;
            if (value != 0) {
                remaining.put(i, value);
            }
        }
        this.sparse = remaining.isEmpty() ? null : remaining;
        this.dense = null;
        this.denseEntries = 0;
    }

}
