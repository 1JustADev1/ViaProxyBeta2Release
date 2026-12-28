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

import com.github.dirtpowered.betatorelease.network.session.BetaPlayer;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerRespawnTranslator;
import com.github.steveice10.mc.protocol.packet.ingame.server.ServerRespawnPacket;
import net.raphimc.b2rplugin.world.ClearableBlockStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Discards old-world state when the Beta client creates a new world. */
@Mixin(ServerRespawnTranslator.class)
public abstract class MixinServerRespawnTranslator {

    @Inject(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/ServerRespawnPacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At("HEAD"))
    private void clearPreviousWorld(final ServerRespawnPacket packet, final Session session, final CallbackInfo ci) {
        final int dimension = packet.getDimension() == 1 ? -1 : packet.getDimension();
        final BetaPlayer player = session.getBetaPlayer();
        if (dimension == player.getDimension()) {
            // Beta retains its world and loaded chunks on a same-dimension death.
            return;
        }
        ((ClearableBlockStorage) session.getBlockStorage()).b2rClearChunks();
        session.getEntityCache().getEntities().clear();
        player.setDiggingEntry(null);
        player.setInVehicle(false, -1);
        player.getWindowTypeMap().clear();
    }

}
