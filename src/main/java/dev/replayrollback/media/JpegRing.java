package dev.replayrollback.media;

import java.util.Arrays;

/**
 * Allocation-free circular buffer of JPEG frames (parallel arrays, O(1) append/evict/overwrite).
 * Bounds memory by both a time window and a byte budget; eviction never touches live frames
 * handed out by {@link #snapshotSince(long, int)} because snapshots copy the array references.
 */
public final class JpegRing {
    public static final class Snapshot {
        public final byte[][] jpegs;
        public final long[] times;
        public final int count;

        Snapshot(byte[][] jpegs, long[] times, int count) {
            this.jpegs = jpegs;
            this.times = times;
            this.count = count;
        }
    }

    private byte[][] jpegs;
    private long[] times;
    private int head;
    private int size;
    private long bytes;

    public JpegRing(int capacity) {
        int cap = Math.max(4, capacity);
        this.jpegs = new byte[cap][];
        this.times = new long[cap];
    }

    public synchronized int capacity() {
        return jpegs.length;
    }

    public synchronized int size() {
        return size;
    }

    public synchronized long bytes() {
        return bytes;
    }

    public synchronized long oldestAt() {
        return size == 0 ? 0L : times[head];
    }

    public synchronized long newestAt() {
        return size == 0 ? 0L : times[index(size - 1)];
    }

    public synchronized long durationMs() {
        return size < 2 ? 0L : times[index(size - 1)] - times[head];
    }

    public synchronized long spanAgainst(long nowMs, boolean frozen) {
        if (size == 0) return 0L;
        long newest = times[index(size - 1)];
        long end = frozen ? newest : Math.max(nowMs, newest);
        return Math.max(0L, end - times[head]);
    }

    /** Grows the ring while preserving chronological order (used when the user enlarges the buffer). */
    public synchronized void ensureCapacity(int wanted) {
        int cap = jpegs.length;
        if (wanted <= cap) return;
        int newCap = Math.max(wanted, cap + (cap >> 1) + 8);
        byte[][] nj = new byte[newCap][];
        long[] nt = new long[newCap];
        for (int i = 0; i < size; i++) {
            int src = index(i);
            nj[i] = jpegs[src];
            nt[i] = times[src];
        }
        jpegs = nj;
        times = nt;
        head = 0;
    }

    public synchronized void clear() {
        // Drop references so the GC can reclaim JPEG arrays even if the ring stays alive.
        for (int i = 0; i < size; i++) {
            int idx = index(i);
            jpegs[idx] = null;
        }
        head = 0;
        size = 0;
        bytes = 0L;
    }

    /**
     * Appends a frame and evicts stale/over-budget frames in O(1) amortised time.
     *
     * @return number of evicted frames
     */
    public synchronized int add(byte[] jpeg, long atMs, long windowMs, long maxBytes) {
        if (jpeg == null) return 0;
        int evicted = 0;
        int cap = jpegs.length;
        if (size == cap) {
            // Overwrite the oldest slot (capacity is a hard bound).
            bytes -= len(jpegs[head]);
            jpegs[head] = null;
            head = (head + 1) % cap;
            size--;
            evicted++;
        }
        int tail = (head + size) % cap;
        jpegs[tail] = jpeg;
        times[tail] = atMs;
        size++;
        bytes += jpeg.length;

        while (size > 1) {
            long oldest = times[head];
            if ((atMs - oldest > windowMs) || bytes > maxBytes) {
                bytes -= len(jpegs[head]);
                jpegs[head] = null;
                head = (head + 1) % cap;
                size--;
                evicted++;
            } else {
                break;
            }
        }
        if (atMs < oldestAt()) {
            // Timestamps went backwards (clock adjustment): keep the ring sane by clearing stale entries.
            clear();
            byte[] keep = jpeg;
            jpegs[0] = keep;
            times[0] = atMs;
            size = 1;
            bytes = keep.length;
        }
        return evicted;
    }

    /**
     * Copies references of frames with {@code time >= cutoff}. When fewer than two frames match, the
     * newest {@code fallbackCount} frames are returned instead (buffer just started).
     */
    public synchronized Snapshot snapshotSince(long cutoff, int fallbackCount) {
        if (size == 0) return new Snapshot(new byte[0][], new long[0], 0);
        int first = 0;
        while (first < size && times[index(first)] < cutoff) first++;
        int count = size - first;
        if (count < 2) {
            first = Math.max(0, size - Math.max(2, fallbackCount));
            count = size - first;
        }
        byte[][] outP = new byte[count][];
        long[] outT = new long[count];
        for (int i = 0; i < count; i++) {
            int src = index(first + i);
            outP[i] = jpegs[src];
            outT[i] = times[src];
        }
        return new Snapshot(outP, outT, count);
    }

    /** Copies up to {@code max} oldest-to-newest frames ignoring a cutoff (debug/bench helper). */
    public synchronized Snapshot snapshotTail(int max) {
        int count = Math.min(size, Math.max(0, max));
        int first = size - count;
        byte[][] outP = new byte[count][];
        long[] outT = new long[count];
        for (int i = 0; i < count; i++) {
            int src = index(first + i);
            outP[i] = jpegs[src];
            outT[i] = times[src];
        }
        return new Snapshot(outP, outT, count);
    }

    private int index(int logical) {
        int cap = jpegs.length;
        return (head + logical) % cap;
    }

    private static int len(byte[] a) {
        return a == null ? 0 : a.length;
    }

    @Override
    public synchronized String toString() {
        return "JpegRing[size=" + size + ", cap=" + jpegs.length + ", bytes=" + bytes + ", spanMs=" + durationMs() + "]";
    }

    /** Test-only view of the backing array lengths. */
    public synchronized int[] debugState() {
        return new int[]{size, jpegs.length, head, (int) Math.min(Integer.MAX_VALUE, bytes), (int) Math.min(Integer.MAX_VALUE, durationMs())};
    }

    public synchronized void debugAssertInvariants() {
        if (size < 0 || size > jpegs.length) throw new AssertionError("bad size " + size);
        if (head < 0 || head >= jpegs.length) throw new AssertionError("bad head " + head);
        long sum = 0;
        for (int i = 0; i < size; i++) {
            int idx = index(i);
            if (jpegs[idx] == null) throw new AssertionError("null frame inside ring at " + i);
            sum += jpegs[idx].length;
        }
        if (sum != bytes) throw new AssertionError("bytes mismatch " + bytes + " != " + sum);
        for (int i = size; i < jpegs.length; i++) {
            if (jpegs[index(i)] != null) throw new AssertionError("leaked frame reference outside size");
        }
        if (Arrays.stream(times).count() != times.length) throw new AssertionError("times corrupted");
    }
}
