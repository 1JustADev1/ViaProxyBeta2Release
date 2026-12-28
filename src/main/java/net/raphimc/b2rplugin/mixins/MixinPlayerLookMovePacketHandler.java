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

import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3PlayerLookMovePacketData;
import com.github.dirtpowered.betatorelease.network.session.BetaPlayer;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.dirtpowered.betatorelease.proxy.translator.serverbound.PlayerLookMovePacketHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Records valid movement at Y zero or below, but not vehicle sentinel coordinates. */
@Mixin(PlayerLookMovePacketHandler.class)
public abstract class MixinPlayerLookMovePacketHandler {

    @Inject(method = "handlePacket(Lcom/github/dirtpowered/betatorelease/network/session/Session;Lcom/github/dirtpowered/betaprotocollib/packet/Version_B1_7/data/V1_7_3PlayerLookMovePacketData;)V", at = @At("HEAD"))
    private void cacheNonPositiveMovement(final Session session, final V1_7_3PlayerLookMovePacketData packet, final CallbackInfo ci) {
        if (!session.isLoggedIn() || !(packet.getY() <= 0)
                || packet.getY() == -999 && packet.getStance() == -999) {
            return;
        }
        final BetaPlayer player = session.getBetaPlayer();
        player.updateLocation(packet.getX(), packet.getY(), packet.getZ(), packet.getYaw(), packet.getPitch());
        player.setOnGround(packet.isOnGround());
    }

}
