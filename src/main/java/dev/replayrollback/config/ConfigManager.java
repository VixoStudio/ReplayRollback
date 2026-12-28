package dev.replayrollback.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Loads and persists {@link ModConfig} in config/replayrollback.json (UTF-8).
 */
public final class ConfigManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("replayrollback");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static ModConfig instance;
    private static Path file;

    private ConfigManager() {
    }

    public static synchronized ModConfig get() {
        if (instance == null) {
            instance = load();
        }
        return instance;
    }

    public static Path configDir() {
        try {
            return FabricLoader.getInstance().getConfigDir();
        } catch (Throwable t) {
            return Path.of(System.getProperty("user.dir", "."), "config");
        }
    }

    public static Path file() {
        if (file == null) {
            file = configDir().resolve("replayrollback.json");
        }
        return file;
    }

    public static synchronized ModConfig load() {
        Path path = file();
        ModConfig cfg = null;
        if (Files.isRegularFile(path)) {
            try {
                String json = Files.readString(path, StandardCharsets.UTF_8);
                cfg = GSON.fromJson(json, ModConfig.class);
            } catch (Throwable t) {
                LOGGER.warn("[ReplayRollback] Could not read config, backing it up and using defaults: {}", t.toString());
                backupCorrupted(path);
            }
        }
        if (cfg == null) {
            cfg = new ModConfig();
        }
        boolean migrated = cfg.migrateSchema();
        cfg.normalize();
        instance = cfg;
        if (!Files.exists(path) || migrated) {
            if (migrated) LOGGER.info("[ReplayRollback] Config migrated to schema {}", ModConfig.SCHEMA_VERSION);
            save();
        }
        return cfg;
    }

    private static void backupCorrupted(Path path) {
        try {
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            Path backup = path.resolveSibling("replayrollback.json.broken-" + stamp);
            Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable ignored) {
        }
    }

    public static synchronized boolean save() {
        if (instance == null) return false;
        instance.normalize();
        Path path = file();
        try {
            Files.createDirectories(path.getParent());
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(instance), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Throwable t) {
            LOGGER.warn("[ReplayRollback] Could not save config: {}", t.toString());
            return false;
        }
    }

    /** Deep copy of the current config for background jobs that outlive GUI edits. */
    public static synchronized ModConfig snapshot() {
        ModConfig cfg = GSON.fromJson(GSON.toJson(get()), ModConfig.class);
        if (cfg == null) cfg = new ModConfig();
        cfg.normalize();
        return cfg;
    }

    /** Restores default values in place (keeps the singleton object identity). */
    public static synchronized void resetToDefaults() {
        ModConfig fresh = new ModConfig();
        fresh.normalize();
        instance = fresh;
        save();
    }
}
