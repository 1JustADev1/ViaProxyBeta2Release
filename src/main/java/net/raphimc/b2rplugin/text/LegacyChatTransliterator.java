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

/** Transliterates Russian chat before Beta2Release removes unsupported characters. */
public final class LegacyChatTransliterator {

    private static final String RUSSIAN_LOWER = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя";
    private static final String RUSSIAN_UPPER = "АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ";
    private static final String[] LATIN_LOWER = {
        "a", "b", "v", "g", "d", "e", "yo", "zh", "z", "i", "y", "k", "l", "m", "n", "o", "p", "r", "s", "t", "u", "f", "kh", "ts", "ch", "sh", "shch", "\"", "y", "'", "e", "yu", "ya"
    };
    private static final String[] LATIN_UPPER = {
        "A", "B", "V", "G", "D", "E", "Yo", "Zh", "Z", "I", "Y", "K", "L", "M", "N", "O", "P", "R", "S", "T", "U", "F", "Kh", "Ts", "Ch", "Sh", "Shch", "\"", "Y", "'", "E", "Yu", "Ya"
    };
    private static final ThreadLocal<Boolean> CHAT_CONTEXT = new ThreadLocal<>();

    private LegacyChatTransliterator() {
    }

    public static boolean enterChat() {
        final boolean previous = Boolean.TRUE.equals(CHAT_CONTEXT.get());
        CHAT_CONTEXT.set(true);
        return previous;
    }

    public static void exitChat(final boolean previous) {
        if (previous) {
            CHAT_CONTEXT.set(true);
        } else {
            CHAT_CONTEXT.remove();
        }
    }

    public static String transliterateIfInChat(final String text) {
        if (!Boolean.TRUE.equals(CHAT_CONTEXT.get())) {
            return text;
        }
        final StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            final char character = text.charAt(i);
            final int lowerIndex = RUSSIAN_LOWER.indexOf(character);
            final int upperIndex = RUSSIAN_UPPER.indexOf(character);
            if (lowerIndex >= 0) {
                result.append(LATIN_LOWER[lowerIndex]);
            } else if (upperIndex >= 0) {
                result.append(LATIN_UPPER[upperIndex]);
            } else {
                result.append(character);
            }
        }
        return result.toString();
    }

}
