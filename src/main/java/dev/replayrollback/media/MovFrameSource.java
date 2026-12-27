package dev.replayrollback.media;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Native Motion JPEG .mov frame source (no ffmpeg required). */
public final class MovFrameSource implements ClipFrameSource {
    private final File file;
    private final MovFile info;
    private final long[] startsMs;
    private final long durationMs;
    private final double fps;
    private final RandomAccessFile raf;
    private final Object ioLock = new Object();

    public MovFrameSource(File file) throws IOException {
        this.file = file;
        this.info = MovFile.read(file);
        if (!info.valid()) throw new IOException(info.error == null ? "Not a Motion JPEG clip" : info.error);
        int n = info.frames();
        this.startsMs = new long[n];
        long acc = 0L;
        for (int i = 0; i < n; i++) {
            startsMs[i] = acc;
            acc += info.durations[i];
        }
        this.durationMs = acc;
        if (n > 1 && startsMs[n - 1] > 0L) {
            this.fps = (n - 1) * 1000.0 / startsMs[n - 1];
        } else {
            this.fps = n > 0 ? 1000.0 / Math.max(1, info.durations[0]) : 30.0;
        }
        this.raf = new RandomAccessFile(file, "r");
    }

    @Override
    public int width() {
        return info.width;
    }

    @Override
    public int height() {
        return info.height;
    }

    @Override
    public int frameCount() {
        return info.frames();
    }

    @Override
    public long durationMs() {
        return durationMs;
    }

    @Override
    public double fps() {
        return fps;
    }

    @Override
    public int frameIndexAt(long ms) {
        return upperBound(startsMs, ms) - 1;
    }

    @Override
    public long frameStartMs(int index) {
        return startsMs[Math.max(0, Math.min(startsMs.length - 1, index))];
    }

    public long frameDurationMs(int index) {
        return info.durations[Math.max(0, Math.min(info.durations.length - 1, index))];
    }

    @Override
    public String kind() {
        return "mov";
    }

    @Override
    public int[] decodeFrame(int index) throws IOException {
        if (index < 0 || index >= info.frames()) throw new IOException("Frame out of range: " + index);
        byte[] jpeg;
        synchronized (ioLock) {
            jpeg = info.frameBytes(raf, index);
        }
        if (jpeg == null) throw new IOException("Frame not readable: " + index);
        return FrameDecoder.decodeJpeg(jpeg, info.width, info.height);
    }

    @Override
    public void close() {
        try {
            raf.close();
        } catch (IOException ignored) {
        }
    }

    /** Largest index whose start time is {@code <= ms}; returns 0 when ms is before the first frame. */
    static int upperBound(long[] starts, long ms) {
        int lo = 0, hi = starts.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (starts[mid] <= ms) lo = mid + 1;
            else hi = mid;
        }
        if (lo <= 0) return 1; // so that upperBound-1 == 0
        return lo;
    }
}
