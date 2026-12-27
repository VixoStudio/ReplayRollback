package dev.replayrollback.ui;

import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.media.ClipLibrary;
import dev.replayrollback.record.RecordingManager;
import dev.replayrollback.rollback.RollbackManager;
import dev.replayrollback.util.FfmpegFinder;
import dev.replayrollback.util.Lang;
import dev.replayrollback.util.Notifier;
import net.minecraft.client.MinecraftClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;

/** Builds the full list of settings for all tabs. */
public final class SettingDefs {
    public static final int TAB_RECORD = 0;
    public static final int TAB_REPLAY = 1;
    public static final int TAB_ROLLBACK = 2;
    public static final int TAB_KEYS = 3;
    public static final int TAB_CLIPS = 4;
    public static final int TAB_LOOK = 5;
    public static final int TAB_ABOUT = 6;
    public static final int TAB_SOUND = 7;
    public static final int TAB_COUNT = 8;
    public static final String[] TAB_IDS = {"record", "replay", "rollback", "keys", "clips", "look", "about", "sound"};
    public static final String[] TAB_FALLBACKS = {"Запись", "Повтор", "Откат", "Клавиши", "Клипы", "Вид", "О моде", "Звук"};
    /** Display order of tabs in the bottom dock (indices into TAB_IDS). */
    public static final int[] TAB_ORDER = {0, 7, 1, 2, 3, 4, 5, 6};

    private static List<Setting> cached;
    private static long resetArmedUntil;

    private SettingDefs() {
    }

    public static synchronized List<Setting> all() {
        if (cached == null) cached = build();
        return cached;
    }

    private static List<Setting> build() {
        List<Setting> out = new ArrayList<>();
        buildRecord(out);
        buildReplay(out);
        buildRollback(out);
        buildKeys(out);
        buildSound(out);
        buildLook(out);
        return out;
    }

    // ------------------------------------------------------------------ builders

    private static Setting toggle(int tab, String id, String fallback, DoubleSupplier get, DoubleConsumer set) {
        Setting s = new Setting(tab, id, Setting.Type.TOGGLE, fallback);
        s.getter = get;
        s.setter = set;
        return s;
    }

    private static Setting slider(int tab, String id, String fallback, double min, double max, double step, String suffix, DoubleSupplier get, DoubleConsumer set) {
        Setting s = new Setting(tab, id, Setting.Type.SLIDER, fallback);
        s.min = min;
        s.max = max;
        s.step = step;
        s.suffix = suffix;
        s.getter = get;
        s.setter = set;
        return s;
    }

    private static Setting cycle(int tab, String id, String fallback, Setting.CycleAccess cycle) {
        Setting s = new Setting(tab, id, Setting.Type.CYCLE, fallback);
        s.cycle = cycle;
        return s;
    }

    private static Setting key(int tab, String id, String fallback, DoubleSupplier get, DoubleConsumer set) {
        Setting s = new Setting(tab, id, Setting.Type.KEY, fallback);
        s.getter = get;
        s.setter = set;
        return s;
    }

    private static Setting text(int tab, String id, String fallback, int maxLen, Setting.TextAccess access) {
        Setting s = new Setting(tab, id, Setting.Type.TEXT, fallback);
        s.text = access;
        s.maxLen = maxLen;
        return s;
    }

    private static Setting action(int tab, String id, String fallback, Runnable action) {
        Setting s = new Setting(tab, id, Setting.Type.ACTION, fallback);
        s.action = action;
        return s;
    }

    private static Setting enumCycle(int tab, String id, String fallback, String[] values, String group, DoubleSupplier getIdx, DoubleConsumer setIdx) {
        Setting s = cycle(tab, id, fallback, new Setting.CycleAccess() {
            @Override
            public int count() {
                return values.length;
            }

            @Override
            public String currentLabel() {
                int i = Math.max(0, Math.min(values.length - 1, (int) Math.round(getIdx.getAsDouble())));
                return Lang.tr("rr.enum." + group + "." + values[i]);
            }

            @Override
            public void select(int index) {
                int i = Math.max(0, Math.min(values.length - 1, index));
                setIdx.accept(i);
            }
        });
        s.cycleIndex = getIdx;
        return s;
    }

    private static Setting numberCycle(int tab, String id, String fallback, int[] values, java.util.function.IntFunction<String> label, DoubleSupplier getValue, DoubleConsumer setValue) {
        Setting s = cycle(tab, id, fallback, new Setting.CycleAccess() {
            @Override
            public int count() {
                return values.length;
            }

            @Override
            public String currentLabel() {
                return label.apply((int) Math.round(getValue.getAsDouble()));
            }

            @Override
            public void select(int index) {
                int i = Math.max(0, Math.min(values.length - 1, index));
                setValue.accept(values[i]);
            }
        });
        s.cycleIndex = () -> ModConfig.indexOf((int) Math.round(getValue.getAsDouble()), values);
        return s;
    }

    private static String num(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.0001) return String.valueOf((long) Math.rint(v));
        return String.format(Locale.ROOT, "%.2f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    // ------------------------------------------------------------------ tabs

    private static void buildRecord(List<Setting> o) {
        int t = TAB_RECORD;
        o.add(enumCycle(t, "record.engine", "Движок записи", ModConfig.ENGINES, "engine",
                () -> ModConfig.indexOf(ConfigManager.get().engine, ModConfig.ENGINES),
                i -> ConfigManager.get().engine = ModConfig.ENGINES[(int) i]));
        o.add(enumCycle(t, "record.format", "Формат (ffmpeg)", ModConfig.FORMATS, "format",
                () -> ModConfig.indexOf(ConfigManager.get().format, ModConfig.FORMATS),
                i -> ConfigManager.get().format = ModConfig.FORMATS[(int) i]));
        o.add(enumCycle(t, "record.codec", "Видеокодек", ModConfig.CODECS, "codec",
                () -> ModConfig.indexOf(ConfigManager.get().codec, ModConfig.CODECS),
                i -> ConfigManager.get().codec = ModConfig.CODECS[(int) i]));
        o.add(enumCycle(t, "record.preset", "Пресет кодека", ModConfig.PRESETS, "preset",
                () -> ModConfig.indexOf(ConfigManager.get().preset, ModConfig.PRESETS),
                i -> ConfigManager.get().preset = ModConfig.PRESETS[(int) i]));
        o.add(enumCycle(t, "record.rateMode", "Режим качества", ModConfig.RATE_MODES, "rate",
                () -> ModConfig.indexOf(ConfigManager.get().rateMode, ModConfig.RATE_MODES),
                i -> ConfigManager.get().rateMode = ModConfig.RATE_MODES[(int) i]));
        o.add(slider(t, "record.crf", "Качество (CRF)", 12, 38, 1, " CRF",
                () -> ConfigManager.get().crf, v -> ConfigManager.get().crf = (int) Math.round(v)));
        o.add(slider(t, "record.bitrateMbps", "Битрейт видео", 2, 60, 1, " " + Lang.tr("rr.unit.mbps"),
                () -> ConfigManager.get().bitrateMbps, v -> ConfigManager.get().bitrateMbps = (int) Math.round(v)));
        o.add(numberCycle(t, "record.recFps", "Частота кадров", ModConfig.FPS_OPTIONS, v -> v + " fps",
                () -> ConfigManager.get().recFps, v -> ConfigManager.get().recFps = (int) v));
        o.add(numberCycle(t, "record.captureHeight", "Разрешение (высота)", ModConfig.HEIGHTS,
                v -> v == 0 ? Lang.tr("rr.value.original") : v + "p",
                () -> ConfigManager.get().captureHeight, v -> ConfigManager.get().captureHeight = (int) v));
        o.add(enumCycle(t, "record.aspect", "Кадрирование", ModConfig.ASPECTS, "aspect",
                () -> ModConfig.indexOf(ConfigManager.get().aspect, ModConfig.ASPECTS),
                i -> ConfigManager.get().aspect = ModConfig.ASPECTS[(int) i]));
        o.add(text(t, "record.ffmpegPath", "Путь к ffmpeg", 180, new Setting.TextAccess() {
            @Override
            public String get() {
                return ConfigManager.get().ffmpegPath;
            }

            @Override
            public void set(String value) {
                ConfigManager.get().ffmpegPath = value;
                FfmpegFinder.invalidate();
            }
        }));
        o.add(toggle(t, "record.ffmpegAuto", "Автоустановка ffmpeg",
                () -> ConfigManager.get().ffmpegAutoInstall ? 1 : 0, v -> {
                    boolean on = v > 0.5;
                    ConfigManager.get().ffmpegAutoInstall = on;
                    if (on && FfmpegFinder.resolve(false) == null) {
                        dev.replayrollback.util.FfmpegInstaller.installAsync(false);
                    }
                }));
        o.add(action(t, "record.ffmpegCheck", "Проверить ffmpeg", () -> {
            FfmpegFinder.FfmpegInfo info = FfmpegFinder.resolve(true);
            if (info == null) Notifier.error("rr.notify.ffmpeg.missing");
            else Notifier.success("rr.notify.ffmpeg.found", info.path(), info.version());
        }));
        o.add(action(t, "record.ffmpegInstall", "Установить ffmpeg", () -> dev.replayrollback.util.FfmpegInstaller.installAsync(true)));
        o.add(text(t, "record.ffmpegExtra", "Доп. аргументы ffmpeg", 220, new Setting.TextAccess() {
            @Override
            public String get() {
                return ConfigManager.get().ffmpegExtra;
            }

            @Override
            public void set(String value) {
                ConfigManager.get().ffmpegExtra = value;
            }
        }));
        o.add(slider(t, "record.jpegQuality", "Качество JPEG (MJPEG)", 50, 95, 1, "%",
                () -> ConfigManager.get().jpegQuality, v -> ConfigManager.get().jpegQuality = (int) Math.round(v)));
        o.add(text(t, "record.clipsDir", "Папка клипов", 140, new Setting.TextAccess() {
            @Override
            public String get() {
                return ConfigManager.get().clipsDir;
            }

            @Override
            public void set(String value) {
                String clean = ClipLibrary.sanitizePath(value);
                ConfigManager.get().clipsDir = clean.isEmpty() ? "clips" : clean;
                ClipLibrary.invalidateThumbs();
            }
        }));
        o.add(text(t, "record.clipPrefix", "Префикс имён клипов", 32, new Setting.TextAccess() {
            @Override
            public String get() {
                return ConfigManager.get().clipPrefix;
            }

            @Override
            public void set(String value) {
                ConfigManager.get().clipPrefix = value;
            }
        }));
        o.add(action(t, "record.openFolder", "Открыть папку клипов", ClipLibrary::openFolder));
        Setting openViewer = action(t, "record.openViewer", "Открыть встроенный просмотрщик", null);
        openViewer.screenAction = s -> s.openLatestClip(false);
        o.add(openViewer);
        o.add(toggle(t, "record.autoRecord", "Автозапись при входе в мир",
                () -> ConfigManager.get().autoRecordOnJoin ? 1 : 0, v -> ConfigManager.get().autoRecordOnJoin = v > 0.5));
        o.add(slider(t, "record.maxRecMinutes", "Лимит длины записи (0 = нет)", 0, 180, 5, " " + Lang.tr("rr.unit.min"),
                () -> ConfigManager.get().maxRecMinutes, v -> ConfigManager.get().maxRecMinutes = (int) Math.round(v)));
    }

    private static void buildReplay(List<Setting> o) {
        int t = TAB_REPLAY;
        o.add(toggle(t, "replay.enabled", "Кольцевой буфер включён",
                () -> ConfigManager.get().replayEnabled ? 1 : 0, v -> {
            boolean want = v > 0.5;
            if (want != ConfigManager.get().replayEnabled) RecordingManager.get().toggleReplay(true);
        }));
        o.add(slider(t, "replay.seconds", "Хранить последних секунд", 10, 120, 5, " " + Lang.tr("rr.unit.sec"),
                () -> ConfigManager.get().replaySeconds, v -> ConfigManager.get().replaySeconds = (int) Math.round(v)));
        o.add(slider(t, "replay.saveSeconds", "Сохранять последних секунд", 5, 120, 5, " " + Lang.tr("rr.unit.sec"),
                () -> ConfigManager.get().replaySaveSeconds, v -> {
            int sec = (int) Math.round(v);
            ConfigManager.get().replaySaveSeconds = Math.min(sec, ConfigManager.get().replaySeconds);
        }));
        o.add(numberCycle(t, "replay.fps", "Частота кадров буфера", ModConfig.FPS_OPTIONS, v -> v + " fps",
                () -> ConfigManager.get().replayFps, v -> ConfigManager.get().replayFps = (int) v));
        o.add(slider(t, "replay.quality", "Качество JPEG буфера", 50, 95, 1, "%",
                () -> ConfigManager.get().ringQuality, v -> ConfigManager.get().ringQuality = (int) Math.round(v)));
        o.add(slider(t, "replay.maxMemory", "Лимит памяти буфера", 32, 1024, 32, " " + Lang.tr("rr.unit.mb"),
                () -> ConfigManager.get().replayMaxMemoryMb, v -> ConfigManager.get().replayMaxMemoryMb = (int) Math.round(v)));
        o.add(action(t, "replay.pause", "Пауза / продолжить буфер", () -> RecordingManager.get().toggleReplayPause()));
        o.add(action(t, "replay.mark", "Поставить метку в буфере", () -> RecordingManager.get().addMarker()));
        o.add(action(t, "replay.saveNow", "Сохранить последние секунды", () -> RecordingManager.get().saveReplayNow(MinecraftClient.getInstance())));
        o.add(toggle(t, "replay.autoOnJoin", "Включать буфер при входе в мир",
                () -> ConfigManager.get().replayAutoOnJoin ? 1 : 0, v -> ConfigManager.get().replayAutoOnJoin = v > 0.5));
        o.add(action(t, "replay.openFolder", "Открыть папку клипов", ClipLibrary::openFolder));
    }

    private static void buildRollback(List<Setting> o) {
        int t = TAB_ROLLBACK;
        o.add(toggle(t, "rollback.enabled", "Автоснимки состояния",
                () -> ConfigManager.get().snapshotsEnabled ? 1 : 0, v -> ConfigManager.get().snapshotsEnabled = v > 0.5));
        o.add(slider(t, "rollback.interval", "Интервал снимков", 1, 60, 1, " " + Lang.tr("rr.unit.sec"),
                () -> ConfigManager.get().snapshotIntervalSec, v -> ConfigManager.get().snapshotIntervalSec = (int) Math.round(v)));
        o.add(slider(t, "rollback.history", "Хранить снимков", 3, 100, 1, " " + Lang.tr("rr.unit.pcs"),
                () -> ConfigManager.get().snapshotHistory, v -> ConfigManager.get().snapshotHistory = (int) Math.round(v)));
        o.add(enumCycle(t, "rollback.mode", "Режим отката", ModConfig.ROLLBACK_MODES, "rollback",
                () -> ModConfig.indexOf(ConfigManager.get().rollbackMode, ModConfig.ROLLBACK_MODES),
                i -> ConfigManager.get().rollbackMode = ModConfig.ROLLBACK_MODES[(int) i]));
        o.add(enumCycle(t, "rollback.target", "Цель F6", ModConfig.ROLLBACK_TARGETS, "rollbackTarget",
                () -> ModConfig.indexOf(ConfigManager.get().rollbackTarget, ModConfig.ROLLBACK_TARGETS),
                i -> ConfigManager.get().rollbackTarget = ModConfig.ROLLBACK_TARGETS[(int) i]));
        o.add(slider(t, "rollback.backTicks", "Откат назад (тиков)", 1, 200, 1, " " + Lang.tr("rr.unit.ticks"),
                () -> ConfigManager.get().rollbackBackTicks, v -> ConfigManager.get().rollbackBackTicks = (int) Math.round(v)));
        o.add(toggle(t, "rollback.pingComp", "Лаг-компенсация (ping)",
                () -> ConfigManager.get().rollbackPingComp ? 1 : 0, v -> ConfigManager.get().rollbackPingComp = v > 0.5));
        o.add(numberCycle(t, "rollback.smooth", "Плавность (тиков)", ModConfig.ROLLBACK_SMOOTH_OPTIONS,
                v -> v == 0 ? Lang.tr("rr.value.instant") : v + " " + Lang.tr("rr.unit.ticks"),
                () -> ConfigManager.get().rollbackSmoothTicks, v -> ConfigManager.get().rollbackSmoothTicks = (int) v));
        o.add(slider(t, "rollback.ticks", "Буфер тиков (20 = 1 с)", 20, 1200, 20, " " + Lang.tr("rr.unit.ticks"),
                () -> ConfigManager.get().rollbackHistoryTicks, v -> ConfigManager.get().rollbackHistoryTicks = (int) Math.round(v)));
        o.add(action(t, "rollback.snapshotNow", "Создать снимок сейчас", () -> RollbackManager.get().addSnapshot(MinecraftClient.getInstance(), true)));
        o.add(action(t, "rollback.rollbackNow", "Откатиться (F6)", () -> RollbackManager.get().rollbackLatest(MinecraftClient.getInstance())));
        Setting hist = action(t, "rollback.historyList", "История снимков", null);
        hist.screenAction = ReplayRollbackScreen::openSnapshots;
        o.add(hist);
        o.add(action(t, "rollback.clear", "Очистить историю снимков", () -> {
            RollbackManager.get().clear();
            Notifier.info("rr.notify.snap.cleared");
        }));
    }

    private static final String[] KEY_FALLBACKS = {
            "Открыть меню", "Начать / остановить запись", "Буфер повтора вкл / выкл", "Сохранить последние секунды",
            "Пауза / продолжить буфер", "Метка в буфере", "Создать снимок состояния", "Откатиться (F6)", "Снимок PNG (кадр)",
            "Просмотр: плей / пауза", "Просмотр: шаг назад", "Просмотр: шаг вперёд",
            "Просмотр: перемотка назад", "Просмотр: перемотка вперёд", "Просмотр: скорость"
    };

    private static void buildKeys(List<Setting> o) {
        int t = TAB_KEYS;
        for (int action = 0; action < dev.replayrollback.input.HotkeyManager.ACTION_COUNT; action++) {
            final int a = action;
            String id = "key." + dev.replayrollback.input.HotkeyManager.ACTION_IDS[action];
            String fallback = action < KEY_FALLBACKS.length ? KEY_FALLBACKS[action] : id;
            Setting s = key(t, id, fallback,
                    () -> dev.replayrollback.input.HotkeyManager.keyFor(ConfigManager.get(), a),
                    v -> dev.replayrollback.input.HotkeyManager.setKey(ConfigManager.get(), a, (int) Math.round(v)));
            s.keyAction = action;
            o.add(s);
        }
        o.add(action(t, "keys.reset", "Сбросить клавиши по умолчанию", () -> {
            dev.replayrollback.input.HotkeyManager.resetAllKeys(ConfigManager.get());
            ConfigManager.save();
            Notifier.info("rr.notify.keys.reset");
        }));
    }

    private static void buildSound(List<Setting> o) {
        int t = TAB_SOUND;
        o.add(enumCycle(t, "sound.mode", "Источник звука", ModConfig.AUDIO_MODES, "audio",
                () -> ModConfig.indexOf(ConfigManager.get().audioMode, ModConfig.AUDIO_MODES),
                i -> {
                    ConfigManager.get().audioMode = ModConfig.AUDIO_MODES[(int) i];
                    RecordingManager.get().restartReplayAudio();
                }));
        Setting outDev = cycle(t, "sound.outputDevice", "Откуда брать звук ПК", new Setting.CycleAccess() {
            @Override
            public int count() {
                return 1 + RecordingManager.get().loopbackDevices().size();
            }

            @Override
            public String currentLabel() {
                String cur = ConfigManager.get().audioOutputDevice == null ? "" : ConfigManager.get().audioOutputDevice.trim();
                return cur.isEmpty() ? Lang.tr("rr.value.default_device") : cur;
            }

            @Override
            public void select(int index) {
                List<String> list = RecordingManager.get().loopbackDevices();
                String next = "";
                if (index > 0 && !list.isEmpty()) next = list.get(Math.floorMod(index - 1, list.size()));
                ConfigManager.get().audioOutputDevice = next;
                RecordingManager.get().restartReplayAudio();
            }
        });
        outDev.cycleIndex = () -> {
            String cur = ConfigManager.get().audioOutputDevice == null ? "" : ConfigManager.get().audioOutputDevice.trim();
            if (cur.isEmpty()) return 0;
            int idx = RecordingManager.get().loopbackDevices().indexOf(cur);
            return idx < 0 ? 0 : idx + 1;
        };
        o.add(outDev);
        o.add(action(t, "sound.findOutputs", "Обновить список устройств", () -> {
            Notifier.info("rr.notify.audio.outputs_scanning");
            RecordingManager.get().scanLoopbackDevices();
        }));
        Setting dev = text(t, "sound.inputDevice", "Микрофон или устройство (ffmpeg)", 96, new Setting.TextAccess() {
            @Override
            public String get() {
                return ConfigManager.get().audioDevice;
            }

            @Override
            public void set(String value) {
                ConfigManager.get().audioDevice = value;
            }
        });
        o.add(dev);
        o.add(action(t, "sound.scanInputs", "Найти микрофоны и устройства", () -> {
            RecordingManager.get().scanDshowDevices();
            Notifier.info("rr.notify.audio.scanning");
        }));
        Setting devList = cycle(t, "sound.inputDeviceList", "Микрофон из списка", new Setting.CycleAccess() {
            @Override
            public int count() {
                return Math.max(1, RecordingManager.get().dshowDevices().size());
            }

            @Override
            public String currentLabel() {
                List<String> list = RecordingManager.get().dshowDevices();
                if (list.isEmpty()) return "-";
                String cur = ConfigManager.get().audioDevice;
                int i = list.indexOf(cur);
                return i >= 0 ? (i + 1) + "/" + list.size() + " — " + list.get(i) : Lang.tr("rr.value.pick");
            }

            @Override
            public void select(int index) {
                List<String> list = RecordingManager.get().dshowDevices();
                if (list.isEmpty()) return;
                ConfigManager.get().audioDevice = list.get(Math.floorMod(index, list.size()));
            }
        });
        devList.cycleIndex = () -> {
            List<String> devices = RecordingManager.get().dshowDevices();
            int idx = devices.indexOf(ConfigManager.get().audioDevice);
            return idx < 0 ? 0 : idx;
        };
        o.add(devList);
        o.add(numberCycle(t, "sound.bitrate", "Качество звука (битрейт)", new int[]{96, 128, 160, 192, 256, 320}, v -> v + " kbps",
                () -> ConfigManager.get().audioBitrateKbps, v -> ConfigManager.get().audioBitrateKbps = (int) v));
        o.add(action(t, "sound.test", "Проверить звук", () -> RecordingManager.get().testAudioAsync()));
    }

    private static void buildLook(List<Setting> o) {
        int t = TAB_LOOK;
        o.add(enumCycle(t, "look.langMode", "Язык интерфейса", ModConfig.LANG_MODES, "lang",
                () -> ModConfig.indexOf(ConfigManager.get().langMode, ModConfig.LANG_MODES),
                i -> ConfigManager.get().langMode = ModConfig.LANG_MODES[(int) i]));
        o.add(enumCycle(t, "look.accent", "Акцентный цвет", ModConfig.ACCENTS, "accent",
                () -> ModConfig.indexOf(ConfigManager.get().accent, ModConfig.ACCENTS),
                i -> ConfigManager.get().accent = ModConfig.ACCENTS[(int) i]));
        o.add(toggle(t, "look.clickSound", "Звук клика", () -> ConfigManager.get().clickSound ? 1 : 0, v -> ConfigManager.get().clickSound = v > 0.5));
        o.add(toggle(t, "look.showTips", "Подсказки", () -> ConfigManager.get().showTips ? 1 : 0, v -> ConfigManager.get().showTips = v > 0.5));
        o.add(action(t, "look.openConfig", "Открыть папку конфигов", () -> {
            if (!ClipLibrary.openFolderPath(ConfigManager.configDir().toFile())) {
                Notifier.error("rr.notify.folder.failed");
            }
        }));
        Setting reset = action(t, "look.resetConfig", "Сбросить настройки", () -> {
            long now = System.currentTimeMillis();
            if (now <= resetArmedUntil) {
                resetArmedUntil = 0;
                ConfigManager.resetToDefaults();
                RecordingManager.get().applyConfigReset();
                Notifier.info("rr.notify.config.reset");
            } else {
                resetArmedUntil = now + 4000;
                Notifier.info("rr.notify.config.reset_confirm");
            }
        });
        reset.danger = true;
        o.add(reset);
    }
}
