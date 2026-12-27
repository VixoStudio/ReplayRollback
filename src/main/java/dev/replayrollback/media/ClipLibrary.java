package dev.replayrollback.media;

import dev.replayrollback.config.ConfigManager;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Clips folder helpers: listing, thumbnails, safe deletion and unique file names. */
public final class ClipLibrary {
    private static final Logger LOGGER = LoggerFactory.getLogger("replayrollback");
    public static final String[] MEDIA_EXT = {"mp4", "mov", "mkv", "webm", "avi"};

    public record Clip(File file, String name, long size, long modified, long durationMs, boolean ownMov, long frames, boolean hasAudio) {
        public boolean knownDuration() {
            return durationMs > 0;
        }
    }

    private record CachedThumb(long stamp, BufferedImage image) {
    }

    private static final Map<String, CachedThumb> THUMBS = new HashMap<>();

    private ClipLibrary() {
    }

    public static File gameDir() {
        try {
            return FabricLoader.getInstance().getGameDir().toFile();
        } catch (Throwable t) {
            return new File(".");
        }
    }

    public static File dir() {
        String configured = ConfigManager.get().clipsDir;
        if (configured == null || configured.isBlank()) configured = "clips";
        Path p = Path.of(configured.trim());
        if (!p.isAbsolute()) p = gameDir().toPath().resolve(p);
        return p.normalize().toFile();
    }

    public static File ensureDir() {
        File dir = dir();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            // Parent may be readonly; fall back to gameDir/clips once.
            File fallback = new File(gameDir(), "clips");
            if (!fallback.isDirectory()) fallback.mkdirs();
            return fallback;
        }
        return dir;
    }

    public static String sanitize(String raw) {
        if (raw == null) return "clip";
        StringBuilder sb = new StringBuilder();
        String input = raw.trim();
        for (int i = 0; i < input.length() && sb.length() < 36; i++) {
            char c = input.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '-' || c == '_') sb.append(c);
            else if (c == ' ' || c == '.') sb.append('_');
        }
        String out = sb.toString().replaceAll("_+", "_").replaceAll("^_+|_+$", "");
        return out.isEmpty() ? "clip" : out;
    }

    /** Keeps a folder setting usable as a path: relative to the game dir or absolute, no control characters. */
    public static String sanitizePath(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replace('\\', '/');
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 150; i++) {
            char c = s.charAt(i);
            if (c < 32) continue;
            if (c == ':' && i != 1) continue;
            if ("*?\"<>|".indexOf(c) >= 0) continue;
            sb.append(c);
        }
        String out = sb.toString().replaceAll("/+", "/");
        while (out.contains("..")) out = out.replace("..", ".");
        while (out.endsWith("/") && out.length() > 1) out = out.substring(0, out.length() - 1);
        return out.trim();
    }

    public static String stamp(long timeMs) {
        return new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(new Date(timeMs));
    }

    /** Returns a new non-existing file in the clips folder using the default timestamped name. */
    public static File unique(String label, String ext, long timeMs) {
        File dir = ensureDir();
        String base = sanitize(label) + "_" + stamp(timeMs);
        File f = new File(dir, base + "." + ext);
        for (int i = 2; f.exists() && i < 1000; i++) {
            f = new File(dir, base + "_" + i + "." + ext);
        }
        return f;
    }

    /** Returns a new non-existing file using a custom sanitized name (no timestamp suffix). */
    public static File uniqueName(String customName, String ext) {
        File dir = ensureDir();
        String base = sanitize(customName);
        File f = new File(dir, base + "." + ext);
        for (int i = 2; f.exists() && i < 1000; i++) {
            f = new File(dir, base + "_" + i + "." + ext);
        }
        return f;
    }

    public static String serverLabel() {
        try {
            var client = net.minecraft.client.MinecraftClient.getInstance();
            if (client != null && client.getCurrentServerEntry() != null && client.getCurrentServerEntry().address != null) {
                return "srv_" + sanitize(client.getCurrentServerEntry().address);
            }
            if (client != null && client.isInSingleplayer()) return "world";
        } catch (Throwable ignored) {
        }
        return "clip";
    }

    public static String label(String prefix, String kind) {
        String p = ConfigManager.get().clipPrefix == null ? "" : ConfigManager.get().clipPrefix.trim();
        if (!p.isEmpty()) return p;
        return kind;
    }

    public static File thumbnailFor(File clip) {
        String name = clip.getName();
        int dot = name.lastIndexOf('.');
        String base = dot >= 0 ? name.substring(0, dot) : name;
        return new File(clip.getParentFile(), base + ".jpg");
    }

    public static File markersFor(File clip) {
        return new File(clip.getAbsolutePath() + ".markers");
    }

    public static List<Clip> list(int max) {
        File dir = dir();
        File[] files = dir.listFiles();
        List<Clip> out = new ArrayList<>();
        if (files == null) return out;
        for (File f : files) {
            if (!f.isFile()) continue;
            String lower = f.getName().toLowerCase(Locale.ROOT);
            boolean media = false;
            for (String e : MEDIA_EXT) {
                if (lower.endsWith("." + e)) {
                    media = true;
                    break;
                }
            }
            if (!media) continue;
            long duration = MediaInfo.durationMs(f);
            boolean ownMov = false;
            boolean hasAudio = false;
            long frames = 0;
            if (lower.endsWith(".mov")) {
                MovFile mf = MovFile.read(f);
                if (mf.valid()) {
                    duration = mf.durationMs;
                    frames = mf.frames();
                    ownMov = true;
                    hasAudio = mf.hasAudio;
                }
            }
            out.add(new Clip(f, f.getName(), f.length(), f.lastModified(), duration, ownMov, frames, hasAudio));
        }
        out.sort(Comparator.comparingLong(Clip::modified).reversed());
        if (out.size() > max) return new ArrayList<>(out.subList(0, max));
        return out;
    }

    public static long totalSize() {
        long total = 0;
        for (Clip c : list(500)) total += c.size();
        return total;
    }

    public static boolean isInsideClips(File file) {
        try {
            File dir = dir().getCanonicalFile();
            File f = file.getCanonicalFile();
            return f.getParentFile() != null && f.getParentFile().equals(dir);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean delete(Clip clip) {
        File f = clip.file();
        if (!f.isFile() || !isInsideClips(f)) return false;
        String lower = f.getName().toLowerCase(Locale.ROOT);
        boolean media = false;
        for (String e : MEDIA_EXT) {
            if (lower.endsWith("." + e)) {
                media = true;
                break;
            }
        }
        if (!media) return false;
        File thumb = thumbnailFor(f);
        File markers = markersFor(f);
        File sideAudio = new File(f.getParentFile(), stripExt(f.getName()) + ".wav");
        boolean ok = false;
        for (int attempt = 0; attempt < 3 && !ok; attempt++) {
            ok = f.delete();
            if (!ok && f.exists()) {
                // Read-only files and short-lived AV scanner locks fail on Windows: clear the
                // read-only bit, give the lock a moment to clear, then retry.
                //noinspection ResultOfMethodCallIgnored
                f.setWritable(true);
                try {
                    Thread.sleep(attempt == 0 ? 15L : 60L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (ok) {
            //noinspection ResultOfMethodCallIgnored
            thumb.delete();
            //noinspection ResultOfMethodCallIgnored
            markers.delete();
            //noinspection ResultOfMethodCallIgnored
            sideAudio.delete();
            THUMBS.remove(f.getAbsolutePath());
        }
        return ok;
    }

    private static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * Opens a file or folder in the system default application. Works reliably with spaces and
     * non-ASCII paths (Explorer / open / xdg-open) and reports failures instead of hiding them.
     */
    public static boolean openFile(File file) {
        return shellOpen(file, false);
    }

    /** Opens Explorer/Finder/file manager with the given file selected (highlights it). */
    public static boolean revealFile(File file) {
        return shellOpen(file, true);
    }

    public static boolean openFolderPath(File dir) {
        if (dir == null) return false;
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return shellOpen(dir, false);
    }

    public static boolean openFolder() {
        return openFolderPath(ensureDir());
    }

    private static boolean shellOpen(File file, boolean select) {
        if (file == null) return false;
        try {
            File abs = file.getAbsoluteFile();
            if (!abs.exists()) return false;
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            ProcessBuilder pb;
            if (os.contains("win")) {
                pb = select
                        ? new ProcessBuilder("explorer.exe", "/select," + abs.getPath())
                        : new ProcessBuilder("explorer.exe", abs.getPath());
            } else if (os.contains("mac")) {
                pb = select ? new ProcessBuilder("open", "-R", abs.getPath()) : new ProcessBuilder("open", abs.getPath());
            } else {
                File target = select && !abs.isDirectory() ? abs.getParentFile() : abs;
                pb = new ProcessBuilder("xdg-open", target == null ? abs.getPath() : target.getPath());
            }
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            pb.start();
            return true;
        } catch (Throwable t) {
            LOGGER.warn("[ReplayRollback] Could not open {} in the system file manager: {}", file, t.toString());
            return false;
        }
    }

    /** Loads (and caches) the sidecar JPEG thumbnail, or null when it is missing/broken. */
    public static BufferedImage thumbnail(Clip clip) {
        File thumb = thumbnailFor(clip.file());
        if (!thumb.isFile()) return null;
        String key = thumb.getAbsolutePath();
        long stamp = thumb.lastModified();
        CachedThumb cached = THUMBS.get(key);
        if (cached != null && cached.stamp == stamp) return cached.image;
        try {
            BufferedImage img = ImageIO.read(thumb);
            if (img != null) {
                THUMBS.put(key, new CachedThumb(stamp, img));
                if (THUMBS.size() > 80) THUMBS.clear();
                return img;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static void invalidateThumbs() {
        THUMBS.clear();
    }
}
