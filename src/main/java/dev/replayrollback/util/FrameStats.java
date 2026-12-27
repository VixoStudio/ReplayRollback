package dev.replayrollback.util;

import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

/**
 * Lightweight lock-free counters for the capture/encode/queue pipeline. All hot-path calls are
 * {@link LongAdder#add} on a few fields, so instrumentation costs nanoseconds and never allocates.
 */
public final class FrameStats {
    private static final FrameStats INSTANCE = new FrameStats();

    private final LongAdder captureIssues = new LongAdder();
    private final LongAdder captureBytes = new LongAdder();
    private final LongAdder captureIssueNanos = new LongAdder();
    private final LongAdder drainFrames = new LongAdder();
    private final LongAdder drainBytes = new LongAdder();
    private final LongAdder drainNanos = new LongAdder();
    private final LongAdder pboBusySkips = new LongAdder();
    private final LongAdder pboTimeouts = new LongAdder();
    private final LongAdder encodeFrames = new LongAdder();
    private final LongAdder encodeJpegNanos = new LongAdder();
    private final LongAdder videoFrames = new LongAdder();
    private final LongAdder videoDropped = new LongAdder();
    private final LongAdder videoWriteNanos = new LongAdder();
    private final LongAdder ringOffered = new LongAdder();
    private final LongAdder ringDropped = new LongAdder();
    private final LongAdder ringCommitted = new LongAdder();
    private final LongAdder ringOutOfOrder = new LongAdder();
    private final LongAdder ringEvicted = new LongAdder();
    private final LongAdder photoFrames = new LongAdder();
    private volatile long lastCaptureIssueNanos;
    private volatile long lastDrainNanos;
    private volatile long lastEncodeNanos;

    private FrameStats() {
    }

    public static FrameStats get() {
        return INSTANCE;
    }

    // ---- hot-path recorders ----

    public void recordCaptureIssue(long nanos, int bytes) {
        lastCaptureIssueNanos = nanos;
        captureIssues.increment();
        captureIssueNanos.add(Math.max(0L, nanos));
        captureBytes.add(bytes);
    }

    public void recordDrain(long nanos, int bytes) {
        lastDrainNanos = nanos;
        drainFrames.increment();
        drainNanos.add(Math.max(0L, nanos));
        drainBytes.add(bytes);
    }

    public void recordPboBusySkip() {
        pboBusySkips.increment();
    }

    public void recordPboTimeout() {
        pboTimeouts.increment();
    }

    public void recordEncode(long nanos) {
        lastEncodeNanos = nanos;
        encodeFrames.increment();
        encodeJpegNanos.add(Math.max(0L, nanos));
    }

    public void recordVideoFrame(long writeNanos) {
        videoFrames.increment();
        videoWriteNanos.add(Math.max(0L, writeNanos));
    }

    public void recordVideoDrop() {
        videoDropped.increment();
    }

    public void recordRingOffer() {
        ringOffered.increment();
    }

    public void recordRingDrop() {
        ringDropped.increment();
    }

    public void recordRingCommit() {
        ringCommitted.increment();
    }

    public void recordRingOutOfOrder() {
        ringOutOfOrder.increment();
    }

    public void recordRingEvicted(int count) {
        if (count > 0) ringEvicted.add(count);
    }

    public void recordPhoto() {
        photoFrames.increment();
    }

    public void reset() {
        captureIssues.reset();
        captureBytes.reset();
        captureIssueNanos.reset();
        drainFrames.reset();
        drainBytes.reset();
        drainNanos.reset();
        pboBusySkips.reset();
        pboTimeouts.reset();
        encodeFrames.reset();
        encodeJpegNanos.reset();
        videoFrames.reset();
        videoDropped.reset();
        videoWriteNanos.reset();
        ringOffered.reset();
        ringDropped.reset();
        ringCommitted.reset();
        ringOutOfOrder.reset();
        ringEvicted.reset();
        photoFrames.reset();
        lastCaptureIssueNanos = 0L;
        lastDrainNanos = 0L;
        lastEncodeNanos = 0L;
    }

    // ---- readers ----

    private static double avgMs(LongAdder nanos, LongAdder count) {
        long c = count.sum();
        return c <= 0 ? 0.0 : nanos.sum() / 1_000_000.0 / c;
    }

    public static double avgMs(long nanos, long count) {
        return count <= 0 ? 0.0 : nanos / 1_000_000.0 / count;
    }

    public double avgCaptureIssueMs() {
        return avgMs(captureIssueNanos, captureIssues);
    }

    public double avgDrainMs() {
        return avgMs(drainNanos, drainFrames);
    }

    public double avgEncodeMs() {
        return avgMs(encodeJpegNanos, encodeFrames);
    }

    public double avgVideoWriteMs() {
        return avgMs(videoWriteNanos, videoFrames);
    }

    public long captureIssues() {
        return captureIssues.sum();
    }

    public long drainFrames() {
        return drainFrames.sum();
    }

    public long encodeFrames() {
        return encodeFrames.sum();
    }

    public long pboBusySkips() {
        return pboBusySkips.sum();
    }

    public long pboTimeouts() {
        return pboTimeouts.sum();
    }

    public long videoFrames() {
        return videoFrames.sum();
    }

    public long videoDropped() {
        return videoDropped.sum();
    }

    public long ringOffered() {
        return ringOffered.sum();
    }

    public long ringDropped() {
        return ringDropped.sum();
    }

    public long ringCommitted() {
        return ringCommitted.sum();
    }

    public long ringOutOfOrder() {
        return ringOutOfOrder.sum();
    }

    public long ringEvicted() {
        return ringEvicted.sum();
    }

    public long photoFrames() {
        return photoFrames.sum();
    }

    public long lastCaptureIssueNanos() {
        return lastCaptureIssueNanos;
    }

    public long lastDrainNanos() {
        return lastDrainNanos;
    }

    public long lastEncodeNanos() {
        return lastEncodeNanos;
    }

    /** One-line compact summary for logs/benchmarks. */
    public String compact() {
        return String.format(Locale.ROOT,
                "capture %.3f ms, drain %.3f ms, jpeg %.2f ms, video %.3f ms | frames cap=%d enc=%d drain=%d | drops video=%d ring=%d | pboBusy=%d timeouts=%d",
                avgCaptureIssueMs(), avgDrainMs(), avgEncodeMs(), avgVideoWriteMs(),
                captureIssues(), encodeFrames(), drainFrames(), videoDropped(), ringDropped(), pboBusySkips(), pboTimeouts());
    }
}
