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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;

/** Tracks upstream resources that otherwise live until JVM shutdown. */
public final class ServerLifecycle {

    private static final List<ScheduledExecutorService> TICK_EXECUTORS = new ArrayList<>();
    private static final List<Thread> SHUTDOWN_HOOKS = new ArrayList<>();
    private static boolean running;

    private ServerLifecycle() {
    }

    public static synchronized void start() {
        if (running || !TICK_EXECUTORS.isEmpty() || !SHUTDOWN_HOOKS.isEmpty()) {
            throw new IllegalStateException("Server lifecycle is already active");
        }
        running = true;
    }

    public static synchronized ScheduledExecutorService newTickExecutor(final ThreadFactory factory) {
        requireRunning();
        final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(factory);
        TICK_EXECUTORS.add(executor);
        return executor;
    }

    public static synchronized void addShutdownHook(final Runtime runtime, final Thread hook) {
        requireRunning();
        runtime.addShutdownHook(hook);
        SHUTDOWN_HOOKS.add(hook);
    }

    private static void requireRunning() {
        if (!running) {
            throw new IllegalStateException("Server lifecycle is not active");
        }
    }

    /** Stops tracked workers, including when upstream initialization failed before hook registration. */
    public static synchronized void stopTickExecutors() {
        for (final ScheduledExecutorService executor : TICK_EXECUTORS) {
            executor.shutdownNow();
        }
        TICK_EXECUTORS.clear();
    }

    /** Detach and execute upstream hooks once; during JVM shutdown the JVM runs them instead. */
    public static synchronized void shutdown() {
        running = false;
        final List<Thread> hooks = new ArrayList<>(SHUTDOWN_HOOKS);
        SHUTDOWN_HOOKS.clear();
        try {
            for (final Thread hook : hooks) {
                final boolean removed;
                try {
                    removed = Runtime.getRuntime().removeShutdownHook(hook);
                } catch (final IllegalStateException ignored) {
                    // Shutdown has already begun: the JVM owns the registered hook.
                    continue;
                }
                if (removed) {
                    hook.run();
                }
            }
        } finally {
            stopTickExecutors();
        }
    }

}
