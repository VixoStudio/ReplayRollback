package dev.replayrollback.util;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import dev.replayrollback.config.ConfigManager;
import net.minecraft.client.MinecraftClient;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Localization + formatting helper. UI strings live in
 * assets/replayrollback/lang/{en_us,ru_ru}.json; AUTO follows Minecraft's language.
 * MAP_TYPE is initialised BEFORE the tables (the earlier field order loaded both maps with a null
 * Type and silently produced empty maps, leaking raw "rr.*" keys into the UI).
 */
public final class Lang {
    private static final Type MAP_TYPE = new TypeToken<Map<String, String>>() {
    }.getType();
    private static final Map<String, String> EN = Collections.unmodifiableMap(load("en_us"));
    private static final Map<String, String> RU = Collections.unmodifiableMap(load("ru_ru"));

    private Lang() {
    }

    private static Map<String, String> load(String code) {
        Map<String, String> out = new HashMap<>();
        try (InputStream in = Lang.class.getResourceAsStream("/assets/replayrollback/lang/" + code + ".json")) {
            if (in == null) return out;
            Map<String, String> map = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), MAP_TYPE);
            if (map != null) {
                for (Map.Entry<String, String> e : map.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) out.put(e.getKey(), e.getValue());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** Raw translation table (en = false, ru = true); used by the GUI audit self-test. */
    public static Map<String, String> table(boolean russian) {
        return russian ? RU : EN;
    }

    /** System (OS/Java) language: any Russian locale -> Russian, any other locale -> English. */
    public static boolean systemRussian() {
        try {
            Locale loc = Locale.getDefault();
            if (loc != null) {
                String lang = loc.getLanguage();
                if (lang != null && !lang.isEmpty()) return lang.equalsIgnoreCase("ru");
            }
        } catch (Throwable ignored) {
        }
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.getLanguageManager() != null) {
                String code = client.getLanguageManager().getLanguage();
                if (code != null) return code.toLowerCase(Locale.ROOT).startsWith("ru");
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isRussian() {
        String mode = ConfigManager.get().langMode;
        if ("ru".equals(mode)) return true;
        if ("en".equals(mode)) return false;
        // AUTO follows the system language of any locale (Russian → RU, everything else → EN).
        return systemRussian();
    }

    /** Pure resolver (no Minecraft/config access), so it can be tested offline. */
    public static String resolve(boolean russian, String key, Object... args) {
        if (key == null) return "";
        Map<String, String> primary = russian ? RU : EN;
        String value = primary.get(key);
        if (value == null) value = EN.get(key);
        if (value == null) value = RU.get(key);
        if (value == null) return key;
        for (int i = 0; i < args.length; i++) {
            value = value.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return value;
    }

    public static String tr(String key) {
        return resolve(isRussian(), key);
    }

    public static String tr(String key, Object... args) {
        return resolve(isRussian(), key, args);
    }

    /** Returns fallback if the key is missing from both language files. */
    public static String trOr(String key, String fallback, Object... args) {
        String pattern = tr(key);
        if (pattern.equals(key)) pattern = fallback;
        for (int i = 0; i < args.length; i++) {
            pattern = pattern.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return pattern;
    }

    public static String option(String group, String value) {
        if (value == null) return "";
        return tr("rr.opt." + group + "." + value);
    }

    public static String duration(long millis) {
        if (millis < 0) millis = 0;
        long totalSec = millis / 1000L;
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) return String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.ROOT, "%02d:%02d", m, s);
    }

    public static String durationShort(long millis) {
        double sec = Math.max(0.0, millis / 1000.0);
        if (sec < 10.0) return String.format(Locale.ROOT, "%.1f", sec);
        return String.format(Locale.ROOT, "%.0f", sec);
    }

    public static String size(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.ROOT, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.ROOT, "%.1f MB", mb);
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }

    public static String clock(long epochMillis) {
        return new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(epochMillis));
    }

    public static String dateTime(long epochMillis) {
        return new SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(new Date(epochMillis));
    }

    public static String fileStamp(long epochMillis) {
        return new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(new Date(epochMillis));
    }

    public static String ago(long millis) {
        if (millis < 1000L) return tr("rr.ago.now");
        long sec = millis / 1000L;
        if (sec < 60L) return tr("rr.ago.sec", sec);
        long min = sec / 60L;
        if (min < 60L) return tr("rr.ago.min", min);
        long hr = min / 60L;
        return tr("rr.ago.hour", hr);
    }

    public static String keyName(int keyCode) {
        if (keyCode <= 0) return tr("rr.key.none");
        if (keyCode >= 500) {
            int btn = keyCode - 500 + 1;
            String k = "rr.key.mouse." + btn;
            String v = tr(k);
            return v.equals(k) ? ("Mouse " + btn) : v;
        }
        try {
            String name = KeyNames.name(keyCode);
            if (name != null && !name.isBlank()) return name;
        } catch (Throwable ignored) {
        }
        return "Key " + keyCode;
    }
}
