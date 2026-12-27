package dev.replayrollback.bench;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import dev.replayrollback.ui.UiText;
import dev.replayrollback.util.Lang;

import java.awt.Font;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Offline localisation audit: loads both language tables through {@link Lang#resolve} and directly,
 * verifies that every literal rr.* key used in main sources plus every dynamic key family exists in
 * both en_us.json and ru_ru.json (full parity), and checks glyph coverage of every translated value
 * in the three bundled Inter faces after {@link UiText#safe(String)} normalisation.
 */
final class LangAudit {
    private static final Type MAP_TYPE = new TypeToken<Map<String, String>>() {
    }.getType();
    private static final String[] KEY_ACTIONS = {
            "menu", "record", "replayToggle", "replaySave", "replayPause", "replayMark", "snapshot", "rollback", "photo",
            "viewerPlay", "viewerPrevFrame", "viewerNextFrame", "viewerSeekBack", "viewerSeekForward", "viewerSpeed"
    };

    private LangAudit() {
    }

    static void run() throws Exception {
        Map<String, String> en = load("/assets/replayrollback/lang/en_us.json");
        Map<String, String> ru = load("/assets/replayrollback/lang/ru_ru.json");
        check(!en.isEmpty() && !ru.isEmpty(), "language tables loaded");
        check(en.keySet().equals(ru.keySet()), "en/ru parity: " + diff(en.keySet(), ru.keySet()));

        // Fixed regression keys (the reason the raw rr.* keys leaked before was Lang's static init order).
        eq(Lang.resolve(false, "rr.enum.engine.auto"), "Auto", "engine.auto en");
        eq(Lang.resolve(true, "rr.enum.engine.auto"), "Авто", "engine.auto ru");
        eq(Lang.resolve(false, "rr.unit.mbps"), "Mbps", "unit.mbps en");
        eq(Lang.resolve(true, "rr.unit.mbps"), "Мбит/с", "unit.mbps ru");
        for (String key : new String[]{"rr.ui.search_placeholder", "rr.hint.tab.record", "rr.status.idle",
                "rr.ui.desc_how_key", "rr.viewer.controls_hint", "rr.hint.tab.clips", "rr.hint.tab.about"}) {
            for (boolean russian : new boolean[]{false, true}) {
                String v = Lang.resolve(russian, key);
                check(!v.equals(key) && !v.isBlank(), "translated " + key + " (" + (russian ? "ru" : "en") + ")");
                check(!v.matches("rr\\.[a-z0-9_.]+"), "no raw key value for " + key);
            }
        }
        // Format placeholders survive resolution.
        eq(Lang.resolve(true, "rr.ui.search_title", 7).contains("7"), true, "arg substitution");
        eq(Lang.resolve(false, "rr.status.rec", "00:05").contains("00:05"), true, "arg substitution 2");
        check(Lang.table(false).size() == en.size() && Lang.table(true).size() == ru.size(), "Lang.table sizes");

        // Dynamic key families.
        List<String> missing = new ArrayList<>();
        String[] tabs = {"record", "replay", "rollback", "keys", "clips", "look", "about", "sound"};
        for (String t : tabs) {
            need(en, ru, "rr.tab." + t, missing);
            need(en, ru, "rr.hint.tab." + t, missing);
        }
        String[][] families = {
                {"rr.enum.engine.", "auto", "ffmpeg", "builtin"},
                {"rr.enum.format.", "mp4", "mov", "mkv"},
                {"rr.enum.codec.", "libx264", "h264_nvenc", "libx265", "h264_qsv", "h264_amf"},
                {"rr.enum.preset.", "ultrafast", "superfast", "veryfast", "faster", "fast", "medium"},
                {"rr.enum.rate.", "crf", "bitrate"},
                {"rr.enum.aspect.", "full", "vertical", "square"},
                {"rr.enum.audio.", "off", "mic", "system", "custom"},
                {"rr.enum.lang.", "auto", "ru", "en"},
                {"rr.enum.quality.", "economy", "standard", "high", "max"},
                {"rr.enum.accent.", "cyan", "violet", "lime", "amber", "rose", "ice"},
                {"rr.enum.rollback.", "full", "view"},
                {"rr.enum.rollbackTarget.", "ticks", "snapshot"},
                {"rr.ui.desc_how_", "toggle", "slider", "cycle", "key", "text", "action"},
                {"rr.ui.help_", "1", "2", "3", "4", "5"},
                {"rr.key.mouse.", "1", "2", "3", "4", "5", "6", "7", "8"},
        };
        for (String[] fam : families) {
            for (int i = 1; i < fam.length; i++) need(en, ru, fam[0] + fam[i], missing);
        }
        for (String a : KEY_ACTIONS) {
            need(en, ru, "rr.opt.key." + a, missing);
            need(en, ru, "rr.tip.key." + a, missing);
        }

        // Every literal rr.* key in main sources.
        File src = new File("src/main/java");
        check(src.isDirectory(), "main sources present for audit");
        Set<String> literals = new TreeSet<>();
        try (Stream<Path> stream = Files.walk(src.toPath())) {
            for (Path p : (Iterable<Path>) stream.filter(x -> x.toString().endsWith(".java"))::iterator) {
                String text = Files.readString(p, StandardCharsets.UTF_8);
                Matcher m = Pattern.compile("\"(rr\\.[a-zA-Z0-9_.]+)\"").matcher(text);
                while (m.find()) {
                    String k = m.group(1);
                    if (!k.endsWith(".") && !k.endsWith("_")) literals.add(k);
                }
            }
        }
        for (String k : literals) need(en, ru, k, missing);

        // Every setting id declared in SettingDefs needs a label and a description in both languages.
        String defs = Files.readString(new File("src/main/java/dev/replayrollback/ui/SettingDefs.java").toPath(), StandardCharsets.UTF_8);
        Matcher sm = Pattern.compile("\\b(?:toggle|slider|cycle|key|text|action|enumCycle|numberCycle)\\(t,\\s*\"([^\"]+)\"").matcher(defs);
        int settingCount = 0;
        while (sm.find()) {
            String id = sm.group(1);
            settingCount++;
            need(en, ru, "rr.opt." + id, missing);
            need(en, ru, "rr.tip." + id, missing);
        }
        check(settingCount >= 40, "settings discovered: " + settingCount);
        check(missing.isEmpty(), "missing keys: " + missing);

        // The UI should speak plainly: no leftover "buffer" jargon in either language.
        for (Map.Entry<String, String> e : ru.entrySet()) {
            String low = e.getValue().toLowerCase(java.util.Locale.ROOT);
            check(!low.contains("буфер"), "ru buffer jargon in " + e.getKey() + ": " + e.getValue());
        }
        for (Map.Entry<String, String> e : en.entrySet()) {
            String low = e.getValue().toLowerCase(java.util.Locale.ROOT);
            check(!low.contains("buffer"), "en buffer jargon in " + e.getKey() + ": " + e.getValue());
        }
        // No other mod/brand names in user-facing text.
        String[] banned = {"aegis", "aeris", "millida", "m1nt", "madness", "plasmo", "vixostudio"};
        for (Map<String, String> map : List.of(en, ru)) {
            for (Map.Entry<String, String> e : map.entrySet()) {
                String low = e.getValue().toLowerCase(java.util.Locale.ROOT);
                for (String b : banned) {
                    check(!low.contains(b), "other-mod mention '" + b + "' in " + e.getKey() + ": " + e.getValue());
                }
            }
        }
        // No value may leak a raw key or be blank.
        List<String> bad = new ArrayList<>();
        for (Map<String, String> map : List.of(en, ru)) {
            for (Map.Entry<String, String> e : map.entrySet()) {
                String v = e.getValue();
                if (v == null || v.isBlank() || v.matches("rr\\.[a-z0-9_.]+")
                        || v.contains("???") || v.indexOf('\uFFFD') >= 0) {
                    bad.add(e.getKey());
                }
            }
        }
        check(bad.isEmpty(), "raw/blank values: " + bad);

        // Glyph coverage of the three bundled Inter faces after safe-text normalisation.
        Font[] fonts = new Font[3];
        String[] files = {"sans-regular.ttf", "sans-medium.ttf", "sans-semibold.ttf"};
        for (int i = 0; i < files.length; i++) {
            try (InputStream in = LangAudit.class.getResourceAsStream("/assets/replayrollback/fonts/" + files[i])) {
                check(in != null, "font resource " + files[i]);
                fonts[i] = Font.createFont(Font.TRUETYPE_FONT, in);
            }
        }
        String sample = "×•→…—–·«»©’‘“”";
        String safeSample = UiText.safe(sample);
        check(safeSample.chars().allMatch(c -> c >= 32 && c < 127), "safe() converts typographic symbols: " + safeSample);
        int checked = 0;
        List<String> tofu = new ArrayList<>();
        for (Map<String, String> map : List.of(en, ru)) {
            for (Map.Entry<String, String> e : map.entrySet()) {
                String clean = UiText.safe(e.getValue());
                for (int f = 0; f < fonts.length; f++) {
                    int badAt = fonts[f].canDisplayUpTo(clean);
                    if (badAt >= 0) {
                        tofu.add(e.getKey() + " [" + files[f] + "] U+" + Integer.toHexString(clean.codePointAt(badAt)).toUpperCase());
                        break;
                    }
                    checked++;
                }
            }
        }
        check(tofu.isEmpty(), "missing glyphs: " + tofu);
        BenchLog.line("AUDIT lang: %d keys x2 (parity OK), %d settings with opt+tip, %d literal keys, %d glyph checks OK; sample: %s/%s, %s/%s",
                en.size(), settingCount, literals.size(), checked,
                Lang.resolve(false, "rr.enum.engine.auto"), Lang.resolve(true, "rr.enum.engine.auto"),
                Lang.resolve(false, "rr.unit.mbps"), Lang.resolve(true, "rr.unit.mbps"));
    }

    private static Map<String, String> load(String resource) throws Exception {
        try (InputStream in = LangAudit.class.getResourceAsStream(resource)) {
            check(in != null, "resource " + resource);
            Map<String, String> map = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), MAP_TYPE);
            return map == null ? new LinkedHashMap<>() : map;
        }
    }

    private static void need(Map<String, String> en, Map<String, String> ru, String key, List<String> missing) {
        if (!en.containsKey(key) || !ru.containsKey(key)) missing.add(key);
    }

    private static Set<String> diff(Set<String> a, Set<String> b) {
        Set<String> out = new TreeSet<>(a);
        out.removeAll(b);
        Set<String> out2 = new TreeSet<>(b);
        out2.removeAll(a);
        out.addAll(out2);
        return out;
    }

    private static void eq(Object a, Object b, String msg) {
        check(java.util.Objects.equals(a, b), msg + ": got '" + a + "', expected '" + b + "'");
    }

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("LangAudit: " + msg);
    }
}
