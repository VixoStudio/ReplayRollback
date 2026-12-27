package dev.replayrollback.input;

import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Mirrors all mod hotkeys as vanilla Minecraft key bindings so they can be changed in
 * Options → Controls → Key Binds as well as in the mod's own Keys tab. Keyboard keys sync both
 * ways; mouse bindings (500..507) stay available through the mod tab and show as unbound in
 * vanilla controls. If the menu key is unbound, Right Shift opens the menu (HotkeyManager).
 */
public final class VanillaKeyBindings {
    private static final Logger LOGGER = LoggerFactory.getLogger("replayrollback");
    private static final KeyBinding[] BINDINGS = new KeyBinding[HotkeyManager.ACTION_COUNT];
    private static final int[] LAST_CONFIG = new int[HotkeyManager.ACTION_COUNT];
    private static final int[] LAST_BINDING = new int[HotkeyManager.ACTION_COUNT];
    private static boolean initialized;
    private static boolean firstTickDone;
    private static boolean failed;

    private VanillaKeyBindings() {
    }

    /** Registers vanilla key bindings; must run during client init before GameOptions are loaded. */
    public static void registerAll() {
        if (initialized || failed) return;
        initialized = true;
        try {
            KeyBinding.Category category = KeyBinding.Category.create(Identifier.of("replayrollback", "keys"));
            ModConfig defaults = new ModConfig();
            for (int i = 0; i < HotkeyManager.ACTION_COUNT; i++) {
                int def = HotkeyManager.keyFor(defaults, i);
                if (def <= 0 || def >= HotkeyManager.MOUSE_CODE_BASE) def = 0;
                String key = "rr.opt.key." + HotkeyManager.ACTION_IDS[i];
                KeyBinding binding = new KeyBinding(key, InputUtil.Type.KEYSYM, def, category);
                BINDINGS[i] = KeyBindingHelper.registerKeyBinding(binding);
            }
            pushFromConfig();
        } catch (Throwable t) {
            failed = true;
            initialized = false;
            LOGGER.warn("[ReplayRollback] Vanilla key binding registration unavailable: {}", t.toString());
        }
    }

    private static int bindingRep(int code) {
        return code > 0 && code < HotkeyManager.MOUSE_CODE_BASE ? code : 0;
    }

    private static void setBinding(int i, int configCode) {
        KeyBinding kb = BINDINGS[i];
        if (kb == null) return;
        try {
            if (configCode > 0 && configCode < HotkeyManager.MOUSE_CODE_BASE) {
                kb.setBoundKey(InputUtil.Type.KEYSYM.createFromCode(configCode));
            } else {
                kb.setBoundKey(InputUtil.UNKNOWN_KEY);
            }
            LAST_BINDING[i] = bindingRep(configCode);
        } catch (Throwable t) {
            LAST_BINDING[i] = 0;
        }
    }

    /** Pushes current mod config keys into the vanilla key binding list. */
    public static void pushFromConfig() {
        if (!initialized) return;
        ModConfig cfg = ConfigManager.get();
        for (int i = 0; i < HotkeyManager.ACTION_COUNT; i++) {
            int code = HotkeyManager.keyFor(cfg, i);
            setBinding(i, code);
            LAST_CONFIG[i] = code;
        }
    }

    private static int toConfigCode(InputUtil.Key key) {
        if (key == null || key.equals(InputUtil.UNKNOWN_KEY)) return 0;
        try {
            int code = key.getCode();
            InputUtil.Type type = key.getCategory();
            if (type == InputUtil.Type.MOUSE) {
                return code >= 0 && code <= 7 ? HotkeyManager.MOUSE_CODE_BASE + code : 0;
            }
            if (type == InputUtil.Type.KEYSYM && code > 0 && code < HotkeyManager.MOUSE_CODE_BASE) return code;
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** Called every client tick: syncs vanilla Controls changes back into the mod config. */
    public static void onClientTick() {
        if (!initialized || failed) return;
        if (!firstTickDone) {
            // GameOptions.load() runs after registration and may hold older options.txt values:
            // on the first tick the mod config is authoritative, afterwards edits sync both ways.
            firstTickDone = true;
            pushFromConfig();
            return;
        }
        ModConfig cfg = ConfigManager.get();
        boolean changed = false;
        for (int i = 0; i < HotkeyManager.ACTION_COUNT; i++) {
            int cfgCode = HotkeyManager.keyFor(cfg, i);
            if (cfgCode != LAST_CONFIG[i]) {
                // Changed in the mod menu (or reset): push into the vanilla binding list.
                setBinding(i, cfgCode);
                LAST_CONFIG[i] = cfgCode;
                continue;
            }
            KeyBinding kb = BINDINGS[i];
            if (kb == null) continue;
            int live;
            try {
                live = toConfigCode(KeyBindingHelper.getBoundKeyOf(kb));
            } catch (Throwable t) {
                continue;
            }
            if (live != LAST_BINDING[i]) {
                // Changed in vanilla Options -> Controls.
                HotkeyManager.setKey(cfg, i, live);
                LAST_CONFIG[i] = live;
                LAST_BINDING[i] = live;
                changed = true;
            }
        }
        if (changed) ConfigManager.save();
    }
}
