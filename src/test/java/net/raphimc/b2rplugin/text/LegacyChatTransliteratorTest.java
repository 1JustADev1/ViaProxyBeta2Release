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
package net.raphimc.b2rplugin.text;

import com.github.dirtpowered.betatorelease.utils.LegacyTextWrapper;

import java.util.concurrent.atomic.AtomicReference;

public final class LegacyChatTransliteratorTest {

    private LegacyChatTransliteratorTest() {
    }

    public static void main(final String[] args) throws InterruptedException {
        assertEquals("Привет, chat!", LegacyChatTransliterator.transliterateIfInChat("Привет, chat!"));
        final boolean outer = LegacyChatTransliterator.enterChat();
        try {
            assertEquals("Privet, chay! Yozh", LegacyChatTransliterator.transliterateIfInChat("Привет, чай! Ёж"));
            assertEquals("§aShchuka: schyot 42!", LegacyChatTransliterator.transliterateIfInChat("§aЩука: счёт 42!"));
            assertEquals("abvgdeyozhziyklmnoprstufkhtschshshch\"y'eyuya",
                LegacyChatTransliterator.transliterateIfInChat("абвгдеёжзийклмнопрстуфхцчшщъыьэюя"));
            assertEquals("ABVGDEYoZhZIYKLMNOPRSTUFKhTsChShShch\"Y'EYuYa",
                LegacyChatTransliterator.transliterateIfInChat("АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ"));
            assertEquals("English 123 §f", LegacyChatTransliterator.transliterateIfInChat("English 123 §f"));
            final String longMessage = LegacyChatTransliterator.transliterateIfInChat("щ".repeat(100));
            final String[] lines = LegacyTextWrapper.wrapText(longMessage);
            if (lines.length < 2 || !longMessage.equals(String.join("", lines))) {
                throw new AssertionError("Wrapped transliteration was lost or corrupted");
            }
            for (final String line : lines) {
                if (line.length() > 119 || line.indexOf('?') >= 0) {
                    throw new AssertionError("Invalid wrapped chat line: " + line);
                }
            }
            final boolean nested = LegacyChatTransliterator.enterChat();
            LegacyChatTransliterator.exitChat(nested);
            assertEquals("ch", LegacyChatTransliterator.transliterateIfInChat("ч"));

            final AtomicReference<String> otherThread = new AtomicReference<>();
            final Thread thread = new Thread(() -> otherThread.set(LegacyChatTransliterator.transliterateIfInChat("ч")));
            thread.start();
            thread.join();
            assertEquals("ч", otherThread.get());
        } finally {
            LegacyChatTransliterator.exitChat(outer);
        }
        assertEquals("ч", LegacyChatTransliterator.transliterateIfInChat("ч"));
        System.out.println("LegacyChatTransliterator tests passed");
    }

    private static void assertEquals(final String expected, final String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected <" + expected + ">, got <" + actual + ">");
        }
    }

}
