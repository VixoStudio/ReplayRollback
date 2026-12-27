package dev.replayrollback.media;

import dev.replayrollback.config.ModConfig;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Pure command-line builders for ffmpeg (kept free of Minecraft classes so they can be unit-tested). */
public final class FfmpegCommands {
    private FfmpegCommands() {
    }

    public static boolean isHardware(String codec) {
        return codec != null && !codec.startsWith("lib");
    }

    public static List<String> live(ModConfig cfg, String ffmpeg, File output, int width, int height, boolean audio, String audioDevice) {
        List<String> a = new ArrayList<>();
        a.add(ffmpeg);
        a.add("-hide_banner");
        a.add("-loglevel");
        a.add("warning");
        a.add("-y");
        a.add("-f");
        a.add("rawvideo");
        a.add("-pix_fmt");
        a.add("rgba");
        a.add("-s");
        a.add(width + "x" + height);
        a.add("-r");
        a.add(String.valueOf(cfg.recFps));
        a.add("-i");
        a.add("pipe:0");
        if (audio) {
            a.add("-f");
            a.add("dshow");
            a.add("-thread_queue_size");
            a.add("512");
            a.add("-i");
            a.add("audio=" + audioDevice.replace("\"", ""));
        }
        addVideoCodec(a, cfg);
        if (audio) {
            a.add("-c:a");
            a.add("aac");
            a.add("-b:a");
            a.add(cfg.audioBitrateKbps + "k");
            a.add("-shortest");
        }
        addContainer(a, cfg.format);
        addExtra(a, cfg.ffmpegExtra);
        a.add("-metadata");
        a.add("comment=Recorded with Replay & Rollback (Minecraft Fabric mod)");
        a.add(output.getAbsolutePath());
        return a;
    }

    /** Re-encodes a sequence of MJPEG frames (instant-replay buffer) into a normal video clip. */
    public static List<String> fromJpegPipe(ModConfig cfg, String ffmpeg, File output, double fps, String extension) {
        return fromJpegPipe(cfg, ffmpeg, output, fps, extension, null);
    }

    /** Same as {@link #fromJpegPipe(ModConfig, String, File, double, String)} with an optional WAV track. */
    public static List<String> fromJpegPipe(ModConfig cfg, String ffmpeg, File output, double fps, String extension, File audioWav) {
        List<String> a = new ArrayList<>();
        a.add(ffmpeg);
        a.add("-hide_banner");
        a.add("-loglevel");
        a.add("warning");
        a.add("-y");
        a.add("-f");
        a.add("image2pipe");
        a.add("-vcodec");
        a.add("mjpeg");
        a.add("-framerate");
        a.add(String.format(Locale.ROOT, "%.3f", Math.max(1.0, Math.min(120.0, fps))));
        a.add("-i");
        a.add("pipe:0");
        boolean hasAudio = audioWav != null && audioWav.isFile();
        if (hasAudio) {
            a.add("-i");
            a.add(audioWav.getAbsolutePath());
        }
        addVideoCodec(a, cfg);
        if (hasAudio) {
            a.add("-map");
            a.add("0:v:0");
            a.add("-map");
            a.add("1:a:0");
            a.add("-c:a");
            a.add("aac");
            a.add("-b:a");
            a.add(cfg.audioBitrateKbps + "k");
            a.add("-shortest");
        }
        addContainer(a, extension == null ? cfg.format : extension);
        a.add("-metadata");
        a.add("comment=Replay buffer clip from Replay & Rollback (Minecraft Fabric mod)");
        a.add(output.getAbsolutePath());
        return a;
    }

    /** Muxes a captured WAV track into a finished silent video (live ffmpeg recording stop step). */
    public static List<String> muxAudio(ModConfig cfg, String ffmpeg, File videoInput, File audioWav, File output, String format) {
        List<String> a = new ArrayList<>();
        a.add(ffmpeg);
        a.add("-hide_banner");
        a.add("-loglevel");
        a.add("warning");
        a.add("-y");
        a.add("-i");
        a.add(videoInput.getAbsolutePath());
        a.add("-i");
        a.add(audioWav.getAbsolutePath());
        a.add("-map");
        a.add("0:v:0");
        a.add("-map");
        a.add("1:a:0");
        a.add("-c:v");
        a.add("copy");
        a.add("-c:a");
        a.add("aac");
        a.add("-b:a");
        a.add(cfg.audioBitrateKbps + "k");
        a.add("-shortest");
        addContainer(a, format == null ? cfg.format : format);
        a.add(output.getAbsolutePath());
        return a;
    }

    /** Re-wraps a clip into another container, keeping video stream-copied and audio as AAC. */
    public static List<String> remux(ModConfig cfg, String ffmpeg, File input, File output, String format) {
        List<String> a = new ArrayList<>();
        a.add(ffmpeg);
        a.add("-hide_banner");
        a.add("-loglevel");
        a.add("warning");
        a.add("-y");
        a.add("-i");
        a.add(input.getAbsolutePath());
        a.add("-map");
        a.add("0:v:0");
        a.add("-map");
        a.add("0:a?");
        a.add("-c:v");
        a.add("copy");
        a.add("-c:a");
        a.add("aac");
        a.add("-b:a");
        a.add(cfg.audioBitrateKbps + "k");
        String ext = format == null ? "mp4" : format.toLowerCase(Locale.ROOT);
        if (ext.equals("mov") || ext.equals("mp4") || ext.equals("mkv")) addContainer(a, ext);
        a.add(output.getAbsolutePath());
        return a;
    }

    /** Stream-copies video without any audio track. */
    public static List<String> stripAudio(String ffmpeg, File input, File output) {
        List<String> a = new ArrayList<>();
        a.add(ffmpeg);
        a.add("-hide_banner");
        a.add("-loglevel");
        a.add("warning");
        a.add("-y");
        a.add("-i");
        a.add(input.getAbsolutePath());
        a.add("-map");
        a.add("0:v:0");
        a.add("-an");
        a.add("-c:v");
        a.add("copy");
        String ext = extension(output);
        if (ext.equals("mp4") || ext.equals("mov") || ext.equals("mkv")) addContainer(a, ext);
        a.add(output.getAbsolutePath());
        return a;
    }

    public static List<String> trim(ModConfig cfg, String ffmpeg, File input, File output, double startSec, double endSec) {
        List<String> a = new ArrayList<>();
        a.add(ffmpeg);
        a.add("-hide_banner");
        a.add("-loglevel");
        a.add("warning");
        a.add("-y");
        if (startSec > 0.001) {
            a.add("-ss");
            a.add(String.format(Locale.ROOT, "%.3f", startSec));
        }
        if (endSec > startSec + 0.001) {
            a.add("-t");
            a.add(String.format(Locale.ROOT, "%.3f", endSec - startSec));
        }
        a.add("-i");
        a.add(input.getAbsolutePath());
        a.add("-map");
        a.add("0:v:0");
        a.add("-map");
        a.add("0:a?");
        a.add("-c:v");
        a.add("libx264");
        a.add("-preset");
        a.add("veryfast");
        a.add("-crf");
        a.add(String.valueOf(Math.max(16, Math.min(28, cfg.crf))));
        a.add("-pix_fmt");
        a.add("yuv420p");
        a.add("-c:a");
        a.add("aac");
        String ext = extension(output);
        if (ext.equals("mp4") || ext.equals("mov")) {
            a.add("-movflags");
            a.add("+faststart");
        }
        a.add(output.getAbsolutePath());
        return a;
    }

    /**
     * Builds a filter-graph command that joins several ranges of {@code input} into one clip
     * (used by the segment editor for foreign formats; video is re-encoded with libx264 and audio
     * with AAC). Adjacent ranges should be merged by the caller.
     */
    public static List<String> joinRanges(ModConfig cfg, String ffmpeg, File input, File output,
                                          long[][] rangesMs, boolean hasAudio, String format) {
        List<String> a = new ArrayList<>();
        a.add(ffmpeg);
        a.add("-hide_banner");
        a.add("-loglevel");
        a.add("warning");
        a.add("-y");
        a.add("-i");
        a.add(input.getAbsolutePath());
        StringBuilder f = new StringBuilder();
        int n = rangesMs.length;
        for (int i = 0; i < n; i++) {
            double s = Math.max(0.0, rangesMs[i][0] / 1000.0);
            double e = Math.max(s + 0.001, rangesMs[i][1] / 1000.0);
            f.append(String.format(Locale.ROOT, "[0:v:0]trim=start=%.3f:end=%.3f,setpts=PTS-STARTPTS[v%d];", s, e, i));
            if (hasAudio) {
                f.append(String.format(Locale.ROOT, "[0:a:0]atrim=start=%.3f:end=%.3f,asetpts=PTS-STARTPTS[a%d];", s, e, i));
            }
        }
        StringBuilder labels = new StringBuilder();
        for (int i = 0; i < n; i++) {
            labels.append("[v").append(i).append(']');
            if (hasAudio) labels.append("[a").append(i).append(']');
        }
        if (hasAudio) {
            f.append(labels).append("concat=n=").append(n).append(":v=1:a=1[vout][aout]");
            a.add("-filter_complex");
            a.add(f.toString());
            a.add("-map");
            a.add("[vout]");
            a.add("-map");
            a.add("[aout]");
        } else {
            f.append(labels).append("concat=n=").append(n).append(":v=1:a=0[vout]");
            a.add("-filter_complex");
            a.add(f.toString());
            a.add("-map");
            a.add("[vout]");
        }
        int crf = Math.max(16, Math.min(28, cfg == null ? 20 : cfg.crf));
        a.add("-c:v");
        a.add("libx264");
        a.add("-preset");
        a.add("veryfast");
        a.add("-crf");
        a.add(String.valueOf(crf));
        a.add("-pix_fmt");
        a.add("yuv420p");
        if (hasAudio) {
            a.add("-c:a");
            a.add("aac");
            a.add("-b:a");
            a.add((cfg == null ? 192 : Math.max(96, cfg.audioBitrateKbps)) + "k");
        }
        String ext = format == null ? "mp4" : format.toLowerCase(Locale.ROOT);
        if (ext.equals("mp4") || ext.equals("mov")) {
            a.add("-movflags");
            a.add("+faststart");
        }
        a.add(output.getAbsolutePath());
        return a;
    }

    /** Concatenates already encoded parts (same codec/format) without re-encoding. */
    public static List<String> concatCopy(String ffmpeg, File listFile, File output) {
        List<String> a = new ArrayList<>();
        a.add(ffmpeg);
        a.add("-hide_banner");
        a.add("-loglevel");
        a.add("error");
        a.add("-y");
        a.add("-f");
        a.add("concat");
        a.add("-safe");
        a.add("0");
        a.add("-i");
        a.add(listFile.getAbsolutePath());
        a.add("-c");
        a.add("copy");
        a.add(output.getAbsolutePath());
        return a;
    }

    private static void addVideoCodec(List<String> a, ModConfig cfg) {
        String codec = cfg.codec == null ? "libx264" : cfg.codec;
        a.add("-c:v");
        a.add(codec);
        boolean crfMode = "crf".equals(cfg.rateMode);
        int bitrateK = cfg.bitrateMbps * 1000;
        switch (codec) {
            case "libx264", "libx265" -> {
                a.add("-preset");
                a.add(cfg.preset);
                a.add("-pix_fmt");
                a.add("yuv420p");
                if (crfMode) {
                    a.add("-crf");
                    a.add(String.valueOf(cfg.crf));
                } else {
                    a.add("-b:v");
                    a.add(bitrateK + "k");
                    a.add("-maxrate");
                    a.add(bitrateK + "k");
                    a.add("-bufsize");
                    a.add((bitrateK * 2) + "k");
                }
                if (codec.equals("libx265")) {
                    a.add("-tag:v");
                    a.add("hvc1");
                }
            }
            case "h264_nvenc" -> {
                a.add("-pix_fmt");
                a.add("yuv420p");
                a.add("-rc");
                a.add("vbr");
                if (crfMode) {
                    a.add("-cq");
                    a.add(String.valueOf(cfg.crf));
                    a.add("-b:v");
                    a.add("0");
                } else {
                    a.add("-b:v");
                    a.add(bitrateK + "k");
                    a.add("-maxrate");
                    a.add(bitrateK + "k");
                    a.add("-bufsize");
                    a.add((bitrateK * 2) + "k");
                }
            }
            case "h264_qsv" -> {
                a.add("-pix_fmt");
                a.add("nv12");
                if (crfMode) {
                    a.add("-global_quality");
                    a.add(String.valueOf(cfg.crf));
                    a.add("-look_ahead");
                    a.add("1");
                } else {
                    a.add("-b:v");
                    a.add(bitrateK + "k");
                    a.add("-maxrate");
                    a.add(bitrateK + "k");
                }
            }
            case "h264_amf" -> {
                a.add("-pix_fmt");
                a.add("yuv420p");
                if (crfMode) {
                    a.add("-rc");
                    a.add("cqp");
                    a.add("-qp_i");
                    a.add(String.valueOf(cfg.crf));
                    a.add("-qp_p");
                    a.add(String.valueOf(cfg.crf));
                } else {
                    a.add("-b:v");
                    a.add(bitrateK + "k");
                    a.add("-maxrate");
                    a.add(bitrateK + "k");
                }
            }
            default -> {
                a.add("-preset");
                a.add(cfg.preset);
                a.add("-pix_fmt");
                a.add("yuv420p");
                a.add("-crf");
                a.add(String.valueOf(cfg.crf));
            }
        }
    }

    private static void addContainer(List<String> a, String format) {
        String fmt = format == null ? "mp4" : format.toLowerCase(Locale.ROOT);
        if (fmt.equals("mp4") || fmt.equals("mov")) {
            a.add("-movflags");
            a.add("+faststart");
        }
    }

    private static void addExtra(List<String> a, String extra) {
        if (extra == null || extra.isBlank()) return;
        for (String token : splitArgs(extra)) {
            if (!token.isEmpty()) a.add(token);
        }
    }

    /** Splits a command-line fragment, honouring simple single/double quotes. */
    public static List<String> splitArgs(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else cur.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    public static String extension(File f) {
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }
}
