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

import com.github.dirtpowered.betatorelease.data.lang.LangStorage;
import com.github.dirtpowered.betatorelease.proxy.translator.clientbound.ServerTitleTranslator;
import net.raphimc.b2rplugin.text.LegacyChatTransliterator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Titles and action bars are displayed as chat by Beta2Release. */
@Mixin(ServerTitleTranslator.class)
public abstract class MixinServerTitleTranslator {

    @Redirect(method = "translate(Lcom/github/steveice10/mc/protocol/packet/ingame/server/ServerTitlePacket;Lcom/github/dirtpowered/betatorelease/network/session/Session;)V", at = @At(value = "INVOKE", target = "Lcom/github/dirtpowered/betatorelease/data/lang/LangStorage;translate(Ljava/lang/String;Z)Ljava/lang/String;"))
    private String translateTitleAsChat(final String text, final boolean forceTranslatable) {
        final boolean previous = LegacyChatTransliterator.enterChat();
        try {
            // forceTranslatable can return a localized value after transformText,
            // so transliterate the result as well as the original component.
            return LegacyChatTransliterator.transliterateIfInChat(LangStorage.translate(text, forceTranslatable));
        } finally {
            LegacyChatTransliterator.exitChat(previous);
        }
    }

}
