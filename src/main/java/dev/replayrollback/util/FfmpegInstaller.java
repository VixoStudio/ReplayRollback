package dev.replayrollback.util;

import dev.replayrollback.config.ConfigManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Downloads a portable Windows ffmpeg build (static release zip) into the instance config folder
 * when no ffmpeg is installed. Runs once in the background; failures are reported in chat and the
 * built-in Motion JPEG recorder keeps working.
 */
public final class FfmpegInstaller {
    private static final Logger LOGGER = LoggerFactory.getLogger("replayrollback");
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static final String[] URLS = {
            "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip",
            "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip"
    };

    private FfmpegInstaller() {
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    public static File managedDir() {
        return ConfigManager.configDir().resolve("replayrollback-ffmpeg").toFile();
    }

    public static File managedExe() {
        return new File(managedDir(), isWindows() ? "ffmpeg.exe" : "ffmpeg");
    }

    public static boolean isRunning() {
        return RUNNING.get();
    }

    /** Starts the background download/extraction; safe to call repeatedly and never blocks the caller. */
    public static void installAsync(boolean userAsked) {
        if (!isWindows()) {
            if (userAsked) Notifier.error("rr.notify.ffmpeg.install_unsupported");
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            if (userAsked) Notifier.info("rr.notify.ffmpeg.install_running");
            return;
        }
        Thread t = new Thread(() -> {
            try {
                if (!userAsked) {
                    // Automatic install waits a few seconds so game startup stays light.
                    try {
                        Thread.sleep(4000L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                FfmpegFinder.FfmpegInfo again = FfmpegFinder.resolve(true);
                if (again != null) {
                    if (userAsked) Notifier.success("rr.notify.ffmpeg.found", again.path(), again.version());
                    return;
                }
                LOGGER.info("[ReplayRollback] ffmpeg not found; installing a portable build into {}", managedDir());
                if (userAsked || ConfigManager.get().ffmpegAutoInstall) {
                    Notifier.info("rr.notify.ffmpeg.install_start");
                }
                File exe = downloadAndExtract();
                if (exe == null || !exe.isFile() || exe.length() < 500_000L) {
                    throw new IOException("ffmpeg.exe was not found in the downloaded archive");
                }
                FfmpegFinder.invalidate();
                FfmpegFinder.FfmpegInfo info = FfmpegFinder.resolve(true);
                if (info == null) throw new IOException("downloaded ffmpeg could not be started");
                LOGGER.info("[ReplayRollback] Portable ffmpeg installed: {} ({})", info.path(), info.version());
                Notifier.success("rr.notify.ffmpeg.install_done", info.version());
            } catch (Throwable err) {
                String reason = err.getMessage() == null ? err.getClass().getSimpleName() : err.getMessage();
                if (reason.length() > 140) reason = reason.substring(0, 140) + "...";
                LOGGER.warn("[ReplayRollback] Automatic ffmpeg installation failed: {}", reason);
                Notifier.error("rr.notify.ffmpeg.install_failed", reason);
            } finally {
                RUNNING.set(false);
            }
        }, "ReplayRollback-ffmpeg-install");
        t.setDaemon(true);
        try {
            t.setPriority(Thread.MIN_PRIORITY);
        } catch (Throwable ignored) {
        }
        t.start();
    }

    private static File downloadAndExtract() throws Exception {
        File dir = managedDir();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File zip = new File(dir, "ffmpeg-download.zip");
        File tmpExe = new File(dir, "ffmpeg.exe.tmp");
        Exception last = null;
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20))
                .build();
        for (String url : URLS) {
            try {
                LOGGER.info("[ReplayRollback] Downloading ffmpeg: {}", url);
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofMinutes(10))
                        .header("User-Agent", "ReplayRollback/1.0 (ffmpeg auto-install)")
                        .GET().build();
                HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (resp.statusCode() / 100 != 2) {
                    try (InputStream ignored = resp.body()) {
                    }
                    throw new IOException("HTTP " + resp.statusCode());
                }
                try (InputStream in = resp.body(); FileOutputStream out = new FileOutputStream(zip)) {
                    byte[] buf = new byte[1 << 16];
                    long total = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        total += n;
                    }
                    if (total < 1_000_000L) throw new IOException("download too small (" + total + " bytes)");
                }
                extractFfmpeg(zip, tmpExe);
                //noinspection ResultOfMethodCallIgnored
                zip.delete();
                if (!tmpExe.isFile() || tmpExe.length() < 500_000L) throw new IOException("archive has no ffmpeg.exe");
                File target = managedExe();
                try {
                    Files.move(tmpExe.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException locked) {
                    Files.move(tmpExe.toPath(), target.toPath());
                }
                return target;
            } catch (Exception e) {
                last = e;
                LOGGER.warn("[ReplayRollback] ffmpeg download source failed ({}): {}", url, e.toString());
                //noinspection ResultOfMethodCallIgnored
                zip.delete();
                //noinspection ResultOfMethodCallIgnored
                tmpExe.delete();
            }
        }
        throw last == null ? new IOException("no download sources") : last;
    }

    private static void extractFfmpeg(File zip, File target) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(zip.toPath()))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                if (!e.isDirectory() && name.endsWith("/bin/ffmpeg.exe")) {
                    try (FileOutputStream out = new FileOutputStream(target)) {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = zin.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    return;
                }
            }
        }
        throw new IOException("bin/ffmpeg.exe not found in archive");
    }
}
