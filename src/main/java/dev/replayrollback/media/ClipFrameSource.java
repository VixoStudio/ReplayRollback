package dev.replayrollback.media;

import java.io.IOException;

/**
 * Random-access frame source for the in-game viewer/editor. Implementations decode frames on
 * worker threads; the player keeps only a bounded LRU cache of decoded ARGB pixels.
 */
public interface ClipFrameSource extends AutoCloseable {
    int width();

    int height();

    int frameCount();

    long durationMs();

    double fps();

    /** Decoded ARGB pixels ({@code width*height}, top-down). May be called from worker threads. */
    int[] decodeFrame(int index) throws IOException;

    /** Frame index for a timeline position in milliseconds. */
    int frameIndexAt(long ms);

    /** Start time of a frame on the timeline in milliseconds. */
    long frameStartMs(int index);

    /** Source kind label: "mov" (native Motion JPEG) or "ffmpeg" (extracted preview frames). */
    String kind();

    @Override
    void close();
}
