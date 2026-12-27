package dev.replayrollback.input;

import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.record.RecordingManager;
import dev.replayrollback.rollback.RollbackManager;
import dev.replayrollback.ui.ClipPlayerScreen;
import dev.replayrollback.ui.ReplayRollbackScreen;
import dev.replayrollback.util.Lang;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/**
 * Polls the configured hotkeys (rising edge only, never while a Screen is open). Supports GLFW
 * keyboard codes (1..400) and mouse buttons encoded as 500 + GLFW button index. Viewer/editor
 * actions (indices 9..14) are dispatched inside {@link ClipPlayerScreen} so they never steal keys
 * like Space from normal gameplay.
 */
public final class HotkeyManager {
    public static final int ACT_MENU = 0;
    public static final int ACT_RECORD = 1;
    public static final int ACT_REPLAY_TOGGLE = 2;
    public static final int ACT_REPLAY_SAVE = 3;
    public static final int ACT_REPLAY_PAUSE = 4;
    public static final int ACT_REPLAY_MARK = 5;
    public static final int ACT_SNAPSHOT = 6;
    public static final int ACT_ROLLBACK = 7;
    public static final int ACT_PHOTO = 8;
    public static final int ACT_VIEWER_PLAY = 9;
    public static final int ACT_VIEWER_PREV_FRAME = 10;
    public static final int ACT_VIEWER_NEXT_FRAME = 11;
    public static final int ACT_VIEWER_SEEK_BACK = 12;
    public static final int ACT_VIEWER_SEEK_FORWARD = 13;
    public static final int ACT_VIEWER_SPEED = 14;
    public static final int VIEWER_FIRST = ACT_VIEWER_PLAY;
    public static final int ACTION_COUNT = 15;
    public static final int MOUSE_CODE_BASE = 500;

    /** Setting ids under "key." (also used in lang keys rr.opt.key.<id> / rr.tip.key.<id>). */
    public static final String[] ACTION_IDS = {
            "menu", "record", "replayToggle", "replaySave", "replayPause", "replayMark", "snapshot", "rollback", "photo",
            "viewerPlay", "viewerPrevFrame", "viewerNextFrame", "viewerSeekBack", "viewerSeekForward", "viewerSpeed"
    };

    private static final boolean[] DOWN = new boolean[ACTION_COUNT];

    private HotkeyManager() {
    }

    public static String actionId(int action) {
        return action >= 0 && action < ACTION_COUNT ? ACTION_IDS[action] : "menu";
    }

    public static int[] actionKeys(ModConfig cfg) {
        return new int[]{
                cfg.keyMenu, cfg.keyRecord, cfg.keyReplayToggle, cfg.keyReplaySave, cfg.keyReplayPause,
                cfg.keyReplayMark, cfg.keySnapshot, cfg.keyRollback, cfg.keyPhoto,
                cfg.keyViewerPlay, cfg.keyViewerPrevFrame, cfg.keyViewerNextFrame,
                cfg.keyViewerSeekBack, cfg.keyViewerSeekForward, cfg.keyViewerSpeed
        };
    }

    public static int keyFor(ModConfig cfg, int action) {
        int[] k = actionKeys(cfg);
        return action >= 0 && action < ACTION_COUNT ? k[action] : 0;
    }

    public static void setKey(ModConfig cfg, int action, int code) {
        switch (action) {
            case ACT_MENU -> cfg.keyMenu = code;
            case ACT_RECORD -> cfg.keyRecord = code;
            case ACT_REPLAY_TOGGLE -> cfg.keyReplayToggle = code;
            case ACT_REPLAY_SAVE -> cfg.keyReplaySave = code;
            case ACT_REPLAY_PAUSE -> cfg.keyReplayPause = code;
            case ACT_REPLAY_MARK -> cfg.keyReplayMark = code;
            case ACT_SNAPSHOT -> cfg.keySnapshot = code;
            case ACT_ROLLBACK -> cfg.keyRollback = code;
            case ACT_PHOTO -> cfg.keyPhoto = code;
            case ACT_VIEWER_PLAY -> cfg.keyViewerPlay = code;
            case ACT_VIEWER_PREV_FRAME -> cfg.keyViewerPrevFrame = code;
            case ACT_VIEWER_NEXT_FRAME -> cfg.keyViewerNextFrame = code;
            case ACT_VIEWER_SEEK_BACK -> cfg.keyViewerSeekBack = code;
            case ACT_VIEWER_SEEK_FORWARD -> cfg.keyViewerSeekForward = code;
            case ACT_VIEWER_SPEED -> cfg.keyViewerSpeed = code;
            default -> {
            }
        }
    }

    public static void resetKey(ModConfig cfg, int action) {
        ModConfig defaults = new ModConfig();
        setKey(cfg, action, keyFor(defaults, action));
    }

    public static void resetAllKeys(ModConfig cfg) {
        ModConfig defaults = new ModConfig();
        for (int i = 0; i < ACTION_COUNT; i++) setKey(cfg, i, keyFor(defaults, i));
    }

    /** Returns the first other action that uses the same non-zero key, or -1. */
    public static int conflict(ModConfig cfg, int action, int code) {
        if (code == 0) return -1;
        int[] keys = actionKeys(cfg);
        for (int i = 0; i < keys.length; i++) {
            if (i != action && keys[i] == code) return i;
        }
        return -1;
    }

    public static int conflictCount(ModConfig cfg) {
        int[] keys = actionKeys(cfg);
        int count = 0;
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != 0 && conflict(cfg, i, keys[i]) >= 0) count++;
        }
        return count;
    }

    public static String conflictText(ModConfig cfg, int action, int code) {
        int other = conflict(cfg, action, code);
        if (other < 0) return "";
        return Lang.tr("rr.ui.key_conflict", Lang.tr("rr.opt.key." + ACTION_IDS[other]));
    }

    private static boolean isDown(MinecraftClient client, int code) {
        if (code <= 0) return false;
        try {
            if (code >= MOUSE_CODE_BASE) {
                return GLFW.glfwGetMouseButton(client.getWindow().getHandle(), code - MOUSE_CODE_BASE) == GLFW.GLFW_PRESS;
            }
            return InputUtil.isKeyPressed(client.getWindow(), code);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void onTick(MinecraftClient client) {
        if (client == null || client.getWindow() == null) return;
        ModConfig cfg = ConfigManager.get();
        int[] keys = actionKeys(cfg);
        boolean screenOpen = client.currentScreen != null;
        for (int i = 0; i < VIEWER_FIRST; i++) {
            int code = keys[i];
            // Unbound menu key still leaves an emergency way to open the menu.
            if (i == ACT_MENU && code == 0) code = GLFW.GLFW_KEY_RIGHT_SHIFT;
            boolean down = isDown(client, code);
            boolean rising = down && !DOWN[i];
            DOWN[i] = down;
            if (!rising || screenOpen) continue;
            trigger(client, i);
        }
        // Viewer keys are handled inside ClipPlayerScreen; keep their edge state clean here.
        for (int i = VIEWER_FIRST; i < ACTION_COUNT; i++) DOWN[i] = false;
    }

    /** Called by {@link ClipPlayerScreen}: maps a pressed key/mouse code to viewer actions using config. */
    public static boolean dispatchViewerKey(ClipPlayerScreen screen, int code) {
        if (screen == null || code <= 0) return false;
        ModConfig cfg = ConfigManager.get();
        int[] keys = actionKeys(cfg);
        for (int i = VIEWER_FIRST; i < ACTION_COUNT; i++) {
            if (keys[i] == code) {
                screen.performViewerAction(i - VIEWER_FIRST);
                return true;
            }
        }
        return false;
    }

    public static void resetState() {
        for (int i = 0; i < ACTION_COUNT; i++) DOWN[i] = false;
    }

    private static void trigger(MinecraftClient client, int action) {
        switch (action) {
            case ACT_MENU -> {
                if (client.currentScreen == null) {
                    client.setScreen(new ReplayRollbackScreen(null));
                }
            }
            case ACT_RECORD -> RecordingManager.get().startVideo(client);
            case ACT_REPLAY_TOGGLE -> RecordingManager.get().toggleReplay(true);
            case ACT_REPLAY_SAVE -> RecordingManager.get().saveReplayNow(client);
            case ACT_REPLAY_PAUSE -> RecordingManager.get().toggleReplayPause();
            case ACT_REPLAY_MARK -> RecordingManager.get().addMarker();
            case ACT_SNAPSHOT -> RollbackManager.get().addSnapshot(client, true);
            case ACT_ROLLBACK -> RollbackManager.get().rollbackLatest(client);
            case ACT_PHOTO -> RecordingManager.get().requestPhoto(client);
            default -> {
            }
        }
    }
}
