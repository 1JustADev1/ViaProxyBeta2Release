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

import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerBlockChangeTranslator;
import com.github.steveice10.mc.protocol.packet.ingame.server.world.ServerBlockChangePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Rejects out-of-height single-block updates before Beta's byte Y wraps. */
@Mixin(ServerBlockChangeTranslator.class)
public abstract class MixinServerBlockChangeTranslator {

    @Inject(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/world/ServerBlockChangePacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At("HEAD"), cancellable = true)
    private void guardHeight(final ServerBlockChangePacket packet, final Session session, final CallbackInfo ci) {
        final int y = packet.getRecord().getPosition().getY();
        if (y < 0 || y >= 128) {
            ci.cancel();
        }
    }

}
