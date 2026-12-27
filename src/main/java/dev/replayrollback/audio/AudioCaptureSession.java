package dev.replayrollback.audio;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

/**
 * One WASAPI loopback capture session backed by the bundled {@code rr-audio-capture.exe} helper.
 * Captures every sound the playback device renders: game, voice chat, music, browser.
 */
public final class AudioCaptureSession {
    public static final int SAMPLE_RATE = 48000;
    public static final int CHANNELS = 2;
    private static final AtomicInteger SEQ = new AtomicInteger(1);
    private static volatile String cachedHelper;

    private final File wav;
    private Process process;
    private BufferedWriter stdin;
    private volatile boolean ready;
    private volatile boolean closed;
    private volatile String error = "";
    private volatile String deviceName = "";
    private long startedAtMs;

    private AudioCaptureSession(File wav) {
        this.wav = wav;
    }

    public static boolean isSupported() {
        return helperPath() != null;
    }

    public static String helperPath() {
        String cached = cachedHelper;
        if (cached != null) return cached.isEmpty() ? null : cached;
        synchronized (AudioCaptureSession.class) {
            if (cachedHelper != null) return cachedHelper.isEmpty() ? null : cachedHelper;
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
            if (!os.contains("win") || !(arch.contains("amd64") || arch.contains("x86_64"))) {
                cachedHelper = "";
                return null;
            }
            try (InputStream in = AudioCaptureSession.class.getResourceAsStream("/assets/replayrollback/native/win-x64/rr-audio-capture.exe")) {
                if (in == null) {
                    cachedHelper = "";
                    return null;
                }
                File dir = new File(System.getProperty("java.io.tmpdir", "."), "replayrollback-native");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                byte[] data = in.readAllBytes();
                CRC32 crc = new CRC32();
                crc.update(data);
                // Content-addressed file name: an updated helper is never masked by an old cached exe.
                File exe = new File(dir, "rr-audio-capture-" + data.length + "-" + Long.toHexString(crc.getValue()) + ".exe");
                if (!exe.isFile() || exe.length() != data.length) {
                    File tmp = new File(dir, "rr-audio-capture-" + SEQ.incrementAndGet() + ".tmp");
                    Files.write(tmp.toPath(), data);
                    try {
                        Files.move(tmp.toPath(), exe.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException busy) {
                        Files.deleteIfExists(tmp.toPath());
                    }
                }
                if (!exe.isFile()) {
                    cachedHelper = "";
                    return null;
                }
                exe.deleteOnExit();
                cachedHelper = exe.getAbsolutePath();
                return cachedHelper;
            } catch (Throwable t) {
                cachedHelper = "";
                return null;
            }
        }
    }

    /** Lists render endpoints usable for loopback capture (system default first, then all others). */
    public static List<String> listLoopbackDevices() {
        String helper = helperPath();
        if (helper == null) return List.of();
        List<String> out = new ArrayList<>();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(helper, "--list");
            pb.redirectErrorStream(false);
            p = pb.start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
                 BufferedReader er = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("DEVICE\t")) {
                        String name = line.substring(7).trim();
                        if (!name.isEmpty() && !out.contains(name)) out.add(name);
                    }
                }
                while (er.readLine() != null) {
                    // drain
                }
            }
            p.waitFor(2500L, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        } finally {
            if (p != null && p.isAlive()) p.destroyForcibly();
        }
        return Collections.unmodifiableList(out);
    }

    public static AudioCaptureSession start(String prefix) {
        return start(prefix, "");
    }

    /** Starts the helper and waits until it reports READY (or fails). Never throws. */
    public static AudioCaptureSession start(String prefix, String outputDevice) {
        File dir = new File(System.getProperty("java.io.tmpdir", "."), "replayrollback-audio");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File wav = new File(dir, sanitize(prefix) + "-" + System.currentTimeMillis() + "-" + SEQ.incrementAndGet() + ".wav");
        AudioCaptureSession s = new AudioCaptureSession(wav);
        String helper = helperPath();
        if (helper == null) {
            s.error = "helper unavailable";
            return s;
        }
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(helper);
            cmd.add(wav.getAbsolutePath());
            if (outputDevice != null && !outputDevice.isBlank()) {
                cmd.add("--device");
                cmd.add(outputDevice.trim());
            }
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            Process p = pb.start();
            s.process = p;
            s.stdin = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
            CountDownLatch readyLatch = new CountDownLatch(1);
            StringBuilder errTail = new StringBuilder();
            Thread stdout = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.startsWith("READY")) {
                            int di = line.indexOf("device=");
                            if (di >= 0) s.deviceName = line.substring(di + 7).trim();
                            s.ready = true;
                            readyLatch.countDown();
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    readyLatch.countDown();
                }
            }, "ReplayRollback-audio-out");
            stdout.setDaemon(true);
            stdout.start();
            Thread stderr = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        synchronized (errTail) {
                            if (errTail.length() > 1200) errTail.setLength(0);
                            errTail.append(line).append(" | ");
                        }
                    }
                } catch (Throwable ignored) {
                }
            }, "ReplayRollback-audio-err");
            stderr.setDaemon(true);
            stderr.start();
            readyLatch.await(2800L, TimeUnit.MILLISECONDS);
            if (!s.ready || !p.isAlive()) {
                synchronized (errTail) {
                    s.error = errTail.length() == 0 ? "audio helper did not start" : errTail.toString().trim();
                }
                s.destroyQuietly();
                return s;
            }
            s.startedAtMs = System.currentTimeMillis();
            return s;
        } catch (Throwable t) {
            s.error = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
            s.destroyQuietly();
            return s;
        }
    }

    public boolean isReady() {
        return ready && !closed && process != null && process.isAlive();
    }

    public boolean isClosed() {
        return closed;
    }

    public String error() {
        return error == null ? "" : error;
    }

    public String deviceName() {
        return deviceName == null ? "" : deviceName;
    }

    public File wavFile() {
        return wav;
    }

    public long startedAtMs() {
        return startedAtMs;
    }

    public long availableMs() {
        try {
            if (!wav.isFile()) return 0L;
            return Math.max(0L, wav.length() - 44L) * 1000L / (SAMPLE_RATE * CHANNELS * 2L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** Newest audio as 48 kHz stereo PCM16; when padded, always returns exactly {@code ms} worth. */
    public byte[] readLast(long ms, boolean padded) {
        try {
            if (!wav.isFile()) {
                return padded && ms > 0 ? new byte[(int) (ms * SAMPLE_RATE / 1000L) * CHANNELS * 2] : new byte[0];
            }
            return WavUtil.readLastMs(wav, ms, padded);
        } catch (Throwable t) {
            error = t.getClass().getSimpleName() + ": " + t.getMessage();
            return padded && ms > 0 ? new byte[(int) (ms * SAMPLE_RATE / 1000L) * CHANNELS * 2] : new byte[0];
        }
    }

    /** Asks the helper to flush/finalize the WAV, waits, and returns the finalized file (or null). */
    public synchronized File stopAndFinalize(long timeoutMs) {
        if (closed) return wav.isFile() ? wav : null;
        closed = true;
        Process p = process;
        if (p != null && p.isAlive()) {
            try {
                if (stdin != null) {
                    stdin.write("stop\n");
                    stdin.flush();
                    stdin.close();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (!p.waitFor(Math.max(200L, timeoutMs), TimeUnit.MILLISECONDS)) {
                    p.destroy();
                    if (!p.waitFor(500L, TimeUnit.MILLISECONDS)) p.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
            }
        }
        return wav.isFile() ? wav : null;
    }

    public synchronized void closeAndDelete() {
        stopAndFinalize(900L);
        //noinspection ResultOfMethodCallIgnored
        if (wav != null) wav.delete();
    }

    public synchronized void destroyQuietly() {
        closed = true;
        Process p = process;
        if (p != null) {
            try {
                if (stdin != null) stdin.close();
            } catch (Throwable ignored) {
            }
            if (p.isAlive()) {
                p.destroy();
                try {
                    if (!p.waitFor(300L, TimeUnit.MILLISECONDS)) p.destroyForcibly();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    p.destroyForcibly();
                }
            }
        }
        process = null;
        //noinspection ResultOfMethodCallIgnored
        if (wav != null) wav.delete();
    }

    private static String sanitize(String s) {
        if (s == null || s.isBlank()) return "audio";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 24; i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_') sb.append(c);
        }
        return sb.length() == 0 ? "audio" : sb.toString();
    }
}
