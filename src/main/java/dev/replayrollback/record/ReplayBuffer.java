package dev.replayrollback.record;

import dev.replayrollback.capture.RgbaFrame;
import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.media.JpegCodec;
import dev.replayrollback.media.JpegRing;
import dev.replayrollback.util.FrameStats;

import java.util.ArrayList;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Rolling buffer of the last N seconds of gameplay, stored as JPEG frames inside a lock-short
 * {@link JpegRing}. Frames arrive as pooled {@link RgbaFrame}s; encoding runs on a small pool of
 * daemon workers (1–3 depending on CPU count) and results are committed in sequence order.
 * The render thread only performs a retain + task submission (no copy, no encode, no blocking).
 */
public final class ReplayBuffer {
    public static final class Snapshot {
        public final byte[][] jpegs;
        public final long[] times;
        public final int count;
        public final int width;
        public final int height;
        public final long[] markers;

        Snapshot(byte[][] jpegs, long[] times, int count, int width, int height, long[] markers) {
            this.jpegs = jpegs;
            this.times = times;
            this.count = count;
            this.width = width;
            this.height = height;
            this.markers = markers;
        }
    }

    private record Committed(byte[] jpeg, long atMs, int w, int h) {
    }

    private final int workers;
    private final int maxPending;
    private final ExecutorService encoder;
    private final ThreadLocal<JpegCodec> codecs = ThreadLocal.withInitial(JpegCodec::new);
    private final JpegRing ring = new JpegRing(64);
    private final Object commitLock = new Object();
    private final TreeMap<Long, Committed> reorder = new TreeMap<>();
    private final ArrayList<Long> markers = new ArrayList<>();
    private final AtomicInteger pending = new AtomicInteger();

    // Guarded by commitLock.
    private long generation;
    private long nextSeq;
    private long nextCommitSeq;
    private int width;
    private int height;

    private volatile boolean paused;
    private volatile long lastOfferAt;
    private volatile long lastEncodedAt;
    private volatile String lastError;

    public ReplayBuffer() {
        int cores = Runtime.getRuntime().availableProcessors();
        this.workers = Math.max(1, Math.min(4, cores / 4));
        this.maxPending = workers * 2;
        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "ReplayRollback-ring-encoder");
            t.setDaemon(true);
            return t;
        };
        this.encoder = Executors.newFixedThreadPool(workers, tf);
    }

    public int workers() {
        return workers;
    }

    public int pending() {
        return pending.get();
    }

    public boolean isPaused() {
        return paused;
    }

    public void setPaused(boolean value) {
        if (paused == value) return;
        paused = value;
        if (!value) lastOfferAt = 0L;
    }

    private static int capacityFor(ModConfig cfg) {
        return Math.max(64, cfg.replaySeconds * cfg.replayFps + cfg.replayFps + 8);
    }

    public boolean wants(long nowMs) {
        ModConfig cfg = ConfigManager.get();
        if (!cfg.replayEnabled || paused) return false;
        long interval = 1000L / Math.max(1, cfg.replayFps);
        return nowMs - lastOfferAt >= interval - 2L && pending.get() < maxPending;
    }

    /**
     * Called on the render thread. The frame is retained by the encoder task; the caller keeps its
     * own reference. Returns true when the frame was accepted for encoding.
     */
    public boolean offer(RgbaFrame frame, long nowMs) {
        if (frame == null || frame.isSentinel()) return false;
        ModConfig cfg = ConfigManager.get();
        if (!cfg.replayEnabled || paused) return false;
        int w = frame.width();
        int h = frame.height();
        if (w <= 0 || h <= 0) return false;
        long interval = 1000L / Math.max(1, cfg.replayFps);
        if (nowMs - lastOfferAt < interval - 2L) return false;
        if (pending.get() >= maxPending) {
            FrameStats.get().recordRingDrop();
            return false;
        }

        final long myGen;
        final long seq;
        final float quality = cfg.ringQuality / 100f;
        final int cap = capacityFor(cfg);
        synchronized (commitLock) {
            if (cap > ring.capacity()) ring.ensureCapacity(cap);
            if (w != width || h != height) {
                // Resolution/framing changed: old frames would not match; restart the ring sequence.
                generation++;
                nextSeq = 0;
                nextCommitSeq = 0;
                reorder.clear();
                ring.clear();
                markers.clear();
                width = w;
                height = h;
            }
            myGen = generation;
            seq = nextSeq++;
        }
        lastOfferAt = nowMs;
        pending.incrementAndGet();
        FrameStats.get().recordRingOffer();
        frame.retain();
        try {
            encoder.execute(() -> encodeTask(frame, myGen, seq, nowMs, w, h, quality));
        } catch (Throwable rejected) {
            pending.decrementAndGet();
            lastError = "encoder rejected task";
            synchronized (commitLock) {
                commitLocked(myGen, seq, null, nowMs, w, h, cfg);
            }
            frame.release();
            return false;
        }
        return true;
    }

    private void encodeTask(RgbaFrame frame, long gen, long seq, long atMs, int w, int h, float quality) {
        byte[] jpeg = null;
        try {
            long t0 = System.nanoTime();
            jpeg = codecs.get().encodeRgba(frame.data(), w, h, quality);
            FrameStats.get().recordEncode(System.nanoTime() - t0);
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
        } finally {
            lastEncodedAt = System.currentTimeMillis();
            frame.release();
        }
        try {
            synchronized (commitLock) {
                commitLocked(gen, seq, jpeg, atMs, w, h, ConfigManager.get());
            }
        } finally {
            pending.decrementAndGet();
        }
    }

    private void commitLocked(long gen, long seq, byte[] jpeg, long atMs, int w, int h, ModConfig cfg) {
        if (gen != generation) return;
        if (seq != nextCommitSeq) FrameStats.get().recordRingOutOfOrder();
        reorder.put(seq, new Committed(jpeg, atMs, w, h));
        long windowMs = cfg.replaySeconds * 1000L;
        long maxBytes = cfg.replayMaxMemoryMb * 1024L * 1024L;
        while (true) {
            long key = nextCommitSeq;
            if (!reorder.containsKey(key)) break;
            Committed done = reorder.remove(key);
            nextCommitSeq++;
            if (done == null || done.jpeg() == null) continue;
            if (done.w() != width || done.h() != height) continue;
            int evicted = ring.add(done.jpeg(), done.atMs(), windowMs, maxBytes);
            FrameStats.get().recordRingCommit();
            FrameStats.get().recordRingEvicted(evicted);
            long newest = ring.newestAt();
            long cutoff = newest - windowMs;
            if (!markers.isEmpty()) {
                markers.removeIf(m -> m < cutoff);
            }
        }
    }

    public void clear() {
        synchronized (commitLock) {
            generation++;
            nextSeq = 0;
            nextCommitSeq = 0;
            reorder.clear();
            ring.clear();
            markers.clear();
            width = 0;
            height = 0;
            lastOfferAt = 0L;
            lastEncodedAt = 0L;
        }
    }

    public int frameCount() {
        return ring.size();
    }

    public long bytes() {
        return ring.bytes();
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public long newestAt() {
        return ring.newestAt();
    }

    public long oldestAt() {
        return ring.oldestAt();
    }

    public long durationMs() {
        return ring.durationMs();
    }

    public long spanAgainst(long nowMs) {
        return ring.spanAgainst(nowMs, paused);
    }

    public long lastEncodedAt() {
        return lastEncodedAt;
    }

    public String lastError() {
        return lastError;
    }

    /** Adds a highlight marker at the newest buffered frame timestamp. */
    public boolean addMarker() {
        synchronized (commitLock) {
            if (ring.size() == 0) return false;
            markers.add(ring.newestAt());
            return true;
        }
    }

    public int markerCount() {
        synchronized (commitLock) {
            return markers.size();
        }
    }

    public void clearMarkers() {
        synchronized (commitLock) {
            markers.clear();
        }
    }

    /** Copies references to the last {@code saveSeconds} of frames (never blocks on encoders). */
    public Snapshot snapshotForSave(int saveSeconds, long nowMs) {
        synchronized (commitLock) {
            if (ring.size() < 2) return null;
            long newest = ring.newestAt();
            long ref = paused ? newest : Math.max(nowMs, newest);
            long cutoff = ref - Math.max(1, saveSeconds) * 1000L;
            JpegRing.Snapshot js = ring.snapshotSince(cutoff, 90);
            if (js.count < 2) return null;
            long first = js.times[0];
            long last = js.times[js.count - 1];
            long[] marks;
            if (markers.isEmpty()) {
                marks = EMPTY_LONGS;
            } else {
                int n = 0;
                for (Long m : markers) if (m >= first && m <= last) n++;
                marks = new long[n];
                int k = 0;
                for (Long m : markers) if (m >= first && m <= last) marks[k++] = m - first;
            }
            return new Snapshot(js.jpegs, js.times, js.count, width, height, marks);
        }
    }

    private static final long[] EMPTY_LONGS = new long[0];

    /** Test/diagnostic hook: exposes the ring for assertions. */
    public JpegRing ringForTests() {
        return ring;
    }
}
