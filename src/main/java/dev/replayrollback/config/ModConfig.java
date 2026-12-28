package dev.replayrollback.config;

import java.util.Arrays;
import java.util.List;

/**
 * Persistent mod configuration. Serialized to config/replayrollback.json.
 */
public final class ModConfig {
    public static final String[] ENGINES = {"auto", "ffmpeg", "builtin"};
    public static final String[] FORMATS = {"mp4", "mov", "mkv"};
    public static final String[] CODECS = {"libx264", "h264_nvenc", "libx265", "h264_qsv", "h264_amf"};
    public static final String[] H264_ENCODERS = {"libx264", "h264_nvenc", "h264_qsv", "h264_amf"};
    public static final String[] PRESETS = {"ultrafast", "superfast", "veryfast", "faster", "fast", "medium"};
    public static final String[] RATE_MODES = {"crf", "bitrate"};
    public static final int[] FPS_OPTIONS = {15, 24, 30, 60};
    public static final int[] HEIGHTS = {480, 540, 720, 1080, 1440, 0};
    public static final String[] ASPECTS = {"full", "vertical", "square"};
    public static final String[] AUDIO_MODES = {"off", "mic", "system", "custom"};
    public static final String[] LANG_MODES = {"auto", "ru", "en"};
    public static final String[] ACCENTS = {"cyan", "violet", "lime", "amber", "rose", "ice"};
    public static final String[] ROLLBACK_MODES = {"full", "view"};
    public static final String[] ROLLBACK_TARGETS = {"ticks", "snapshot"};
    public static final int[] ROLLBACK_SMOOTH_OPTIONS = {0, 2, 4, 6, 10};
    public static final int SCHEMA_VERSION = 4;

    public int schema = SCHEMA_VERSION;

    // ---- Interface ----
    public String langMode = "auto";      // auto | ru | en
    public String accent = "cyan";        // cyan | violet | lime | amber | rose | ice
    public boolean clickSound = true;
    public boolean showTips = true;
    public int guiTab = 0;

    // ---- Recording (continuous clip) ----
    public String engine = "auto";        // auto | ffmpeg | builtin
    public String ffmpegPath = "";
    public String ffmpegExtra = "";
    public boolean ffmpegAutoInstall = true; // download a portable ffmpeg build when none is found
    public String format = "mp4";         // mp4 | mov | mkv
    public String codec = "libx264";      // libx264 | h264_nvenc | libx265
    public String preset = "veryfast";
    public String rateMode = "crf";       // crf | bitrate
    public int crf = 20;                  // 12..38
    public int bitrateMbps = 12;          // 2..60
    public int recFps = 30;
    public int captureHeight = 720;       // 0 = original
    public String aspect = "full";        // full | vertical | square
    public String audioMode = "system";   // off | system (whole PC, default) | mic | custom
    public String audioOutputDevice = ""; // loopback playback device name; empty = system default
    public String audioDevice = "";       // ffmpeg DirectShow input device (mic / custom)
    public int audioBitrateKbps = 160;
    public String clipsDir = "clips";
    public String clipPrefix = "";
    public boolean autoRecordOnJoin = false;
    public int maxRecMinutes = 0;         // 0 = unlimited
    public int jpegQuality = 85;          // 50..95, built-in MOV & thumbnails

    // ---- Instant replay (ring buffer of last N seconds) ----
    public boolean replayEnabled = false;
    public int replaySeconds = 30;
    public int replaySaveSeconds = 15;
    public int replayFps = 30;
    public int replayMaxMemoryMb = 192;
    public int ringQuality = 80;
    public boolean replayAutoOnJoin = false;

    // ---- Rollback (state snapshots) ----
    public boolean snapshotsEnabled = true;
    public int snapshotIntervalSec = 5;
    public int snapshotHistory = 20;
    public String rollbackMode = "full";  // full | view
    public String rollbackTarget = "ticks"; // ticks (F6 jumps N ticks back) | snapshot (latest anchor)
    public int rollbackBackTicks = 40;    // 1..200 ticks (20 ticks = 1 second)
    public boolean rollbackPingComp = true; // add latency/50ms ticks to the target
    public int rollbackSmoothTicks = 0;   // 0 = instant; 2/4/6/10 = one packet per tick
    public int rollbackHistoryTicks = 400; // tick ring capacity 20..1200 (400 = 20 s)

    // ---- Hotkeys (GLFW key codes, 0 = unbound) ----
    public int keyMenu = 76;              // L
    public int keyRecord = 82;            // R
    public int keyReplayToggle = 298;     // F9
    public int keyReplaySave = 299;       // F10
    public int keyReplayPause = 296;      // F7
    public int keyReplayMark = 297;       // F8
    public int keySnapshot = 75;          // K
    public int keyRollback = 295;         // F6
    public int keyPhoto = 293;            // F4
    // Viewer/editor keys (handled inside the in-game clip viewer; never trigger in normal gameplay).
    public int keyViewerPlay = 32;        // Space
    public int keyViewerPrevFrame = 263;  // Left
    public int keyViewerNextFrame = 262;  // Right
    public int keyViewerSeekBack = 44;    // Comma
    public int keyViewerSeekForward = 46; // Period
    public int keyViewerSpeed = 86;       // V

    /** Old schema 3 tab order (HUD was index 3, Sound index 8) -> current 8-tab order. */
    private static final int[] LEGACY_TAB_MAP = {0, 1, 2, 0, 3, 4, 5, 6, 7};

    /**
     * Schema migrations. 1/2 -> 3 enables whole-PC sound; 3 -> 4 drops the HUD tab and remaps
     * {@code guiTab} to the current 8-tab order. Everything else (paths, keys, replay, rollback) is kept.
     *
     * @return true when the config was migrated and should be saved
     */
    public boolean migrateSchema() {
        if (schema >= SCHEMA_VERSION) return false;
        if (schema < 3) {
            // Old default was "off" for sound.
            if (audioMode == null || audioMode.isBlank() || "off".equalsIgnoreCase(audioMode)) audioMode = "system";
        }
        if (schema < 4) {
            // Schema 3 stored a HUD tab at index 3 and Sound at index 8.
            if (schema >= 3) {
                guiTab = guiTab >= 0 && guiTab < LEGACY_TAB_MAP.length ? LEGACY_TAB_MAP[guiTab] : 0;
            } else {
                guiTab = 0;
            }
        }
        schema = SCHEMA_VERSION;
        return true;
    }

    public void normalize() {
        langMode = oneOf(langMode, LANG_MODES, "auto");
        accent = oneOf(accent, ACCENTS, "cyan");
        guiTab = clamp(guiTab, 0, 7);
        engine = oneOf(engine, ENGINES, "auto");
        format = oneOf(format, FORMATS, "mp4");
        codec = oneOf(codec, CODECS, "libx264");
        preset = oneOf(preset, PRESETS, "veryfast");
        rateMode = oneOf(rateMode, RATE_MODES, "crf");
        crf = clamp(crf, 12, 38);
        bitrateMbps = clamp(bitrateMbps, 2, 60);
        recFps = nearest(recFps, FPS_OPTIONS, 30);
        captureHeight = nearest(captureHeight, HEIGHTS, 720);
        aspect = oneOf(aspect, ASPECTS, "full");
        audioMode = oneOf(normalizeAudioMode(audioMode), AUDIO_MODES, "system");
        audioBitrateKbps = clamp(audioBitrateKbps, 64, 320);
        if (clipsDir == null || clipsDir.isBlank()) clipsDir = "clips";
        if (clipPrefix == null) clipPrefix = "";
        if (clipPrefix.length() > 32) clipPrefix = clipPrefix.substring(0, 32);
        if (ffmpegPath == null) ffmpegPath = "";
        if (ffmpegExtra == null) ffmpegExtra = "";
        if (ffmpegExtra.length() > 300) ffmpegExtra = ffmpegExtra.substring(0, 300);
        if (audioDevice == null) audioDevice = "";
        if (audioOutputDevice == null) audioOutputDevice = "";
        audioOutputDevice = audioOutputDevice.replaceAll("[\\p{Cntrl}]", "").trim();
        if (audioOutputDevice.length() > 120) audioOutputDevice = audioOutputDevice.substring(0, 120);
        maxRecMinutes = clamp(maxRecMinutes, 0, 240);
        jpegQuality = clamp(jpegQuality, 50, 95);
        replaySeconds = clamp(replaySeconds, 5, 120);
        replaySaveSeconds = clamp(replaySaveSeconds, 3, replaySeconds);
        replayFps = nearest(replayFps, FPS_OPTIONS, 30);
        replayMaxMemoryMb = clamp(replayMaxMemoryMb, 32, 2048);
        ringQuality = clamp(ringQuality, 50, 95);
        snapshotIntervalSec = clamp(snapshotIntervalSec, 1, 120);
        snapshotHistory = clamp(snapshotHistory, 3, 100);
        rollbackMode = oneOf(rollbackMode, ROLLBACK_MODES, "full");
        rollbackTarget = oneOf(rollbackTarget, ROLLBACK_TARGETS, "ticks");
        rollbackBackTicks = clamp(rollbackBackTicks, 1, 200);
        rollbackSmoothTicks = nearest(rollbackSmoothTicks, ROLLBACK_SMOOTH_OPTIONS, 0);
        rollbackHistoryTicks = clamp(((rollbackHistoryTicks + 10) / 20) * 20, 20, 1200);
        keyMenu = clampKey(keyMenu);
        keyRecord = clampKey(keyRecord);
        keyReplayToggle = clampKey(keyReplayToggle);
        keyReplaySave = clampKey(keyReplaySave);
        keyReplayPause = clampKey(keyReplayPause);
        keyReplayMark = clampKey(keyReplayMark);
        keySnapshot = clampKey(keySnapshot);
        keyRollback = clampKey(keyRollback);
        keyPhoto = clampKey(keyPhoto);
        keyViewerPlay = clampKey(keyViewerPlay);
        keyViewerPrevFrame = clampKey(keyViewerPrevFrame);
        keyViewerNextFrame = clampKey(keyViewerNextFrame);
        keyViewerSeekBack = clampKey(keyViewerSeekBack);
        keyViewerSeekForward = clampKey(keyViewerSeekForward);
        keyViewerSpeed = clampKey(keyViewerSpeed);
    }

    private static String normalizeAudioMode(String mode) {
        if (mode == null) return "system";
        String m = mode.trim().toLowerCase(java.util.Locale.ROOT);
        if (m.equals("off") || m.equals("system") || m.equals("mic") || m.equals("custom")) return m;
        if (m.equals("microphone")) return "mic";
        if (m.equals("loopback") || m.equals("desktop") || m.equals("all") || m.equals("wasapi")) return "system";
        return "system";
    }

    /** 0 = unbound, 1..400 = GLFW keyboard key, 500..507 = mouse button (500 + GLFW button). */
    private static int clampKey(int key) {
        if (key >= 0 && key <= 400) return key;
        if (key >= 500 && key <= 507) return key;
        return 0;
    }

    public static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static String oneOf(String value, String[] allowed, String fallback) {
        if (value != null) {
            for (String s : allowed) {
                if (s.equalsIgnoreCase(value)) return s;
            }
        }
        return fallback;
    }

    public static int nearest(int value, int[] allowed, int fallback) {
        if (allowed == null || allowed.length == 0) return fallback;
        int best = allowed[0];
        int bestDist = Integer.MAX_VALUE;
        for (int v : allowed) {
            int d = Math.abs(v - value);
            if (d < bestDist) {
                bestDist = d;
                best = v;
            }
        }
        return best;
    }

    public static int indexOf(int value, int[] allowed) {
        for (int i = 0; i < allowed.length; i++) {
            if (allowed[i] == value) return i;
        }
        return 0;
    }

    public static int indexOf(String value, String[] allowed) {
        for (int i = 0; i < allowed.length; i++) {
            if (allowed[i].equals(value)) return i;
        }
        return 0;
    }

    public static List<String> list(String[] values) {
        return Arrays.asList(values);
    }
}
