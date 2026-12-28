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

import java.util.Arrays;
import java.util.Random;

public final class PartialChunkSectionsTest {

    private PartialChunkSectionsTest() {
    }

    public static void main(final String[] args) {
        final byte[] full = new byte[16 * 128 * 16 * 5 / 2];
        new Random(1967).nextBytes(full);
        final byte[] reconstructed = new byte[full.length];
        for (int section = 0; section < 8; section++) {
            final byte[] data = PartialChunkSections.extract(full, section);
            if (data.length != 16 * 16 * 16 * 5 / 2) {
                throw new AssertionError("Incorrect section size");
            }
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = 0; y < 16; y++) {
                        final int fullIndex = (x * 16 + z) * 128 + section * 16 + y;
                        final int partIndex = (x * 16 + z) * 16 + y;
                        if (data[partIndex] != full[fullIndex]) {
                            throw new AssertionError("Block coordinate mismatch");
                        }
                        reconstructed[fullIndex] = data[partIndex];
                        if ((y & 1) == 0) {
                            for (int array = 0; array < 3; array++) {
                                final int from = 32768 + array * 16384 + fullIndex / 2;
                                final int to = 4096 + array * 2048 + partIndex / 2;
                                if (data[to] != full[from]) {
                                    throw new AssertionError("Metadata or light coordinate mismatch");
                                }
                                reconstructed[from] = data[to];
                            }
                        }
                    }
                }
            }
        }
        if (!Arrays.equals(full, reconstructed)) {
            throw new AssertionError("Sections did not reconstruct the full chunk");
        }
        rejects(new byte[0], 0);
        rejects(full, -1);
        rejects(full, 8);
        System.out.println("Partial chunk section tests passed");
    }

    private static void rejects(final byte[] data, final int section) {
        try {
            PartialChunkSections.extract(data, section);
            throw new AssertionError("Invalid chunk was accepted");
        } catch (final IllegalArgumentException expected) {
            // Expected.
        }
    }

}
