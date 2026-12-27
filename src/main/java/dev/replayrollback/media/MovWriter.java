package dev.replayrollback.media;

import dev.replayrollback.audio.WavUtil;
import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Minimal QuickTime .mov (Motion JPEG) muxer: ftyp + mdat (streamed JPEG frames through a 1 MiB
 * BufferedOutputStream) + moov written on finish. No external tools are required, so it doubles as
 * the built-in fallback when ffmpeg is not installed. The layout written here is parsed back by
 * {@link MovFile}; appending a frame is O(1) and only the final moov is built in memory.
 */
public final class MovWriter implements AutoCloseable {
    public static final int MAX_FRAMES = 500_000;
    private static final long MAX_OFFSET = 0xFFFF_0000L;
    private static final int IO_BUFFER = 1 << 20;

    private final File target;
    private final int width;
    private final int height;
    private BufferedOutputStream out;
    private long pos;
    private int[] sizes;
    private int[] durations;
    private long[] offsets;
    private int count;
    private long totalDurationMs;
    private long mdatSizePos;
    private boolean closed;
    private boolean finished;
    private boolean audioSet;
    private int audioSampleRate;
    private int audioChannels;
    private int audioBits;
    private long audioFrames;
    private long[] audioChunkOffsets = new long[0];
    private int[] audioChunkSizes = new int[0];
    private int[] audioChunkFrames = new int[0];

    public MovWriter(File target, int width, int height, int expectedFrames) throws IOException {
        this.target = target;
        this.width = Math.max(2, width & ~1);
        this.height = Math.max(2, height & ~1);
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("cannot create folder " + parent);
        }
        int cap = Math.max(64, Math.min(MAX_FRAMES, expectedFrames + 16));
        this.sizes = new int[cap];
        this.durations = new int[cap];
        this.offsets = new long[cap];
        this.out = new BufferedOutputStream(new FileOutputStream(target, false), IO_BUFFER);
        // ftyp: QuickTime movie.
        Buf ftypBody = new Buf();
        ftypBody.fourcc("qt  ");
        ftypBody.u32(0x00000200L);
        ftypBody.fourcc("qt  ");
        write(Buf.atom("ftyp", ftypBody.toByteArray()));
        // mdat: 32-bit size patched in finish(); frames follow immediately.
        mdatSizePos = pos;
        Buf hdr = new Buf();
        hdr.u32(0);
        hdr.fourcc("mdat");
        write(hdr.toByteArray());
    }

    public synchronized void addJpeg(byte[] jpeg, int durationMs) throws IOException {
        if (closed) throw new IOException("writer closed");
        if (jpeg == null || jpeg.length < 4) throw new IOException("empty frame");
        if (count >= MAX_FRAMES) throw new IOException("too many frames");
        if (count >= sizes.length) {
            int ncap = Math.min(MAX_FRAMES, sizes.length * 2);
            if (count >= ncap) throw new IOException("too many frames");
            sizes = Arrays.copyOf(sizes, ncap);
            durations = Arrays.copyOf(durations, ncap);
            offsets = Arrays.copyOf(offsets, ncap);
        }
        if (pos > MAX_OFFSET) throw new IOException("clip is larger than 4 GB");
        offsets[count] = pos;
        sizes[count] = jpeg.length;
        durations[count] = Math.max(1, Math.min(60_000, durationMs));
        totalDurationMs += durations[count];
        out.write(jpeg);
        pos += jpeg.length;
        count++;
    }

    /**
     * Streams 16-bit PCM from a WAV file into the movie as a QuickTime {@code sowt} audio track.
     * Must be called before {@link #finish()}; the data is appended to the same {@code mdat} and
     * split into 1-second PCM chunks for broad player compatibility.
     */
    public synchronized boolean addAudioWav(File wav) throws IOException {
        if (closed) throw new IOException("writer closed");
        if (audioSet) throw new IOException("audio already set");
        if (wav == null || !wav.isFile()) return false;
        WavUtil.Info info;
        try {
            info = WavUtil.readInfo(wav);
        } catch (IOException e) {
            return false;
        }
        if (info.bitsPerSample() != 16 || info.channels() <= 0 || info.sampleRate() <= 0 || info.dataBytes() < info.blockAlign()) return false;
        int block = info.channels() * 2;
        long before = pos;
        long copied = 0L;
        byte[] buf = new byte[1 << 16];
        try (InputStream in = new BufferedInputStream(new FileInputStream(wav), 1 << 16)) {
            long toSkip = info.dataOffset();
            while (toSkip > 0) {
                long s = in.skip(toSkip);
                if (s <= 0) {
                    if (in.read() < 0) break;
                    s = 1;
                }
                toSkip -= s;
            }
            long remaining = info.dataBytes();
            while (remaining > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (n < 0) break;
                if (pos + n > MAX_OFFSET) throw new IOException("clip is larger than 4 GB");
                out.write(buf, 0, n);
                pos += n;
                copied += n;
                remaining -= n;
            }
        }
        if (copied < block) {
            // Nothing usable was written; keep the video-only file unchanged (pos already moved,
            // caller only calls this at the very end before finish()).
            return false;
        }
        copied -= copied % block;
        setupAudioTrack(info.sampleRate(), info.channels(), copied, before);
        return true;
    }

    /**
     * Writes raw 16-bit little-endian PCM as the movie's audio track (used for trims/cuts and
     * saved replay clips). Must be called before {@link #finish()}.
     */
    public synchronized boolean addAudioPcm(byte[] pcm, int sampleRate, int channels) throws IOException {
        if (closed) throw new IOException("writer closed");
        if (audioSet) throw new IOException("audio already set");
        if (pcm == null || sampleRate <= 0 || channels <= 0) return false;
        int block = channels * 2;
        int len = pcm.length - (pcm.length % block);
        if (len < block) return false;
        if (pos + len > MAX_OFFSET) throw new IOException("clip is larger than 4 GB");
        long start = pos;
        out.write(pcm, 0, len);
        pos += len;
        setupAudioTrack(sampleRate, channels, len, start);
        return true;
    }

    private void setupAudioTrack(int sampleRate, int channels, long bytes, long startOffset) {
        int block = channels * 2;
        this.audioSampleRate = sampleRate;
        this.audioChannels = channels;
        this.audioBits = 16;
        this.audioFrames = bytes / block;
        int framesPerChunk = Math.max(1, sampleRate);
        int chunks = (int) ((audioFrames + framesPerChunk - 1) / framesPerChunk);
        audioChunkOffsets = new long[chunks];
        audioChunkSizes = new int[chunks];
        audioChunkFrames = new int[chunks];
        long off = startOffset;
        long remainingFrames = audioFrames;
        for (int i = 0; i < chunks; i++) {
            int frames = (int) Math.min(framesPerChunk, remainingFrames);
            audioChunkOffsets[i] = off;
            audioChunkSizes[i] = frames * block;
            audioChunkFrames[i] = frames;
            off += audioChunkSizes[i];
            remainingFrames -= frames;
        }
        audioSet = true;
    }

    public synchronized boolean hasAudio() {
        return audioSet;
    }

    public synchronized int frames() {
        return count;
    }

    public synchronized long durationMs() {
        return totalDurationMs;
    }

    /** Cheap file-size check without closing the writer (used to stop before the 4 GB stco limit). */
    public synchronized boolean nearlyFull() {
        return pos > 0xFFFF_0000L - (1L << 20);
    }

    public synchronized long bytesWritten() {
        return pos;
    }

    public synchronized File finish() throws IOException {
        if (finished) return target;
        if (count <= 0) throw new IOException("no frames");
        long end = pos;
        out.flush();
        out.close();
        closed = true;
        long mdatSize = end - mdatSizePos;
        if (mdatSize > 0xFFFF_FFFFL) throw new IOException("clip is larger than 4 GB");
        // Patch the mdat size and append moov using one random-access pass.
        try (RandomAccessFile raf = new RandomAccessFile(target, "rw")) {
            raf.seek(mdatSizePos);
            raf.writeInt((int) mdatSize);
            raf.seek(end);
            raf.write(Buf.atom("moov", moov()));
        }
        finished = true;
        return target;
    }

    public synchronized void abandon() {
        if (!closed) {
            try {
                out.close();
            } catch (IOException ignored) {
            }
            closed = true;
        }
        //noinspection ResultOfMethodCallIgnored
        target.delete();
    }

    @Override
    public void close() {
        if (!closed) abandon();
    }

    private long audioDurationMs() {
        if (!audioSet || audioSampleRate <= 0) return 0L;
        return Math.round(audioFrames * 1000.0 / audioSampleRate);
    }

    private byte[] moov() {
        long aDur = audioDurationMs();
        int duration = (int) Math.min(Integer.MAX_VALUE, Math.max(totalDurationMs, aDur));
        byte[] mvhd = mvhd(duration, audioSet ? 3 : 2);
        byte[] tkhd = tkhd(duration);
        byte[] mdhd = mdhd(totalDurationMs);
        byte[] hdlr = hdlrVideo();
        byte[] vmhd = Buf.full("vmhd", 0, 1, new Buf().u16(0).u16(0).u16(0).u16(0).toByteArray());
        byte[] dinf = Buf.atom("dinf", dref());
        byte[] stbl = Buf.atom("stbl", stsd(), stts(), stsc(), stsz(), stco());
        byte[] minf = Buf.atom("minf", vmhd, dinf, stbl);
        byte[] mdia = Buf.atom("mdia", mdhd, hdlr, minf);
        byte[] trak = Buf.atom("trak", tkhd, mdia);
        if (!audioSet) return Buf.atom("moov", mvhd, trak);
        byte[] atkhd = audioTkhd(aDur);
        byte[] amdhd = audioMdhd();
        byte[] ahdlr = hdlrSound();
        byte[] asmhd = Buf.full("smhd", 0, 0, new Buf().u16(0).u16(0).toByteArray());
        byte[] astbl = Buf.atom("stbl", audioStsd(), audioStts(), audioStsc(), audioStsz(), audioStco());
        byte[] aminf = Buf.atom("minf", asmhd, dinf, astbl);
        byte[] amdia = Buf.atom("mdia", amdhd, ahdlr, aminf);
        byte[] atrak = Buf.atom("trak", atkhd, amdia);
        return Buf.atom("moov", mvhd, trak, atrak);
    }

    private byte[] mvhd(int duration, int nextTrackId) {
        Buf b = new Buf();
        b.u32(0);                 // creation time
        b.u32(0);                 // modification time
        b.u32(1000);              // timescale
        b.u32(duration);          // duration
        b.u32(0x00010000L);       // rate 1.0
        b.u16(0x0100);            // volume 1.0
        b.u16(0);                 // reserved
        b.u32(0);                 // reserved
        b.u32(0);
        matrix(b);
        for (int i = 0; i < 6; i++) b.u32(0); // pre_defined
        b.u32(nextTrackId);       // next track id
        return Buf.full("mvhd", 0, 0, b.toByteArray());
    }

    private byte[] tkhd(int duration) {
        Buf b = new Buf();
        b.u32(0);                 // creation
        b.u32(0);                 // modification
        b.u32(1);                 // track id
        b.u32(0);                 // reserved
        b.u32(duration);
        b.u32(0);                 // reserved
        b.u32(0);
        b.u16(0);                 // layer
        b.u16(0);                 // alternate group
        b.u16(0);                 // volume (video = 0)
        b.u16(0);                 // reserved
        matrix(b);
        b.u32(((long) width) << 16);
        b.u32(((long) height) << 16);
        return Buf.full("tkhd", 0, 0x000007, b.toByteArray());
    }

    private byte[] mdhd(long duration) {
        Buf b = new Buf();
        b.u32(0);
        b.u32(0);
        b.u32(1000);
        b.u32((int) Math.min(Integer.MAX_VALUE, duration));
        b.u16(0x55C4);            // 'und'
        b.u16(0);
        return Buf.full("mdhd", 0, 0, b.toByteArray());
    }

    private byte[] audioTkhd(long durationMs) {
        Buf b = new Buf();
        b.u32(0);
        b.u32(0);
        b.u32(2);                 // track id
        b.u32(0);
        b.u32((int) Math.min(Integer.MAX_VALUE, durationMs));
        b.u32(0);
        b.u32(0);
        b.u16(0);                 // layer
        b.u16(0);                 // alternate group
        b.u16(0x0100);            // volume 1.0
        b.u16(0);                 // reserved
        matrix(b);
        b.u32(0);
        b.u32(0);
        return Buf.full("tkhd", 0, 0x000007, b.toByteArray());
    }

    private byte[] audioMdhd() {
        Buf b = new Buf();
        b.u32(0);
        b.u32(0);
        b.u32(audioSampleRate);
        b.u32(audioFrames);
        b.u16(0x55C4);
        b.u16(0);
        return Buf.full("mdhd", 0, 0, b.toByteArray());
    }

    private static byte[] hdlrSound() {
        Buf b = new Buf();
        b.u32(0);
        b.fourcc("soun");
        b.u32(0);
        b.u32(0);
        b.u32(0);
        b.u8(0);
        return Buf.full("hdlr", 0, 0, b.toByteArray());
    }

    private byte[] audioStsd() {
        Buf entry = new Buf();
        entry.u32(0);
        entry.fourcc("sowt");     // 16-bit little-endian PCM
        entry.zeros(6);
        entry.u16(1);             // data reference index
        entry.u16(0);             // version
        entry.u16(0);             // revision
        entry.u32(0);             // vendor
        entry.u16(audioChannels);
        entry.u16(audioBits);
        entry.u16(0);             // compression id
        entry.u16(0);             // packet size
        entry.u32(((long) audioSampleRate) << 16);
        byte[] eb = entry.toByteArray();
        int es = eb.length;
        eb[0] = (byte) (es >>> 24);
        eb[1] = (byte) (es >>> 16);
        eb[2] = (byte) (es >>> 8);
        eb[3] = (byte) es;
        Buf body = new Buf();
        body.u32(1);
        body.bytes(eb);
        return Buf.full("stsd", 0, 0, body.toByteArray());
    }

    private byte[] audioStts() {
        List<int[]> entries = new ArrayList<>();
        for (int f : audioChunkFrames) {
            if (!entries.isEmpty() && entries.get(entries.size() - 1)[1] == f) entries.get(entries.size() - 1)[0]++;
            else entries.add(new int[]{1, f});
        }
        Buf b = new Buf();
        b.u32(entries.size());
        for (int[] e : entries) {
            b.u32(e[0]);
            b.u32(e[1]);
        }
        return Buf.full("stts", 0, 0, b.toByteArray());
    }

    private byte[] audioStsc() {
        Buf b = new Buf();
        b.u32(1);
        b.u32(1);
        b.u32(1);
        b.u32(1);
        return Buf.full("stsc", 0, 0, b.toByteArray());
    }

    private byte[] audioStsz() {
        Buf b = new Buf();
        b.u32(0);
        b.u32(audioChunkSizes.length);
        for (int s : audioChunkSizes) b.u32(s);
        return Buf.full("stsz", 0, 0, b.toByteArray());
    }

    private byte[] audioStco() {
        Buf b = new Buf();
        b.u32(audioChunkOffsets.length);
        for (long o : audioChunkOffsets) b.u32(o);
        return Buf.full("stco", 0, 0, b.toByteArray());
    }

    private static byte[] hdlrVideo() {
        Buf b = new Buf();
        b.u32(0);                 // pre_defined / component type
        b.fourcc("vide");
        b.u32(0);
        b.u32(0);
        b.u32(0);
        b.u8(0);                  // empty C string name
        return Buf.full("hdlr", 0, 0, b.toByteArray());
    }

    private static byte[] dref() {
        Buf body = new Buf();
        body.u32(1);              // entry count
        body.bytes(Buf.full("alis", 0, 1, new byte[0]));
        return Buf.full("dref", 0, 0, body.toByteArray());
    }

    private byte[] stsd() {
        Buf entry = new Buf();
        entry.u32(0);             // size placeholder
        entry.fourcc("jpeg");
        entry.zeros(6);           // reserved
        entry.u16(1);             // data reference index
        entry.u16(0);             // version
        entry.u16(0);             // revision level
        entry.u32(0);             // vendor
        entry.u32(0);             // temporal quality
        entry.u32(0);             // spatial quality
        entry.u16(width);
        entry.u16(height);
        entry.u32(0x00480000L);   // horizontal resolution 72 dpi
        entry.u32(0x00480000L);   // vertical resolution 72 dpi
        entry.u32(0);             // data size (0 = unknown)
        entry.u16(1);             // frame count per sample
        byte[] name = new byte[32];
        byte[] raw = "Motion JPEG".getBytes(StandardCharsets.US_ASCII);
        name[0] = (byte) raw.length;
        System.arraycopy(raw, 0, name, 1, raw.length);
        entry.bytes(name);
        entry.u16(0x0018);        // depth: 24-bit colour
        entry.u16(0xFFFF);        // pre_defined = -1
        byte[] ebytes = entry.toByteArray();
        int esize = ebytes.length;
        ebytes[0] = (byte) (esize >>> 24);
        ebytes[1] = (byte) (esize >>> 16);
        ebytes[2] = (byte) (esize >>> 8);
        ebytes[3] = (byte) esize;
        Buf body = new Buf();
        body.u32(1);              // entry count
        body.bytes(ebytes);
        return Buf.full("stsd", 0, 0, body.toByteArray());
    }

    private byte[] stts() {
        // Run-length merge equal durations.
        List<int[]> entries = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int d = durations[i];
            if (!entries.isEmpty() && entries.get(entries.size() - 1)[1] == d) {
                entries.get(entries.size() - 1)[0]++;
            } else {
                entries.add(new int[]{1, d});
            }
        }
        Buf b = new Buf();
        b.u32(entries.size());
        for (int[] e : entries) {
            b.u32(e[0]);
            b.u32(e[1]);
        }
        return Buf.full("stts", 0, 0, b.toByteArray());
    }

    private byte[] stsc() {
        Buf b = new Buf();
        b.u32(1);
        b.u32(1);                 // first chunk
        b.u32(1);                 // samples per chunk
        b.u32(1);                 // sample description index
        return Buf.full("stsc", 0, 0, b.toByteArray());
    }

    private byte[] stsz() {
        Buf b = new Buf();
        b.u32(0);                 // variable sample size
        b.u32(count);
        for (int i = 0; i < count; i++) b.u32(sizes[i]);
        return Buf.full("stsz", 0, 0, b.toByteArray());
    }

    private byte[] stco() {
        Buf b = new Buf();
        b.u32(count);
        for (int i = 0; i < count; i++) b.u32(offsets[i]);
        return Buf.full("stco", 0, 0, b.toByteArray());
    }

    private static void matrix(Buf b) {
        b.u32(0x00010000L);
        b.u32(0);
        b.u32(0);
        b.u32(0);
        b.u32(0x00010000L);
        b.u32(0);
        b.u32(0);
        b.u32(0);
        b.u32(0x40000000L);
    }

    private void write(byte[] data) throws IOException {
        out.write(data);
        pos += data.length;
    }

    /** Big-endian buffer helper. */
    static final class Buf {
        private final ByteArrayOutputStream baos = new ByteArrayOutputStream(256);
        private final DataOutputStream d = new DataOutputStream(baos);

        Buf u8(int v) {
            try {
                d.writeByte(v);
            } catch (IOException ignored) {
            }
            return this;
        }

        Buf u16(int v) {
            try {
                d.writeShort(v);
            } catch (IOException ignored) {
            }
            return this;
        }

        Buf u32(long v) {
            try {
                d.writeInt((int) v);
            } catch (IOException ignored) {
            }
            return this;
        }

        Buf fourcc(String s) {
            byte[] raw = s.getBytes(StandardCharsets.US_ASCII);
            try {
                d.write(raw, 0, Math.min(4, raw.length));
                for (int i = raw.length; i < 4; i++) d.write(0);
            } catch (IOException ignored) {
            }
            return this;
        }

        Buf bytes(byte[] b) {
            try {
                d.write(b);
            } catch (IOException ignored) {
            }
            return this;
        }

        Buf zeros(int n) {
            for (int i = 0; i < n; i++) u8(0);
            return this;
        }

        byte[] toByteArray() {
            return baos.toByteArray();
        }

        static byte[] atom(String type, byte[]... children) {
            int size = 8;
            for (byte[] c : children) size += c.length;
            Buf b = new Buf();
            b.u32(size);
            b.fourcc(type);
            for (byte[] c : children) b.bytes(c);
            return b.toByteArray();
        }

        static byte[] full(String type, int version, int flags, byte[] body) {
            Buf b = new Buf();
            b.u32(body.length + 12);
            b.fourcc(type);
            b.u8(version);
            b.u8((flags >>> 16) & 0xFF);
            b.u8((flags >>> 8) & 0xFF);
            b.u8(flags & 0xFF);
            b.bytes(body);
            return b.toByteArray();
        }
    }
}
