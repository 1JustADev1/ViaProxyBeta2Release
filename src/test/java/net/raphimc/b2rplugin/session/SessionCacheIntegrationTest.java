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
package net.raphimc.b2rplugin.session;

import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3NamedEntitySpawnPacketData;
import com.github.dirtpowered.betaprotocollib.packet.Version_B1_7.data.V1_7_3RespawnPacketData;
import com.github.dirtpowered.betatorelease.data.chunk.BlockDigEntry;
import com.github.dirtpowered.betatorelease.data.chunk.BlockStorage;
import com.github.dirtpowered.betatorelease.data.entity.EntityPlayer;
import com.github.dirtpowered.betatorelease.network.registry.SessionRegistry;
import com.github.dirtpowered.betatorelease.network.session.Session;
import com.github.steveice10.mc.auth.data.GameProfile;
import com.github.steveice10.mc.protocol.data.game.PlayerListEntry;
import com.github.steveice10.mc.protocol.data.game.PlayerListEntryAction;
import com.github.steveice10.mc.protocol.data.game.entity.metadata.EntityMetadata;
import com.github.steveice10.mc.protocol.data.game.window.WindowType;
import com.github.steveice10.mc.protocol.packet.ingame.server.ServerPlayerListEntryPacket;
import com.github.steveice10.mc.protocol.packet.ingame.server.ServerRespawnPacket;
import com.github.steveice10.mc.protocol.packet.ingame.server.entity.spawn.ServerSpawnPlayerPacket;
import io.netty.channel.embedded.EmbeddedChannel;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;
import net.raphimc.b2rplugin.world.ClearableBlockStorage;

import java.lang.reflect.Method;
import java.util.UUID;

/** Exercises transformed world and player-list lifecycle against separate sessions. */
public final class SessionCacheIntegrationTest {

    private SessionCacheIntegrationTest() {
    }

    public static void main(final String[] args) throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerRespawnTranslator");
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerPlayerListEntryTranslator");
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServerSpawnPlayerTranslator");
        final String base = "com.github.dirtpowered.betatorelease.proxy.translator.clientbound.";
        final Object list = transformed(manager, provider, base + "ServerPlayerListEntryTranslator");
        final Object spawn = transformed(manager, provider, base + "ServerSpawnPlayerTranslator");
        final Object respawn = transformed(manager, provider, base + "ServerRespawnTranslator");
        final Method listTranslate = list.getClass().getMethod("translate", ServerPlayerListEntryPacket.class, Session.class);
        final Method spawnTranslate = spawn.getClass().getMethod("translate", ServerSpawnPlayerPacket.class, Session.class);
        final Method respawnTranslate = respawn.getClass().getMethod("translate", ServerRespawnPacket.class, Session.class);
        testPlayerLists(list, spawn, listTranslate, spawnTranslate);
        testRespawns(respawn, respawnTranslate);
        System.out.println("Session player-list and world lifecycle integration tests passed");
    }

    private static void testPlayerLists(final Object list, final Object spawn, final Method listTranslate, final Method spawnTranslate) throws Exception {
        final EmbeddedChannel firstChannel = new EmbeddedChannel();
        final EmbeddedChannel secondChannel = new EmbeddedChannel();
        final SessionRegistry registry = new SessionRegistry();
        final ViaProxyBetaSession first = new ViaProxyBetaSession(null, firstChannel, registry, null);
        final ViaProxyBetaSession second = new ViaProxyBetaSession(null, secondChannel, registry, null);
        firstChannel.pipeline().addLast("b2r-user_session", first);
        secondChannel.pipeline().addLast("b2r-user_session", second);
        final UUID uuid = UUID.fromString("f6d96704-9b52-4ad9-9638-1e4eed91e695");
        listTranslate.invoke(list, entries(PlayerListEntryAction.ADD_PLAYER, uuid, "First"), first);
        listTranslate.invoke(list, entries(PlayerListEntryAction.ADD_PLAYER, uuid, "Second"), second);
        final ServerSpawnPlayerPacket player = new ServerSpawnPlayerPacket(9, uuid, 1, 2, 3, 0, 0, new EntityMetadata[0]);
        spawnTranslate.invoke(spawn, player, first);
        spawnTranslate.invoke(spawn, player, second);
        final V1_7_3NamedEntitySpawnPacketData firstSpawn = firstChannel.readOutbound();
        final V1_7_3NamedEntitySpawnPacketData secondSpawn = secondChannel.readOutbound();
        if (firstSpawn == null || !"First".equals(firstSpawn.getName())
                || secondSpawn == null || !"Second".equals(secondSpawn.getName())) {
            throw new AssertionError("Different sessions shared their player-list names");
        }
        listTranslate.invoke(list, entries(PlayerListEntryAction.REMOVE_PLAYER, uuid, null), first);
        if (!first.playerCache().getPlayers().isEmpty() || second.playerCache().getPlayers().size() != 1) {
            throw new AssertionError("A player-list removal affected another session");
        }
        listTranslate.invoke(list, entries(PlayerListEntryAction.ADD_PLAYER, uuid, "First"), first);
        firstChannel.close();
        if (!first.playerCache().getPlayers().isEmpty() || !first.getEntityCache().getEntities().isEmpty()
                || second.playerCache().getPlayers().size() != 1 || registry.getSessions().contains(first)) {
            throw new AssertionError("Disconnect did not release only the closed session's caches");
        }
        secondChannel.close();
        if (!second.playerCache().getPlayers().isEmpty() || !registry.getSessions().isEmpty()) {
            throw new AssertionError("Second session remained registered or retained its player list");
        }
        firstChannel.finishAndReleaseAll();
        secondChannel.finishAndReleaseAll();
    }

    private static void testRespawns(final Object translator, final Method translate) throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final TestSession session = new TestSession(channel);
        session.getBlockStorage().setBlockAt(1, 64, 2, 64, 0);
        session.getEntityCache().addEntity(new EntityPlayer(5));
        session.getBetaPlayer().setInVehicle(true, 5);
        session.getBetaPlayer().setDiggingEntry(new BlockDigEntry());
        session.getBetaPlayer().cacheWindowType(4, WindowType.FURNACE);
        translate.invoke(translator, new ServerRespawnPacket(0, null, null, null), session);
        if (!session.getBlockStorage().isChunkLoaded(0, 0) || session.getEntityCache().getEntities().size() != 1
                || !session.getBetaPlayer().isInVehicle() || session.storage.clears != 0) {
            throw new AssertionError("Same-dimension respawn discarded the existing Beta world");
        }
        final V1_7_3RespawnPacketData same = channel.readOutbound();
        if (same == null || same.getDimension() != 0) {
            throw new AssertionError("Same-dimension respawn was not forwarded");
        }
        translate.invoke(translator, new ServerRespawnPacket(-1, null, null, null), session);
        final V1_7_3RespawnPacketData switched = channel.readOutbound();
        if (switched == null || switched.getDimension() != -1 || session.getBetaPlayer().getDimension() != -1
                || session.storage.clears != 1 || session.getBlockStorage().isChunkLoaded(0, 0)
                || !session.getEntityCache().getEntities().isEmpty() || session.getBetaPlayer().isInVehicle()
                || session.getBetaPlayer().getDiggingEntry() != null || !session.getBetaPlayer().getWindowTypeMap().isEmpty()) {
            throw new AssertionError("Dimension switch retained old world state");
        }
        session.getBlockStorage().setBlockAt(1, 64, 2, 64, 0);
        translate.invoke(translator, new ServerRespawnPacket(1, null, null, null), session);
        if (session.storage.clears != 1 || !session.getBlockStorage().isChunkLoaded(0, 0)) {
            throw new AssertionError("End remapping must follow the dimension visible to Beta");
        }
        channel.finishAndReleaseAll();
    }

    private static ServerPlayerListEntryPacket entries(final PlayerListEntryAction action, final UUID uuid, final String name) {
        return new ServerPlayerListEntryPacket(action, new PlayerListEntry[] {new PlayerListEntry(new GameProfile(uuid, name))});
    }

    private static Object transformed(final TransformerManager manager, final BasicClassProvider provider, final String name) throws Exception {
        final byte[] bytes = manager.transform(name, provider.getClass(name));
        if (bytes == null) {
            throw new AssertionError("Translator was not transformed: " + name);
        }
        return new TranslatorLoader(provider, name, bytes).loadClass(name).getConstructor().newInstance();
    }

    private static final class TranslatorLoader extends ClassLoader {

        private final BasicClassProvider provider;
        private final String target;
        private final byte[] transformed;

        private TranslatorLoader(final BasicClassProvider provider, final String target, final byte[] transformed) {
            super(SessionCacheIntegrationTest.class.getClassLoader());
            this.provider = provider;
            this.target = target;
            this.transformed = transformed;
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            if (!name.equals(this.target) && !name.startsWith(this.target + "$")) {
                return super.loadClass(name, resolve);
            }
            synchronized (this.getClassLoadingLock(name)) {
                Class<?> result = this.findLoadedClass(name);
                if (result == null) {
                    final byte[] bytes = name.equals(this.target) ? this.transformed : this.provider.getClass(name);
                    result = this.defineClass(name, bytes, 0, bytes.length);
                }
                if (resolve) {
                    this.resolveClass(result);
                }
                return result;
            }
        }

    }

    private static final class TestSession extends Session {

        private final TestBlockStorage storage = new TestBlockStorage();

        private TestSession(final EmbeddedChannel channel) {
            super(null, channel, null, null);
        }

        @Override
        public BlockStorage getBlockStorage() {
            return this.storage;
        }

    }

    private static final class TestBlockStorage extends BlockStorage implements ClearableBlockStorage {

        private int clears;

        @Override
        public void b2rClearChunks() {
            this.clears++;
            this.removeChunk(0, 0);
        }

    }

}
