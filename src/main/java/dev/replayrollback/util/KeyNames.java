package dev.replayrollback.util;

import net.minecraft.client.util.InputUtil;

/** Resolves a readable GLFW key name (key code based, no version specific input records here). */
final class KeyNames {
    private KeyNames() {
    }

    static String name(int keyCode) {
        // Reverse lookup on GLFW key constants (works on every MC version).
        String named = switch (keyCode) {
            case 256 -> "Esc";
            case 258 -> "Tab";
            case 259 -> "Backspace";
            case 257, 335 -> "Enter";
            case 260 -> "Insert";
            case 261 -> "Delete";
            case 262 -> "→";
            case 263 -> "←";
            case 264 -> "↓";
            case 265 -> "↑";
            case 266 -> "Page Up";
            case 267 -> "Page Down";
            case 268 -> "Home";
            case 269 -> "End";
            case 280 -> "Caps Lock";
            case 281 -> "Scroll Lock";
            case 282 -> "Num Lock";
            case 283 -> "Print Screen";
            case 284 -> "Pause";
            case 32 -> "Space";
            case 340 -> "Left Shift";
            case 341 -> "Left Ctrl";
            case 342 -> "Left Alt";
            case 343 -> "Left Super";
            case 344 -> "Right Shift";
            case 345 -> "Right Ctrl";
            case 346 -> "Right Alt";
            case 347 -> "Right Super";
            case 39 -> "'";
            case 44 -> ",";
            case 45 -> "-";
            case 46 -> ".";
            case 47 -> "/";
            case 59 -> ";";
            case 61 -> "=";
            case 91 -> "[";
            case 92 -> "\\";
            case 93 -> "]";
            case 96 -> "`";
            default -> null;
        };
        if (named != null) return named;
        if (keyCode >= 290 && keyCode <= 314) {
            return "F" + (keyCode - 290 + 1);
        }
        if (keyCode >= 65 && keyCode <= 90) {
            return String.valueOf((char) ('A' + keyCode - 65));
        }
        if (keyCode >= 48 && keyCode <= 57) {
            return String.valueOf((char) ('0' + keyCode - 48));
        }
        if (keyCode >= 320 && keyCode <= 329) {
            return "Num " + (keyCode - 320);
        }
        try {
            String localized = KeyCompat.localized(keyCode);
            if (localized != null && !localized.isBlank()) return localized;
        } catch (Throwable ignored) {
        }
        return "Key " + keyCode;
    }
}
