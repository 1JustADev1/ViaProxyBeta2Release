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
import com.github.dirtpowered.betaprotocollib.utils.Location;
import com.github.dirtpowered.betatorelease.network.session.BetaPlayer;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.dirtpowered.betatorelease.proxy.ModernClient;
import com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerPlayerPositionRotationTranslator;
import com.github.steveice10.mc.protocol.data.game.entity.player.PositionElement;
import com.github.steveice10.mc.protocol.packet.ingame.client.player.ClientPlayerPositionRotationPacket;
import com.github.steveice10.mc.protocol.packet.ingame.server.entity.player.ServerPlayerPositionRotationPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Normalizes relative teleports and makes initial movement eligible before flushing. */
@Mixin(ServerPlayerPositionRotationTranslator.class)
public abstract class MixinServerPlayerPositionRotationTranslator {

    private static final double LEGACY_EYE_HEIGHT = 1.6200000047683716D;

    @Inject(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/entity/player/ServerPlayerPositionRotationPacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At("HEAD"), cancellable = true)
    private void normalizeRelativeTeleport(final ServerPlayerPositionRotationPacket packet, final Session session, final CallbackInfo ci) {
        final List<PositionElement> relative = packet.getRelativeElements();
        if (relative.isEmpty()) {
            return;
        }
        // The upstream translator treats all components as absolute. Resolve
        // each flagged component against the last client feet position/rotation.
        final Location previous = session.getBetaPlayer().getLocation();
        final ServerPlayerPositionRotationPacket absolute = new ServerPlayerPositionRotationPacket(
            packet.getX() + (relative.contains(PositionElement.X) ? previous.getX() : 0),
            packet.getY() + (relative.contains(PositionElement.Y) ? previous.getY() : 0),
            packet.getZ() + (relative.contains(PositionElement.Z) ? previous.getZ() : 0),
            packet.getYaw() + (relative.contains(PositionElement.YAW) ? previous.getYaw() : 0),
            packet.getPitch() + (relative.contains(PositionElement.PITCH) ? previous.getPitch() : 0),
            packet.getTeleportId());
        ((ServerPlayerPositionRotationTranslator) (Object) this).translate(absolute, session);
        ci.cancel();
    }

    @Redirect(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/entity/player/ServerPlayerPositionRotationPacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At(value = "INVOKE", target = "Lcom/github/dirtpowered/betatorelease/network/session/BetaPlayer;updateLocation(DDDFF)V"))
    private void cacheFeetPosition(final BetaPlayer player, final double x, final double eyeY, final double z, final float yaw, final float pitch) {
        // Beta's clientbound position uses eye Y, but subsequent serverbound
        // positions and modern relative teleport deltas use feet Y.
        player.updateLocation(x, eyeY - LEGACY_EYE_HEIGHT, z, yaw, pitch);
    }

    @Redirect(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/entity/player/ServerPlayerPositionRotationPacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At(value = "INVOKE", target = "Lcom/github/dirtpowered/betatorelease/proxy/ModernClient;sendModernPacket(Lcom/github/steveice10/packetlib/packet/Packet;)V"))
    private void useFeetPositionForModernAck(final ModernClient client, final com.github.steveice10.packetlib.packet.Packet packet) {
        if (packet instanceof ClientPlayerPositionRotationPacket position) {
            // Modern serverbound movement uses feet Y, not the eye Y sent to
            // the legacy client. All other settings and confirms are unchanged.
            client.sendModernPacket(new ClientPlayerPositionRotationPacket(position.isOnGround(), position.getX(),
                position.getY() - LEGACY_EYE_HEIGHT, position.getZ(), (float) position.getYaw(), (float) position.getPitch()));
        } else {
            client.sendModernPacket(packet);
        }
    }

    @Redirect(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/entity/player/ServerPlayerPositionRotationPacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At(value = "INVOKE", target = "Lcom/github/dirtpowered/betatorelease/network/session/Session;sendPacket(Lcom/github/dirtpowered/betaprotocollib/model/Packet;)V"))
    private void markLoggedInBeforePosition(final Session session, final Packet<?> packet) {
        // The client can reply on another event loop as soon as sendPacket
        // flushes. Beta2Release otherwise marks it logged in only afterwards.
        session.setLoggedIn(true);
        session.sendPacket(packet);
    }

}
