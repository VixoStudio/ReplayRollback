package dev.replayrollback.media;

import dev.replayrollback.audio.WavUtil;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Reads and slices the PCM audio track of our Motion JPEG QuickTime clips. */
public final class MovAudio {
    private MovAudio() {
    }

    public static boolean hasAudio(File mov) {
        if (mov == null || !mov.isFile()) return false;
        MovFile info = MovFile.read(mov);
        return info.valid() && info.hasAudio;
    }

    /**
     * Returns 16-bit PCM between {@code startMs} and {@code endMs}. When {@code padMissing} is
     * true the result is zero-padded to the requested range; otherwise it is trimmed to the
     * available audio. Returns an empty array when the clip has no audio.
     */
    public static byte[] readPcm(MovFile info, long startMs, long endMs, boolean padMissing) throws IOException {
        if (info == null || !info.valid() || !info.hasAudio || info.audioSampleRate <= 0 || info.audioChannels <= 0) return new byte[0];
        int block = info.audioChannels * (info.audioBits / 8);
        long rate = info.audioSampleRate;
        long startFrame = Math.max(0L, Math.min(startMs, endMs)) * rate / 1000L;
        long endFrame = Math.max(startMs, endMs) * rate / 1000L;
        if (endFrame <= startFrame) endFrame = startFrame + 1;
        long total = info.audioDurationFrames;
        long wantEnd = endFrame;
        if (!padMissing) wantEnd = Math.min(endFrame, total);
        long outFrames = Math.max(0L, wantEnd - startFrame);
        if (outFrames <= 0 || outFrames > Integer.MAX_VALUE / Math.max(1, block)) {
            if (outFrames <= 0) return new byte[0];
            throw new IOException("audio range too large");
        }
        byte[] out = new byte[(int) outFrames * block];
        long audioStartFrame = startFrame;
        long answerStartFrame = startFrame;
        long answerEndFrame = wantEnd;
        try (RandomAccessFile raf = new RandomAccessFile(info.file, "r")) {
            long sampleStart = 0L;
            for (int i = 0; i < info.audioFrames.length; i++) {
                long sampleFrames = info.audioFrames[i];
                long sampleEnd = sampleStart + sampleFrames;
                if (sampleEnd > answerStartFrame && sampleStart < answerEndFrame) {
                    long from = Math.max(sampleStart, answerStartFrame);
                    long to = Math.min(sampleEnd, answerEndFrame);
                    long srcFrameOffset = from - sampleStart;
                    int bytes = (int) ((to - from) * block);
                    long srcByte = info.audioOffsets[i] + srcFrameOffset * block;
                    if (bytes > 0 && srcByte >= 0 && srcByte + bytes <= info.file.length()) {
                        int dest = (int) ((from - audioStartFrame) * block);
                        raf.seek(srcByte);
                        raf.readFully(out, dest, bytes);
                    }
                }
                sampleStart = sampleEnd;
                if (sampleStart >= answerEndFrame) break;
            }
        }
        return out;
    }

    /** Extracts the entire audio track into a PCM WAV file. Returns false when there is no audio. */
    public static boolean extractWav(File mov, File wav) throws IOException {
        MovFile info = MovFile.read(mov);
        if (!info.valid() || !info.hasAudio) return false;
        long ms = Math.max(1L, info.audioDurationMs());
        byte[] pcm = readPcm(info, 0L, ms, false);
        if (pcm.length == 0) return false;
        WavUtil.writeWav(wav, pcm, info.audioSampleRate, info.audioChannels);
        return wav.isFile() && wav.length() > 44;
    }

    /** Reads arbitrary disjoint ranges from one parsed MOV, concatenated in order. */
    public static byte[] readRanges(MovFile info, long[]... ranges) throws IOException {
        if (info == null || !info.hasAudio || ranges == null || ranges.length == 0) return new byte[0];
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        long totalMs = info.audioDurationMs();
        for (long[] r : ranges) {
            if (r == null || r.length < 2) continue;
            long a = Math.max(0L, Math.min(r[0], r[1]));
            long b = Math.min(totalMs, Math.max(r[0], r[1]));
            if (b <= a) continue;
            byte[] part = readPcm(info, a, b, false);
            if (part.length > 0) out.write(part);
        }
        return out.toByteArray();
    }
}
