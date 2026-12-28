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

/** Extracts one complete 16-high section from Beta2Release's full-height chunk data. */
public final class PartialChunkSections {

    private static final int COLUMNS = 16 * 16;
    private static final int FULL_HEIGHT = 128;
    private static final int SECTION_HEIGHT = 16;
    private static final int FULL_BLOCKS = COLUMNS * FULL_HEIGHT;
    private static final int SECTION_BLOCKS = COLUMNS * SECTION_HEIGHT;
    private static final int FULL_NIBBLES = FULL_BLOCKS / 2;
    private static final int SECTION_NIBBLES = SECTION_BLOCKS / 2;

    private PartialChunkSections() {
    }

    /** Extracts block IDs, metadata, block light and skylight, in wire order. */
    public static byte[] extract(final byte[] fullChunk, final int section) {
        if (fullChunk.length != FULL_BLOCKS + 3 * FULL_NIBBLES || section < 0 || section >= 8) {
            throw new IllegalArgumentException("Expected a complete 16x128x16 chunk and a section from 0 to 7");
        }
        final byte[] result = new byte[SECTION_BLOCKS + 3 * SECTION_NIBBLES];
        for (int column = 0; column < COLUMNS; column++) {
            System.arraycopy(fullChunk, column * FULL_HEIGHT + section * SECTION_HEIGHT,
                result, column * SECTION_HEIGHT, SECTION_HEIGHT);
            for (int array = 0; array < 3; array++) {
                System.arraycopy(fullChunk, FULL_BLOCKS + array * FULL_NIBBLES + column * (FULL_HEIGHT / 2) + section * (SECTION_HEIGHT / 2),
                    result, SECTION_BLOCKS + array * SECTION_NIBBLES + column * (SECTION_HEIGHT / 2), SECTION_HEIGHT / 2);
            }
        }
        return result;
    }

}
