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
package net.raphimc.b2rplugin;

import com.github.dirtpowered.betatorelease.network.session.BetaPlayer;
import com.mojang.authlib.GameProfile;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.loader.InjectionClassLoader;
import net.lenni0451.lambdaevents.EventHandler;
import net.lenni0451.reflect.stream.RStream;
import net.raphimc.b2rplugin.alpha.Alpha126SessionBridge;
import net.raphimc.b2rplugin.session.EmbeddedFrontendCompression;
import net.raphimc.viaproxy.ViaProxy;
import net.raphimc.viaproxy.plugins.PluginManager;
import net.raphimc.viaproxy.plugins.ViaProxyPlugin;
import net.raphimc.viaproxy.plugins.events.Client2ProxyChannelInitializeEvent;
import net.raphimc.viaproxy.plugins.events.ConnectEvent;
import net.raphimc.viaproxy.plugins.events.ShouldVerifyOnlineModeEvent;
import net.raphimc.viaproxy.plugins.events.types.ITyped;
import net.raphimc.viaproxy.util.logging.Logger;

import java.io.File;
import java.util.List;

public class Beta2ReleasePlugin extends ViaProxyPlugin {

    public static final File ROOT_FOLDER = new File(PluginManager.PLUGINS_DIR, "Beta2Release");
    private volatile List<BetaPlayer> b2rPlayers;
    private boolean b2rOnlineMode;
    private boolean b2rStrictVersionCheck;

    @Override
    public void onEnable() {
        Beta2ReleasePlugin.ROOT_FOLDER.mkdirs();

        final InjectionClassLoader injectionClassLoader = (InjectionClassLoader) this.getClassLoader();
        injectionClassLoader.getTransformerManager().addTransformerPreprocessor(new MixinsTranslator());
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinBlockMappings");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinBlockStorage");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinPlayerPositionPacketHandler");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinPlayerLookMovePacketHandler");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinConfiguration");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinLangStorage");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinModernClient");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServer");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinMain");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServerChunkDataTranslator");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServerBlockChangeTranslator");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServerMultiBlockChangeTranslator");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServerRespawnTranslator");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServerPlayerListEntryTranslator");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServerSpawnPlayerTranslator");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServerPlayerPositionRotationTranslator");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServerChatTranslator");
        injectionClassLoader.getTransformerManager().addTransformer("net.raphimc.b2rplugin.mixins.MixinServerTitleTranslator");

        ServerLifecycle.start();
        try {
            final Class<?> mainClass = injectionClassLoader.loadClass("com.github.dirtpowered.betatorelease.Main");
            RStream.of(mainClass).methods().by("main").invoke();
            this.b2rPlayers = RStream.of(mainClass).fields().by("server").stream().fields().by("onlinePlayers").get();
            this.b2rOnlineMode = RStream.of(mainClass).fields().by("server").stream().fields().by("configuration").stream().fields().by("onlineMode").get();
            this.b2rStrictVersionCheck = RStream.of(mainClass).fields().by("server").stream().fields().by("configuration").stream().fields().by("strictVersionCheck").get();
            ViaProxy.EVENT_MANAGER.register(this);
        } catch (final Throwable e) {
            try {
                ViaProxy.EVENT_MANAGER.unregister(this);
            } catch (final Throwable cleanup) {
                e.addSuppressed(cleanup);
            }
            ServerPipelineHooker.clear();
            try {
                ServerLifecycle.shutdown();
            } catch (final Throwable cleanup) {
                e.addSuppressed(cleanup);
            } finally {
                this.b2rPlayers = null;
            }
            throw new RuntimeException("Failed to start Beta2Release", e);
        }

        if (ClientProtocolDetector.experimentalAlphaEnabled()) {
            Logger.LOGGER.warn("Experimental Alpha protocol 1-6, 13/14 support is enabled; gameplay and authentication are not verified.");
        }
    }

    @Override
    public void onDisable() {
        try {
            ViaProxy.EVENT_MANAGER.unregister(this);
        } finally {
            ServerPipelineHooker.clear();
            try {
                ServerLifecycle.shutdown();
            } finally {
                this.b2rPlayers = null;
            }
        }
    }

    @EventHandler
    private void onClient2ProxyChannelInit(final Client2ProxyChannelInitializeEvent event) {
        if (event.getType() != ITyped.Type.PRE) {
            return;
        }

        event.getChannel().pipeline().addFirst("b2r-initial-handler", new ClientProtocolDetector(
            ClientProtocolDetector.experimentalAlphaEnabled(),
            channel -> {
                Logger.LOGGER.info("Detected pre 1.7 client connection. Adding Beta2Release handlers.");
                ServerPipelineHooker.addB2R(channel);
            },
            channel -> {
                Logger.LOGGER.warn("Detected experimental Alpha-format connection; gameplay is restricted and incomplete.");
                ServerPipelineHooker.addB2R(channel);
                Alpha126SessionBridge.install(channel.pipeline(), this.b2rStrictVersionCheck, this.b2rOnlineMode);
            }
        ));
    }

    @EventHandler
    private void onConnect(final ConnectEvent event) {
        EmbeddedFrontendCompression.install(event.getProxyConnection());
    }

    @EventHandler
    private void onShouldVerifyOnlineModeEvent(final ShouldVerifyOnlineModeEvent event) {
        if (!this.b2rOnlineMode) {
            return;
        }

        final String username = event.getProxyConnection().getGameProfile().name();
        if (username == null) {
            return;
        }

        final List<BetaPlayer> players = this.b2rPlayers;
        if (players == null) {
            return;
        }
        final BetaPlayer player = players.stream().filter(p -> username.equals(p.getSession().getPlayerName())).findFirst().orElse(null);
        if (player != null && player.getUuid() != null) {
            event.getProxyConnection().setGameProfile(new GameProfile(player.getUuid(), username));
            event.setCancelled(true);
        }
    }

}
