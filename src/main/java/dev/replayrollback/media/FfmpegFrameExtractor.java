package dev.replayrollback.media;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/**
 * Extracts a bounded preview index (JPEG frames at a fixed rate) and an optional PCM WAV audio track
 * from arbitrary clips using ffmpeg. Frames are decoded natively later by {@link ExtractedFrameSource}.
 */
public final class FfmpegFrameExtractor {
    public static final double PREVIEW_FPS = 24.0;
    public static final int PREVIEW_MAX_WIDTH = 800;

    private FfmpegFrameExtractor() {
    }

    /** Creates a clean temporary working folder for a clip. */
    public static File prepareDir(File clip) throws IOException {
        String base = System.getProperty("java.io.tmpdir", ".");
        String clean = ClipLibrary.sanitize(clip.getName()) + "_" + Long.toHexString(clip.length()) + "_" + Long.toHexString(clip.lastModified());
        File dir = new File(new File(base, "replayrollback-viewer"), clean).getCanonicalFile();
        String tmpRoot = new File(base, "replayrollback-viewer").getCanonicalPath();
        if (!dir.getPath().startsWith(tmpRoot)) throw new IOException("Invalid viewer work folder");
        deleteRecursively(dir);
        if (!dir.mkdirs()) throw new IOException("Could not create work folder: " + dir);
        return dir;
    }

    public static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursively(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /**
     * Runs ffmpeg to extract up to {@link #PREVIEW_FPS} fps preview frames scaled to at most
     * {@link #PREVIEW_MAX_WIDTH} px wide.
     *
     * @return number of extracted frames
     */
    public static int extractFrames(String ffmpeg, File input, File dir, IntConsumer progress) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpeg);
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-y");
        cmd.add("-i");
        cmd.add(input.getAbsolutePath());
        cmd.add("-vf");
        cmd.add(String.format(Locale.ROOT, "fps=%.3f,scale=w='min(%d,iw)':h=-2", PREVIEW_FPS, PREVIEW_MAX_WIDTH));
        cmd.add("-q:v");
        cmd.add("3");
        cmd.add(new File(dir, "f_%06d.jpg").getAbsolutePath());
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        StringBuilder log = new StringBuilder();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    synchronized (log) {
                        if (log.length() < 4000) log.append(line).append('\n');
                    }
                }
            } catch (Throwable ignored) {
            }
        }, "ReplayRollback-viewer-log");
        reader.setDaemon(true);
        reader.start();
        try {
            while (!p.waitFor(150, TimeUnit.MILLISECONDS)) {
                if (progress != null) progress.accept(countFrames(dir));
            }
            reader.join(1000);
            if (p.exitValue() != 0) {
                String tail = log.toString().trim();
                if (tail.length() > 180) tail = tail.substring(tail.length() - 180);
                throw new IOException("ffmpeg exit " + p.exitValue() + (tail.isEmpty() ? "" : ": " + tail));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            throw new IOException("interrupted");
        }
        int count = countFrames(dir);
        if (count == 0) throw new IOException("ffmpeg produced no preview frames");
        if (progress != null) progress.accept(count);
        return count;
    }

    /** Extracts the audio track as PCM WAV; returns null when the clip has no usable audio track. */
    public static File extractAudio(String ffmpeg, File input, File dir) {
        try {
            List<String> cmd = List.of(ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", input.getAbsolutePath(),
                    "-vn", "-ac", "2", "-ar", "44100", "-c:a", "pcm_s16le", new File(dir, "audio.wav").getAbsolutePath());
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                while (br.readLine() != null) {
                    // drain
                }
            }
            if (!p.waitFor(25, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            File wav = new File(dir, "audio.wav");
            return p.exitValue() == 0 && wav.isFile() && wav.length() > 44 ? wav : null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static int countFrames(File dir) {
        File[] files = dir.listFiles((d, name) -> name.startsWith("f_") && name.endsWith(".jpg"));
        return files == null ? 0 : files.length;
    }
}
