package dev.replayrollback.record;

import dev.replayrollback.audio.AudioCaptureSession;
import dev.replayrollback.audio.WavUtil;
import dev.replayrollback.capture.RgbaFrame;
import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.media.ClipLibrary;
import dev.replayrollback.media.ClipTrimmer;
import dev.replayrollback.media.FfmpegCommands;
import dev.replayrollback.media.JpegCodec;
import dev.replayrollback.media.MediaInfo;
import dev.replayrollback.media.MovWriter;
import dev.replayrollback.util.FfmpegFinder;
import dev.replayrollback.util.Lang;
import dev.replayrollback.util.Notifier;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Central coordinator for frame consumers (continuous recorder, instant-replay ring, PNG photo),
 * background clip saving/trimming and world-join automation.
 */
public final class RecordingManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("replayrollback");
    private static final RecordingManager INSTANCE = new RecordingManager();

    private final ReplayBuffer ring = new ReplayBuffer();
    private final VideoRecorder video = new VideoRecorder();
    private final ExecutorService saver = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ReplayRollback-saver");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean photoRequested;
    private volatile boolean savingRing;
    private volatile long savingSince;
    private volatile List<String> dshowDevices = List.of();
    private volatile AudioCaptureSession replayAudio;
    private volatile boolean replayAudioStarting;
    private volatile String replayAudioError = "";
    private volatile String replayAudioDevice = "";
    private volatile long replayAudioRetryAfterMs;
    private volatile String replayAudioLastLoggedError = "";
    private volatile List<String> loopbackDevices = List.of();
    private final AtomicBoolean loopbackScanning = new AtomicBoolean();
    private volatile long loopbackScanAtMs;
    private volatile ClientWorld lastWorld;

    private RecordingManager() {
    }

    public static RecordingManager get() {
        return INSTANCE;
    }

    public ReplayBuffer ring() {
        return ring;
    }

    public VideoRecorder video() {
        return video;
    }

    public boolean isSavingRing() {
        return savingRing;
    }

    public List<String> dshowDevices() {
        return dshowDevices;
    }

    // ------------------------------------------------------------------ whole-PC loopback audio (all mods)

    public boolean replayAudioReady() {
        AudioCaptureSession s = replayAudio;
        return s != null && s.isReady();
    }

    public boolean replayAudioStarting() {
        return replayAudioStarting;
    }

    public String replayAudioError() {
        AudioCaptureSession s = replayAudio;
        return s != null && !s.isReady() ? s.error() : replayAudioError;
    }

    /** True when the current audio mode captures through our bundled loopback helper. */
    public static boolean usesLoopback(ModConfig cfg) {
        return cfg != null && "system".equals(cfg.audioMode) && AudioCaptureSession.isSupported();
    }

    private static String cleanDevice(String name) {
        return name == null ? "" : name.trim();
    }

    public List<String> loopbackDevices() {
        return loopbackDevices;
    }

    public String replayAudioDeviceName() {
        AudioCaptureSession s = replayAudio;
        if (s != null && s.isReady()) return s.deviceName();
        return replayAudioDevice;
    }

    /** Enumerates playback devices available for whole-PC loopback capture. */
    public void scanLoopbackDevices() {
        scanLoopbackDevices(true);
    }

    public void scanLoopbackDevices(boolean announce) {
        if (!loopbackScanning.compareAndSet(false, true)) return;
        loopbackScanAtMs = System.currentTimeMillis();
        Thread t = new Thread(() -> {
            try {
                List<String> list = AudioCaptureSession.listLoopbackDevices();
                loopbackDevices = List.copyOf(list);
                if (announce) {
                    if (list.isEmpty()) Notifier.error("rr.notify.audio.outputs_none");
                    else Notifier.success("rr.notify.audio.outputs_found", list.size(), String.join(", ", list));
                }
            } finally {
                loopbackScanning.set(false);
            }
        }, "ReplayRollback-audio-list");
        t.setDaemon(true);
        t.start();
    }

    /** Restarts the replay loopback capture (used after changing the sound output device). */
    public void restartReplayAudio() {
        stopReplayAudio();
        replayAudioRetryAfterMs = 0L;
        replayAudioLastLoggedError = "";
        startReplayAudioIfNeeded();
    }

    /** Records ~1 s from the selected source and reports the peak level. */
    public void testAudioAsync() {
        ModConfig cfg = ConfigManager.snapshot();
        String mode = cfg.audioMode == null ? "system" : cfg.audioMode;
        if ("off".equals(mode)) {
            Notifier.info("rr.notify.audio.test_off");
            return;
        }
        String wantDevice = cleanDevice(cfg.audioOutputDevice);
        Notifier.info("rr.notify.audio.testing");
        saver.execute(() -> {
            try {
                if ("system".equals(mode)) {
                    if (!AudioCaptureSession.isSupported()) {
                        Notifier.error("rr.notify.audio.loopback_unavailable");
                        return;
                    }
                    AudioCaptureSession s = AudioCaptureSession.start("test", wantDevice);
                    if (!s.isReady()) {
                        String err = s.error();
                        s.closeAndDelete();
                        Notifier.error("rr.notify.audio.loopback_failed", err == null || err.isBlank() ? "?" : err);
                        return;
                    }
                    try {
                        Thread.sleep(900L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    byte[] pcm = s.readLast(800L, true);
                    String actual = s.deviceName();
                    s.closeAndDelete();
                    int peak = WavUtil.peakPermille(pcm);
                    if (peak > 0) Notifier.success("rr.notify.audio.test_ok", actual.isEmpty() ? "default" : actual, Math.max(1, peak / 10));
                    else Notifier.info("rr.notify.audio.test_silent", actual.isEmpty() ? "default" : actual);
                } else {
                    FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve();
                    if (ff == null) {
                        Notifier.error("rr.notify.ffmpeg.missing");
                        return;
                    }
                    String dev = cfg.audioDevice == null ? "" : cfg.audioDevice.trim();
                    if (dev.isEmpty()) {
                        Notifier.error("rr.notify.audio.no_device");
                        return;
                    }
                    File tmp = File.createTempFile("rr-audio-test-", ".wav");
                    try {
                        List<String> cmd = new ArrayList<>();
                        cmd.add(ff.path());
                        cmd.add("-hide_banner");
                        cmd.add("-loglevel");
                        cmd.add("error");
                        cmd.add("-y");
                        cmd.add("-f");
                        cmd.add("dshow");
                        cmd.add("-i");
                        cmd.add("audio=" + dev.replace("\"", ""));
                        cmd.add("-t");
                        cmd.add("1");
                        cmd.add("-ac");
                        cmd.add("2");
                        cmd.add("-ar");
                        cmd.add("48000");
                        cmd.add("-c:a");
                        cmd.add("pcm_s16le");
                        cmd.add(tmp.getAbsolutePath());
                        String err = runTool(cmd, 15);
                        if (err != null) {
                            Notifier.error("rr.notify.audio.test_device_failed", err);
                            return;
                        }
                        WavUtil.Info info = WavUtil.readInfo(tmp);
                        byte[] pcm = WavUtil.readPcm(tmp, 0, Math.max(1L, info.durationMs()), false);
                        int peak = WavUtil.peakPermille(pcm);
                        if (peak > 0) Notifier.success("rr.notify.audio.test_ok", dev, Math.max(1, peak / 10));
                        else Notifier.info("rr.notify.audio.test_silent", dev);
                    } finally {
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                    }
                }
            } catch (Throwable t) {
                Notifier.error("rr.notify.audio.test_device_failed", shortReason(t));
            }
        });
    }

    private void startReplayAudioIfNeeded() {
        ModConfig cfg = ConfigManager.get();
        if (!cfg.replayEnabled || !usesLoopback(cfg)) return;
        if (System.currentTimeMillis() < replayAudioRetryAfterMs) return;
        String wantDevice = cleanDevice(cfg.audioOutputDevice);
        AudioCaptureSession cur = replayAudio;
        if (cur != null && cur.isReady() && wantDevice.equals(replayAudioDevice)) return;
        synchronized (this) {
            if (replayAudioStarting || System.currentTimeMillis() < replayAudioRetryAfterMs) return;
            cur = replayAudio;
            if (cur != null && cur.isReady() && wantDevice.equals(replayAudioDevice)) return;
            if (cur != null) {
                // Device changed or helper died: drop the old session before starting a new one.
                replayAudio = null;
                AudioCaptureSession old = cur;
                Thread closer = new Thread(old::closeAndDelete, "ReplayRollback-audio-close");
                closer.setDaemon(true);
                closer.start();
            }
            replayAudioStarting = true;
            replayAudioError = "";
            final String deviceAtStart = wantDevice;
            Thread t = new Thread(() -> {
                AudioCaptureSession s = AudioCaptureSession.start("replay", deviceAtStart);
                synchronized (RecordingManager.this) {
                    replayAudioStarting = false;
                    ModConfig live = ConfigManager.get();
                    boolean keep = live.replayEnabled && usesLoopback(live) && lastWorld != null
                            && cleanDevice(live.audioOutputDevice).equals(deviceAtStart);
                    if (s.isReady() && keep) {
                        AudioCaptureSession old = replayAudio;
                        replayAudio = s;
                        replayAudioDevice = deviceAtStart;
                        replayAudioError = "";
                        replayAudioRetryAfterMs = 0L;
                        replayAudioLastLoggedError = "";
                        LOGGER.info("[ReplayRollback] Loopback capture: {} (requested '{}')", s.deviceName(), deviceAtStart);
                        if (!deviceAtStart.isEmpty() && !deviceAtStart.equalsIgnoreCase(s.deviceName())) {
                            LOGGER.warn("[ReplayRollback] Requested playback device '{}' was not found; capturing '{}' instead",
                                    deviceAtStart, s.deviceName());
                        }
                        if (old != null) old.closeAndDelete();
                    } else {
                        if (!s.isReady()) {
                            String err = s.error();
                            replayAudioError = err;
                            // Back off so a missing endpoint never spawns a helper every tick.
                            replayAudioRetryAfterMs = System.currentTimeMillis() + 5000L;
                            if (!err.equals(replayAudioLastLoggedError)) {
                                replayAudioLastLoggedError = err;
                                LOGGER.warn("[ReplayRollback] Loopback capture failed (requested '{}'): {}", deviceAtStart, err);
                            }
                        }
                        s.closeAndDelete();
                    }
                }
            }, "ReplayRollback-audio-start");
            t.setDaemon(true);
            t.start();
        }
    }

    private void stopReplayAudio() {
        stopReplayAudio(false);
    }

    private void stopReplayAudio(boolean blocking) {
        AudioCaptureSession s;
        synchronized (this) {
            s = replayAudio;
            replayAudio = null;
            replayAudioDevice = "";
            replayAudioError = "";
        }
        if (s == null) return;
        if (blocking) {
            s.closeAndDelete();
        } else {
            Thread t = new Thread(s::closeAndDelete, "ReplayRollback-audio-stop");
            t.setDaemon(true);
            t.start();
        }
    }

    /**
     * Waits briefly for the replay loopback session and returns the newest {@code spanMs} of audio.
     * {@code delayMs} is how long ago the matching video frames were captured, so the audio window
     * ends at the same moment even when the background saver was busy with an earlier job.
     */
    private byte[] readReplayAudioFor(long spanMs, long delayMs) {
        ModConfig cfg = ConfigManager.get();
        if (!usesLoopback(cfg)) return null;
        long deadline = System.currentTimeMillis() + 1400L;
        while (System.currentTimeMillis() < deadline) {
            AudioCaptureSession s = replayAudio;
            if (s != null && s.isReady()) {
                return readAudioWindow(s, spanMs, delayMs);
            }
            if (!replayAudioStarting && s == null) {
                startReplayAudioIfNeeded();
                if (!replayAudioStarting) break;
            }
            try {
                Thread.sleep(40L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        AudioCaptureSession s = replayAudio;
        if (s != null && s.isReady()) {
            return readAudioWindow(s, spanMs, delayMs);
        }
        return null;
    }

    private static byte[] readAudioWindow(AudioCaptureSession s, long spanMs, long delayMs) {
        try {
            long endMs = Math.max(0L, s.availableMs() - Math.max(0L, delayMs));
            byte[] pcm = WavUtil.readWindowMs(s.wavFile(), endMs, spanMs, true);
            return pcm != null && pcm.length > 0 ? pcm : null;
        } catch (Throwable t) {
            byte[] pcm = s.readLast(spanMs, true);
            return pcm != null && pcm.length > 0 ? pcm : null;
        }
    }

    // ------------------------------------------------------------------ capture path (render thread)

    /** Target capture frame rate requested by active consumers (0 = none). */
    public int desiredFps() {
        ModConfig cfg = ConfigManager.get();
        int fps = 0;
        if (video.state() == VideoRecorder.State.RECORDING) fps = Math.max(fps, cfg.recFps);
        // Do not encode replay ring frames while a menu/viewer is open: keeps the UI responsive.
        if (cfg.replayEnabled && !ring.isPaused() && !isScreenOpen()) fps = Math.max(fps, cfg.replayFps);
        return fps;
    }

    private static boolean isScreenOpen() {
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            return client != null && client.currentScreen != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean wantsPhoto() {
        return photoRequested;
    }

    /** Cancels a pending PNG capture (capture failed or became unavailable). */
    public void cancelPhoto() {
        photoRequested = false;
    }

    /**
     * Hand-off of one captured pooled frame. Consumers retain the frame when they accept it; the
     * producer reference is released here, so no pixel copy is made on the render thread.
     */
    public void onCaptured(RgbaFrame frame, long nowMs) {
        if (frame == null || frame.isSentinel()) return;
        ModConfig cfg = ConfigManager.get();
        try {
            if (video.state() == VideoRecorder.State.RECORDING) {
                video.offer(frame, nowMs);
            }
            if (cfg.replayEnabled && !ring.isPaused() && !isScreenOpen()) {
                ring.offer(frame, nowMs);
            }
            if (photoRequested) {
                photoRequested = false;
                final int w = frame.width();
                final int h = frame.height();
                final long stamp = System.currentTimeMillis();
                frame.retain();
                try {
                    saver.execute(() -> {
                        File out = ClipLibrary.unique("photo", "png", stamp);
                        try {
                            JpegCodec.writePng(frame.data(), w, h, out);
                            dev.replayrollback.util.FrameStats.get().recordPhoto();
                            Notifier.success("rr.notify.photo.saved", out.getName(), w + "x" + h);
                        } catch (Throwable t) {
                            Notifier.error("rr.notify.photo.failed", shortReason(t));
                        } finally {
                            frame.release();
                        }
                    });
                } catch (Throwable rejected) {
                    frame.release();
                    Notifier.error("rr.notify.photo.failed", "saver busy");
                }
            }
        } finally {
            frame.release();
        }
    }

    // ------------------------------------------------------------------ user actions

    public boolean startVideo(MinecraftClient client) {
        if (video.isRecording()) {
            video.stopAsync();
            return true;
        }
        if (video.isBusy()) {
            Notifier.info("rr.notify.rec.stopping");
            return false;
        }
        if (client == null || client.world == null || client.player == null) {
            Notifier.error("rr.notify.rec.no_world");
            return false;
        }
        FfmpegFinder.FfmpegInfo ffmpeg = FfmpegFinder.resolve();
        boolean ok = video.start(client, ffmpeg);
        if (!ok) {
            String reason = video.lastError();
            Notifier.error("rr.notify.rec.failed", reason == null ? Lang.tr("rr.notify.rec.unknown") : reason);
        }
        return ok;
    }

    public void toggleReplay(boolean announce) {
        ModConfig cfg = ConfigManager.get();
        cfg.replayEnabled = !cfg.replayEnabled;
        if (!cfg.replayEnabled) {
            ring.setPaused(false);
            ring.clear();
            stopReplayAudio();
        } else {
            startReplayAudioIfNeeded();
        }
        ConfigManager.save();
        if (announce) {
            if (cfg.replayEnabled) Notifier.info("rr.notify.replay.on", cfg.replaySeconds);
            else Notifier.info("rr.notify.replay.off");
        }
    }

    public void toggleReplayPause() {
        ModConfig cfg = ConfigManager.get();
        if (!cfg.replayEnabled) {
            Notifier.error("rr.notify.replay.disabled");
            return;
        }
        boolean p = !ring.isPaused();
        ring.setPaused(p);
        Notifier.info(p ? "rr.notify.replay.paused" : "rr.notify.replay.resumed");
    }

    public void addMarker() {
        ModConfig cfg = ConfigManager.get();
        if (!cfg.replayEnabled) {
            Notifier.error("rr.notify.replay.disabled");
            return;
        }
        if (ring.addMarker()) {
            long offset = Math.max(0L, ring.newestAt() - ring.oldestAt());
            Notifier.info("rr.notify.replay.mark", Lang.duration(offset));
        } else {
            Notifier.error("rr.notify.replay.empty");
        }
    }

    public boolean saveReplayNow(MinecraftClient client) {
        ModConfig cfg = ConfigManager.get();
        if (!cfg.replayEnabled) {
            Notifier.error("rr.notify.replay.disabled");
            return false;
        }
        if (savingRing) {
            Notifier.info("rr.notify.replay.busy");
            return false;
        }
        long now = System.currentTimeMillis();
        ReplayBuffer.Snapshot snap = ring.snapshotForSave(cfg.replaySaveSeconds, now);
        if (snap == null) {
            Notifier.error("rr.notify.replay.empty");
            return false;
        }
        ModConfig opts = ConfigManager.snapshot();
        int requestedSec = cfg.replaySaveSeconds;
        boolean hadMarkers = snap.markers.length > 0;
        savingRing = true;
        savingSince = now;
        long snapWallMs = now;
        // Capture the matching audio window right now (main thread, F10 keypress) so a later saver
        // backlog, world change or device switch can never shift or drop the sound of this clip.
        byte[] preAudio = null;
        long spanMs = snapshotSpanMs(snap, cfg.replayFps);
        AudioCaptureSession s = replayAudio;
        if (usesLoopback(opts) && s != null && s.isReady()) {
            preAudio = readAudioWindow(s, spanMs, 0L);
        }
        final byte[] audioAtSave = preAudio;
        String label = (opts.clipPrefix != null && !opts.clipPrefix.isBlank()) ? opts.clipPrefix : "replay";
        Notifier.info("rr.notify.replay.saving", Lang.durationShort(requestedSec * 1000L));
        saver.execute(() -> {
            try {
                doSaveRing(snap, opts, label, hadMarkers, snapWallMs, audioAtSave);
            } finally {
                savingRing = false;
            }
        });
        return true;
    }

    private static long snapshotSpanMs(ReplayBuffer.Snapshot snap, int replayFps) {
        long first = snap.times[0];
        long last = snap.times[snap.count - 1];
        long fallbackFrame = 1000L / Math.max(1, replayFps);
        return Math.max(fallbackFrame, last - first + fallbackFrame);
    }

    public boolean requestPhoto(MinecraftClient client) {
        if (client == null || client.world == null || client.player == null) {
            Notifier.error("rr.notify.rec.no_world");
            return false;
        }
        photoRequested = true;
        return true;
    }

    public void scanDshowDevices() {
        saver.execute(() -> {
            FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve(true);
            if (ff == null) {
                Notifier.error("rr.notify.ffmpeg.missing_start");
                return;
            }
            List<String> found = FfmpegFinder.listDshowAudioDevices(ff);
            dshowDevices = List.copyOf(found);
            if (found.isEmpty()) {
                Notifier.info("rr.notify.audio.devices_none");
            } else {
                Notifier.success("rr.notify.audio.devices_found", found.size(), String.join(", ", found));
            }
        });
    }

    /** Re-applies runtime state after the config was reset to defaults. */
    public void applyConfigReset() {
        ring.setPaused(false);
        ring.clear();
        photoRequested = false;
        stopReplayAudio();
    }

    // ------------------------------------------------------------------ ring clip saving (background)

    private void doSaveRing(ReplayBuffer.Snapshot snap, ModConfig opts, String label, boolean hadMarkers,
                            long snapWallMs, byte[] preAudio) {
        int n = snap.count;
        long first = snap.times[0];
        long last = snap.times[n - 1];
        long spanMs = snapshotSpanMs(snap, opts.replayFps);
        double actualFps = (n > 2 && last > first) ? (n - 1) * 1000.0 / (last - first) : opts.replayFps;
        actualFps = Math.max(5.0, Math.min(120.0, actualFps));
        File out = null;
        boolean success = false;
        File tempAudio = null;
        try {
            long delayMs = Math.max(0L, System.currentTimeMillis() - snapWallMs);
            byte[] audioPcm = preAudio != null && preAudio.length > 0 ? preAudio : readReplayAudioFor(spanMs, delayMs);
            if (usesLoopback(opts)) {
                if (audioPcm == null || audioPcm.length == 0) {
                    LOGGER.warn("[ReplayRollback] Replay audio unavailable for {} ms (mode={}, device='{}', error='{}')",
                            spanMs, opts.audioMode, opts.audioOutputDevice, replayAudioError());
                    Notifier.info("rr.notify.audio.missing_clip");
                } else {
                    int peak = WavUtil.peakPermille(audioPcm);
                    if (peak == 0) {
                        LOGGER.warn("[ReplayRollback] Replay audio is silent (peak=0, device='{}') for {} ms",
                                replayAudioDeviceName(), spanMs);
                        Notifier.info("rr.notify.audio.silent_clip");
                    } else {
                        LOGGER.info("[ReplayRollback] Replay audio: {} ms, peak {}‰, device='{}'",
                                spanMs, peak, replayAudioDeviceName());
                    }
                }
            }
            FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve();
            boolean wantFfmpeg = !"builtin".equals(opts.engine);
            if (wantFfmpeg && ff == null) {
                if ("ffmpeg".equals(opts.engine)) {
                    throw new IOException(Lang.tr("rr.notify.ffmpeg.missing_start"));
                }
            } else if (wantFfmpeg) {
                File candidate = ClipLibrary.unique(label, opts.format, System.currentTimeMillis());
                String pipeError = null;
                try {
                    File audioWav = null;
                    if (audioPcm != null && audioPcm.length > 0) {
                        tempAudio = File.createTempFile("rr-replay-audio-", ".wav");
                        WavUtil.writeWav(tempAudio, audioPcm, AudioCaptureSession.SAMPLE_RATE, AudioCaptureSession.CHANNELS);
                        audioWav = tempAudio;
                    }
                    pipeError = pipeJpeg(ff.path(), FfmpegCommands.fromJpegPipe(opts, ff.path(), candidate, actualFps, opts.format, audioWav), snap, 120);
                } catch (Throwable t) {
                    pipeError = shortReason(t);
                } finally {
                    if (tempAudio != null) {
                        //noinspection ResultOfMethodCallIgnored
                        tempAudio.delete();
                        tempAudio = null;
                    }
                }
                if (pipeError == null && candidate.isFile() && candidate.length() > 0) {
                    out = candidate;
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    if (candidate.exists()) candidate.delete();
                    LOGGER.warn("[ReplayRollback] ffmpeg ring encode failed: {}", pipeError);
                    if ("ffmpeg".equals(opts.engine)) {
                        throw new IOException(pipeError == null ? Lang.tr("rr.notify.rec.no_frames") : pipeError);
                    }
                    Notifier.info("rr.notify.replay.ffmpeg_fallback");
                }
            }
            if (out == null) {
                out = ClipLibrary.unique(label, "mov", System.currentTimeMillis());
                writeMov(snap, out, opts, audioPcm);
            }
            // Sidecars: thumbnail + markers.
            Files.write(ClipLibrary.thumbnailFor(out).toPath(), snap.jpegs[n - 1]);
            if (snap.markers.length > 0) {
                StringBuilder sb = new StringBuilder();
                for (long m : snap.markers) sb.append(m).append('\n');
                Files.writeString(ClipLibrary.markersFor(out).toPath(), sb.toString(), StandardCharsets.UTF_8);
            }
            ClipLibrary.invalidateThumbs();
            long size = out.length();
            long dur = MediaInfo.durationMs(out);
            if (dur <= 0) dur = spanMs;
            Notifier.success("rr.notify.replay.saved", out.getName(), Lang.duration(dur), Lang.size(size));
            if (hadMarkers) Notifier.info("rr.notify.replay.markers_written", snap.markers.length);
            ring.clearMarkers();
            success = true;
        } catch (Throwable t) {
            String reason = shortReason(t);
            LOGGER.warn("[ReplayRollback] Could not save replay clip", t);
            Notifier.error("rr.notify.replay.failed", reason);
        } finally {
            if (!success && out != null && out.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
            }
        }
    }

    private static void writeMov(ReplayBuffer.Snapshot snap, File out, ModConfig opts, byte[] audioPcm) throws IOException {
        int n = snap.count;
        MovWriter writer = new MovWriter(out, snap.width, snap.height, n);
        boolean ok = false;
        try {
            for (int i = 0; i < n; i++) {
                int dur;
                if (i + 1 < n) {
                    dur = (int) Math.max(1L, Math.min(1000L, snap.times[i + 1] - snap.times[i]));
                } else {
                    long prev = i > 0 ? snap.times[i] - snap.times[i - 1] : 0L;
                    dur = (int) Math.max(1L, Math.min(1000L, prev > 0 ? prev : 1000L / Math.max(1, opts.replayFps)));
                }
                writer.addJpeg(snap.jpegs[i], dur);
            }
            if (audioPcm != null && audioPcm.length > 0) {
                writer.addAudioPcm(audioPcm, AudioCaptureSession.SAMPLE_RATE, AudioCaptureSession.CHANNELS);
            }
            writer.finish();
            ok = true;
        } finally {
            if (!ok) writer.abandon();
        }
    }

    private static String pipeJpeg(String ffmpeg, List<String> cmd, ReplayBuffer.Snapshot snap, long timeoutSec) throws IOException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        final StringBuilder log = new StringBuilder();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    synchronized (log) {
                        if (log.length() > 6000) log.delete(0, log.length() - 3000);
                        log.append(line).append('\n');
                    }
                }
            } catch (Throwable ignored) {
            }
        }, "ReplayRollback-pipe-log");
        reader.setDaemon(true);
        reader.start();
        String writeError = null;
        // Batched pipe writes: 256 KiB buffer coalesces JPEG frames into fewer syscalls.
        try (OutputStream os = new java.io.BufferedOutputStream(p.getOutputStream(), 256 * 1024)) {
            for (int i = 0; i < snap.count; i++) {
                os.write(snap.jpegs[i]);
            }
            os.flush();
        } catch (Throwable t) {
            writeError = shortReason(t);
        }
        try {
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "ffmpeg timeout";
            }
            reader.join(1500);
            if (p.exitValue() != 0) {
                String tail = lastLines(log.toString());
                return tail.isEmpty() ? ("ffmpeg exit " + p.exitValue()) : tail;
            }
            return writeError;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            return "interrupted";
        }
    }

    // ------------------------------------------------------------------ clip trimming / cutting

    /** Trims a clip between two fractions (0..1) on the background saver thread. */
    public void trimAsync(ClipLibrary.Clip clip, double startFrac, double endFrac, Runnable onDone) {
        trimRangeAsync(clip, startFrac, endFrac, null, 0L, onDone);
    }

    /**
     * Trims [startFrac, endFrac] into a new clip. {@code customName} (optional) sets the output file
     * name; {@code fallbackDurationMs} is used when the container has no readable duration.
     */
    public void trimRangeAsync(ClipLibrary.Clip clip, double startFrac, double endFrac, String customName, long fallbackDurationMs, Runnable onDone) {
        ModConfig opts = ConfigManager.snapshot();
        saver.execute(() -> {
            File result = null;
            try {
                double s = Math.max(0.0, Math.min(0.98, Math.min(startFrac, endFrac)));
                double e = Math.max(s + 0.01, Math.min(1.0, Math.max(startFrac, endFrac)));
                if (e - s < 0.01) throw new IOException("range too short");
                long now = System.currentTimeMillis();
                if (clip.ownMov()) {
                    long dur = clip.durationMs();
                    if (dur <= 0) dur = MovFileDuration(clip.file());
                    if (dur <= 0) throw new IOException(Lang.tr("rr.notify.trim.unknown_duration"));
                    File dst = targetFile(clip, "trim", customName, "mov");
                    ClipTrimmer.trimMov(clip.file(), dst, Math.round(s * dur), Math.round(e * dur));
                    copyThumb(clip.file(), dst);
                    result = dst;
                } else {
                    FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve();
                    if (ff == null) throw new IOException(Lang.tr("rr.notify.ffmpeg.missing_start"));
                    long dur = MediaInfo.durationMs(clip.file());
                    if (dur <= 0) dur = fallbackDurationMs;
                    if (dur <= 0) throw new IOException(Lang.tr("rr.notify.trim.unknown_duration"));
                    String ext = outputExt(clip.file());
                    File dst = targetFile(clip, "trim", customName, ext);
                    List<String> cmd = FfmpegCommands.trim(opts, ff.path(), clip.file(), dst, s * dur / 1000.0, e * dur / 1000.0);
                    String runError = runTool(cmd, 180);
                    if (runError != null || !dst.isFile() || dst.length() == 0) {
                        if (dst.exists()) {
                            //noinspection ResultOfMethodCallIgnored
                            dst.delete();
                        }
                        throw new IOException(runError == null ? Lang.tr("rr.notify.rec.no_frames") : runError);
                    }
                    copyThumb(clip.file(), dst);
                    result = dst;
                }
                ClipLibrary.invalidateThumbs();
                Notifier.success("rr.notify.trim.saved", result.getName(), Lang.size(result.length()));
            } catch (Throwable t) {
                String error = shortReason(t);
                LOGGER.warn("[ReplayRollback] Trim failed for {}", clip.file(), t);
                Notifier.error("rr.notify.trim.failed", error);
            }
            runOnClient(onDone);
        });
    }

    /**
     * Removes the middle fragment [startFrac, endFrac] and saves the remaining head + tail as a new
     * clip. Our own Motion JPEG clips are cut losslessly; other formats use two ffmpeg trims + concat.
     */
    public void cutMiddleAsync(ClipLibrary.Clip clip, double startFrac, double endFrac, String customName, long fallbackDurationMs, Runnable onDone) {
        ModConfig opts = ConfigManager.snapshot();
        saver.execute(() -> {
            File result = null;
            File tmpDir = null;
            try {
                double s = Math.max(0.0, Math.min(0.95, Math.min(startFrac, endFrac)));
                double e = Math.max(s + 0.02, Math.min(1.0, Math.max(startFrac, endFrac)));
                if (s <= 0.001 && e >= 0.999) throw new IOException("the whole clip would be removed");
                if (clip.ownMov()) {
                    long dur = clip.durationMs();
                    if (dur <= 0) dur = MovFileDuration(clip.file());
                    if (dur <= 0) throw new IOException(Lang.tr("rr.notify.trim.unknown_duration"));
                    File dst = targetFile(clip, "cut", customName, "mov");
                    ClipTrimmer.middleMov(clip.file(), dst, Math.round(s * dur), Math.round(e * dur));
                    copyThumb(clip.file(), dst);
                    result = dst;
                } else {
                    FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve();
                    if (ff == null) throw new IOException(Lang.tr("rr.notify.ffmpeg.missing_start"));
                    long dur = MediaInfo.durationMs(clip.file());
                    if (dur <= 0) dur = fallbackDurationMs;
                    if (dur <= 0) throw new IOException(Lang.tr("rr.notify.trim.unknown_duration"));
                    String ext = outputExt(clip.file());
                    tmpDir = Files.createTempDirectory("rr-cut").toFile();
                    double cutFrom = s * dur / 1000.0;
                    double cutTo = e * dur / 1000.0;
                    double total = dur / 1000.0;
                    java.util.List<File> parts = new java.util.ArrayList<>();
                    if (cutFrom > 0.03) {
                        File p1 = new File(tmpDir, "part1." + ext);
                        String err = runTool(FfmpegCommands.trim(opts, ff.path(), clip.file(), p1, 0.0, cutFrom), 180);
                        if (err != null || !p1.isFile() || p1.length() == 0) throw new IOException(err == null ? "part1 failed" : err);
                        parts.add(p1);
                    }
                    if (cutTo < total - 0.03) {
                        File p2 = new File(tmpDir, "part2." + ext);
                        String err = runTool(FfmpegCommands.trim(opts, ff.path(), clip.file(), p2, cutTo, total), 180);
                        if (err != null || !p2.isFile() || p2.length() == 0) throw new IOException(err == null ? "part2 failed" : err);
                        parts.add(p2);
                    }
                    if (parts.isEmpty()) throw new IOException("the whole clip would be removed");
                    File dst = targetFile(clip, "cut", customName, ext);
                    if (parts.size() == 1) {
                        Files.copy(parts.get(0).toPath(), dst.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        File list = new File(tmpDir, "list.txt");
                        StringBuilder sb = new StringBuilder();
                        for (File part : parts) {
                            String p = part.getAbsolutePath().replace('\\', '/').replace("'", "'\\''");
                            sb.append("file '").append(p).append("'\n");
                        }
                        Files.writeString(list.toPath(), sb.toString(), StandardCharsets.UTF_8);
                        String err = runTool(FfmpegCommands.concatCopy(ff.path(), list, dst), 180);
                        if (err != null || !dst.isFile() || dst.length() == 0) {
                            if (dst.exists()) {
                                //noinspection ResultOfMethodCallIgnored
                                dst.delete();
                            }
                            throw new IOException(err == null ? "concat failed" : err);
                        }
                    }
                    copyThumb(clip.file(), dst);
                    result = dst;
                }
                ClipLibrary.invalidateThumbs();
                Notifier.success("rr.notify.cut.saved", result.getName(), Lang.size(result.length()));
            } catch (Throwable t) {
                String error = shortReason(t);
                LOGGER.warn("[ReplayRollback] Middle cut failed for {}", clip.file(), t);
                Notifier.error("rr.notify.cut.failed", error);
            } finally {
                if (tmpDir != null) dev.replayrollback.media.FfmpegFrameExtractor.deleteRecursively(tmpDir);
            }
            runOnClient(onDone);
        });
    }

    private static long MovFileDuration(File f) {
        return dev.replayrollback.media.MovFile.read(f).durationMs;
    }

    private static String outputExt(File src) throws IOException {
        String ext = FfmpegCommands.extension(src);
        if (!ext.equals("mp4") && !ext.equals("mov") && !ext.equals("mkv")) {
            throw new IOException(Lang.tr("rr.notify.trim.unsupported"));
        }
        return ext;
    }

    private static File targetFile(ClipLibrary.Clip clip, String defaultSuffix, String customName, String ext) {
        if (customName != null && !customName.isBlank()) {
            return ClipLibrary.uniqueName(customName, ext);
        }
        String srcName = clip.name();
        int dot = srcName.lastIndexOf('.');
        String base = ClipLibrary.sanitize(dot > 0 ? srcName.substring(0, dot) : srcName) + "_" + defaultSuffix;
        return ClipLibrary.unique(base, ext, System.currentTimeMillis());
    }

    private static void runOnClient(Runnable r) {
        if (r == null) return;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null) client.execute(r);
            else r.run();
        } catch (Throwable ignored) {
        }
    }

    private static void copyThumb(File src, File dst) {
        try {
            File from = ClipLibrary.thumbnailFor(src);
            if (from.isFile()) {
                Files.copy(from.toPath(), ClipLibrary.thumbnailFor(dst).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable ignored) {
        }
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
                            if (log.length() > 6000) log.delete(0, log.length() - 3000);
                            log.append(line).append('\n');
                        }
                    }
                } catch (Throwable ignored) {
                }
            }, "ReplayRollback-tool-log");
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "timeout";
            }
            reader.join(1500);
            if (p.exitValue() != 0) {
                String tail = lastLines(log.toString());
                return tail.isEmpty() ? ("exit " + p.exitValue()) : tail;
            }
            return null;
        } catch (Throwable t) {
            if (p != null) p.destroyForcibly();
            return shortReason(t);
        }
    }

    // ------------------------------------------------------------------ extra viewer tools

    private static String baseName(ClipLibrary.Clip clip) {
        String n = clip.name();
        int dot = n.lastIndexOf('.');
        return ClipLibrary.sanitize(dot > 0 ? n.substring(0, dot) : n);
    }

    /** Exports a copy of the clip as MP4/MOV/MKV (stream copy + AAC audio via ffmpeg). */
    public void exportAsync(ClipLibrary.Clip clip, String targetExt, String customName, Runnable onDone) {
        exportAsync(clip, targetExt, customName, (Consumer<File>) saved -> {
            if (onDone != null) runOnClient(onDone);
        });
    }

    public void exportAsync(ClipLibrary.Clip clip, String targetExt, String customName, Consumer<File> onDone) {
        ModConfig opts = ConfigManager.snapshot();
        saver.execute(() -> {
            File result = null;
            try {
                String ext = targetExt == null ? opts.format : targetExt.toLowerCase(Locale.ROOT);
                if (!ext.equals("mp4") && !ext.equals("mov") && !ext.equals("mkv")) ext = "mp4";
                String custom = customName == null ? "" : customName.trim();
                File dst = custom.isEmpty()
                        ? ClipLibrary.unique(baseName(clip) + "_export", ext, System.currentTimeMillis())
                        : ClipLibrary.uniqueName(custom, ext);
                boolean sameContainer = clip.ownMov() && ext.equals("mov");
                if (sameContainer) {
                    Files.copy(clip.file().toPath(), dst.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    copyThumb(clip.file(), dst);
                } else {
                    FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve();
                    if (ff == null) throw new IOException(Lang.tr("rr.notify.export.need_ffmpeg"));
                    String err = runTool(FfmpegCommands.remux(opts, ff.path(), clip.file(), dst, ext), 240);
                    if (err != null || !dst.isFile() || dst.length() == 0) {
                        if (dst.exists()) {
                            //noinspection ResultOfMethodCallIgnored
                            dst.delete();
                        }
                        throw new IOException(err == null ? Lang.tr("rr.notify.rec.no_frames") : err);
                    }
                    copyThumb(clip.file(), dst);
                }
                result = dst;
                ClipLibrary.invalidateThumbs();
                Notifier.success("rr.notify.export.saved", result.getName(), Lang.size(result.length()));
            } catch (Throwable t) {
                String error = shortReason(t);
                LOGGER.warn("[ReplayRollback] Export failed for {}", clip.file(), t);
                Notifier.error("rr.notify.export.failed", error);
            }
            final File saved = result;
            runOnClient(() -> {
                if (onDone != null) onDone.accept(saved);
            });
        });
    }

    private static long[][] normalizeRanges(long[][] rangesMs, long durMs) {
        if (rangesMs == null) return new long[0][];
        ArrayList<long[]> list = new ArrayList<>();
        for (long[] r : rangesMs) {
            if (r == null || r.length < 2) continue;
            long a = Math.max(0L, Math.min(durMs, Math.min(r[0], r[1])));
            long b = Math.min(durMs, Math.max(r[0], r[1]));
            if (b - a >= 1L) list.add(new long[]{a, b});
        }
        list.sort((x, y) -> Long.compare(x[0], y[0]));
        ArrayList<long[]> merged = new ArrayList<>();
        for (long[] r : list) {
            if (!merged.isEmpty()) {
                long[] prev = merged.get(merged.size() - 1);
                // Adjacent parts (only split, nothing deleted between them) are one continuous range.
                if (r[0] <= prev[1] + 1L) {
                    if (r[1] > prev[1]) prev[1] = r[1];
                    continue;
                }
            }
            merged.add(new long[]{r[0], r[1]});
        }
        return merged.toArray(new long[0][]);
    }

    /**
     * Saves the segment-editor result: the remaining parts of the clip concatenated in order
     * (holes left by deleted parts close automatically). Native MOV clips are copied losslessly;
     * other formats are joined through ffmpeg.
     */
    public void saveEditAsync(ClipLibrary.Clip clip, long[][] rangesMs, String customName, Consumer<File> onDone) {
        saveEditAsync(clip, rangesMs, customName, clip != null && clip.hasAudio(), onDone);
    }

    /**
     * Same as {@link #saveEditAsync(ClipLibrary.Clip, long[][], String, Consumer)} with an explicit
     * audio flag (foreign containers are probed by the viewer; clip list metadata may not know).
     */
    public void saveEditAsync(ClipLibrary.Clip clip, long[][] rangesMs, String customName, boolean sourceHasAudio, Consumer<File> onDone) {
        ModConfig opts = ConfigManager.snapshot();
        long[][] requested = rangesMs == null ? new long[0][] : rangesMs;
        saver.execute(() -> {
            File result = null;
            File dst = null;
            try {
                long dur = clip.durationMs();
                if (dur <= 0 && clip.ownMov()) dur = MovFileDuration(clip.file());
                if (dur <= 0) {
                    try {
                        dur = MediaInfo.durationMs(clip.file());
                    } catch (Throwable ignored) {
                    }
                }
                if (dur <= 0) dur = Long.MAX_VALUE / 4;
                long[][] ranges = normalizeRanges(requested, dur);
                if (ranges.length == 0) throw new IOException(Lang.tr("rr.viewer.err_nothing_left"));
                long total = 0L;
                for (long[] r : ranges) total += r[1] - r[0];
                if (total < 40L) throw new IOException(Lang.tr("rr.notify.trim.too_short"));
                String ext = clip.ownMov() ? "mov" : outputExt(clip.file());
                String custom = customName == null ? "" : customName.trim();
                dst = custom.isEmpty()
                        ? ClipLibrary.unique(baseName(clip) + "_edit", ext, System.currentTimeMillis())
                        : ClipLibrary.uniqueName(custom, ext);
                boolean fullSingle = ranges.length == 1 && ranges[0][0] <= 1L && ranges[0][1] >= dur - 1L;
                if (clip.ownMov()) {
                    ClipTrimmer.copyRangesMov(clip.file(), dst, true, ranges);
                } else {
                    FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve();
                    if (ff == null) throw new IOException(Lang.tr("rr.notify.ffmpeg.install_hint"));
                    String err;
                    if (fullSingle) {
                        err = runTool(FfmpegCommands.remux(opts, ff.path(), clip.file(), dst, ext), 240);
                    } else {
                        err = runTool(FfmpegCommands.joinRanges(opts, ff.path(), clip.file(), dst, ranges, sourceHasAudio || clip.hasAudio(), ext), 360);
                    }
                    if (err != null || !dst.isFile() || dst.length() == 0) {
                        throw new IOException(err == null ? Lang.tr("rr.notify.rec.no_frames") : err);
                    }
                }
                if (!dst.isFile() || dst.length() == 0) throw new IOException(Lang.tr("rr.notify.rec.no_frames"));
                copyThumb(clip.file(), dst);
                ClipLibrary.invalidateThumbs();
                result = dst;
                Notifier.success("rr.notify.edit.saved", result.getName(), Lang.size(result.length()));
            } catch (Throwable t) {
                String error = shortReason(t);
                LOGGER.warn("[ReplayRollback] Edited save failed for {}", clip.file(), t);
                Notifier.error("rr.notify.edit.failed", error);
                if (dst != null && dst.isFile()) {
                    //noinspection ResultOfMethodCallIgnored
                    dst.delete();
                }
                result = null;
            }
            final File saved = result;
            runOnClient(() -> {
                if (onDone != null) onDone.accept(saved);
            });
        });
    }

    /** Splits a clip at {@code frac} (0..1) into two new files. */
    public void splitAsync(ClipLibrary.Clip clip, double frac, String customName, Runnable onDone) {
        ModConfig opts = ConfigManager.snapshot();
        saver.execute(() -> {
            try {
                String ext = clip.ownMov() ? "mov" : outputExt(clip.file());
                long dur = clip.durationMs();
                if (dur <= 0) dur = MediaInfo.durationMs(clip.file());
                if (dur <= 0) throw new IOException(Lang.tr("rr.notify.trim.unknown_duration"));
                double f = Math.max(0.05, Math.min(0.95, frac));
                long cutMs = Math.round(dur * f);
                if (cutMs < 100 || dur - cutMs < 100) throw new IOException(Lang.tr("rr.notify.trim.too_short"));
                String base = customName == null || customName.isBlank() ? baseName(clip) + "_split" : customName.trim();
                File p1 = ClipLibrary.uniqueName(base + "_part1", ext);
                File p2 = ClipLibrary.uniqueName(base + "_part2", ext);
                if (clip.ownMov()) {
                    ClipTrimmer.trimMov(clip.file(), p1, 0, cutMs);
                    ClipTrimmer.trimMov(clip.file(), p2, cutMs, dur);
                } else {
                    FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve();
                    if (ff == null) throw new IOException(Lang.tr("rr.notify.ffmpeg.missing_start"));
                    String e1 = runTool(FfmpegCommands.trim(opts, ff.path(), clip.file(), p1, 0.0, cutMs / 1000.0), 180);
                    if (e1 != null || !p1.isFile() || p1.length() == 0) throw new IOException(e1 == null ? "part1 failed" : e1);
                    String e2 = runTool(FfmpegCommands.trim(opts, ff.path(), clip.file(), p2, cutMs / 1000.0, dur / 1000.0), 180);
                    if (e2 != null || !p2.isFile() || p2.length() == 0) {
                        //noinspection ResultOfMethodCallIgnored
                        p1.delete();
                        throw new IOException(e2 == null ? "part2 failed" : e2);
                    }
                }
                copyThumb(clip.file(), p1);
                copyThumb(clip.file(), p2);
                ClipLibrary.invalidateThumbs();
                Notifier.success("rr.notify.split.saved", p1.getName(), p2.getName());
            } catch (Throwable t) {
                String error = shortReason(t);
                LOGGER.warn("[ReplayRollback] Split failed for {}", clip.file(), t);
                Notifier.error("rr.notify.split.failed", error);
            }
            runOnClient(onDone);
        });
    }

    /** Saves a muted copy of the clip next to the source. */
    public void stripAudioAsync(ClipLibrary.Clip clip, String customName, Runnable onDone) {
        stripAudioAsync(clip, customName, (Consumer<File>) saved -> {
            if (onDone != null) runOnClient(onDone);
        });
    }

    public void stripAudioAsync(ClipLibrary.Clip clip, String customName, Consumer<File> onDone) {
        ModConfig opts = ConfigManager.snapshot();
        saver.execute(() -> {
            File result = null;
            try {
                String ext = clip.ownMov() ? "mov" : outputExt(clip.file());
                String custom = customName == null ? "" : customName.trim();
                File dst = custom.isEmpty()
                        ? ClipLibrary.unique(baseName(clip) + "_mute", ext, System.currentTimeMillis())
                        : ClipLibrary.uniqueName(custom, ext);
                if (clip.ownMov()) {
                    ClipTrimmer.stripAudioMov(clip.file(), dst);
                } else {
                    FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve();
                    if (ff == null) throw new IOException(Lang.tr("rr.notify.ffmpeg.missing_start"));
                    String err = runTool(FfmpegCommands.stripAudio(ff.path(), clip.file(), dst), 180);
                    if (err != null || !dst.isFile() || dst.length() == 0) {
                        if (dst.exists()) {
                            //noinspection ResultOfMethodCallIgnored
                            dst.delete();
                        }
                        throw new IOException(err == null ? Lang.tr("rr.notify.rec.no_frames") : err);
                    }
                }
                copyThumb(clip.file(), dst);
                ClipLibrary.invalidateThumbs();
                Notifier.success("rr.notify.mute.saved", dst.getName(), Lang.size(dst.length()));
                result = dst;
            } catch (Throwable t) {
                String error = shortReason(t);
                LOGGER.warn("[ReplayRollback] Audio strip failed for {}", clip.file(), t);
                Notifier.error("rr.notify.mute.failed", error);
            }
            final File saved = result;
            runOnClient(() -> {
                if (onDone != null) onDone.accept(saved);
            });
        });
    }

    /** Saves the current decoded video frame as a PNG in the clips folder. */
    public void saveFrameAsync(int[] pixels, int w, int h, String clipBaseName, long timeMs) {
        saveFrameAsync(pixels, w, h, clipBaseName, timeMs, (Consumer<File>) null);
    }

    public void saveFrameAsync(int[] pixels, int w, int h, String clipBaseName, long timeMs, Consumer<File> onDone) {
        if (pixels == null || w <= 0 || h <= 0) {
            Notifier.error("rr.notify.frame.failed", Lang.tr("rr.viewer.err_no_frame"));
            runOnClient(() -> {
                if (onDone != null) onDone.accept(null);
            });
            return;
        }
        int[] copy = pixels.clone();
        saver.execute(() -> {
            File result = null;
            try {
                if (copy.length < w * h) throw new IOException("frame pixel data is incomplete");
                byte[] rgba = new byte[w * h * 4];
                for (int i = 0, n = w * h; i < n; i++) {
                    int argb = copy[i];
                    int o = i * 4;
                    rgba[o] = (byte) ((argb >> 16) & 0xFF);
                    rgba[o + 1] = (byte) ((argb >> 8) & 0xFF);
                    rgba[o + 2] = (byte) (argb & 0xFF);
                    rgba[o + 3] = (byte) ((argb >>> 24) & 0xFF);
                }
                File out = ClipLibrary.unique(ClipLibrary.sanitize(clipBaseName) + "_frame", "png", System.currentTimeMillis());
                JpegCodec.writePng(rgba, w, h, out);
                Notifier.success("rr.notify.frame.saved", out.getName(), w + "x" + h);
                result = out;
            } catch (Throwable t) {
                Notifier.error("rr.notify.frame.failed", shortReason(t));
            }
            final File saved = result;
            runOnClient(() -> {
                if (onDone != null) onDone.accept(saved);
            });
        });
    }

    // ------------------------------------------------------------------ lifecycle

    /** Called from the client tick event. */
    public void onTick(MinecraftClient client) {
        video.step();
        ModConfig cfg = ConfigManager.get();
        ClientWorld world = client.world;
        if (world != lastWorld) {
            lastWorld = world;
            ring.clear();
            ring.setPaused(false);
            photoRequested = false;
            stopReplayAudio();
            if (world == null) {
                if (video.isRecording()) {
                    video.stopAsync();
                }
            } else {
                if (cfg.replayAutoOnJoin && !cfg.replayEnabled) {
                    cfg.replayEnabled = true;
                    ConfigManager.save();
                    Notifier.info("rr.notify.replay.on", cfg.replaySeconds);
                }
                if (cfg.autoRecordOnJoin && !video.isBusy()) {
                    startVideo(client);
                }
                if (cfg.replayEnabled) startReplayAudioIfNeeded();
            }
        } else if (world != null) {
            if (cfg.replayEnabled && usesLoopback(cfg)) startReplayAudioIfNeeded();
            else if (replayAudio != null) stopReplayAudio();
        }
        if (world != null && cfg.guiTab == 8 && loopbackDevices.isEmpty()
                && System.currentTimeMillis() - loopbackScanAtMs > 10000L && !loopbackScanning.get()) {
            // Visiting the Sound tab: populate the playback-device picker quietly (throttled).
            scanLoopbackDevices(false);
        }
    }

    /** Called from ClientLifecycleEvents.CLIENT_STOPPING. */
    public void shutdown() {
        stopReplayAudio(true);
        try {
            video.stopSync(4000);
        } catch (Throwable ignored) {
        }
        ConfigManager.save();
        saver.shutdown();
    }

    private static String lastLines(String text) {
        String[] lines = text.split("\\R");
        int added = 0;
        StringBuilder sb = new StringBuilder();
        for (int i = lines.length - 1; i >= 0 && added < 2; i--) {
            String l = lines[i].trim();
            if (l.isEmpty()) continue;
            if (sb.length() > 0) sb.insert(0, " | ");
            sb.insert(0, l.length() > 110 ? l.substring(0, 110) + "..." : l);
            added++;
        }
        return sb.toString();
    }

    private static String shortReason(Throwable t) {
        String msg = t.getMessage();
        if (msg == null || msg.isBlank()) return t.getClass().getSimpleName();
        return msg.length() > 140 ? msg.substring(0, 140) + "..." : msg;
    }
}
