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

import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3MultiBlockChangePacketData;
import com.github.dirtpowered.betatorelease.data.chunk.Block;
import com.github.dirtpowered.betatorelease.data.chunk.BlockStorage;
import com.github.dirtpowered.betatorelease.data.remap.BlockMappings;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.dirtpowered.betatorelease.utils.LegacyDoorDataFixer;
import com.github.dirtpowered.betatorelease.utils.Utils;
import com.github.steveice10.mc.protocol.data.game.entity.metadata.Position;
import com.github.steveice10.mc.protocol.data.game.world.block.BlockChangeRecord;
import com.github.steveice10.mc.protocol.packet.ingame.server.world.ServerMultiBlockChangePacket;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Converts modern multi-block changes without placeholder records or height wrapping. */
public final class LegacyMultiBlockChanges {

    private static final int MAX_RECORDS = 65535;

    private LegacyMultiBlockChanges() {
    }

    public static void translate(final ServerMultiBlockChangePacket packet, final Session session) {
        final BlockStorage storage = session.getBlockStorage();
        final Map<Long, List<Block>> chunks = new LinkedHashMap<>();
        for (final BlockChangeRecord record : packet.getRecords()) {
            final Position pos = record.getPosition();
            final int y = pos.getY();
            final int chunkX = pos.getX() >> 4;
            final int chunkZ = pos.getZ() >> 4;
            if (y < 0 || y >= 128 || !storage.isChunkLoaded(chunkX, chunkZ)) {
                continue;
            }
            final BlockMappings.RemappedBlock mapped = BlockMappings.getRemappedBlock(record.getBlock().getId(), record.getBlock().getData());
            storage.setBlockAt(pos.getX(), y, pos.getZ(), mapped.blockId(), mapped.blockData());
            final long key = ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
            chunks.computeIfAbsent(key, ignored -> new ArrayList<>())
                .add(new Block(pos.getX(), y, pos.getZ(), mapped.blockId(), mapped.blockData()));
        }

        // Cache every changed block before calculating either half of a door.
        for (final Map.Entry<Long, List<Block>> chunk : chunks.entrySet()) {
            final int chunkX = (int) (chunk.getKey() >> 32);
            final int chunkZ = (int) (long) chunk.getKey();
            final List<Block> blocks = chunk.getValue();
            for (int start = 0; start < blocks.size(); start += MAX_RECORDS) {
                final int size = Math.min(MAX_RECORDS, blocks.size() - start);
                final short[] positions = new short[size];
                final byte[] ids = new byte[size];
                final byte[] metadata = new byte[size];
                for (int i = 0; i < size; i++) {
                    final Block block = blocks.get(start + i);
                    positions[i] = (short) ((block.getX() & 15) << 12 | (block.getZ() & 15) << 8 | block.getY());
                    ids[i] = (byte) block.getBlockId();
                    final int data = Utils.isDoor(block.getBlockId())
                        ? LegacyDoorDataFixer.getLegacyDoorData(session, block.getX(), block.getY(), block.getZ(), block.getBlockData())
                        : block.getBlockData();
                    metadata[i] = (byte) data;
                }
                session.sendPacket(new V1_7_3MultiBlockChangePacketData(chunkX, chunkZ, positions, ids, metadata, size));
            }
        }
    }

}
