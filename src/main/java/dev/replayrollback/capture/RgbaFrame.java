package dev.replayrollback.capture;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Reference-counted RGBA frame backed by a pooled heap buffer. One instance is produced per capture
 * and shared by all consumers (video writer, replay encoders, PNG saver) without copying pixels;
 * the buffer returns to its {@link FramePool} when the last consumer releases it.
 */
public final class RgbaFrame {
    private final FramePool pool;
    private byte[] data;
    private int width;
    private int height;
    private long timestampMs;
    private long sequence;
    private final AtomicInteger refs = new AtomicInteger(0);
    private boolean sentinel;

    RgbaFrame(FramePool pool, byte[] data) {
        this.pool = pool;
        this.data = data;
    }

    private RgbaFrame() {
        this.pool = null;
        this.sentinel = true;
    }

    /** Queue stop marker (not a real frame; retain/release are no-ops). */
    public static RgbaFrame sentinel() {
        return new RgbaFrame();
    }

    public boolean isSentinel() {
        return sentinel;
    }

    void init(int width, int height, long sequence) {
        this.width = width;
        this.height = height;
        this.sequence = sequence;
        this.timestampMs = 0L;
        this.refs.set(1);
    }

    public byte[] data() {
        return data;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public long timestampMs() {
        return timestampMs;
    }

    public void timestampMs(long value) {
        this.timestampMs = value;
    }

    public long sequence() {
        return sequence;
    }

    public int refCount() {
        return refs.get();
    }

    public void retain() {
        if (sentinel) return;
        int n = refs.incrementAndGet();
        if (n <= 1) throw new IllegalStateException("RgbaFrame retained after release");
    }

    public void release() {
        if (sentinel) return;
        int n = refs.decrementAndGet();
        if (n < 0) throw new IllegalStateException("RgbaFrame released too many times");
        if (n == 0) {
            if (pool != null) pool.recycle(this);
        }
    }

    void resetForPool() {
        // Keep the array reference so the pool can hand it out again; drop metadata only.
        this.width = 0;
        this.height = 0;
        this.timestampMs = 0L;
        this.sequence = 0L;
    }

    byte[] rawData() {
        return data;
    }

    void setData(byte[] data) {
        this.data = data;
    }
}
