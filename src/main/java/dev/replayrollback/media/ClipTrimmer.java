package dev.replayrollback.media;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Lossless trimming and middle-cut for our own Motion JPEG QuickTime clips. */
public final class ClipTrimmer {
    private ClipTrimmer() {
    }

    /**
     * Copies the part of {@code source} between {@code fromMs} and {@code toMs} into {@code target}.
     */
    public static File trimMov(File source, File target, long fromMs, long toMs) throws IOException {
        long start = Math.max(0, Math.min(fromMs, toMs));
        long end = Math.max(fromMs, toMs);
        if (end - start <= 10) throw new IOException("range too short");
        return copyRangesMov(source, target, new long[][]{{start, end}});
    }

    /**
     * Removes the middle part {@code [cutFromMs, cutToMs)} and writes the remaining head + tail
     * into a new Motion JPEG clip (lossless, no ffmpeg).
     */
    public static File middleMov(File source, File target, long cutFromMs, long cutToMs) throws IOException {
        MovFile info = MovFile.read(source);
        if (!info.valid()) throw new IOException(info.error == null ? "not a Motion JPEG clip" : info.error);
        long dur = info.durationMs;
        long from = Math.max(0, Math.min(cutFromMs, cutToMs));
        long to = Math.min(dur, Math.max(cutFromMs, cutToMs));
        if (to <= from) throw new IOException("empty cut range");
        if (from <= 0 && to >= dur) throw new IOException("cut removes the whole clip");
        long[][] ranges;
        if (from > 0 && to < dur) {
            ranges = new long[][]{{0, from}, {to, dur}};
        } else if (from > 0) {
            ranges = new long[][]{{0, from}};
        } else {
            ranges = new long[][]{{to, dur}};
        }
        return copyRangesMov(source, target, ranges);
    }

    /** Copies the clip without its audio track (used by the viewer's "remove sound" action). */
    public static File stripAudioMov(File source, File target) throws IOException {
        return copyRangesMov(source, target, false, new long[][]{{0, Long.MAX_VALUE / 4}});
    }

    /**
     * Copies the given disjoint, sorted millisecond ranges {@code [start, end)} from a Motion JPEG
     * clip into a new clip, preserving frame JPEG data, clipping boundary frame durations and
     * carrying over the matching PCM audio ranges when the source has sound.
     */
    public static File copyRangesMov(File source, File target, long[]... ranges) throws IOException {
        return copyRangesMov(source, target, true, ranges);
    }

    public static File copyRangesMov(File source, File target, boolean includeAudio, long[]... ranges) throws IOException {
        MovFile info = MovFile.read(source);
        if (!info.valid()) throw new IOException(info.error == null ? "not a Motion JPEG clip" : info.error);
        if (ranges == null || ranges.length == 0) throw new IOException("range too short");
        MovWriter writer = new MovWriter(target, info.width, info.height, info.frames());
        boolean ok = false;
        try (RandomAccessFile raf = new RandomAccessFile(source, "r")) {
            long t = 0L;
            int written = 0;
            for (int i = 0; i < info.frames(); i++) {
                int dur = info.durations[i];
                long fStart = t;
                long fEnd = t + dur;
                t = fEnd;
                for (long[] r : ranges) {
                    if (r == null || r.length < 2) continue;
                    long clipStart = Math.max(fStart, r[0]);
                    long clipEnd = Math.min(fEnd, r[1]);
                    if (clipEnd <= clipStart) continue;
                    byte[] jpeg = info.frameBytes(raf, i);
                    if (jpeg == null) continue;
                    writer.addJpeg(jpeg, (int) Math.max(1L, clipEnd - clipStart));
                    written++;
                }
            }
            if (written < 1) throw new IOException("no frames in range");
            if (includeAudio && info.hasAudio) {
                try {
                    byte[] pcm = MovAudio.readRanges(info, ranges);
                    if (pcm.length > 0) writer.addAudioPcm(pcm, info.audioSampleRate, info.audioChannels);
                } catch (Throwable ignored) {
                    // Audio is best-effort for edits; the video part must still succeed.
                }
            }
            writer.finish();
            ok = true;
            return target;
        } finally {
            if (!ok) writer.abandon();
        }
    }
}
