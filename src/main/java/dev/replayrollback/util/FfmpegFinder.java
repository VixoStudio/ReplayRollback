package dev.replayrollback.util;

import dev.replayrollback.config.ConfigManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds and validates an ffmpeg executable: configured path, FFMPEG_PATH, PATH and common install folders.
 */
public final class FfmpegFinder {
    public record FfmpegInfo(String path, String version) {
    }

    private static final Object LOCK = new Object();
    private static FfmpegInfo cached;
    private static long checkedAt;
    private static String cachedFor = "\u0000";

    private FfmpegFinder() {
    }

    public static FfmpegInfo resolve() {
        return resolve(false);
    }

    public static FfmpegInfo resolve(boolean force) {
        String configured = ConfigManager.get().ffmpegPath == null ? "" : ConfigManager.get().ffmpegPath.trim();
        if (configured.length() >= 2 && configured.startsWith("\"") && configured.endsWith("\"")) {
            configured = configured.substring(1, configured.length() - 1).trim();
        }
        synchronized (LOCK) {
            long now = System.currentTimeMillis();
            if (!force && cachedFor.equals(configured) && now - checkedAt < 30_000L) {
                return cached;
            }
            FfmpegInfo info = detect(configured);
            cached = info;
            cachedFor = configured;
            checkedAt = now;
            return info;
        }
    }

    public static void invalidate() {
        synchronized (LOCK) {
            checkedAt = 0L;
        }
    }

    private static FfmpegInfo detect(String configured) {
        for (String candidate : candidates(configured)) {
            FfmpegInfo info = probe(candidate);
            if (info != null) return info;
        }
        return null;
    }

    private static List<String> candidates(String configured) {
        Set<String> out = new LinkedHashSet<>();
        Path gameDir = Path.of(".").toAbsolutePath().normalize();
        try {
            gameDir = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir();
        } catch (Throwable ignored) {
        }
        String exe = isWindows() ? "ffmpeg.exe" : "ffmpeg";
        if (!configured.isEmpty()) {
            Path p = Path.of(configured);
            if (!p.isAbsolute()) p = gameDir.resolve(configured);
            if (Files.isDirectory(p)) {
                out.add(p.resolve(exe).toString());
                out.add(p.resolve("bin").resolve(exe).toString());
            } else {
                out.add(p.toAbsolutePath().normalize().toString());
            }
        }
        String env = System.getenv("FFMPEG_PATH");
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env.trim());
            if (Files.isDirectory(p)) out.add(p.resolve(exe).toString());
            else out.add(p.toAbsolutePath().normalize().toString());
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(Pattern.quote(File.pathSeparator))) {
                if (dir == null || dir.isBlank()) continue;
                try {
                    Path p = Path.of(dir.trim()).resolve(exe);
                    if (Files.isRegularFile(p)) out.add(p.toAbsolutePath().normalize().toString());
                } catch (Throwable ignored) {
                }
            }
        }
        // Portable build installed by the mod's own auto-installer.
        out.add(FfmpegInstaller.managedExe().getAbsolutePath());
        // Common folders, including portable installs placed next to the game.
        out.add(gameDir.resolve(exe).toString());
        out.add(gameDir.resolve("ffmpeg").resolve(exe).toString());
        out.add(gameDir.resolve("ffmpeg").resolve("bin").resolve(exe).toString());
        if (isWindows()) {
            String local = System.getenv("LOCALAPPDATA");
            String programFiles = System.getenv("ProgramFiles");
            String programData = System.getenv("ProgramData");
            String userProfile = System.getenv("USERPROFILE");
            if (local != null) {
                out.add(Path.of(local, "Microsoft", "WinGet", "Links", "ffmpeg.exe").toString());
            }
            if (programFiles != null) {
                out.add(Path.of(programFiles, "ffmpeg", "bin", "ffmpeg.exe").toString());
            }
            if (programData != null) {
                out.add(Path.of(programData, "chocolatey", "bin", "ffmpeg.exe").toString());
            }
            if (userProfile != null) {
                out.add(Path.of(userProfile, "scoop", "shims", "ffmpeg.exe").toString());
            }
            out.add("C:\\ffmpeg\\bin\\ffmpeg.exe");
            out.add("C:\\ffmpeg\\ffmpeg.exe");
            out.add("C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe");
        }
        // Finally allow plain name lookup on PATH by ProcessBuilder.
        out.add(exe);
        return new ArrayList<>(out);
    }

    private static FfmpegInfo probe(String executable) {
        try {
            if (!executable.equals("ffmpeg") && !executable.equals("ffmpeg.exe")) {
                Path p = Path.of(executable);
                if (!Files.isRegularFile(p)) return null;
            }
            List<String> cmd = List.of(executable, "-hide_banner", "-version");
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    int lines = 0;
                    while ((line = br.readLine()) != null && lines++ < 3) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(line);
                    }
                } catch (Throwable ignored) {
                }
            }, "ReplayRollback-ffmpeg-probe");
            reader.setDaemon(true);
            reader.start();
            boolean done = p.waitFor(5, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                return null;
            }
            reader.join(1000);
            String out = sb.toString();
            if (p.exitValue() != 0 && !out.toLowerCase(Locale.ROOT).contains("ffmpeg version")) return null;
            String first = out.lines().findFirst().orElse("ffmpeg");
            String version = first.replaceFirst("(?i)^ffmpeg version\\s*", "").trim();
            int slash = version.indexOf(" Copyright");
            if (slash > 0) version = version.substring(0, slash).trim();
            if (version.length() > 48) version = version.substring(0, 45) + "...";
            if (version.isBlank()) version = "ffmpeg";
            return new FfmpegInfo(executable, version);
        } catch (Throwable t) {
            return null;
        }
    }

    private static final Pattern DSHOW_AUDIO = Pattern.compile("\"([^\"]+)\"\\s*\\(audio\\)");

    /** Lists DirectShow audio devices (Windows). Runs ffmpeg briefly; the command exits non-zero by design. */
    public static List<String> listDshowAudioDevices(FfmpegInfo info) {
        List<String> devices = new ArrayList<>();
        if (info == null) return devices;
        try {
            Process p = new ProcessBuilder(info.path(), "-hide_banner", "-list_devices", "true", "-f", "dshow", "-i", "dummy")
                    .redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line).append('\n');
                        if (sb.length() > 200_000) break;
                    }
                } catch (Throwable ignored) {
                }
            }, "ReplayRollback-dshow-list");
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(6, TimeUnit.SECONDS)) p.destroyForcibly();
            reader.join(1000);
            Matcher m = DSHOW_AUDIO.matcher(sb.toString());
            while (m.find()) {
                String name = m.group(1).trim();
                if (!name.isEmpty() && !devices.contains(name)) devices.add(name);
            }
        } catch (Throwable ignored) {
        }
        return devices;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
