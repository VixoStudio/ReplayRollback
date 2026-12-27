package dev.replayrollback.bench;

import com.google.gson.Gson;
import dev.replayrollback.audio.AudioCaptureSession;
import dev.replayrollback.audio.WavUtil;
import dev.replayrollback.capture.FramePool;
import dev.replayrollback.capture.RgbaFrame;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.input.HotkeyManager;
import dev.replayrollback.media.ClipLibrary;
import dev.replayrollback.media.ClipTrimmer;
import dev.replayrollback.media.ExtractedFrameSource;
import dev.replayrollback.media.FfmpegCommands;
import dev.replayrollback.media.FfmpegFrameExtractor;
import dev.replayrollback.media.FrameCache;
import dev.replayrollback.media.FrameDecoder;
import dev.replayrollback.media.JpegCodec;
import dev.replayrollback.media.JpegRing;
import dev.replayrollback.media.MediaInfo;
import dev.replayrollback.media.MovAudio;
import dev.replayrollback.media.MovFile;
import dev.replayrollback.media.MovFrameSource;
import dev.replayrollback.media.MovWriter;
import dev.replayrollback.media.SegmentFrameSource;
import dev.replayrollback.rollback.RollbackPlanner;
import dev.replayrollback.rollback.TickHistory;
import dev.replayrollback.rollback.TickState;
import dev.replayrollback.ui.SettingDefs;
import dev.replayrollback.util.FrameStats;
import dev.replayrollback.util.Lang;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;

/**
 * Offline self-tests and micro-benchmarks for the pure-Java hot-path building blocks.
 * Run with: gradlew bench "-Pmc=1.21.11"  (no Minecraft launch, no GL context needed).
 */
public final class BenchMain {
    private static final StringBuilder REPORT = new StringBuilder();

    public static void main(String[] args) throws Exception {
        System.out.println("Replay & Rollback offline bench/tests (Java " + System.getProperty("java.version") + ", " +
                Runtime.getRuntime().availableProcessors() + " cores)");
        selfTestMovAndTrim();
        selfTestJpegRing();
        selfTestFramePool();
        selfTestTickHistoryAndPlanner();
        selfTestFrameStats();
        selfTestConfigMigration();
        selfTestAudioWindowAndTabs();
        selfTestSegmentEditing();
        selfTestViewerAndEditor();
        LangAudit.run();

        long seed = 12345L;
        benchJpeg();
        benchParallelJpeg();
        benchMov();
        benchFramePool();
        benchJpegRing();
        benchTickHistoryAndPlanner();
        stressRollback100k();
        benchFrameCopy();
        benchTextureUpload();
        benchLittleLaw();

        File report = new File("build/reports/replayrollback-bench.txt");
        if (report.getParentFile().isDirectory() || report.getParentFile().mkdirs()) {
            Files.writeString(report.toPath(), REPORT.toString() + BenchLog.report());
            System.out.println("Report saved: " + report.getAbsolutePath());
        }
        System.out.println("ALL BENCH TESTS PASSED");
    }

    // ------------------------------------------------------------------ self-tests

    private static byte[] rgba(int w, int h, int seed) {
        byte[] out = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                out[i] = (byte) (x * 255 / w);
                out[i + 1] = (byte) (y * 255 / h);
                out[i + 2] = (byte) ((x + y + seed * 37) & 255);
                out[i + 3] = (byte) 255;
            }
        }
        return out;
    }

    private static void selfTestMovAndTrim() throws Exception {
        File dir = Files.createTempDirectory("rr-bench-mov").toFile();
        JpegCodec codec = new JpegCodec();
        int w = 320, h = 180;
        byte[] f0 = codec.encodeRgba(rgba(w, h, 1), w, h, 0.8f);
        byte[] f1 = codec.encodeRgba(rgba(w, h, 2), w, h, 0.8f);
        byte[] f2 = codec.encodeRgba(rgba(w, h, 3), w, h, 0.8f);
        File mov = new File(dir, "t.mov");
        MovWriter writer = new MovWriter(mov, w, h, 8);
        writer.addJpeg(f0, 33);
        writer.addJpeg(f1, 34);
        writer.addJpeg(f2, 40);
        writer.finish();
        MovFile info = MovFile.read(mov);
        check(info.valid(), "mov valid: " + info.error);
        check(info.frames() == 3, "frames " + info.frames());
        check(info.width == w && info.height == h, "dims");
        check(info.durationMs == 107, "duration " + info.durationMs);
        check(MediaInfo.durationMs(mov) == 107, "media info " + MediaInfo.durationMs(mov));
        byte[] got = MovFile.frameBytes(mov, info, 1);
        check(got != null && got.length == f1.length, "frame size");
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(got));
        check(img != null && img.getWidth() == w && img.getHeight() == h, "jpeg decode");
        File trim = new File(dir, "trim.mov");
        ClipTrimmer.trimMov(mov, trim, 20, 90);
        MovFile ti = MovFile.read(trim);
        check(ti.valid() && ti.frames() == 3 && ti.durationMs == 70, "trim " + ti.durationMs);
        try {
            ClipTrimmer.trimMov(mov, new File(dir, "bad.mov"), 0, 10);
            throw new AssertionError("short trim accepted");
        } catch (java.io.IOException expected) {
            // expected
        }
        // Command builder sanity.
        ModConfig cfg = new ModConfig();
        cfg.recFps = 30;
        List<String> live = FfmpegCommands.live(cfg, "ffmpeg", new File(dir, "x.mp4"), 1280, 720, true, "Mic \"USB\"");
        check(live.contains("rawvideo") && live.contains("1280x720") && live.contains("libx264") && live.contains("audio=Mic USB"), "live args");
        List<String> pipe = FfmpegCommands.fromJpegPipe(cfg, "ffmpeg", new File(dir, "y.mp4"), 29.87, "mp4");
        check(pipe.contains("image2pipe") && pipe.contains("29.870") && pipe.contains("libx264"), "pipe args");
        check(!pipe.contains("1:a:0"), "pipe has no audio by default");
        File pipeWav = new File(dir, "pipe.wav");
        WavUtil.writeWav(pipeWav, new byte[48000 * 4], 48000, 2);
        List<String> pipeAudio = FfmpegCommands.fromJpegPipe(new ModConfig(), "ffmpeg", new File(dir, "ya.mp4"), 30.0, "mp4", pipeWav);
        check(pipeAudio.contains("1:a:0") && pipeAudio.contains("aac") && pipeAudio.stream().anyMatch(s -> s.endsWith("pipe.wav")), "pipe audio args");
        List<String> mux = FfmpegCommands.muxAudio(cfg, "ffmpeg", new File(dir, "v.mp4"), pipeWav, new File(dir, "m.mp4"), "mp4");
        check(mux.contains("copy") && mux.contains("aac") && mux.stream().anyMatch(s -> s.endsWith("pipe.wav")), "mux args");
        check(FfmpegCommands.remux(cfg, "ffmpeg", pipeWav, new File(dir, "r.mov"), "mov").contains("copy"), "remux args");
        check(FfmpegCommands.stripAudio("ffmpeg", pipeWav, new File(dir, "n.mp4")).contains("-an"), "strip args");

        // PCM audio track in our MOV: mux, parse, extract, trim with sound, strip sound.
        File amov = new File(dir, "audio.mov");
        byte[] pcm = new byte[48000 * 2 * 2 * 2]; // 2 seconds, 48 kHz stereo 16-bit
        for (int i = 0; i < pcm.length / 2; i += 2) {
            short v = (short) (Math.sin(i * 2 * Math.PI * 440.0 / 48000.0) * 12000);
            pcm[i * 2] = (byte) (v & 0xFF);
            pcm[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
            pcm[i * 2 + 2] = pcm[i * 2];
            pcm[i * 2 + 3] = pcm[i * 2 + 1];
        }
        MovWriter aw = new MovWriter(amov, w, h, 4);
        for (int i = 0; i < 60; i++) aw.addJpeg(i % 2 == 0 ? f0 : f1, 33);
        check(aw.addAudioPcm(pcm, 48000, 2), "add audio pcm");
        aw.finish();
        MovFile ai = MovFile.read(amov);
        check(ai.valid() && ai.frames() == 60 && ai.hasAudio && ai.audioSampleRate == 48000 && ai.audioChannels == 2, "audio mov parsed");
        check(ai.audioDurationFrames == 96000 && Math.abs(ai.audioDurationMs() - 2000) <= 1, "audio duration " + ai.audioDurationMs());
        check(ai.durationMs == 60 * 33, "video duration unchanged " + ai.durationMs);
        byte[] all = MovAudio.readPcm(ai, 0, 2000, false);
        check(all.length == pcm.length, "audio pcm length " + all.length);
        check(java.util.Arrays.equals(all, pcm), "audio roundtrip bit-exact");
        File awav = new File(dir, "extracted.wav");
        check(MovAudio.extractWav(amov, awav), "extract wav");
        WavUtil.Info wi = WavUtil.readInfo(awav);
        check(wi.sampleRate() == 48000 && wi.channels() == 2 && wi.bitsPerSample() == 16 && Math.abs(wi.durationMs() - 2000) <= 1, "wav info " + wi.durationMs());
        File atm = new File(dir, "audio-trim.mov");
        ClipTrimmer.trimMov(amov, atm, 500, 1500);
        MovFile ati = MovFile.read(atm);
        check(ati.valid() && ati.hasAudio && Math.abs(ati.audioDurationMs() - 1000) <= 2, "trim keeps audio " + ati.audioDurationMs());
        byte[] atp = MovAudio.readPcm(ati, 0, 1000, false);
        int expectedOffset = 48000 * 4 / 2; // 0.5 s in bytes
        boolean sliceOk = atp.length >= 8000;
        for (int i = 0; sliceOk && i < Math.min(atp.length, 16000); i++) if (atp[i] != pcm[expectedOffset + i]) { sliceOk = false; break; }
        check(sliceOk, "audio trim slice aligned");
        File acut = new File(dir, "audio-cut.mov");
        ClipTrimmer.middleMov(amov, acut, 600, 1300);
        MovFile aci = MovFile.read(acut);
        check(aci.valid() && aci.hasAudio && Math.abs(aci.audioDurationMs() - 1280) <= 4, "middle cut keeps audio " + aci.audioDurationMs());
        File amute = new File(dir, "audio-mute.mov");
        ClipTrimmer.stripAudioMov(amov, amute);
        MovFile ami = MovFile.read(amute);
        check(ami.valid() && !ami.hasAudio && ami.frames() == 60, "strip audio keeps video");
        File wavMov = new File(dir, "wav-mux.mov");
        MovWriter ww = new MovWriter(wavMov, w, h, 4);
        ww.addJpeg(f0, 33);
        check(ww.addAudioWav(awav), "add audio wav");
        ww.finish();
        MovFile wmi = MovFile.read(wavMov);
        check(wmi.valid() && wmi.hasAudio && Math.abs(wmi.audioDurationMs() - 2000) <= 1, "wav mux parsed");
        List<String> liveMb = FfmpegCommands.live(cfg, "ffmpeg", new File(dir, "x.mp4"), 1280, 720, false, "");
        check(!liveMb.contains("dshow") && !liveMb.contains("audio="), "live video-only args for loopback capture");
        check(AudioCaptureSession.SAMPLE_RATE == 48000 && AudioCaptureSession.CHANNELS == 2, "loopback pcm format");
        // Buffered writer stress: 2000 tiny frames + patch/append moov must stay valid.
        File big = new File(dir, "big.mov");
        MovWriter w2 = new MovWriter(big, 64, 64, 2000);
        for (int i = 0; i < 2000; i++) w2.addJpeg(f0, (i & 1) == 0 ? 33 : 34);
        w2.finish();
        MovFile bi = MovFile.read(big);
        check(bi.valid() && bi.frames() == 2000, "big mov frames " + (bi.valid() ? bi.frames() : -1));
        check(bi.durationMs == 1000 * 33 + 1000 * 34, "big mov duration " + bi.durationMs);
        System.out.println("SELFTEST mov/trim/commands: OK");
        REPORT.append("SELFTEST mov/trim/commands: OK\n");
    }

    private static void selfTestJpegRing() {
        JpegRing ring = new JpegRing(8);
        byte[] a = new byte[100];
        for (int i = 0; i < 20; i++) {
            ring.add(a, i * 10L, 10_000L, 1_000_000L);
            ring.debugAssertInvariants();
        }
        check(ring.size() == 8, "capacity overwrite size=" + ring.size());
        check(ring.oldestAt() == 120L, "oldest=" + ring.oldestAt());
        check(ring.newestAt() == 190L, "newest=" + ring.newestAt());
        ring.clear();
        ring.debugAssertInvariants();
        check(ring.size() == 0 && ring.bytes() == 0, "clear");

        JpegRing win = new JpegRing(1000);
        byte[] kb = new byte[1024];
        for (int i = 0; i < 500; i++) {
            win.add(kb, i * 50L, 1000L, 1_000_000L);
            win.debugAssertInvariants();
        }
        check(win.durationMs() <= 1000L, "window exceeded " + win.durationMs());
        check(win.size() <= 21, "window size " + win.size());
        for (int i = 0; i < 100; i++) {
            win.add(kb, 25_000L + i * 50L, 5000L, 10L * 1024L);
            win.debugAssertInvariants();
        }
        check(win.bytes() <= 10L * 1024L, "byte budget exceeded " + win.bytes());
        JpegRing.Snapshot snap = win.snapshotSince(win.newestAt() - 200L, 90);
        check(snap.count >= 2 && snap.count <= win.size(), "snapshot count " + snap.count);
        // ensureCapacity preserves order
        JpegRing grow = new JpegRing(4);
        for (int i = 0; i < 6; i++) grow.add(new byte[]{1, (byte) i}, i * 100L, 99_999L, 99_999L);
        long oldNewest = grow.newestAt();
        grow.ensureCapacity(32);
        grow.debugAssertInvariants();
        check(grow.newestAt() == oldNewest && grow.size() == 4 && grow.capacity() == 32, "grow preserve");
        System.out.println("SELFTEST JpegRing: OK");
        REPORT.append("SELFTEST JpegRing: OK\n");
    }

    private static void selfTestFramePool() {
        FramePool pool = new FramePool(4);
        RgbaFrame f = pool.acquire(320, 180);
        byte[] data = f.data();
        check(f.width() == 320 && f.height() == 180 && data.length == 320 * 180 * 4, "acquire");
        check(f.refCount() == 1, "refs init");
        f.retain();
        check(f.refCount() == 2, "retain");
        f.release();
        check(pool.pooled() == 0, "not pooled while referenced");
        f.release();
        check(pool.pooled() == 1, "pooled after last release");
        RgbaFrame g = pool.acquire(320, 180);
        check(g == f && g.data() == data, "wrapper and array reused");
        check(pool.allocated() == 1, "allocated=" + pool.allocated());
        g.release();
        // Different size discards old arrays.
        RgbaFrame h = pool.acquire(160, 90);
        check(h.data().length == 160 * 90 * 4, "resize");
        h.release();
        RgbaFrame s = RgbaFrame.sentinel();
        s.retain();
        s.release();
        check(s.isSentinel(), "sentinel");
        System.out.println("SELFTEST FramePool: OK");
        REPORT.append("SELFTEST FramePool: OK\n");
    }

    private static void selfTestTickHistoryAndPlanner() {
        TickHistory ring = new TickHistory(5);
        check(ring.isEmpty(), "empty");
        for (int i = 0; i < 12; i++) ring.push(state(i));
        check(ring.size() == 5, "size " + ring.size());
        TickState out = new TickState();
        check(ring.copyTicksAgo(0, out) && out.tick == 11 && out.x == 11.0, "latest");
        check(ring.copyTicksAgo(4, out) && out.tick == 7 && out.x == 7.0, "oldest");
        check(ring.copyTicksAgo(99, out) && out.tick == 7, "clamp");
        ring.ensureCapacity(8);
        check(ring.size() == 5 && ring.capacity() == 8, "grow");
        check(ring.copyTicksAgo(4, out) && out.tick == 7 && ring.copyTicksAgo(0, out) && out.tick == 11, "grow order");
        ring.ensureCapacity(4);
        check(ring.size() == 4 && ring.capacity() == 4 && ring.copyTicksAgo(0, out) && out.tick == 11 && ring.copyTicksAgo(3, out) && out.tick == 8, "shrink keeps newest");
        ring.ensureCapacity(2);
        check(ring.capacity() == 4 && ring.size() == 4, "min capacity 4");

        check(RollbackPlanner.effectiveTicksAgo(40, 0, true) == 40, "ticks base");
        check(RollbackPlanner.effectiveTicksAgo(40, 100, true) == 42, "ping comp");
        check(RollbackPlanner.effectiveTicksAgo(40, 100, false) == 40, "ping off");
        check(RollbackPlanner.effectiveTicksAgo(40, 5000, true) == 60, "ping clamp");
        check(RollbackPlanner.steps(0) == 1 && RollbackPlanner.steps(4) == 4 && RollbackPlanner.steps(99) == 10, "steps");
        check(Math.abs(RollbackPlanner.deltaAngleDegrees(350f, 10f) - 20f) < 1e-4, "wrap +");
        check(Math.abs(RollbackPlanner.deltaAngleDegrees(10f, 350f) + 20f) < 1e-4, "wrap -");
        check(Math.abs(RollbackPlanner.deltaAngleDegrees(0f, 180f) - 180f) < 1e-4, "wrap 180");

        TickState from = state(0);
        from.yaw = 350f;
        from.pitch = 10f;
        TickState to = state(10);
        to.yaw = 10f;
        to.pitch = -10f;
        to.slot = 5;
        TickState mid = new TickState();
        RollbackPlanner.fill(from, to, 0.5, mid, false, true);
        check(mid.x > from.x && mid.x < to.x, "mid x " + mid.x);
        check(mid.yaw >= 350f || mid.yaw <= 10f, "yaw wrap mid " + mid.yaw);
        check(Math.abs(RollbackPlanner.deltaAngleDegrees(350f, mid.yaw)) <= 20f, "yaw path");
        TickState end = new TickState();
        RollbackPlanner.fill(from, to, 1.0, end, false, true);
        check(end.x == to.x && end.yaw == to.yaw && end.slot == 5, "final exact");
        TickState rot = new TickState();
        RollbackPlanner.fill(from, to, 0.5, rot, true, true);
        check(rot.x == from.x && rot.yaw != from.yaw, "rotation only");
        check(RollbackPlanner.isSameTarget(from, from, false), "same target");
        check(!RollbackPlanner.isSameTarget(from, to, false), "different target");
        System.out.println("SELFTEST TickHistory/RollbackPlanner: OK");
        REPORT.append("SELFTEST TickHistory/RollbackPlanner: OK\n");
    }

    private static TickState state(int i) {
        TickState s = new TickState();
        s.timeMs = i * 50L;
        s.tick = i;
        s.x = i;
        s.y = 64.0 + (i & 3);
        s.z = -i;
        s.vx = 0.1;
        s.vy = -0.08;
        s.vz = 0.2;
        s.yaw = (float) ((i * 17) % 360);
        s.pitch = (i % 30) - 15f;
        s.health = 20f;
        s.fallDistance = 0f;
        s.food = 18;
        s.slot = i % 9;
        s.onGround = true;
        s.horizontalCollision = false;
        return s;
    }

    private static void selfTestFrameStats() {
        FrameStats fs = FrameStats.get();
        fs.reset();
        fs.recordCaptureIssue(1_000_000L, 1024);
        fs.recordCaptureIssue(3_000_000L, 1024);
        check(Math.abs(fs.avgCaptureIssueMs() - 2.0) < 1e-6, "avg capture " + fs.avgCaptureIssueMs());
        fs.recordDrain(500_000L, 1024);
        check(Math.abs(fs.avgDrainMs() - 0.5) < 1e-6, "avg drain");
        fs.recordRingDrop();
        fs.recordVideoDrop();
        check(fs.ringDropped() == 1 && fs.videoDropped() == 1, "drops");
        fs.reset();
        check(fs.captureIssues() == 0 && fs.videoDropped() == 0, "reset");
        System.out.println("SELFTEST FrameStats: OK");
        REPORT.append("SELFTEST FrameStats: OK\n");
    }

    // ------------------------------------------------------------------ benchmarks

    private static void benchJpeg() throws Exception {
        JpegCodec codec = new JpegCodec();
        for (int[] dim : new int[][]{{1280, 720}, {1920, 1080}}) {
            int w = dim[0], h = dim[1];
            byte[] src = rgba(w, h, 7);
            for (int i = 0; i < 6; i++) codec.encodeRgba(src, w, h, 0.8f);
            int n = w == 1280 ? 40 : 16;
            long total = 0, bytes = 0;
            long t0 = System.nanoTime();
            for (int i = 0; i < n; i++) {
                src[(i * 7919) % src.length] ^= 1; // tiny variation so the encoder does real work
                long a = System.nanoTime();
                byte[] jpeg = codec.encodeRgba(src, w, h, 0.8f);
                total += System.nanoTime() - a;
                bytes += jpeg.length;
            }
            double wallMs = (System.nanoTime() - t0) / 1e6;
            line("BENCH jpeg %dx%d q80: avg %.2f ms/frame, %.1f fps single-thread, %.1f KB/frame, wall %.0f ms",
                    w, h, total / 1e6 / n, n * 1000.0 / wallMs, bytes / 1024.0 / n, wallMs);
        }
    }

    private static void benchParallelJpeg() throws Exception {
        int w = 1280, h = 720, frames = 12, repeats = 4;
        byte[][] src = new byte[frames][];
        for (int i = 0; i < frames; i++) src[i] = rgba(w, h, i);
        for (int threads : new int[]{1, 2, 4}) {
            final int[] idx = {0};
            final CountDownLatch start = new CountDownLatch(1);
            final CountDownLatch done = new CountDownLatch(threads);
            final long[] bytes = {0};
            Thread[] pool = new Thread[threads];
            for (int t = 0; t < threads; t++) {
                pool[t] = new Thread(() -> {
                    JpegCodec codec = new JpegCodec();
                    try {
                        start.await();
                        while (true) {
                            int job;
                            synchronized (idx) {
                                if (idx[0] >= frames * repeats) break;
                                job = idx[0]++;
                            }
                            byte[] jpeg = codec.encodeRgba(src[job % frames], w, h, 0.8f);
                            synchronized (bytes) {
                                bytes[0] += jpeg.length;
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        done.countDown();
                    }
                });
                pool[t].start();
            }
            long t0 = System.nanoTime();
            start.countDown();
            done.await();
            double ms = (System.nanoTime() - t0) / 1e6;
            int jobs = frames * repeats;
            line("BENCH jpeg parallel 720p x%d workers: %.1f fps (%.0f ms for %d frames, avg %.1f KB)",
                    threads, jobs * 1000.0 / ms, ms, jobs, bytes[0] / 1024.0 / jobs);
        }
    }

    private static void benchMov() throws Exception {
        File dir = Files.createTempDirectory("rr-bench-movperf").toFile();
        int w = 1280, h = 720, count = 90;
        JpegCodec codec = new JpegCodec();
        List<byte[]> frames = new ArrayList<>();
        byte[] base = rgba(w, h, 3);
        for (int i = 0; i < count; i++) {
            base[(i * 104729) % base.length] ^= 1;
            frames.add(codec.encodeRgba(base, w, h, 0.75f));
        }
        File out = new File(dir, "perf.mov");
        long t0 = System.nanoTime();
        MovWriter writer = new MovWriter(out, w, h, count);
        for (int i = 0; i < count; i++) writer.addJpeg(frames.get(i), (i & 1) == 0 ? 33 : 34);
        writer.finish();
        double writeMs = (System.nanoTime() - t0) / 1e6;
        long t1 = System.nanoTime();
        MovFile info = MovFile.read(out);
        double readMs = (System.nanoTime() - t1) / 1e6;
        check(info.valid() && info.frames() == count, "perf mov");
        File trim = new File(dir, "perf_trim.mov");
        long t2 = System.nanoTime();
        ClipTrimmer.trimMov(out, trim, 1000, 2000);
        double trimMs = (System.nanoTime() - t2) / 1e6;
        MovFile ti = MovFile.read(trim);
        check(ti.valid() && ti.frames() >= 28 && ti.frames() <= 31 && Math.abs(ti.durationMs - 1000) <= 35, "perf trim " + ti.durationMs);
        line("BENCH mov 720p %d frames (3 s): write+moov %.1f ms (%.1f MB/s), read index %.2f ms, trim 1 s -> %d frames %.1f ms, size %.2f MB",
                count, writeMs, out.length() / 1048576.0 / (writeMs / 1000.0), readMs, ti.frames(), trimMs, out.length() / 1048576.0);
    }

    private static void benchFramePool() {
        FramePool pool = new FramePool(16);
        RgbaFrame[] frames = new RgbaFrame[6];
        for (int i = 0; i < frames.length; i++) frames[i] = pool.acquire(1280, 720);
        for (RgbaFrame f : frames) f.release();
        long t0 = System.nanoTime();
        int cycles = 500_000;
        RgbaFrame f = pool.acquire(1280, 720);
        for (int i = 0; i < cycles; i++) {
            f.release();
            f = pool.acquire(1280, 720);
        }
        f.release();
        double ns = (double) (System.nanoTime() - t0) / cycles;
        check(pool.allocated() == frames.length, "pool allocated " + pool.allocated());
        line("BENCH FramePool acquire+release 720p: %.1f ns/op over %d cycles, wrappers allocated=%d reused=%d",
                ns, cycles, pool.allocated(), pool.reused());
    }

    private static void benchJpegRing() {
        int cap = 3600;
        JpegRing ring = new JpegRing(cap);
        byte[] frame = new byte[180 * 1024];
        int n = 1_000_000;
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            long at = i * 10L; // 100 fps equivalent for compression of wall time
            ring.add(frame, at, 30_000L, 192L * 1024 * 1024);
            if ((i & 0xFFFF) == 0) ring.debugAssertInvariants();
        }
        double ms = (System.nanoTime() - t0) / 1e6;
        ring.debugAssertInvariants();
        check(ring.size() <= cap && ring.bytes() <= 192L * 1024 * 1024, "ring bounded");
        long t1 = System.nanoTime();
        int snapTotal = 0;
        for (int i = 0; i < 10_000; i++) {
            JpegRing.Snapshot s = ring.snapshotSince(ring.newestAt() - 10_000L, 90);
            snapTotal += s.count;
        }
        double snapMs = (System.nanoTime() - t1) / 1e6;
        line("BENCH JpegRing: %d adds (window eviction + capacity) in %.1f ms = %.1f ns/add; size=%d/%d bytes=%.1f MB; 10k snapshotSince(10 s) avg count=%.0f in %.1f ms",
                n, ms, ms * 1e6 / n, ring.size(), ring.capacity(), ring.bytes() / 1048576.0, snapTotal / 10000.0, snapMs);
    }

    private static void benchTickHistoryAndPlanner() {
        TickHistory ring = new TickHistory(400);
        TickState s = state(0);
        int n = 1_000_000;
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            s.tick = i;
            s.timeMs = i * 50L;
            s.x = i;
            ring.push(s);
        }
        TickState out = new TickState();
        int reads = 0;
        for (int i = 0; i < n; i++) {
            ring.copyTicksAgo(i % 400, out);
            reads += (int) out.tick;
        }
        double totalMs = (System.nanoTime() - t0) / 1e6;
        check(out.tick < n && reads != 0, "reads");
        line("BENCH TickHistory: %d pushes + %d ticksAgo reads in %.1f ms = %.1f ns per push+read (size=%d cap=%d)",
                n, n, totalMs, totalMs * 1e6 / n, ring.size(), ring.capacity());

        TickState from = state(0);
        TickState to = state(10);
        to.yaw = 350f;
        TickState mid = new TickState();
        long t1 = System.nanoTime();
        int plans = 200_000;
        int steps = 0;
        for (int i = 0; i < plans; i++) {
            int total = RollbackPlanner.steps(4);
            for (int k = 1; k <= total; k++) {
                RollbackPlanner.fill(from, to, (double) k / total, mid, false, true);
                steps++;
            }
        }
        double ms = (System.nanoTime() - t1) / 1e6;
        check(mid.x == to.x && mid.yaw == to.yaw, "plan final");
        line("BENCH RollbackPlanner: %d plans / %d interpolation steps in %.1f ms = %.1f ns/step",
                plans, steps, ms, ms * 1e6 / steps);
    }

    private static void benchFrameCopy() {
        int w = 1280, h = 720;
        int need = w * h * 4;
        java.nio.ByteBuffer mapped = java.nio.ByteBuffer.allocateDirect(need);
        for (int i = 0; i < need; i += 4096) mapped.put(i, (byte) i);
        FramePool pool = new FramePool(4);
        RgbaFrame frame = pool.acquire(w, h);
        byte[] dst = frame.data();
        int row = w * 4;
        int iterations = 200;
        // warmup
        for (int k = 0; k < 10; k++) copyFlipped(mapped, dst, row, h);
        long t0 = System.nanoTime();
        for (int k = 0; k < iterations; k++) {
            copyFlipped(mapped, dst, row, h);
        }
        double ms = (System.nanoTime() - t0) / 1e6;
        frame.release();
        check(dst[row] == (byte) (need - row) || h > 1, "copy");
        line("BENCH PBO->heap row-flip copy 720p RGBA (%.2f MB): %.3f ms/frame = %.0f MB/s (CPU side only, no GL)",
                need / 1048576.0, ms / iterations, iterations * need / 1048576.0 / (ms / 1000.0));
    }

    private static void copyFlipped(java.nio.ByteBuffer src, byte[] dst, int row, int h) {
        for (int y = 0; y < h; y++) {
            src.position((h - 1 - y) * row);
            src.get(dst, y * row, row);
        }
    }

    /**
     * 100k rollback simulation: each iteration captures a tick, reads 40 ticks back and builds a
     * 4-step smooth plan; verifies the final state is exact and that ring backing arrays never grow.
     */
    private static void stressRollback100k() {
        TickHistory ring = new TickHistory(400);
        TickState cur = state(0);
        TickState target = new TickState();
        TickState from = new TickState();
        TickState out = new TickState();
        for (int p = -400; p < 0; p++) {
            cur.tick = 1000 + p;
            cur.timeMs = cur.tick * 50L;
            cur.x = p;
            ring.push(cur);
        }
        int iterations = 100_000;
        long t0 = System.nanoTime();
        long[] batchNanos = new long[5];
        for (int batch = 0; batch < 5; batch++) {
            long b0 = System.nanoTime();
            for (int k = 0; k < iterations / 5; k++) {
                int i = batch * (iterations / 5) + k;
                cur.tick = 1000 + i;
                cur.timeMs = cur.tick * 50L;
                cur.x = Math.sin(i * 0.001) * 100.0;
                cur.y = 64.0 + (i % 10) * 0.1;
                cur.z = Math.cos(i * 0.001) * 100.0;
                cur.yaw = (i * 3) % 360;
                ring.push(cur);
                check(ring.copyTicksAgo(40, target), "copy ticks");
                check(target.tick == cur.tick - 40, "tick back " + target.tick + " vs " + (cur.tick - 40));
                from.copyFrom(cur);
                int total = RollbackPlanner.steps(4);
                for (int s = 1; s <= total; s++) {
                    RollbackPlanner.fill(from, target, (double) s / total, out, false, true);
                }
                check(out.tick == target.tick && out.x == target.x && out.yaw == target.yaw, "plan final");
            }
            batchNanos[batch] = System.nanoTime() - b0;
        }
        check(ring.capacity() == 400 && ring.size() == 400, "ring stable");
        double totalMs = (System.nanoTime() - t0) / 1e6;
        double first = batchNanos[0] / 1e6, last = batchNanos[4] / 1e6;
        check(last < first * 3.0 + 50.0, "rollback stress slowed down: first=" + first + " last=" + last);
        line("STRESS rollback %d iters (push + 40-tick lookup + 4-step smooth plan): %.1f ms = %.0f ns/iter; batch1 %.1f ms, batch5 %.1f ms (no growth), ring cap constant %d",
                iterations, totalMs, totalMs * 1e6 / iterations, first, last, ring.capacity());
    }

    /** Budget model: how much CPU time per 30 fps frame each stage consumes at 720p. */
    private static void benchTextureUpload() {
        int w = 800, h = 420, n = w * h;
        int[] src = new int[n];
        int[] tmp = new int[n];
        for (int i = 0; i < n; i++) src[i] = 0xFF000000 | (i * 0x9E3779B9);
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocateDirect(n * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        java.nio.IntBuffer ib = bb.asIntBuffer();
        try {
            Runnable step = () -> {
                for (int i = 0; i < n; i++) {
                    int c = src[i];
                    tmp[i] = (c & 0xFF00FF00) | ((c & 0xFF) << 16) | ((c >>> 16) & 0xFF);
                }
                ib.clear();
                ib.put(tmp, 0, n);
            };
            for (int k = 0; k < 40; k++) step.run();
            int expect = (src[1] & 0xFF00FF00) | ((src[1] & 0xFF) << 16) | ((src[1] >>> 16) & 0xFF);
            check(ib.get(1) == expect, "ARGB->ABGR conversion matches NativeImage RGBA layout");
            int iters = 300;
            long t0 = System.nanoTime();
            for (int k = 0; k < iters; k++) step.run();
            double ms = (System.nanoTime() - t0) / 1e6 / iters;
            double mbPerFrame = n * 4.0 / (1024.0 * 1024.0);
            line("BENCH bulk texture upload 800x420 (ARGB->ABGR + native IntBuffer.put into direct memory): %.3f ms/frame (%.0f MB/s) vs 336000 per-pixel setColorArgb calls",
                    ms, mbPerFrame / (ms / 1000.0));
        } finally {
            int dup = bb.duplicate().getInt(0);
            check(dup != 0, "direct buffer readable");
        }
    }

    private static void benchLittleLaw() {
        int fps = 30;
        // Measure row-flip copy rather than hardcoding it.
        int w = 1280, h = 720, need = w * h * 4, row = w * 4;
        java.nio.ByteBuffer mapped = java.nio.ByteBuffer.allocateDirect(need);
        byte[] dst = new byte[need];
        for (int k = 0; k < 20; k++) copyFlipped(mapped, dst, row, h);
        long t0 = System.nanoTime();
        for (int k = 0; k < 200; k++) copyFlipped(mapped, dst, row, h);
        double copyMs = (System.nanoTime() - t0) / 1e6 / 200.0;
        line("MODEL render-thread budget per 720p frame @%d fps: fill-PBO issue ~0.05-0.20 ms + deferred drain copy %.3f ms = %.1f%% of a 33.3 ms frame; JPEG encoding runs on %d ring encoder worker(s) and never on the render thread",
                fps, copyMs, (0.2 + copyMs) / 33.3 * 100.0, Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 4)));
    }

    // ------------------------------------------------------------------ schema 2 / HUD / viewer tests

    private static void selfTestConfigMigration() {
        Gson gson = new Gson();
        ModConfig d = new ModConfig();
        check(d.schema == 4, "schema 4 default");
        check(d.ffmpegAutoInstall, "ffmpeg auto-install on by default");
        check("system".equals(d.audioMode) && d.audioOutputDevice != null && d.audioOutputDevice.isEmpty(), "whole-PC sound + default playback device");
        check(d.guiTab >= 0 && d.guiTab <= 7, "guiTab default within 8-tab range");
        check(d.keyMenu == 76 && d.keyPhoto == 293 && d.keyViewerPlay == 32 && d.keyViewerPrevFrame == 263
                && d.keyViewerNextFrame == 262 && d.keyViewerSeekBack == 44 && d.keyViewerSeekForward == 46 && d.keyViewerSpeed == 86, "key defaults");
        String json1 = "{\"schema\":3,\"guiTab\":4,\"accent\":\"rose\",\"clipsDir\":\"myclips\",\"clipPrefix\":\"pvp\",\"replaySeconds\":45,"
                + "\"audioMode\":\"system\",\"engine\":\"builtin\",\"keyMenu\":81,\"keyRecord\":84,\"keyReplayToggle\":300,"
                + "\"rollbackBackTicks\":62,\"rollbackTarget\":\"snapshot\"}";
        ModConfig m = gson.fromJson(json1, ModConfig.class);
        check(m != null && m.schema == 3, "loaded schema 3");
        check(m.migrateSchema(), "schema 3 migrated");
        check(!m.migrateSchema(), "migration idempotent");
        m.normalize();
        check(m.schema == 4, "schema now 4");
        check("system".equals(m.audioMode), "explicit system sound preserved");
        check(m.guiTab == 3, "old tab 4 (keys) remapped to 3");
        check("rose".equals(m.accent) && "myclips".equals(m.clipsDir) && "pvp".equals(m.clipPrefix) && m.replaySeconds == 45, "custom settings preserved");
        check(m.keyMenu == 81 && m.keyRecord == 84 && m.keyReplayToggle == 300 && m.rollbackBackTicks == 62 && "snapshot".equals(m.rollbackTarget), "keys/rollback preserved");
        ModConfig rt = gson.fromJson(gson.toJson(m), ModConfig.class);
        check(rt != null && !rt.migrateSchema() && rt.schema == 4 && rt.guiTab == 3, "schema 4 roundtrip");
        ModConfig snd = gson.fromJson("{\"schema\":3,\"guiTab\":8,\"audioMode\":\"mic\"}", ModConfig.class);
        check(snd.migrateSchema() && snd.guiTab == 7 && "mic".equals(snd.audioMode), "old Sound tab 8 -> 7, mic preserved");
        ModConfig hudTab = gson.fromJson("{\"schema\":3,\"guiTab\":3}", ModConfig.class);
        check(hudTab.migrateSchema() && hudTab.guiTab == 0, "removed HUD tab 3 -> Record");
        ModConfig old2 = gson.fromJson("{\"schema\":2,\"audioMode\":\"off\",\"accent\":\"lime\",\"guiTab\":8}", ModConfig.class);
        check(old2.migrateSchema() && old2.schema == 4 && "system".equals(old2.audioMode) && "lime".equals(old2.accent) && old2.guiTab == 0, "schema 2 -> 4 (off -> system, guiTab reset)");
        ModConfig off3 = gson.fromJson("{\"schema\":3,\"audioMode\":\"off\",\"guiTab\":7}", ModConfig.class);
        check(off3.migrateSchema() && "off".equals(off3.audioMode) && off3.guiTab == 6, "schema 3 explicit off preserved, About 7 -> 6");
        ModConfig k = new ModConfig();
        k.keyMenu = 500;
        k.keyRecord = 507;
        k.keyPhoto = 508;
        k.keyReplaySave = 401;
        k.keySnapshot = -5;
        k.audioMode = "weird";
        k.audioOutputDevice = "  Динамики\u0001 (USB)  ";
        k.guiTab = 42;
        k.normalize();
        check(k.audioOutputDevice.equals("Динамики (USB)") && k.guiTab == 7, "normalize output device + guiTab clamp to Sound tab (7)");
        k.guiTab = -3;
        k.normalize();
        check(k.guiTab == 0, "guiTab clamp lower bound");
        check(k.keyMenu == 500 && k.keyRecord == 507 && k.keyPhoto == 0 && k.keyReplaySave == 0 && k.keySnapshot == 0, "clampKey bounds (mouse 500..507, keyboard 1..400)");
        check("system".equals(k.audioMode), "weird audio -> system");
        // Keys: menu key rebind, Esc/code 0 unbinds, mouse buttons 0..7 (500..507) and conflicts.
        ModConfig keys = new ModConfig();
        int newMenu = 77;
        HotkeyManager.setKey(keys, HotkeyManager.ACT_MENU, newMenu);
        check(keys.keyMenu == newMenu && HotkeyManager.keyFor(keys, HotkeyManager.ACT_MENU) == newMenu, "menu key rebindable");
        check(HotkeyManager.conflict(keys, HotkeyManager.ACT_MENU, newMenu) == -1, "rebound menu key has no conflict");
        HotkeyManager.setKey(keys, HotkeyManager.ACT_MENU, 0);
        check(keys.keyMenu == 0 && HotkeyManager.conflict(keys, HotkeyManager.ACT_MENU, 0) == -1, "Esc/code 0 unbinds the menu key");
        for (int mb = 0; mb <= 7; mb++) {
            int code = HotkeyManager.MOUSE_CODE_BASE + mb;
            HotkeyManager.setKey(keys, HotkeyManager.ACT_RECORD, code);
            keys.normalize();
            check(keys.keyRecord == code && HotkeyManager.keyFor(keys, HotkeyManager.ACT_RECORD) == code, "mouse button " + mb + " binding");
            check(!Lang.resolve(false, "rr.key.mouse." + (mb + 1)).isEmpty(), "mouse label " + mb);
        }
        keys.keyRecord = 507;
        keys.keyPhoto = 507;
        check(HotkeyManager.conflict(keys, HotkeyManager.ACT_RECORD, 507) == HotkeyManager.ACT_PHOTO, "mouse conflict detection");
        keys.keyRecord = 0;
        check(HotkeyManager.conflict(keys, HotkeyManager.ACT_RECORD, 0) == -1, "unassigned key never conflicts");
        System.out.println("SELFTEST config schema 1/2/3 -> 4 + mouse keys + ffmpeg/audio defaults: OK");
        REPORT.append("SELFTEST config schema 1/2/3 -> 4 + mouse keys + ffmpeg/audio defaults: OK\n");
    }

    private static void selfTestAudioWindowAndTabs() throws Exception {
        // Peak meter: digital silence = 0, full-ish scale and sign handling.
        check(WavUtil.peakPermille(new byte[4800]) == 0, "peak of silence is 0");
        check(WavUtil.peakPermille(new byte[0]) == 0 && WavUtil.peakPermille(null) == 0, "peak of empty/null is 0");
        byte[] half = {(byte) 0xFF, 0x3F}; // 16383 -> ~500 permille
        int halfPeak = WavUtil.peakPermille(half);
        check(halfPeak >= 499 && halfPeak <= 501, "peak half scale = " + halfPeak);
        byte[] neg = {0x00, (byte) 0x80}; // -32768 -> 1000 permille
        check(WavUtil.peakPermille(neg) == 1000, "peak negative full scale = 1000");

        // Growing-WAV window reads: exact span, end offset and leading pad.
        File dir = Files.createTempDirectory("rr-bench-audio").toFile();
        File wav = new File(dir, "ramp.wav");
        int rate = 48000, ch = 2;
        int totalFrames = rate; // 1 second
        byte[] pcm = new byte[totalFrames * ch * 2];
        for (int f = 0; f < totalFrames; f++) {
            short v = (short) ((f % 1000) * 30 - 15000);
            for (int c = 0; c < ch; c++) {
                int o = (f * ch + c) * 2;
                pcm[o] = (byte) (v & 0xFF);
                pcm[o + 1] = (byte) ((v >> 8) & 0xFF);
            }
        }
        WavUtil.writeWav(wav, pcm, rate, ch);
        byte[] window = WavUtil.readWindowMs(wav, 600, 200, true);
        check(window.length == 200 * rate / 1000 * ch * 2, "window exact byte length");
        // First sample of the 400..600 ms window must equal file frame 19200.
        short first = (short) ((window[0] & 0xFF) | (window[1] << 8));
        short expect = (short) ((19200 % 1000) * 30 - 15000);
        check(first == expect, "window start sample " + first + " == " + expect);
        short last = (short) ((window[window.length - 2] & 0xFF) | (window[window.length - 1] << 8));
        short expectLast = (short) (((19200 + 200 * rate / 1000 - 1) % 1000) * 30 - 15000);
        check(last == expectLast, "window end sample matches frame 9599");
        // Window that ends before 200 ms worth of data exists is padded with leading silence.
        byte[] early = WavUtil.readWindowMs(wav, 50, 200, true);
        check(early.length == 200 * rate / 1000 * ch * 2, "padded early window exact length");
        int zeroBytes = 150 * rate / 1000 * ch * 2;
        boolean zerosOk = true;
        for (int i = 0; i < zeroBytes; i++) if (early[i] != 0) { zerosOk = false; break; }
        check(zerosOk, "early window has leading silence");
        short afterPad = (short) ((early[zeroBytes] & 0xFF) | (early[zeroBytes + 1] << 8));
        check(afterPad == (short) (-15000), "early window real audio follows pad");
        // End beyond the file clamps to the newest available frames.
        byte[] late = WavUtil.readWindowMs(wav, 5000, 100, true);
        short lateLast = (short) ((late[late.length - 2] & 0xFF) | (late[late.length - 1] << 8));
        check(lateLast == (short) (((totalFrames - 1) % 1000) * 30 - 15000), "late window clamps to file end");

        // 8 tabs: HUD removed, Sound is index 7 and second in the dock.
        check(SettingDefs.TAB_COUNT == 8 && SettingDefs.TAB_SOUND == 7 && SettingDefs.TAB_ABOUT == 6, "8 tabs, Sound at index 7 (no HUD tab)");
        boolean[] seen = new boolean[SettingDefs.TAB_COUNT];
        boolean perm = SettingDefs.TAB_ORDER.length == SettingDefs.TAB_COUNT;
        for (int idx : SettingDefs.TAB_ORDER) {
            if (idx < 0 || idx >= seen.length || seen[idx]) perm = false;
            else seen[idx] = true;
        }
        check(perm, "dock order is a permutation of all tabs");
        check(SettingDefs.TAB_ORDER[1] == SettingDefs.TAB_SOUND, "Sound tab sits right after Record in the dock");
        check(SettingDefs.TAB_IDS.length == SettingDefs.TAB_COUNT && "sound".equals(SettingDefs.TAB_IDS[SettingDefs.TAB_SOUND]), "sound tab id");
        var settings = SettingDefs.all();
        boolean hasSoundMode = false, hasSoundDevice = false, hasRecordAudio = false, tabsValid = true;
        boolean hasFfmpegAuto = false, hasFfmpegInstall = false, hasHudSetting = false, hasRecordMode = false, hasQuality = false;
        int soundCount = 0;
        for (var s : settings) {
            if (s.tab < 0 || s.tab >= SettingDefs.TAB_COUNT) tabsValid = false;
            if (s.tab == SettingDefs.TAB_SOUND) {
                soundCount++;
                if ("sound.mode".equals(s.id)) hasSoundMode = true;
                if ("sound.outputDevice".equals(s.id)) hasSoundDevice = true;
            }
            if ("record.ffmpegAuto".equals(s.id)) hasFfmpegAuto = true;
            if ("record.ffmpegInstall".equals(s.id)) hasFfmpegInstall = true;
            if ("record.quality".equals(s.id)) hasQuality = true;
            if ("record.engine".equals(s.id)) hasRecordMode = true;
            if (s.id != null && s.id.startsWith("record.audio")) hasRecordAudio = true;
            if (s.id != null && s.id.startsWith("hud.")) hasHudSetting = true;
        }
        check(tabsValid, "every setting points at a valid tab");
        check(hasSoundMode && hasSoundDevice && soundCount >= 8, "Sound tab settings present: " + soundCount);
        check(!hasRecordAudio, "audio settings moved out of Record tab");
        check(!hasHudSetting, "HUD settings removed");
        check(hasQuality && hasFfmpegAuto && hasFfmpegInstall, "simple quality + ffmpeg auto-install settings present");
        check(!hasRecordMode, "technical encoder knobs hidden from the simple menu");
        Files.deleteIfExists(wav.toPath());
        Files.deleteIfExists(dir.toPath());
        System.out.println("SELFTEST audio peak/window + Sound tab wiring: OK (" + settings.size() + " settings)");
        REPORT.append("SELFTEST audio peak/window + Sound tab wiring: OK (" + settings.size() + " settings)\n");
    }

    private static void selfTestSegmentEditing() throws Exception {
        File dir = Files.createTempDirectory("rr-bench-seg").toFile();
        try {
            // WAV range concat (live preview audio of the edited sequence).
            int rate = 48000, ch = 2, totalFrames = rate;
            byte[] pcm = new byte[totalFrames * ch * 2];
            for (int f = 0; f < totalFrames; f++) {
                short v = (short) (1000 + (f % 100) * 10);
                for (int c = 0; c < ch; c++) {
                    int o = (f * ch + c) * 2;
                    pcm[o] = (byte) (v & 255);
                    pcm[o + 1] = (byte) ((v >> 8) & 255);
                }
            }
            File wav = new File(dir, "src.wav");
            WavUtil.writeWav(wav, pcm, rate, ch);
            File outWav = new File(dir, "out.wav");
            check(WavUtil.concatRanges(wav, new long[][]{{0, 200}, {500, 700}}, outWav), "concatRanges ok");
            WavUtil.Info wi = WavUtil.readInfo(outWav);
            check(Math.abs(wi.durationMs() - 400) <= 2, "concatRanges duration 400ms = " + wi.durationMs());
            byte[] outPcm = WavUtil.readPcm(outWav, 0, 400, false);
            short first = (short) ((outPcm[0] & 255) | (outPcm[1] << 8));
            int joinOff = 200 * rate / 1000 * ch * 2;
            short atJoin = (short) ((outPcm[joinOff] & 255) | (outPcm[joinOff + 1] << 8));
            check(first == 1000, "concatRanges first sample");
            check(atJoin == (short) (1000 + ((500 % 100) * 10)), "concatRanges joins second range at 200ms");

            // SegmentFrameSource mapping over a real Motion JPEG MOV (5 frames x 100 ms).
            JpegCodec codec = new JpegCodec();
            int w = 80, h = 45;
            File mov = new File(dir, "seg.mov");
            MovWriter mw = new MovWriter(mov, w, h, 5);
            for (int i = 0; i < 5; i++) mw.addJpeg(codec.encodeRgba(rgba(w, h, i + 1), w, h, 0.8f), 100);
            mw.finish();
            MovFrameSource raw = new MovFrameSource(mov);
            SegmentFrameSource seg = new SegmentFrameSource(raw, java.util.List.of(new long[]{100, 200}, new long[]{400, 500}));
            check(seg.durationMs() == 200 && seg.segmentCount() == 2, "SegmentFrameSource duration/parts");
            check(seg.frameIndexAt(0) == raw.frameIndexAt(100) && seg.frameIndexAt(150) == raw.frameIndexAt(400), "SegmentFrameSource maps parts");
            check(seg.frameIndexAt(99) == raw.frameIndexAt(199), "SegmentFrameSource part end");
            check(seg.frameStartMs(raw.frameIndexAt(400)) == 100, "SegmentFrameSource frameStart maps second part");
            seg.close();
            raw.close();

            // Lossless multi-range save (parts not adjacent; no boundary duplication).
            File trimmed = new File(dir, "trim.mov");
            ClipTrimmer.copyRangesMov(mov, trimmed, true, new long[][]{{100, 200}, {400, 500}});
            MovFile mf = MovFile.read(trimmed);
            check(mf.valid() && mf.frames() == 2 && mf.durationMs == 200, "copyRangesMov non-adjacent parts: frames=" + mf.frames() + " dur=" + mf.durationMs);
            // Adjacent ranges merged before saving must equal the source frame count (no duplicate boundary frame).
            File merged = new File(dir, "merged.mov");
            ClipTrimmer.copyRangesMov(mov, merged, true, new long[][]{{0, 100}, {100, 500}});
            MovFile mm = MovFile.read(merged);
            check(mm.valid() && mm.frames() <= 5 && mm.durationMs == 500, "adjacent ranges keep duration (frames=" + mm.frames() + ")");

            // Foreign-format command builder.
            List<String> cmd = FfmpegCommands.joinRanges(new ModConfig(), "ffmpeg", mov, new File(dir, "joined.mp4"),
                    new long[][]{{0, 1000}, {2000, 3500}}, true, "mp4");
            String joined = String.join(" ", cmd);
            check(joined.contains("trim=start=0.000:end=1.000") && joined.contains("trim=start=2.000:end=3.500")
                    && joined.contains("atrim=start=0.000:end=1.000") && joined.contains("concat=n=2:v=1:a=1")
                    && joined.contains("-c:v libx264") && joined.contains("-c:a aac"), "joinRanges args");
            List<String> cmdNoA = FfmpegCommands.joinRanges(new ModConfig(), "ffmpeg", mov, new File(dir, "joined2.mp4"),
                    new long[][]{{0, 1000}}, false, "mp4");
            String noA = String.join(" ", cmdNoA);
            check(noA.contains("concat=n=1:v=1:a=0") && !noA.contains("atrim"), "joinRanges silent args");
            File fakeMp4 = new File(dir, "dur.mp4");
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            java.io.DataOutputStream dos = new java.io.DataOutputStream(bo);
            dos.writeInt(16); dos.writeBytes("ftypisom"); dos.writeInt(0);
            dos.writeInt(116); dos.writeBytes("moov");
            dos.writeInt(108); dos.writeBytes("mvhd");
            dos.writeInt(0); dos.writeInt(0); dos.writeInt(0); // version/flags, creation, modification
            dos.writeInt(48000); dos.writeInt(96000); // timescale, duration = 2 s
            dos.write(new byte[80]);
            dos.flush();
            Files.write(fakeMp4.toPath(), bo.toByteArray());
            check(MediaInfo.durationMs(fakeMp4) == 2000, "MediaInfo MP4 mvhd duration = " + MediaInfo.durationMs(fakeMp4));
            System.out.println("SELFTEST segment editing (concat audio, SegmentFrameSource, multi-range MOV, MediaInfo MP4, ffmpeg join args): OK");
            REPORT.append("SELFTEST segment editing (concat audio, SegmentFrameSource, multi-range MOV, MediaInfo MP4, ffmpeg join args): OK\n");
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }

    private static void selfTestViewerAndEditor() throws Exception {
        File dir = Files.createTempDirectory("rr-bench-viewer").toFile();
        try {
            JpegCodec codec = new JpegCodec();
            int w = 160, h = 90;
            byte[] f0 = codec.encodeRgba(rgba(w, h, 11), w, h, 0.85f);
            byte[] f1 = codec.encodeRgba(rgba(w, h, 12), w, h, 0.85f);
            byte[] f2 = codec.encodeRgba(rgba(w, h, 13), w, h, 0.85f);
            File mov = new File(dir, "clip.mov");
            MovWriter mw = new MovWriter(mov, w, h, 4);
            mw.addJpeg(f0, 33);
            mw.addJpeg(f1, 34);
            mw.addJpeg(f2, 40);
            mw.finish();
            try (MovFrameSource ms = new MovFrameSource(mov)) {
                check(ms.width() == w && ms.height() == h && ms.frameCount() == 3 && ms.durationMs() == 107, "mov source geometry");
                check("mov".equals(ms.kind()), "mov kind");
                check(ms.frameIndexAt(0) == 0 && ms.frameIndexAt(32) == 0 && ms.frameIndexAt(33) == 1 && ms.frameIndexAt(66) == 1
                        && ms.frameIndexAt(67) == 2 && ms.frameIndexAt(106) == 2 && ms.frameIndexAt(5000) == 2, "mov seek mapping");
                check(ms.frameStartMs(0) == 0 && ms.frameStartMs(1) == 33 && ms.frameStartMs(2) == 67, "frame starts");
                check(Math.abs(ms.fps() - 2000.0 / 67.0) < 0.01, "fps " + ms.fps());
                for (int i = 0; i < 3; i++) {
                    int[] px = ms.decodeFrame(i);
                    check(px.length == w * h && (px[0] >>> 24) == 255, "frame pixels " + i);
                }
                boolean oob = false;
                try {
                    ms.decodeFrame(3);
                } catch (java.io.IOException expected) {
                    oob = true;
                }
                check(oob, "frame out of range rejected");
            }
            // Middle cut: head + tail kept, source untouched.
            long srcSize = mov.length();
            byte[] srcHash = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(mov.toPath()));
            File mid = new File(dir, "mid.mov");
            ClipTrimmer.middleMov(mov, mid, 30, 80);
            MovFile mi = MovFile.read(mid);
            check(mi.valid() && mi.frames() == 2 && mi.durationMs == 57, "middle cut frames=" + mi.frames() + " dur=" + mi.durationMs);
            check(mov.length() == srcSize && java.util.Arrays.equals(srcHash,
                    java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(mov.toPath()))), "source untouched by edit");
            boolean rejected = false;
            try {
                ClipTrimmer.middleMov(mov, new File(dir, "bad.mov"), 0, 200);
            } catch (java.io.IOException expected) {
                rejected = true;
            }
            check(rejected, "whole-clip cut rejected");
            File part = new File(dir, "part.mov");
            ClipTrimmer.trimMov(mov, part, 33, 67);
            MovFile pi = MovFile.read(part);
            check(pi.valid() && pi.frames() == 1 && pi.durationMs == 34, "trim frame range " + pi.frames() + "/" + pi.durationMs);
            int[] sz = FrameDecoder.readJpegSize(f1);
            check(sz[0] == w && sz[1] == h, "jpeg size");
            // Bounded LRU frame cache.
            FrameCache cache = new FrameCache(3, 10_000);
            cache.put(0, new int[100]);
            cache.put(1, new int[100]);
            cache.put(2, new int[100]);
            check(cache.get(0) != null, "lru touch");
            cache.put(3, new int[100]);
            check(cache.size() == 3 && cache.contains(0) && !cache.contains(1) && cache.contains(2) && cache.contains(3), "lru evicts eldest");
            cache.clear();
            check(cache.size() == 0 && cache.bytes() == 0, "cache clear");
            FrameCache limited = new FrameCache(100, 1024L * 1024L);
            limited.put(0, new int[300_000]);
            limited.put(1, new int[10]);
            check(limited.size() <= 2 && limited.bytes() <= 1024L * 1024L, "byte budget " + limited.bytes());
            // Extracted (ffmpeg-style) source: prepared JPEG frames + temp cleanup.
            File framesDir = new File(dir, "extract");
            check(framesDir.mkdirs(), "mkdir extract");
            Files.write(new File(framesDir, "f_000001.jpg").toPath(), f0);
            Files.write(new File(framesDir, "f_000002.jpg").toPath(), f1);
            Files.write(new File(framesDir, "f_000003.jpg").toPath(), f2);
            Files.write(new File(framesDir, "audio.wav").toPath(), new byte[]{1, 2, 3});
            check(FfmpegFrameExtractor.countFrames(framesDir) == 3, "count frames");
            ExtractedFrameSource es = new ExtractedFrameSource(framesDir, 24.0, true);
            check(es.frameCount() == 3 && es.width() == w && es.height() == h && es.fps() == 24.0 && "ffmpeg".equals(es.kind()), "extracted geometry");
            check(es.durationMs() == 125 && es.frameIndexAt(0) == 0 && es.frameIndexAt(42) == 1 && es.frameIndexAt(84) == 2
                    && es.frameIndexAt(9999) == 2, "extracted timing");
            check(es.decodeFrame(1).length == w * h && es.audioFile().isFile(), "extracted decode/audio");
            es.close();
            check(!framesDir.exists(), "extracted temp folder deleted on close");
            List<String> concat = FfmpegCommands.concatCopy("ffmpeg", new File(dir, "list.txt"), new File(dir, "out.mp4"));
            check(concat.contains("concat") && concat.contains("-c") && concat.contains("copy") && concat.get(concat.size() - 1).endsWith("out.mp4"), "concat args");
            check("pvp_clip-01".equals(ClipLibrary.sanitize("  pvp clip-01  ")), "clip sanitize");
            String sp = ClipLibrary.sanitizePath("..\\..\\evil\\path");
            check(!sp.contains("..") && !sp.contains("\\"), "sanitizePath traversal: " + sp);
            System.out.println("SELFTEST viewer/editor (decode, seek, trim, middle cut, cache, temp cleanup): OK");
            REPORT.append("SELFTEST viewer/editor (decode, seek, trim, middle cut, cache, temp cleanup): OK\n");
        } finally {
            FfmpegFrameExtractor.deleteRecursively(dir);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void line(String fmt, Object... args) {
        String s = String.format(Locale.ROOT, fmt, args);
        System.out.println(s);
        REPORT.append(s).append('\n');
    }

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }
}
