package dev.replayrollback.media;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Reader for Motion JPEG QuickTime files (at least the ones produced by {@link MovWriter}).
 * Exposes per-frame byte ranges, sizes and timing so clips can be trimmed without re-encoding.
 */
public final class MovFile {
    public final File file;
    public final int width;
    public final int height;
    public final int[] sizes;
    public final long[] offsets;
    public final int[] durations;
    public final long durationMs;
    public final String error;

    // Optional PCM audio track (our own sowt 16-bit little-endian track).
    public final boolean hasAudio;
    public final String audioFormat;
    public final int audioSampleRate;
    public final int audioChannels;
    public final int audioBits;
    public final long[] audioOffsets;
    public final int[] audioSizes;
    public final int[] audioFrames;
    public final long audioDurationFrames;

    private record AudioData(String format, int sampleRate, int channels, int bits, long[] offsets, int[] sizes, int[] frames) {
        long totalFrames() {
            long t = 0;
            if (frames != null) for (int f : frames) t += f;
            return t;
        }
    }

    private MovFile(File file, int width, int height, int[] sizes, long[] offsets, int[] durations, String error, AudioData audio) {
        this.file = file;
        this.width = width;
        this.height = height;
        this.sizes = sizes;
        this.offsets = offsets;
        this.durations = durations;
        this.error = error;
        long total = 0;
        if (durations != null) {
            for (int d : durations) total += d;
        }
        this.durationMs = total;
        this.hasAudio = audio != null;
        this.audioFormat = audio == null ? "" : audio.format();
        this.audioSampleRate = audio == null ? 0 : audio.sampleRate();
        this.audioChannels = audio == null ? 0 : audio.channels();
        this.audioBits = audio == null ? 0 : audio.bits();
        this.audioOffsets = audio == null ? null : audio.offsets();
        this.audioSizes = audio == null ? null : audio.sizes();
        this.audioFrames = audio == null ? null : audio.frames();
        this.audioDurationFrames = audio == null ? 0L : audio.totalFrames();
    }

    public long audioDurationMs() {
        if (!hasAudio || audioSampleRate <= 0) return 0L;
        return Math.round(audioDurationFrames * 1000.0 / audioSampleRate);
    }

    private MovFile withAudio(AudioData audio) {
        return new MovFile(file, width, height, sizes, offsets, durations, error, audio);
    }

    public boolean valid() {
        return error == null && sizes != null && offsets != null && durations != null && sizes.length > 0;
    }

    public int frames() {
        return sizes == null ? 0 : sizes.length;
    }

    public static MovFile read(File file) {
        try {
            RandomAccessFile raf = new RandomAccessFile(file, "r");
            try {
                long len = raf.length();
                long pos = 0;
                byte[] moov = null;
                byte[] buf8 = new byte[8];
                while (pos + 8 <= len) {
                    raf.seek(pos);
                    raf.readFully(buf8);
                    long size = u32(buf8, 0);
                    String type = fourcc(buf8, 4);
                    int header = 8;
                    if (size == 1) {
                        if (pos + 16 > len) break;
                        byte[] ext = new byte[8];
                        raf.readFully(ext);
                        size = ((long) u32(ext, 0) << 32) | u32(ext, 4);
                        header = 16;
                    } else if (size == 0) {
                        size = len - pos;
                    }
                    if (size < header || pos + size > len) break;
                    if (type.equals("moov")) {
                        moov = new byte[(int) (size - header)];
                        raf.readFully(moov);
                        break;
                    }
                    pos += size;
                }
                if (moov == null) return fail(file, "no moov atom");
                return parse(file, moov, len);
            } finally {
                raf.close();
            }
        } catch (Throwable t) {
            return fail(file, t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private static MovFile fail(File file, String error) {
        return new MovFile(file, 0, 0, null, null, null, error, null);
    }

    private static final class Atom {
        int start;
        int end;
        int body;
        String type;
    }

    private static Atom atom(byte[] data, int pos, int limit) {
        if (pos + 8 > limit) return null;
        long size = u32(data, pos);
        int header = 8;
        if (size == 1) {
            if (pos + 16 > limit) return null;
            size = ((long) u32(data, pos + 8) << 32) | u32(data, pos + 12);
            header = 16;
        } else if (size == 0) {
            size = limit - pos;
        }
        if (size < header || pos + size > limit) return null;
        Atom a = new Atom();
        a.start = pos;
        a.end = pos + (int) size;
        a.body = pos + header;
        a.type = fourcc(data, pos + 4);
        return a;
    }

    private static Atom find(byte[] data, int from, int to, String type) {
        int pos = from;
        while (pos + 8 <= to) {
            Atom a = atom(data, pos, to);
            if (a == null) return null;
            if (a.type.equals(type)) return a;
            pos = a.end;
        }
        return null;
    }

    private static MovFile parse(File file, byte[] moov, long fileLen) {
        int trakPos = moov.length > 8 ? 8 : 0;
        int end = moov.length;
        MovFile video = null;
        AudioData audio = null;
        while (trakPos + 8 <= end) {
            Atom trak = atom(moov, trakPos, end);
            if (trak == null) break;
            if (trak.type.equals("trak")) {
                if (video == null) {
                    MovFile parsed = parseTrack(file, moov, trak, fileLen);
                    if (parsed != null) video = parsed;
                }
                if (audio == null) {
                    AudioData a = parseAudioTrack(moov, trak);
                    if (a != null) audio = a;
                }
            }
            trakPos = trak.end;
        }
        if (video == null) return fail(file, "no video track");
        return audio == null ? video : video.withAudio(audio);
    }

    private static AudioData parseAudioTrack(byte[] moov, Atom trak) {
        Atom mdia = find(moov, trak.body, trak.end, "mdia");
        if (mdia == null) return null;
        Atom hdlr = find(moov, mdia.body, mdia.end, "hdlr");
        if (hdlr == null || hdlr.body + 12 > hdlr.end || !fourcc(moov, hdlr.body + 8).equals("soun")) return null;
        Atom mdhd = find(moov, mdia.body, mdia.end, "mdhd");
        int mdhdRate = 0;
        if (mdhd != null && mdhd.body + 20 <= mdhd.end) {
            int version = moov[mdhd.body] & 0xFF;
            if (version == 0) mdhdRate = (int) u32(moov, mdhd.body + 12);
        }
        Atom minf = find(moov, mdia.body, mdia.end, "minf");
        if (minf == null) return null;
        Atom stbl = find(moov, minf.body, minf.end, "stbl");
        if (stbl == null) return null;
        String format = "";
        int channels = 0, bits = 0, rate = 0;
        int[] sizes = null, sampleDurations = null;
        long[] chunkOffsets = null;
        int[][] stsc = null;
        int pos = stbl.body;
        while (pos + 8 <= stbl.end) {
            Atom a = atom(moov, pos, stbl.end);
            if (a == null) break;
            int b = a.body;
            switch (a.type) {
                case "stsd" -> {
                    if (b + 12 <= a.end) {
                        int entry = b + 8;
                        format = fourcc(moov, entry + 4);
                        if (entry + 36 <= a.end) {
                            channels = u16(moov, entry + 24);
                            bits = u16(moov, entry + 26);
                            rate = (int) (u32(moov, entry + 32) >>> 16);
                        }
                    }
                }
                case "stts" -> {
                    if (b + 8 <= a.end) {
                        int n = (int) Math.min(1_000_000, u32(moov, b + 4));
                        int[] tmp = new int[0];
                        int k = 0;
                        int p = b + 8;
                        for (int i = 0; i < n && p + 8 <= a.end; i++, p += 8) {
                            long count = Math.min(1_000_000L, u32(moov, p));
                            int delta = (int) u32(moov, p + 4);
                            if (k + count > 2_000_000L) break;
                            if (k + (int) count > tmp.length) tmp = java.util.Arrays.copyOf(tmp, Math.min(2_000_000, Math.max(16, k + (int) count + 64)));
                            for (int c = 0; c < count; c++) tmp[k++] = Math.max(0, delta);
                        }
                        sampleDurations = java.util.Arrays.copyOf(tmp, k);
                    }
                }
                case "stsc" -> {
                    if (b + 8 <= a.end) {
                        int n = (int) Math.min(1_000_000, u32(moov, b + 4));
                        int[][] tmp = new int[n][];
                        int p = b + 8;
                        for (int i = 0; i < n && p + 12 <= a.end; i++, p += 12) {
                            tmp[i] = new int[]{(int) u32(moov, p), (int) u32(moov, p + 4), (int) u32(moov, p + 8)};
                        }
                        stsc = tmp;
                    }
                }
                case "stsz" -> {
                    if (b + 12 <= a.end) {
                        long sampleSize = u32(moov, b + 4);
                        int count = (int) Math.min(1_000_000, u32(moov, b + 8));
                        sizes = new int[count];
                        if (sampleSize != 0) {
                            java.util.Arrays.fill(sizes, (int) sampleSize);
                        } else {
                            int p = b + 12;
                            for (int i = 0; i < count && p + 4 <= a.end; i++, p += 4) sizes[i] = (int) u32(moov, p);
                        }
                    }
                }
                case "stco" -> {
                    if (b + 8 <= a.end) {
                        int count = (int) Math.min(1_000_000, u32(moov, b + 4));
                        chunkOffsets = new long[count];
                        int p = b + 8;
                        for (int i = 0; i < count && p + 4 <= a.end; i++, p += 4) chunkOffsets[i] = u32(moov, p) & 0xFFFFFFFFL;
                    }
                }
                default -> {
                }
            }
            pos = a.end;
        }
        if (rate <= 0) rate = mdhdRate;
        if (!"sowt".equals(format) || bits != 16 || channels <= 0 || rate <= 0 || sizes == null || sizes.length == 0
                || chunkOffsets == null || stsc == null) return null;
        long[] offsets = new long[sizes.length];
        int[] frames = new int[sizes.length];
        int sample = 0;
        int block = channels * 2;
        for (int chunk = 0; chunk < chunkOffsets.length && sample < sizes.length; chunk++) {
            int chunkNumber = chunk + 1;
            int spc = 1;
            for (int[] e : stsc) {
                if (e != null && e[0] <= chunkNumber) spc = Math.max(1, e[1]);
            }
            long off = chunkOffsets[chunk];
            for (int s = 0; s < spc && sample < sizes.length; s++, sample++) {
                offsets[sample] = off;
                off += sizes[sample] & 0xFFFFFFFFL;
                int dur = (sampleDurations != null && sample < sampleDurations.length && sampleDurations[sample] > 0)
                        ? sampleDurations[sample] : Math.max(1, sizes[sample] / block);
                frames[sample] = dur;
            }
        }
        if (sample <= 0) return null;
        if (sample < sizes.length) {
            sizes = java.util.Arrays.copyOf(sizes, sample);
            offsets = java.util.Arrays.copyOf(offsets, sample);
            frames = java.util.Arrays.copyOf(frames, sample);
        }
        return new AudioData("sowt", rate, channels, 16, offsets, sizes, frames);
    }

    private static MovFile parseTrack(File file, byte[] moov, Atom trak, long fileLen) {
        Atom mdia = find(moov, trak.body, trak.end, "mdia");
        if (mdia == null) return null;
        Atom hdlr = find(moov, mdia.body, mdia.end, "hdlr");
        if (hdlr == null) return null;
        // Full atom header (4 bytes), pre_defined (4), handler_type (4).
        if (hdlr.body + 12 > hdlr.end || !fourcc(moov, hdlr.body + 8).equals("vide")) return null;
        Atom minf = find(moov, mdia.body, mdia.end, "minf");
        if (minf == null) return null;
        Atom stbl = find(moov, minf.body, minf.end, "stbl");
        if (stbl == null) return null;

        int width = 0;
        int height = 0;
        int[] durationsRaw = null;
        int[] sizes = null;
        long[] chunkOffsets = null;
        int[][] stsc = null;
        boolean jpeg = false;

        int pos = stbl.body;
        while (pos + 8 <= stbl.end) {
            Atom a = atom(moov, pos, stbl.end);
            if (a == null) break;
            int b = a.body;
            switch (a.type) {
                case "stsd" -> {
                    // full header (4) + entry_count (4) -> first sample entry
                    if (b + 12 <= a.end) {
                        int entry = b + 8;
                        String format = fourcc(moov, entry + 4);
                        jpeg = format.equals("jpeg") || format.equals("mjpa");
                        if (entry + 36 <= a.end) {
                            width = u16(moov, entry + 32);
                            height = u16(moov, entry + 34);
                        }
                    }
                }
                case "stts" -> {
                    if (b + 8 <= a.end) {
                        int n = (int) u32(moov, b + 4);
                        int[] tmp = new int[Math.max(0, n * 2)];
                        int k = 0;
                        int p = b + 8;
                        for (int i = 0; i < n && p + 8 <= a.end; i++, p += 8) {
                            long count = u32(moov, p);
                            int delta = (int) u32(moov, p + 4);
                            if (k + count > 2_000_000L) break;
                            for (int c = 0; c < count; c++) {
                                if (k >= tmp.length) tmp = java.util.Arrays.copyOf(tmp, Math.min(2_000_000, tmp.length * 2 + 64));
                                tmp[k++] = Math.max(1, delta);
                            }
                        }
                        durationsRaw = java.util.Arrays.copyOf(tmp, k);
                    }
                }
                case "stsc" -> {
                    if (b + 8 <= a.end) {
                        int n = (int) u32(moov, b + 4);
                        int[][] tmp = new int[Math.max(0, n)][];
                        int p = b + 8;
                        for (int i = 0; i < n && p + 12 <= a.end; i++, p += 12) {
                            tmp[i] = new int[]{(int) u32(moov, p), (int) u32(moov, p + 4), (int) u32(moov, p + 8)};
                        }
                        stsc = tmp;
                    }
                }
                case "stsz" -> {
                    if (b + 12 <= a.end) {
                        long sampleSize = u32(moov, b + 4);
                        int count = (int) Math.min(1_000_000, u32(moov, b + 8));
                        sizes = new int[count];
                        if (sampleSize != 0) {
                            java.util.Arrays.fill(sizes, (int) sampleSize);
                        } else {
                            int p = b + 12;
                            for (int i = 0; i < count && p + 4 <= a.end; i++, p += 4) {
                                sizes[i] = (int) u32(moov, p);
                            }
                        }
                    }
                }
                case "stco" -> {
                    if (b + 8 <= a.end) {
                        int count = (int) Math.min(1_000_000, u32(moov, b + 4));
                        chunkOffsets = new long[count];
                        int p = b + 8;
                        for (int i = 0; i < count && p + 4 <= a.end; i++, p += 4) {
                            chunkOffsets[i] = u32(moov, p) & 0xFFFFFFFFL;
                        }
                    }
                }
                default -> {
                }
            }
            pos = a.end;
        }
        if (!jpeg || width <= 0 || height <= 0 || sizes == null || sizes.length == 0 || chunkOffsets == null || stsc == null) {
            return null;
        }
        long[] offsets = new long[sizes.length];
        int sample = 0;
        for (int chunk = 0; chunk < chunkOffsets.length && sample < sizes.length; chunk++) {
            int chunkNumber = chunk + 1;
            int spc = 1;
            for (int[] e : stsc) {
                if (e != null && e[0] <= chunkNumber) spc = Math.max(1, e[1]);
            }
            long off = chunkOffsets[chunk];
            for (int s = 0; s < spc && sample < sizes.length; s++, sample++) {
                offsets[sample] = off;
                off += sizes[sample] & 0xFFFFFFFFL;
            }
        }
        if (sample < sizes.length) {
            // Incomplete chunk table: cannot address remaining samples safely.
            int n = sample;
            sizes = java.util.Arrays.copyOf(sizes, n);
            offsets = java.util.Arrays.copyOf(offsets, n);
        }
        if (sizes.length == 0) return fail(file, "empty video track");
        int[] durations = new int[sizes.length];
        for (int i = 0; i < durations.length; i++) {
            durations[i] = (durationsRaw != null && i < durationsRaw.length) ? durationsRaw[i] : 33;
        }
        return new MovFile(file, width, height, sizes, offsets, durations, null, null);
    }

    /** Reads one JPEG frame from the source file. */
    public byte[] frameBytes(RandomAccessFile raf, int index) throws IOException {
        if (!valid() || index < 0 || index >= sizes.length) return null;
        byte[] out = new byte[sizes[index]];
        raf.seek(offsets[index]);
        raf.readFully(out);
        return out;
    }

    public static byte[] frameBytes(File file, MovFile info, int index) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            return info.frameBytes(raf, index);
        }
    }

    private static long u32(byte[] d, int p) {
        return ((long) (d[p] & 0xFF) << 24) | ((d[p + 1] & 0xFF) << 16) | ((d[p + 2] & 0xFF) << 8) | (d[p + 3] & 0xFF);
    }

    private static int u16(byte[] d, int p) {
        return ((d[p] & 0xFF) << 8) | (d[p + 1] & 0xFF);
    }

    private static String fourcc(byte[] d, int p) {
        return new String(d, p, 4, StandardCharsets.US_ASCII);
    }
}
