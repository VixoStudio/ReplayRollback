package dev.replayrollback.media;

import java.io.File;
import java.io.RandomAccessFile;

/** Reads the duration of MP4/MOV files (mvhd) without any external tools. */
public final class MediaInfo {
    private MediaInfo() {
    }

    /** @return duration in milliseconds, or -1 if unknown. */
    public static long durationMs(File file) {
        if (file == null || !file.isFile()) return -1L;
        String name = file.getName().toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".mov")) {
            MovFile mf = MovFile.read(file);
            if (mf.valid()) return mf.durationMs;
        }
        if (!(name.endsWith(".mp4") || name.endsWith(".mov") || name.endsWith(".m4v"))) return -1L;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long len = raf.length();
            long pos = 0;
            byte[] b8 = new byte[8];
            while (pos + 8 <= len) {
                raf.seek(pos);
                raf.readFully(b8);
                long size = u32(b8, 0);
                String type = fourcc(b8, 4);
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
                    long limit = Math.min(size - header, 4L * 1024 * 1024);
                    byte[] moov = new byte[(int) limit];
                    raf.readFully(moov);
                    return fromMoov(moov);
                }
                pos += size;
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private static long fromMoov(byte[] moov) {
        // The caller passes the payload of the 'moov' atom (starting with its first child atom).
        int pos = 0;
        while (pos + 8 <= moov.length) {
            long size = u32(moov, pos);
            String type = fourcc(moov, pos + 4);
            if (size < 8 || pos + size > moov.length) break;
            if (type.equals("mvhd")) {
                int body = pos + 8;
                if (body + 20 <= moov.length) {
                    int version = moov[body] & 0xFF;
                    long timescale;
                    long duration;
                    if (version == 1) {
                        if (body + 32 > moov.length) break;
                        timescale = u32(moov, body + 20);
                        duration = ((long) u32(moov, body + 24) << 32) | u32(moov, body + 28);
                    } else {
                        timescale = u32(moov, body + 12);
                        duration = u32(moov, body + 16);
                    }
                    if (timescale > 0 && duration > 0) {
                        return Math.round(duration * 1000.0 / timescale);
                    }
                    return -1L;
                }
            }
            pos += (int) size;
        }
        return -1L;
    }

    private static long u32(byte[] d, int p) {
        return ((long) (d[p] & 0xFF) << 24) | ((d[p + 1] & 0xFF) << 16) | ((d[p + 2] & 0xFF) << 8) | (d[p + 3] & 0xFF);
    }

    private static String fourcc(byte[] d, int p) {
        return new String(d, p, 4, java.nio.charset.StandardCharsets.US_ASCII);
    }
}
