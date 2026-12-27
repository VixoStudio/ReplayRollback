package dev.replayrollback.record;

import dev.replayrollback.audio.AudioCaptureSession;
import dev.replayrollback.capture.FrameCapture;
import dev.replayrollback.capture.RgbaFrame;
import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.media.ClipLibrary;
import dev.replayrollback.media.FfmpegCommands;
import dev.replayrollback.media.JpegCodec;
import dev.replayrollback.media.MovWriter;
import dev.replayrollback.util.FfmpegFinder;
import dev.replayrollback.util.FrameStats;
import dev.replayrollback.util.Lang;
import dev.replayrollback.util.Notifier;
import net.minecraft.client.MinecraftClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Continuous clip recorder. Pooled {@link RgbaFrame}s are captured by {@link FrameCapture} and
 * handed to a bounded queue (retain/release, no copies on the render thread). A dedicated writer
 * thread feeds ffmpeg's stdin (rawvideo RGBA) or encodes JPEG frames into the built-in .mov muxer.
 * When the writer falls behind, frames are dropped and counted instead of stalling rendering.
 */
public final class VideoRecorder {
    public enum State {IDLE, RECORDING, STOPPING}

    private static final Logger LOGGER = LoggerFactory.getLogger("replayrollback");
    private static final RgbaFrame SENTINEL = RgbaFrame.sentinel();
    private static final int QUEUE_CAPACITY = 8;

    private final ArrayBlockingQueue<RgbaFrame> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Deque<String> errTail = new ArrayDeque<>();

    private volatile State state = State.IDLE;
    private volatile boolean ffmpegEngine;
    private volatile File outputFile;
    private volatile int width;
    private volatile int height;
    private volatile int fps;
    private volatile long startedAtMs;
    private volatile long framesWritten;
    private volatile long droppedFrames;
    private volatile String failure;
    private volatile String lastError;
    private volatile boolean limitReached;
    private volatile RgbaFrame thumbFrame;
    private volatile Process process;
    private volatile Thread writerThread;
    private volatile Thread stopperThread;
    private volatile boolean stopping;
    private volatile long lastAcceptedAt;
    private volatile AudioCaptureSession audioSession;
    private volatile boolean loopbackActive;
    private volatile boolean dshowAudioActive;
    private volatile File stoppingAudioWav;
    private volatile String ffmpegPath;

    public State state() {
        return state;
    }

    public boolean isRecording() {
        return state == State.RECORDING;
    }

    public boolean isBusy() {
        return state != State.IDLE;
    }

    public boolean isFfmpeg() {
        return ffmpegEngine;
    }

    public File outputFile() {
        return outputFile;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int fps() {
        return fps;
    }

    public long elapsedMs() {
        return state == State.IDLE ? 0L : Math.max(0L, System.currentTimeMillis() - startedAtMs);
    }

    public long framesWritten() {
        return framesWritten;
    }

    public long droppedFrames() {
        return droppedFrames;
    }

    public String lastError() {
        return lastError;
    }

    public boolean isAudioActive() {
        return loopbackActive || dshowAudioActive;
    }

    public boolean isLoopbackAudio() {
        return loopbackActive;
    }

    /** Releases any frames still sitting in the queue (including sentinels). */
    private void drainQueueRelease() {
        RgbaFrame f;
        while ((f = queue.poll()) != null) {
            f.release();
        }
    }

    /**
     * Starts a recording. Returns true on success; on failure {@link #lastError()} holds a readable reason.
     */
    public synchronized boolean start(MinecraftClient client, FfmpegFinder.FfmpegInfo ffmpeg) {
        if (state != State.IDLE) return false;
        lastError = null;
        failure = null;
        droppedFrames = 0;
        framesWritten = 0;
        lastAcceptedAt = 0L;
        errTail.clear();
        drainQueueRelease();
        stopping = false;
        limitReached = false;
        RgbaFrame oldThumb = thumbFrame;
        thumbFrame = null;
        if (oldThumb != null) oldThumb.release();
        ModConfig cfg = ConfigManager.get();
        String engine = cfg.engine;
        boolean canFfmpeg = ffmpeg != null;
        boolean useFfmpeg;
        if ("builtin".equals(engine)) {
            useFfmpeg = false;
        } else if ("ffmpeg".equals(engine)) {
            if (!canFfmpeg) {
                lastError = Lang.tr("rr.notify.ffmpeg.missing_start");
                return false;
            }
            useFfmpeg = true;
        } else {
            useFfmpeg = canFfmpeg;
        }

        int[] size = FrameCapture.targetSize(client, cfg);
        if (size == null || size[0] < 16 || size[1] < 16) {
            lastError = Lang.tr("rr.notify.rec.no_world");
            return false;
        }
        int w = size[0];
        int h = size[1];
        int useFps = cfg.recFps;
        long now = System.currentTimeMillis();
        String label = (cfg.clipPrefix != null && !cfg.clipPrefix.isBlank()) ? cfg.clipPrefix : ClipLibrary.serverLabel();
        String ext = useFfmpeg ? cfg.format : "mov";
        File out = ClipLibrary.unique(label, ext, now);

        String rawMode = cfg.audioMode == null ? "system" : cfg.audioMode;
        String device = cfg.audioDevice == null ? "" : cfg.audioDevice.trim();
        boolean wantLoopback = "system".equals(rawMode);
        boolean audio = false; // ffmpeg DirectShow live input (mic / custom device)
        AudioCaptureSession session = null;
        boolean loopback = false;
        if (wantLoopback) {
            if (AudioCaptureSession.isSupported()) {
                session = AudioCaptureSession.start("rec", cfg.audioOutputDevice);
                loopback = session.isReady();
                if (!loopback) {
                    Notifier.error("rr.notify.audio.loopback_failed", shortReasonText(session.error()));
                }
            } else {
                Notifier.error("rr.notify.audio.loopback_unavailable");
            }
        } else if (!"off".equals(rawMode)) {
            if (useFfmpeg) {
                if (!device.isEmpty()) {
                    audio = true;
                } else {
                    Notifier.error("rr.notify.audio.no_device");
                }
            } else {
                Notifier.info("rr.notify.audio.builtin_silent");
            }
        }

        this.ffmpegEngine = useFfmpeg;
        this.outputFile = out;
        this.width = w;
        this.height = h;
        this.fps = useFps;
        this.startedAtMs = now;
        this.audioSession = session;
        this.loopbackActive = loopback;
        this.dshowAudioActive = audio;
        this.stoppingAudioWav = null;
        this.ffmpegPath = ffmpeg != null ? ffmpeg.path() : null;

        if (useFfmpeg) {
            List<String> cmd = FfmpegCommands.live(cfg, ffmpeg.path(), out, w, h, audio, device);
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(false);
                Process p = pb.start();
                this.process = p;
                Thread err = new Thread(() -> drainStderr(p), "ReplayRollback-ffmpeg-log");
                err.setDaemon(true);
                err.start();
                this.writerThread = new Thread(() -> runFfmpegWriter(p), "ReplayRollback-ffmpeg-writer");
                this.writerThread.setDaemon(true);
            } catch (Throwable t) {
                this.process = null;
                this.audioSession = null;
                this.loopbackActive = false;
                this.dshowAudioActive = false;
                if (session != null) session.closeAndDelete();
                lastError = Lang.tr("rr.notify.rec.start_failed", shortReason(t));
                LOGGER.warn("[ReplayRollback] ffmpeg start failed: {}", cmd, t);
                return false;
            }
        } else {
            this.process = null;
            this.writerThread = new Thread(() -> runMovWriter(out), "ReplayRollback-mov-writer");
            this.writerThread.setDaemon(true);
        }
        state = State.RECORDING;
        writerThread.start();
        String audioLabel = loopback ? " + " + Lang.tr("rr.audio.pc_suffix") : (audio ? " + AAC" : "");
        String engineLabel = useFfmpeg ? "ffmpeg" + audioLabel : "MJPEG (.mov)" + audioLabel;
        Notifier.info("rr.notify.rec.started", out.getName(), engineLabel, w + "x" + h + " " + useFps + " fps");
        if (!useFfmpeg && "auto".equals(engine) && !canFfmpeg) {
            Notifier.info("rr.notify.rec.builtin_fallback");
        }
        return true;
    }

    /**
     * Called from the render capture path. The recorder retains the pooled frame only when it is
     * accepted; the caller keeps its own reference and releases it afterwards.
     */
    public boolean offer(RgbaFrame frame, long nowMs) {
        if (state != State.RECORDING || frame == null || frame.isSentinel()) return false;
        if (frame.width() != width || frame.height() != height) {
            droppedFrames++;
            FrameStats.get().recordVideoDrop();
            return false;
        }
        // Capture may run faster than the recorder (e.g. ring buffer at 60 fps, recording at 30 fps).
        long interval = 1000L / Math.max(1, fps);
        if (nowMs - lastAcceptedAt < interval - 2L) return false;
        lastAcceptedAt = nowMs;
        frame.retain();
        if (!queue.offer(frame)) {
            frame.release();
            droppedFrames++;
            FrameStats.get().recordVideoDrop();
            return false;
        }
        // Keep the newest accepted frame alive until stop() to write the clip thumbnail without copying.
        frame.retain();
        RgbaFrame old = thumbFrame;
        thumbFrame = frame;
        if (old != null) old.release();
        return true;
    }

    public synchronized void step() {
        if (state != State.RECORDING) return;
        if (failure != null) {
            stopAsync();
            return;
        }
        if (limitReached) {
            stopAsync();
            Notifier.info("rr.notify.rec.limit_size");
            return;
        }
        ModConfig cfg = ConfigManager.get();
        if (cfg.maxRecMinutes > 0 && elapsedMs() >= cfg.maxRecMinutes * 60_000L) {
            stopAsync();
            Notifier.info("rr.notify.rec.limit", cfg.maxRecMinutes);
        }
    }

    /** Non-blocking stop: finalizes the clip on a background thread and shows a notification. */
    public synchronized void stopAsync() {
        if (state != State.RECORDING) return;
        state = State.STOPPING;
        stopping = true;
        Thread stopper = new Thread(() -> {
            finalizeLoopbackAudio();
            wakeWriter();
            finishStop(true);
        }, "ReplayRollback-rec-stopper");
        stopper.setDaemon(true);
        stopperThread = stopper;
        stopper.start();
    }

    /** Blocking stop used when the game is closing. */
    public void stopSync(long waitMs) {
        Thread stopper;
        boolean mine = false;
        synchronized (this) {
            if (state == State.RECORDING) {
                state = State.STOPPING;
                stopping = true;
                mine = true;
            }
            stopper = stopperThread;
        }
        if (mine) {
            finalizeLoopbackAudio();
            wakeWriter();
            finishStop(false);
        } else if (stopper != null) {
            try {
                stopper.join(waitMs);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void wakeWriter() {
        drainQueueRelease();
        queue.offer(SENTINEL);
    }

    /** Stops the WASAPI loopback helper first so the WAV is finalized before the writer closes. */
    private void finalizeLoopbackAudio() {
        AudioCaptureSession s = audioSession;
        if (s == null) return;
        File wav = s.stopAndFinalize(2000L);
        if (wav != null && wav.isFile()) stoppingAudioWav = wav;
    }

    private static String shortReasonText(String s) {
        if (s == null || s.isBlank()) return "?";
        return s.length() > 140 ? s.substring(0, 140) + "..." : s;
    }

    /**
     * Joins the writer, collects the process exit status, checks the output file, writes the thumbnail
     * and either notifies success or explains the failure. All retained frames are released here.
     */
    private void finishStop(boolean notify) {
        Thread w = writerThread;
        Process p = process;
        boolean ff = ffmpegEngine;
        File out = outputFile;
        long elapsed = elapsedMs();
        String name = out == null ? "" : out.getName();
        String error = failure;
        if (w != null) {
            try {
                w.join(25_000L);
                if (w.isAlive()) {
                    if (p != null) p.destroyForcibly();
                    w.interrupt();
                    w.join(2000L);
                    if (error == null) error = "writer timeout";
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        drainQueueRelease();
        if (ff && p != null) {
            try {
                if (!p.waitFor(45, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    p.waitFor(3, TimeUnit.SECONDS);
                    if (error == null) error = "ffmpeg timeout";
                }
                int exit = p.isAlive() ? -1 : p.exitValue();
                if (exit != 0) {
                    String ffErr = "ffmpeg exit " + exit + tailText();
                    if (error == null || error.contains("Broken pipe") || error.contains("Stream closed") || error.contains("Pipe")) {
                        error = ffErr;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (error == null) error = "interrupted";
            }
        }
        // For ffmpeg live recordings the loopback WAV was finalized separately: mux it now by
        // stream-copying video and encoding the PCM track to AAC. Failure keeps the silent clip.
        File wav = stoppingAudioWav;
        if (error == null && ff && loopbackActive && wav != null && wav.isFile() && out != null && out.isFile() && ffmpegPath != null) {
            File tmp = null;
            try {
                String ext = FfmpegCommands.extension(out);
                if (!ext.equals("mp4") && !ext.equals("mov") && !ext.equals("mkv")) ext = "mp4";
                tmp = new File(out.getParentFile(), out.getName() + ".mux." + ext);
                String muxErr = runTool(FfmpegCommands.muxAudio(ConfigManager.snapshot(), ffmpegPath, out, wav, tmp, ext), 240);
                if (muxErr == null && tmp.isFile() && tmp.length() > 0) {
                    java.nio.file.Files.move(tmp.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    LOGGER.info("[ReplayRollback] Muxed loopback audio into {}", out.getName());
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    if (tmp != null && tmp.exists()) tmp.delete();
                    LOGGER.warn("[ReplayRollback] Audio mux failed for {}: {}", out, muxErr);
                    if (notify) Notifier.info("rr.notify.audio.mux_failed");
                }
            } catch (Throwable t) {
                if (tmp != null) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
                LOGGER.warn("[ReplayRollback] Audio mux failed for {}", out, t);
                if (notify) Notifier.info("rr.notify.audio.mux_failed");
            }
        }
        long size = out != null && out.isFile() ? out.length() : 0L;
        if (error == null && size <= 0L) {
            error = framesWritten < 2 ? Lang.tr("rr.notify.rec.no_frames") : "empty file";
        }
        RgbaFrame tf = thumbFrame;
        thumbFrame = null;
        if (error == null) {
            writeThumbnail(out, tf);
            LOGGER.info("[ReplayRollback] Saved {} ({} frames, {} dropped, {} bytes) in {} ms engine={} | {}",
                    out, framesWritten, droppedFrames, size, elapsed, ff ? "ffmpeg" : "builtin-mov", FrameStats.get().compact());
            if (notify) {
                Notifier.success("rr.notify.rec.saved", name, Lang.duration(elapsed), Lang.size(size));
                long dropped = droppedFrames;
                if (dropped > 0) {
                    Notifier.info("rr.notify.rec.dropped", dropped);
                }
            }
        } else {
            lastError = error;
            if (out != null && out.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                File thumb = ClipLibrary.thumbnailFor(out);
                //noinspection ResultOfMethodCallIgnored
                thumb.delete();
            }
            LOGGER.warn("[ReplayRollback] Recording failed: {} (file={}, frames={}, size={})", error, out, framesWritten, size);
            if (notify) Notifier.error("rr.notify.rec.failed", error);
        }
        if (tf != null) tf.release();
        if (wav != null) {
            //noinspection ResultOfMethodCallIgnored
            wav.delete();
        }
        this.stoppingAudioWav = null;
        this.audioSession = null;
        this.loopbackActive = false;
        this.dshowAudioActive = false;
        this.process = null;
        this.writerThread = null;
        state = State.IDLE;
        if (ff && p != null) {
            try {
                p.getInputStream().close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void writeThumbnail(File out, RgbaFrame tf) {
        if (out == null || tf == null) return;
        try {
            JpegCodec codec = new JpegCodec();
            byte[] jpg = codec.encodeRgba(tf.data(), tf.width(), tf.height(), 0.8f);
            java.nio.file.Files.write(ClipLibrary.thumbnailFor(out).toPath(), jpg);
        } catch (Throwable ignored) {
        }
    }

    private void runMovWriter(File out) {
        long lastAt = 0L;
        boolean have = false;
        int count = 0;
        MovWriter writer = null;
        JpegCodec codec = new JpegCodec();
        float quality = ConfigManager.get().jpegQuality / 100f;
        RgbaFrame item = null;
        try {
            writer = new MovWriter(out, width, height, Math.max(64, fps * 60));
            while (true) {
                item = queue.take();
                if (item.isSentinel()) {
                    item.release();
                    item = null;
                    break;
                }
                long t0 = System.nanoTime();
                byte[] jpeg = codec.encodeRgba(item.data(), width, height, quality);
                long enc = System.nanoTime() - t0;
                FrameStats.get().recordEncode(enc);
                long at = item.timestampMs() != 0L ? item.timestampMs() : System.currentTimeMillis();
                int dur = have ? (int) Math.max(1L, Math.min(250L, at - lastAt)) : Math.max(1, 1000 / fps);
                writer.addJpeg(jpeg, dur);
                FrameStats.get().recordVideoFrame(System.nanoTime() - t0);
                lastAt = at;
                have = true;
                framesWritten = ++count;
                item.release();
                item = null;
                if (failure != null) break;
                if (writer.nearlyFull()) {
                    limitReached = true;
                    break;
                }
            }
            if (failure == null) {
                if (count == 0) {
                    failure = Lang.tr("rr.notify.rec.no_frames");
                    writer.abandon();
                } else {
                    File wav = stoppingAudioWav;
                    if (wav != null && wav.isFile()) {
                        try {
                            writer.addAudioWav(wav);
                        } catch (Throwable t) {
                            LOGGER.warn("[ReplayRollback] Built-in MOV audio mux failed", t);
                        }
                    }
                    writer.finish();
                }
            } else {
                writer.abandon();
            }
        } catch (Throwable t) {
            if (item != null) item.release();
            if (failure == null) {
                if (stopping) failure = "stopped";
                else failure = shortReason(t);
            }
            if (writer != null) {
                try {
                    writer.abandon();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void runFfmpegWriter(Process p) {
        int count = 0;
        RgbaFrame item = null;
        try (OutputStream os = p.getOutputStream()) {
            while (true) {
                item = queue.take();
                if (item.isSentinel()) {
                    item.release();
                    item = null;
                    break;
                }
                long t0 = System.nanoTime();
                os.write(item.data(), 0, width * height * 4);
                FrameStats.get().recordVideoFrame(System.nanoTime() - t0);
                framesWritten = ++count;
                item.release();
                item = null;
                if ((count & 7) == 0) os.flush();
            }
            os.flush();
        } catch (Throwable t) {
            if (item != null) item.release();
            if (failure == null && !(stopping && (t instanceof InterruptedException))) {
                failure = shortReason(t);
            }
        }
    }

    private void drainStderr(Process p) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                synchronized (errTail) {
                    errTail.addLast(line);
                    while (errTail.size() > 6) errTail.removeFirst();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private String tailText() {
        synchronized (errTail) {
            if (errTail.isEmpty()) return "";
            StringBuilder sb = new StringBuilder(": ");
            int i = 0;
            for (String line : errTail) {
                if (i++ > 0) sb.append(" | ");
                sb.append(line.length() > 90 ? line.substring(0, 90) + "..." : line);
            }
            return sb.toString();
        }
    }

    private static String shortReason(Throwable t) {
        String msg = t.getMessage();
        if (msg == null || msg.isBlank()) return t.getClass().getSimpleName();
        return msg.length() > 100 ? msg.substring(0, 100) : msg;
    }

    private static String runTool(List<String> cmd, long timeoutSec) {
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final Process proc = p;
            final StringBuilder log = new StringBuilder();
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        synchronized (log) {
                            if (log.length() > 3000) log.delete(0, log.length() - 1500);
                            log.append(line).append('\n');
                        }
                    }
                } catch (Throwable ignored) {
                }
            }, "ReplayRollback-mux-log");
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "timeout";
            }
            reader.join(1000);
            if (p.exitValue() != 0) {
                String tail = log.toString().trim();
                return tail.isEmpty() ? ("exit " + p.exitValue()) : (tail.length() > 240 ? tail.substring(tail.length() - 240) : tail);
            }
            return null;
        } catch (Throwable t) {
            if (p != null) p.destroyForcibly();
            return shortReason(t);
        }
    }
}
