package dev.replayrollback.media;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Preview frame source based on JPEG frames extracted by ffmpeg into a temporary folder.
 * The folder (frames + optional audio.wav) is deleted when the source is closed.
 */
public final class ExtractedFrameSource implements ClipFrameSource {
    private final File dir;
    private final boolean ownsDir;
    private final List<File> frames = new ArrayList<>();
    private final double fps;
    private final int width;
    private final int height;
    private final long durationMs;

    public ExtractedFrameSource(File dir, double fps, boolean ownsDir) throws IOException {
        this.dir = dir;
        this.ownsDir = ownsDir;
        this.fps = fps > 0 ? fps : 24.0;
        File[] files = dir.listFiles((d, name) -> name.startsWith("f_") && name.endsWith(".jpg"));
        if (files == null || files.length == 0) throw new IOException("No extracted preview frames");
        List<File> list = new ArrayList<>();
        for (File f : files) list.add(f);
        list.sort(Comparator.comparing(File::getName));
        frames.addAll(list);
        int[] size = FrameDecoder.readJpegSize(Files.readAllBytes(frames.get(0).toPath()));
        this.width = size[0];
        this.height = size[1];
        this.durationMs = Math.round(frames.size() * 1000.0 / this.fps);
    }

    @Override
    public int width() {
        return width;
    }

    @Override
    public int height() {
        return height;
    }

    @Override
    public int frameCount() {
        return frames.size();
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
        int idx = (int) Math.floor((ms / 1000.0) * fps);
        return Math.max(0, Math.min(frames.size() - 1, idx));
    }

    @Override
    public long frameStartMs(int index) {
        int i = Math.max(0, Math.min(frames.size() - 1, index));
        return Math.round(i * 1000.0 / fps);
    }

    @Override
    public String kind() {
        return "ffmpeg";
    }

    @Override
    public int[] decodeFrame(int index) throws IOException {
        if (index < 0 || index >= frames.size()) throw new IOException("Frame out of range: " + index);
        return FrameDecoder.decodeJpeg(Files.readAllBytes(frames.get(index).toPath()), width, height);
    }

    public File directory() {
        return dir;
    }

    public File audioFile() {
        return new File(dir, "audio.wav");
    }

    @Override
    public void close() {
        if (ownsDir) FfmpegFrameExtractor.deleteRecursively(dir);
    }
}
