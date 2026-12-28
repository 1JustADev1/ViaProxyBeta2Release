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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.Collectors;

/** Exercises configuration creation and reload in an isolated working directory. */
public final class ConfigurationMixinIntegrationTest {

    private static final String TARGET = "com.github.dirtpowered.betatorelease.configuration.Configuration";

    private ConfigurationMixinIntegrationTest() {
    }

    public static void main(final String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("child")) {
            checkConfiguration();
            return;
        }
        final Path directory = Files.createTempDirectory("b2r-config-test-");
        try {
            final String classpath = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .map(entry -> Path.of(entry).toAbsolutePath().toString())
                .collect(Collectors.joining(File.pathSeparator));
            final Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-ea", "-cp", classpath, ConfigurationMixinIntegrationTest.class.getName(), "child")
                .directory(directory.toFile()).inheritIO().start();
            if (process.waitFor() != 0) {
                throw new AssertionError("Isolated configuration test failed");
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
        System.out.println("Configuration mixin integration tests passed");
    }

    private static void checkConfiguration() throws Exception {
        final BasicClassProvider provider = new BasicClassProvider();
        final TransformerManager manager = new TransformerManager(provider);
        manager.setFailStrategy(FailStrategy.THROW);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        manager.addTransformer("net.raphimc.b2rplugin.mixins.MixinConfiguration");
        final byte[] bytes = manager.transform(TARGET, provider.getClass(TARGET));
        if (bytes == null) {
            throw new AssertionError("Configuration was not transformed");
        }
        final Class<?> configClass = new ConfigurationLoader().define(bytes);
        final Path configFile = Path.of("plugins", "Beta2Release", "config.toml");
        Files.createDirectories(configFile.getParent());
        final Object initial = configClass.getConstructor().newInstance();
        assertDefaults(configClass, initial);
        if (!Files.isRegularFile(configFile) || Files.exists(Path.of("config.toml"))) {
            throw new AssertionError("Configuration was not created under the plugin directory");
        }
        final String contents = Files.readString(configFile, StandardCharsets.UTF_8);
        for (final String key : new String[] {"bind-address", "bind-port", "remote-address", "remote-port", "haproxy-support"}) {
            if (contents.contains(key)) {
                throw new AssertionError("Unsupported option persisted: " + key);
            }
        }
        if (!contents.contains("world-seed")) {
            throw new AssertionError("Supported options were not saved");
        }
        final String updated = contents.replaceFirst("(?m)^strict-version-check\\s*=\\s*false\\s*$", "strict-version-check = true");
        if (updated.equals(contents)) {
            throw new AssertionError("Default strict-version-check option was not saved");
        }
        Files.writeString(configFile, updated + "\nbind-address = \"wrong\"\nbind-port = 1\nremote-address = \"wrong\"\nremote-port = 2\nhaproxy-support = true\n", StandardCharsets.UTF_8);
        final Object reloaded = configClass.getConstructor().newInstance();
        assertDefaults(configClass, reloaded);
        if (!configClass.getMethod("isStrictVersionCheck").invoke(reloaded).equals(true)) {
            throw new AssertionError("Supported option was not reloaded");
        }
    }

    private static void assertDefaults(final Class<?> type, final Object config) throws Exception {
        if (!type.getMethod("getBindAddress").invoke(config).equals("127.0.0.1")
                || !type.getMethod("getBindPort").invoke(config).equals(25565)
                || !type.getMethod("getRemoteAddress").invoke(config).equals("127.0.0.1")
                || !type.getMethod("getRemotePort").invoke(config).equals(25565)
                || !type.getMethod("isHaproxySupport").invoke(config).equals(false)) {
            throw new AssertionError("Unsupported options were not overridden");
        }
    }

    private static final class ConfigurationLoader extends ClassLoader {

        private ConfigurationLoader() {
            super(ConfigurationMixinIntegrationTest.class.getClassLoader());
        }

        private Class<?> define(final byte[] bytes) {
            return defineClass(TARGET, bytes, 0, bytes.length);
        }

    }

}
