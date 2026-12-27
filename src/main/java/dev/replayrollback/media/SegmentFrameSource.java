package dev.replayrollback.media;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Presents a source clip as the concatenation of its remaining parts: deleted parts disappear and
 * the timeline closes the gap automatically. Ranges are {@code [startMs, endMs)} in source time,
 * ordered and non-overlapping. The wrapper owns no resources ({@link #close()} does not close the
 * delegate).
 */
public final class SegmentFrameSource implements ClipFrameSource {
    private final ClipFrameSource delegate;
    private final long[] segStart;
    private final long[] segEnd;
    private final long[] resStart;
    private final long durationMs;

    public SegmentFrameSource(ClipFrameSource delegate, List<long[]> ranges) {
        if (delegate == null) throw new IllegalArgumentException("delegate");
        this.delegate = delegate;
        List<long[]> clean = new ArrayList<>();
        long srcDur = Math.max(1L, delegate.durationMs());
        if (ranges != null) {
            for (long[] r : ranges) {
                if (r == null || r.length < 2) continue;
                long a = Math.max(0L, Math.min(r[0], r[1]));
                long b = Math.min(srcDur, Math.max(r[0], r[1]));
                if (b > a) clean.add(new long[]{a, b});
            }
        }
        clean.sort((x, y) -> Long.compare(x[0], y[0]));
        int n = Math.max(1, clean.size());
        this.segStart = new long[n];
        this.segEnd = new long[n];
        this.resStart = new long[n];
        long acc = 0L;
        if (clean.isEmpty()) {
            segStart[0] = 0L;
            segEnd[0] = srcDur;
            resStart[0] = 0L;
            acc = srcDur;
        } else {
            for (int i = 0; i < clean.size(); i++) {
                segStart[i] = clean.get(i)[0];
                segEnd[i] = clean.get(i)[1];
                resStart[i] = acc;
                acc += segEnd[i] - segStart[i];
            }
        }
        this.durationMs = Math.max(1L, acc);
    }

    public int segmentCount() {
        return segStart.length;
    }

    private int segmentAt(long ms) {
        long t = Math.max(0L, Math.min(durationMs - 1L, ms));
        int lo = 0, hi = resStart.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (resStart[mid] <= t) lo = mid;
            else hi = mid - 1;
        }
        return lo;
    }

    /** Maps a timeline position in the edited sequence to the original source time. */
    public long sourceTimeAt(long resultMs) {
        int i = segmentAt(resultMs);
        long local = Math.max(0L, Math.min(segEnd[i] - segStart[i] - 1L, resultMs - resStart[i]));
        return segStart[i] + local;
    }

    @Override
    public int width() {
        return delegate.width();
    }

    @Override
    public int height() {
        return delegate.height();
    }

    @Override
    public int frameCount() {
        return delegate.frameCount();
    }

    @Override
    public long durationMs() {
        return durationMs;
    }

    @Override
    public double fps() {
        return delegate.fps();
    }

    @Override
    public int[] decodeFrame(int index) throws IOException {
        return delegate.decodeFrame(index);
    }

    @Override
    public int frameIndexAt(long ms) {
        return delegate.frameIndexAt(sourceTimeAt(ms));
    }

    @Override
    public long frameStartMs(int index) {
        for (int i = 0; i < segStart.length; i++) {
            long len = segEnd[i] - segStart[i];
            if (len <= 0) continue;
            int first = delegate.frameIndexAt(segStart[i]);
            int last = delegate.frameIndexAt(segEnd[i] - 1L);
            if (index >= first && index <= last) {
                long local = delegate.frameStartMs(index) - segStart[i];
                local = Math.max(0L, Math.min(len - 1L, local));
                return resStart[i] + local;
            }
        }
        return 0L;
    }

    @Override
    public String kind() {
        return delegate.kind();
    }

    @Override
    public void close() {
        // The screen owns and closes the delegate source.
    }
}
