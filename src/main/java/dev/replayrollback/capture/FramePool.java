package dev.replayrollback.capture;

import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Small lock-protected pool of {@link RgbaFrame} wrappers and their byte[] buffers. Steady-state
 * capture reuses frames and arrays, so the render thread performs zero heap allocations per frame.
 */
public final class FramePool {
    private final ArrayDeque<RgbaFrame> free = new ArrayDeque<>();
    private final int maxPooled;
    private int expectedLength = -1;
    private final AtomicLong allocated = new AtomicLong();
    private final AtomicLong reused = new AtomicLong();
    private final AtomicLong recycled = new AtomicLong();
    private final AtomicLong discarded = new AtomicLong();

    public FramePool(int maxPooled) {
        this.maxPooled = Math.max(2, maxPooled);
    }

    public synchronized RgbaFrame acquire(int width, int height) {
        int need = width * height * 4;
        if (expectedLength != need) {
            // Window/config size changed: old arrays cannot be reused for the new frame size.
            if (!free.isEmpty()) {
                discarded.addAndGet(free.size());
                free.clear();
            }
            expectedLength = need;
        }
        RgbaFrame frame = free.pollFirst();
        if (frame == null) {
            frame = new RgbaFrame(this, new byte[need]);
            allocated.incrementAndGet();
        } else {
            reused.incrementAndGet();
            if (frame.rawData().length != need) {
                frame.setData(new byte[need]);
                allocated.incrementAndGet();
            }
        }
        frame.init(width, height, reused.get() + allocated.get());
        return frame;
    }

    synchronized void recycle(RgbaFrame frame) {
        byte[] data = frame.rawData();
        if (expectedLength != data.length || free.size() >= maxPooled) {
            discarded.incrementAndGet();
            return;
        }
        frame.resetForPool();
        free.addLast(frame);
        recycled.incrementAndGet();
    }

    public synchronized int pooled() {
        return free.size();
    }

    public synchronized int expectedLength() {
        return expectedLength;
    }

    public long allocated() {
        return allocated.get();
    }

    public long reused() {
        return reused.get();
    }

    public long recycled() {
        return recycled.get();
    }

    public long discarded() {
        return discarded.get();
    }

    /** Drops pooled arrays (e.g. before leaving a world); safe to call from any thread. */
    public synchronized void clear() {
        discarded.addAndGet(free.size());
        free.clear();
        expectedLength = -1;
    }
}
