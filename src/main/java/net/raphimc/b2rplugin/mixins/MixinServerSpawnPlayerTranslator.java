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

import com.github.dirtpowered.betatorelease.Server;
import com.github.dirtpowered.betatorelease.data.entity.cache.PlayerCache;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerSpawnPlayerTranslator;
import net.lenni0451.classtransform.annotations.CLocalVariable;
import net.raphimc.b2rplugin.session.SessionPlayerCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ServerSpawnPlayerTranslator.class)
public abstract class MixinServerSpawnPlayerTranslator {

    @Redirect(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/entity/spawn/ServerSpawnPlayerPacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At(value = "INVOKE", target = "Lcom/github/dirtpowered/betatorelease/Server;getPlayerCache()Lcom/github/dirtpowered/betatorelease/data/entity/cache/PlayerCache;"))
    private PlayerCache sessionCache(final Server server, @CLocalVariable(index = 2) final Session session) {
        return SessionPlayerCache.forSession(session);
    }

}
