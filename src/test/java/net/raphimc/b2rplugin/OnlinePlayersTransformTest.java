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

import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import net.lenni0451.classtransform.utils.FailStrategy;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

/** Exercises the actual transformed online-player initialization and concurrent updates. */
public final class OnlinePlayersTransformTest {

    private OnlinePlayersTransformTest() {
    }

    public static void main(final String[] args) throws Exception {
        final String name = "com.github.dirtpowered.betatorelease.Server";
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinServer");
        final byte[] transformed = manager.transform(name, provider.getClass(name));
        if (transformed == null) {
            throw new AssertionError("Server was not transformed");
        }
        final ClassNode node = new ClassNode();
        new ClassReader(transformed).accept(node, 0);
        final FieldNode field = node.fields.stream().filter(f -> f.name.equals("onlinePlayers")).findFirst().orElseThrow();
        if ((field.access & Opcodes.ACC_FINAL) != 0) {
            throw new AssertionError("Injected initializer cannot replace the final online list");
        }
        final MethodNode bind = node.methods.stream().filter(m -> m.name.equals("bind")).findFirst().orElseThrow();
        boolean replacedBeforePublication = false;
        boolean published = false;
        for (final AbstractInsnNode instruction : bind.instructions) {
            if (instruction instanceof FieldInsnNode access && access.getOpcode() == Opcodes.PUTFIELD
                    && access.name.equals("onlinePlayers") && !published) {
                replacedBeforePublication = true;
            }
            if (instruction instanceof MethodInsnNode call && call.name.equals("prepare")
                    && call.owner.equals("net/raphimc/b2rplugin/ServerPipelineHooker")) {
                published = true;
                break;
            }
        }
        if (!published || !replacedBeforePublication) {
            throw new AssertionError("Online list must be replaced before the server is published");
        }
        final Class<?> type = new ServerLoader().define(name, transformed);
        final Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        final Field unsafeField = unsafeType.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        final Object unsafe = unsafeField.get(null);
        final Object instance = unsafeType.getMethod("allocateInstance", Class.class).invoke(unsafe, type);
        final Field listField = type.getDeclaredField("onlinePlayers");
        listField.setAccessible(true);
        listField.set(instance, new ArrayList<>());
        final Method initializer = type.getDeclaredMethod("bind", String.class, int.class);
        initializer.setAccessible(true);
        initializer.invoke(instance, "127.0.0.1", 0);
        final Object value = listField.get(instance);
        if (!(value instanceof CopyOnWriteArrayList<?>)) {
            throw new AssertionError("Online-player list is not copy-on-write");
        }
        @SuppressWarnings("unchecked")
        final List<Object> players = (List<Object>) value;
        final List<Throwable> errors = new CopyOnWriteArrayList<>();
        final int threads = 8;
        final int iterations = 5000;
        final CountDownLatch start = new CountDownLatch(1);
        final Thread[] workers = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            workers[i] = new Thread(() -> {
                try {
                    start.await();
                    for (int j = 0; j < iterations; j++) {
                        final Object player = new Object();
                        players.add(player);
                        players.stream().count();
                        if (!players.remove(player)) {
                            throw new AssertionError("A concurrent player removal was lost");
                        }
                    }
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            });
            workers[i].setUncaughtExceptionHandler((thread, error) -> errors.add(error));
            workers[i].start();
        }
        start.countDown();
        for (final Thread worker : workers) {
            worker.join();
        }
        if (!players.isEmpty() || !errors.isEmpty()) {
            throw new AssertionError("Concurrent online-player mutations failed: " + errors);
        }
        System.out.println("Transformed concurrent online-player list test passed (40,000 updates)");
    }

    private static final class ServerLoader extends ClassLoader {

        private ServerLoader() {
            super(OnlinePlayersTransformTest.class.getClassLoader());
        }

        private Class<?> define(final String name, final byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }

    }

}
