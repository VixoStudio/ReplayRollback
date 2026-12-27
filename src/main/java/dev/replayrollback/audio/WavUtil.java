package dev.replayrollback.audio;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** Small RIFF/WAVE helper for 16-bit PCM tracks produced by the loopback helper and MOV muxer. */
public final class WavUtil {
    public record Info(int sampleRate, int channels, int bitsPerSample, int dataOffset, long dataBytes) {
        public int blockAlign() {
            return Math.max(1, channels * Math.max(1, bitsPerSample / 8));
        }

        public long durationMs() {
            return dataBytes <= 0 ? 0L : dataBytes * 1000L / Math.max(1, sampleRate * blockAlign());
        }
    }

    private WavUtil() {
    }

    public static Info readInfo(File file) throws IOException {
        if (file == null || !file.isFile()) throw new IOException("WAV missing");
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long len = raf.length();
            if (len < 44) throw new IOException("WAV too short");
            byte[] head = new byte[12];
            raf.readFully(head);
            if (!tag(head, 0).equals("RIFF") || !tag(head, 8).equals("WAVE")) throw new IOException("not a RIFF/WAVE file");
            int fmtTag = -1, channels = 0, rate = 0, bits = 0;
            long dataOffset = -1, dataBytes = 0;
            long pos = 12;
            byte[] ck = new byte[8];
            while (pos + 8 <= len) {
                raf.seek(pos);
                raf.readFully(ck);
                String id = tag(ck, 0);
                long size = u32le(ck, 4);
                long body = pos + 8;
                if (id.equals("fmt ") && size >= 16 && body + 16 <= len) {
                    byte[] f = new byte[16];
                    raf.readFully(f);
                    fmtTag = (int) u16le(f, 0);
                    channels = (int) u16le(f, 2);
                    rate = (int) u32le(f, 4);
                    bits = (int) u16le(f, 14);
                } else if (id.equals("data")) {
                    dataOffset = body;
                    dataBytes = size;
                    break;
                }
                pos = body + size + (size & 1L);
            }
            if (fmtTag != 1) throw new IOException("unsupported WAV codec " + fmtTag);
            if (channels <= 0 || rate <= 0 || bits <= 0) throw new IOException("invalid WAV fmt chunk");
            if (dataOffset < 0) throw new IOException("WAV has no data chunk");
            long available = Math.max(0L, len - dataOffset);
            if (dataBytes == 0L || dataBytes > available) dataBytes = available;
            return new Info(rate, channels, bits, (int) dataOffset, dataBytes);
        }
    }

    /** Reads raw PCM bytes between two millisecond positions; optionally pads missing tail/head with silence. */
    public static byte[] readPcm(File file, long startMs, long endMs, boolean padMissing) throws IOException {
        Info info = readInfo(file);
        int block = info.blockAlign();
        long fileFrames = info.dataBytes / block;
        long wantStart = Math.max(0L, Math.min(startMs, endMs)) * info.sampleRate() / 1000L;
        long wantEnd = Math.max(0L, Math.max(startMs, endMs)) * info.sampleRate() / 1000L;
        wantEnd = Math.max(wantStart + 1, wantEnd);
        long wantFrames = wantEnd - wantStart;
        byte[] out = new byte[(int) Math.min(Integer.MAX_VALUE - 8, wantFrames * block)];
        long copyStart = Math.min(wantStart, fileFrames);
        long copyEnd = Math.min(wantEnd, fileFrames);
        long copyFrames = Math.max(0L, copyEnd - copyStart);
        if (copyFrames > 0) {
            int destOff = (int) ((copyStart - wantStart) * block);
            int bytes = (int) Math.min(copyFrames * block, out.length - destOff);
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                raf.seek(info.dataOffset() + copyStart * block);
                raf.readFully(out, destOff, bytes);
            }
        }
        if (!padMissing && out.length > (int) (Math.max(0L, fileFrames - wantStart) * block)) {
            int valid = (int) (Math.max(0L, fileFrames - wantStart) * block);
            if (valid >= 0 && valid < out.length) {
                byte[] trimmed = new byte[valid];
                System.arraycopy(out, 0, trimmed, 0, valid);
                return trimmed;
            }
        }
        return out;
    }

    /**
     * Reads the newest {@code ms} of audio from a file that may still be growing (the helper only
     * patches the RIFF sizes on stop). When {@code padToRange} is true the result always contains
     * exactly {@code ms} of 48 kHz audio, padded with leading silence if the session is younger.
     */
    public static byte[] readLastMs(File file, long ms, boolean padToRange) throws IOException {
        if (file == null || !file.isFile() || ms <= 0) return new byte[0];
        Info info = readInfo(file);
        long len;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            len = raf.length();
        }
        long available = Math.max(0L, len - info.dataOffset());
        return copyWindow(file, info, available, ms, padToRange);
    }

    /**
     * Reads a {@code spanMs} window ending at {@code endMs} (0 = start of the file). Works on a file
     * that is still growing; with {@code padToRange} the result always contains exactly the window,
     * padded with leading silence when the file ends before {@code endMs} or is shorter than the span.
     */
    public static byte[] readWindowMs(File file, long endMs, long spanMs, boolean padToRange) throws IOException {
        if (file == null || !file.isFile() || spanMs <= 0) return new byte[0];
        Info info = readInfo(file);
        long len;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            len = raf.length();
        }
        long available = Math.max(0L, len - info.dataOffset());
        int block = info.blockAlign();
        long availableFrames = available / block;
        long wantFrames = spanMs * info.sampleRate() / 1000L;
        long endFrame = Math.max(0L, Math.min(availableFrames, Math.max(0L, endMs) * info.sampleRate() / 1000L));
        long take = Math.min(endFrame, wantFrames);
        long startFrame = endFrame - take;
        int prepend = padToRange ? (int) Math.max(0L, wantFrames - take) : 0;
        int outFrames = (int) Math.min(Integer.MAX_VALUE / block - 8, take + prepend);
        byte[] out = new byte[outFrames * block];
        if (take > 0 && prepend * block < out.length) {
            int bytes = (int) Math.min(take * block, out.length - prepend * block);
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                raf.seek(info.dataOffset() + startFrame * block);
                raf.readFully(out, prepend * block, bytes);
            }
        }
        return out;
    }

    private static byte[] copyWindow(File file, Info info, long availableBytes, long ms, boolean padToRange) throws IOException {
        int block = info.blockAlign();
        long frames = availableBytes / block;
        long wantFrames = ms * info.sampleRate() / 1000L;
        long take = Math.min(frames, wantFrames);
        int prepend = padToRange ? (int) Math.max(0L, wantFrames - take) : 0;
        int outFrames = (int) Math.min(Integer.MAX_VALUE / block - 8, take + prepend);
        byte[] out = new byte[outFrames * block];
        if (take > 0) {
            long startByte = info.dataOffset() + (frames - take) * block;
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                raf.seek(startByte);
                raf.readFully(out, prepend * block, (int) (take * block));
            }
        }
        return out;
    }

    public static void writeWav(File file, byte[] pcm, int sampleRate, int channels) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
        int bits = 16;
        int block = channels * bits / 8;
        long dataLen = pcm == null ? 0 : Math.min(pcm.length, 0xFFFFFF00L);
        byte[] h = new byte[44];
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, h, 0, 4);
        put32le(h, 4, 36L + dataLen);
        System.arraycopy("WAVEfmt ".getBytes(StandardCharsets.US_ASCII), 0, h, 8, 8);
        put32le(h, 16, 16);
        put16le(h, 20, 1);
        put16le(h, 22, channels);
        put32le(h, 24, sampleRate);
        put32le(h, 28, (long) sampleRate * block);
        put16le(h, 32, block);
        put16le(h, 34, bits);
        System.arraycopy("data".getBytes(StandardCharsets.US_ASCII), 0, h, 36, 4);
        put32le(h, 40, dataLen);
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(file), 1 << 16)) {
            out.write(h);
            if (pcm != null) out.write(pcm, 0, (int) dataLen);
        }
    }

    /** Peak level of 16-bit little-endian PCM in permille (0 = digital silence, 1000 = full scale). */
    public static int peakPermille(byte[] pcm16) {
        if (pcm16 == null) return 0;
        int peak = 0;
        int n = pcm16.length & ~1;
        for (int i = 0; i < n; i += 2) {
            int v = (short) ((pcm16[i] & 0xFF) | (pcm16[i + 1] << 8));
            int a = v < 0 ? -v : v;
            if (a > peak) peak = a;
        }
        return Math.min(1000, (int) Math.round(peak * 1000.0 / 32768.0));
    }

    public static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) if (p != null) total += p.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] p : parts) {
            if (p == null) continue;
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    /**
     * Concatenates the given {@code [startMs, endMs)} ranges of a PCM16 WAV into a new WAV
     * (used for live preview of the edited sequence in the viewer).
     */
    public static boolean concatRanges(File wav, long[][] rangesMs, File out) {
        try {
            if (wav == null || !wav.isFile() || rangesMs == null || rangesMs.length == 0) return false;
            Info info = readInfo(wav);
            long dur = info.durationMs();
            java.io.ByteArrayOutputStream pcm = new java.io.ByteArrayOutputStream();
            boolean any = false;
            for (long[] r : rangesMs) {
                if (r == null || r.length < 2) continue;
                long a = Math.max(0L, Math.min(dur, Math.min(r[0], r[1])));
                long b = Math.max(0L, Math.min(dur, Math.max(r[0], r[1])));
                if (b - a < 1L) continue;
                byte[] part = readPcm(wav, a, b, false);
                if (part.length > 0) {
                    pcm.write(part);
                    any = true;
                }
            }
            if (!any) return false;
            writeWav(out, pcm.toByteArray(), info.sampleRate(), info.channels());
            return out.isFile() && out.length() > 44;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Streams a WAV file's PCM data to an output without loading it into memory. */
    public static long copyPcmTo(File wav, OutputStream out) throws IOException {
        Info info = readInfo(wav);
        long remaining = info.dataBytes();
        byte[] buf = new byte[1 << 16];
        try (InputStream in = new BufferedInputStream(new FileInputStream(wav), 1 << 16)) {
            long skipped = 0;
            while (skipped < info.dataOffset()) {
                long s = in.skip(info.dataOffset() - skipped);
                if (s <= 0) {
                    if (in.read() < 0) break;
                    s = 1;
                }
                skipped += s;
            }
            while (remaining > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (n < 0) break;
                out.write(buf, 0, n);
                remaining -= n;
            }
        }
        return info.dataBytes() - remaining;
    }

    private static boolean tagCheck(byte[] d, int p, String expected) {
        return tag(d, p).equals(expected);
    }

    private static String tag(byte[] d, int p) {
        if (p + 4 > d.length) return "";
        return new String(d, p, 4, StandardCharsets.US_ASCII);
    }

    private static long u16le(byte[] d, int p) {
        return (d[p] & 0xFFL) | ((d[p + 1] & 0xFFL) << 8);
    }

    private static long u32le(byte[] d, int p) {
        return (d[p] & 0xFFL) | ((d[p + 1] & 0xFFL) << 8) | ((d[p + 2] & 0xFFL) << 16) | ((d[p + 3] & 0xFFL) << 24);
    }

    private static void put16le(byte[] d, int p, long v) {
        d[p] = (byte) (v & 0xFF);
        d[p + 1] = (byte) ((v >> 8) & 0xFF);
    }

    private static void put32le(byte[] d, int p, long v) {
        d[p] = (byte) (v & 0xFF);
        d[p + 1] = (byte) ((v >> 8) & 0xFF);
        d[p + 2] = (byte) ((v >> 16) & 0xFF);
        d[p + 3] = (byte) ((v >> 24) & 0xFF);
    }
}
