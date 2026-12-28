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
package net.raphimc.b2rplugin.alpha;

/** Approximate Beta 1.7.3 blocks using blocks present in Alpha 1.2.6. */
public final class Alpha126BlockMapping {

    private Alpha126BlockMapping() {
    }

    static int mapForProtocol(final int id, final int data, final int protocol) {
        final int mapped = map(id, data);
        // Early Alpha predates the Halloween blocks (86–91).
        final int maximum = protocol == 1 ? 84 : 85;
        return protocol <= 2 && (mapped >>> 4) > maximum ? 1 << 4 : mapped;
    }

    /** Returns an unsigned block ID and a four-bit metadata value packed as (id &lt;&lt; 4) | data. */
    public static int map(final int id, final int data) {
        if (id < 0 || id > 255 || data < 0 || data > 15) {
            throw new IllegalArgumentException("Block ID or metadata out of range");
        }
        final int replacement = switch (id) {
            case 21 -> 16; // lapis ore -> coal ore
            case 22 -> 42; // lapis block -> iron block
            case 23 -> 61; // dispenser -> furnace
            case 24 -> 12; // sandstone -> sand
            case 25 -> 5; // note block -> planks
            case 26 -> 35; // bed -> wool
            case 27, 28 -> 66; // powered/detector rails -> rails
            case 29, 33, 34, 36 -> 4; // pistons and extensions -> cobblestone
            case 30, 31, 32 -> 0; // webs and plants without an Alpha equivalent
            case 92 -> 35; // cake -> wool
            case 93, 94 -> 55; // repeaters -> redstone dust
            case 95 -> 54; // locked chest -> chest
            case 96 -> 5; // trapdoor -> planks
            default -> id <= 91 ? id : 1; // unknown newer blocks -> stone
        };
        // Beta introduced wool colours, tree variants and additional slab types after Alpha 1.2.6.
        final int mappedData = replacement != id || id == 6 || id == 17 || id == 18 || id == 35 || id == 43 || id == 44 ? 0 : data;
        return (replacement << 4) | mappedData;
    }

}
