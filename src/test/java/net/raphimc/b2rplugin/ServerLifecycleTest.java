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

import com.github.dirtpowered.betatorelease.data.entity.cache.PlayerCache;
import com.github.dirtpowered.betatorelease.network.registry.SessionRegistry;
import io.netty.channel.embedded.EmbeddedChannel;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;
import net.raphimc.b2rplugin.session.ViaProxyBetaSession;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Covers the transformed lifecycle hooks and actual worker/hook cleanup. */
public final class ServerLifecycleTest {

    private ServerLifecycleTest() {
    }

    public static void main(final String[] args) throws Exception {
        transformedHooks();
        transformedStopClosesChannels();
        clearWaitsForInstallation();
        ServerLifecycle.start();
        final CountDownLatch started = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        final ScheduledExecutorService executor = ServerLifecycle.newTickExecutor(r -> new Thread(r, "LifecycleTestTick"));
        executor.scheduleAtFixedRate(started::countDown, 0, 10, TimeUnit.MILLISECONDS);
        if (!started.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Tick worker did not start");
        }
        final Thread hook = new Thread(calls::incrementAndGet, "LifecycleTestHook");
        ServerLifecycle.addShutdownHook(Runtime.getRuntime(), hook);
        ServerLifecycle.shutdown();
        ServerLifecycle.shutdown();
        if (calls.get() != 1 || !executor.isShutdown() || !executor.awaitTermination(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Tick worker or hook was not stopped exactly once");
        }
        ServerLifecycle.start();
        final ScheduledExecutorService partial = ServerLifecycle.newTickExecutor(r -> new Thread(r, "PartialLifecycleTest"));
        ServerLifecycle.shutdown(); // Startup failed before the JVM hook was registered.
        if (!partial.isShutdown() || !partial.awaitTermination(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Partial startup retained its executor");
        }
        final AtomicInteger installations = new AtomicInteger();
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            ServerPipelineHooker.prepare(c -> installations.incrementAndGet());
            ServerPipelineHooker.addB2R(channel);
            ServerPipelineHooker.clear();
            try {
                ServerPipelineHooker.addB2R(channel);
                throw new AssertionError("Stopped pipeline hook accepted another client");
            } catch (final IllegalStateException expected) {
                if (installations.get() != 1) {
                    throw new AssertionError("Pipeline handler was unexpectedly invoked");
                }
            }
        } finally {
            ServerPipelineHooker.clear();
            channel.finishAndReleaseAll();
        }
        System.out.println("Server lifecycle transformer, worker and shutdown-hook tests passed");
    }

    private static void clearWaitsForInstallation() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch cleared = new CountDownLatch(1);
        ServerPipelineHooker.prepare(c -> {
            entered.countDown();
            try {
                release.await();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        final Thread installer = new Thread(() -> ServerPipelineHooker.addB2R(channel), "LifecycleInstaller");
        final Thread clearer = new Thread(() -> {
            ServerPipelineHooker.clear();
            cleared.countDown();
        }, "LifecycleClearer");
        try {
            installer.start();
            if (!entered.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Pipeline installation did not start");
            }
            clearer.start();
            if (cleared.await(200, TimeUnit.MILLISECONDS)) {
                throw new AssertionError("Clear raced past an in-flight installation");
            }
            release.countDown();
            installer.join(5000);
            clearer.join(5000);
            if (installer.isAlive() || clearer.isAlive() || cleared.getCount() != 0) {
                throw new AssertionError("Pipeline cleanup did not finish");
            }
        } finally {
            release.countDown();
            installer.join(5000);
            clearer.join(5000);
            ServerPipelineHooker.clear();
            channel.finishAndReleaseAll();
        }
    }

    private static void transformedHooks() throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServer");
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinMain");
        final ClassNode server = transform(manager, provider, "com.github.dirtpowered.betatorelease.Server");
        final ClassNode main = transform(manager, provider, "com.github.dirtpowered.betatorelease.Main");
        assertCall(server, "<init>", "trackTickExecutor");
        assertCall(server, "stop", "stopTrackedResources");
        assertCall(main, "addShutdownHook", "trackShutdownHook");
    }

    private static void transformedStopClosesChannels() throws Exception {
        final String name = "com.github.dirtpowered.betatorelease.Server";
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServer");
        final byte[] bytes = manager.transform(name, provider.getClass(name));
        final Class<?> type = new ServerLoader().define(name, bytes);
        final Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        final Field unsafeField = unsafeType.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        final Object unsafe = unsafeField.get(null);
        final Object server = unsafeType.getMethod("allocateInstance", Class.class).invoke(unsafe, type);
        final SessionRegistry registry = new SessionRegistry();
        setField(type, server, "sessionRegistry", registry);
        setField(type, server, "playerCache", new PlayerCache());
        final CopyOnWriteArrayList<Object> players = new CopyOnWriteArrayList<>();
        players.add(new Object());
        setField(type, server, "onlinePlayers", players);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ViaProxyBetaSession session = new ViaProxyBetaSession(null, channel, registry, null);
        channel.pipeline().addLast("b2r-user_session", session);
        ServerLifecycle.start();
        final ScheduledExecutorService executor = ServerLifecycle.newTickExecutor(r -> new Thread(r, "StopTest"));
        try {
            final Method stop = type.getDeclaredMethod("stop");
            stop.setAccessible(true);
            stop.invoke(server);
            if (channel.isOpen() || !registry.getSessions().isEmpty() || !players.isEmpty()
                    || !executor.isShutdown() || !executor.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Transformed server stop did not close channels and release tracked state");
            }
        } finally {
            ServerLifecycle.shutdown();
            channel.finishAndReleaseAll();
        }
    }

    private static void setField(final Class<?> type, final Object target, final String name, final Object value) throws Exception {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static ClassNode transform(final TransformerManager manager, final BasicClassProvider provider, final String name) throws Exception {
        final byte[] transformed = manager.transform(name, provider.getClass(name));
        if (transformed == null) {
            throw new AssertionError("Missing transformation: " + name);
        }
        final ClassNode node = new ClassNode();
        new ClassReader(transformed).accept(node, 0);
        return node;
    }

    private static void assertCall(final ClassNode node, final String methodName, final String expected) {
        for (final MethodNode method : node.methods) {
            if (!method.name.equals(methodName)) {
                continue;
            }
            for (final AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.owner.equals(node.name) && call.name.contains(expected)) {
                    return;
                }
            }
        }
        throw new AssertionError("Missing " + expected + " hook in " + node.name + "." + methodName);
    }

    private static final class ServerLoader extends ClassLoader {

        private ServerLoader() {
            super(ServerLifecycleTest.class.getClassLoader());
        }

        private Class<?> define(final String name, final byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }

    }

}
