package dev.replayrollback.util;

import net.minecraft.client.input.KeyInput;
import net.minecraft.client.util.InputUtil;

/** 1.21.11 / 1.21.10 input bridge. */
final class KeyCompat {
    private KeyCompat() {
    }

    static String localized(int keyCode) {
        return InputUtil.fromKeyCode(new KeyInput(keyCode, 0, 0)).getLocalizedText().getString();
    }
}
