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

import com.github.dirtpowered.betaprotocollib.model.Packet;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3MapChunkPacketData;
import com.github.dirtpowered.betatorelease.data.chunk.BlockStorage;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerChunkDataTranslator;
import com.github.steveice10.mc.protocol.data.game.chunk.Chunk;
import com.github.steveice10.mc.protocol.data.game.chunk.Column;
import com.github.steveice10.mc.protocol.packet.ingame.server.world.ServerChunkDataPacket;
import net.lenni0451.classtransform.annotations.CLocalVariable;
import net.raphimc.b2rplugin.world.PartialChunkSections;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Preserves partial sections and resets the cache for full columns. */
@Mixin(ServerChunkDataTranslator.class)
public abstract class MixinServerChunkDataTranslator {

    @Inject(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/world/ServerChunkDataPacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At("HEAD"))
    private void resetFullColumnCache(final ServerChunkDataPacket incoming, final Session session, final CallbackInfo ci) {
        final Column column = incoming.getColumn();
        if (!column.hasBiomeData()) {
            return;
        }
        final int x = column.getX();
        final int z = column.getZ();
        final BlockStorage storage = session.getBlockStorage();
        storage.removeChunk(x, z);
        // Even an all-air full column is loaded. Beta2Release's cache otherwise
        // never allocates it, so subsequent individual block updates are dropped.
        if (x >= Integer.MIN_VALUE / 16 && x <= Integer.MAX_VALUE / 16
                && z >= Integer.MIN_VALUE / 16 && z <= Integer.MAX_VALUE / 16) {
            storage.setBlockAt(x * 16, 0, z * 16, 0, 0);
        }
    }

    @Redirect(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/world/ServerChunkDataPacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At(value = "INVOKE", target = "Lcom/github/dirtpowered/betatorelease/network/session/Session;sendPacket(Lcom/github/dirtpowered/betaprotocollib/model/Packet;)V"))
    private void sendPartialSections(final Session session, final Packet<?> outgoing, @CLocalVariable(index = 1) final ServerChunkDataPacket incoming) {
        final Column column = incoming.getColumn();
        if (!(outgoing instanceof V1_7_3MapChunkPacketData chunk) || column.hasBiomeData()) {
            session.sendPacket(outgoing);
            return;
        }
        if (chunk.getY() != 0 || chunk.getXSize() != 16 || chunk.getYSize() != 128 || chunk.getZSize() != 16) {
            throw new IllegalStateException("Unexpected Beta2Release partial chunk layout");
        }
        final Chunk[] sections = column.getChunks();
        for (int i = 0; i < Math.min(8, sections.length); i++) {
            if (sections[i] != null) {
                session.sendPacket(new V1_7_3MapChunkPacketData(chunk.getX(), i * 16, chunk.getZ(), 16, 16, 16,
                    PartialChunkSections.extract(chunk.getChunk(), i)));
            }
        }
    }

}
