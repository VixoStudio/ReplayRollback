package dev.replayrollback.ui;

import dev.replayrollback.audio.WavUtil;
import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.input.HotkeyManager;
import dev.replayrollback.media.ClipAudio;
import dev.replayrollback.media.ClipFrameSource;
import dev.replayrollback.media.ClipLibrary;
import dev.replayrollback.media.ExtractedFrameSource;
import dev.replayrollback.media.FfmpegFrameExtractor;
import dev.replayrollback.media.FrameCache;
import dev.replayrollback.media.MovAudio;
import dev.replayrollback.media.MovFile;
import dev.replayrollback.media.MovFrameSource;
import dev.replayrollback.media.SegmentFrameSource;
import dev.replayrollback.record.RecordingManager;
import dev.replayrollback.util.FfmpegFinder;
import dev.replayrollback.util.Lang;
import dev.replayrollback.util.Notifier;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-game clip viewer and editor. Frames are decoded on background workers into a bounded LRU cache
 * and shown as a texture inside Minecraft: native Motion JPEG .mov clips are decoded directly,
 * other formats are indexed to temporary JPEG frames by ffmpeg (deleted when the screen closes).
 * The editor trims or cuts out a middle fragment into a new file without touching the source.
 */
public final class ClipPlayerScreen extends Screen {
    private static final int BASE_W = 1040;
    private static final int BASE_H = 620;
    private static final int PANEL_RADIUS = 28;
    private static final Identifier UI_TEX = Identifier.of("replayrollback", "viewer/ui");
    private static final Identifier FRAME_TEX = Identifier.of("replayrollback", "viewer/frame");
    private static final Identifier TRACK_TEX = Identifier.of("replayrollback", "viewer/track");

    private static final int HIT_CLOSE = 1;
    private static final int HIT_MODE_VIEW = 10;
    private static final int HIT_MODE_EDIT = 11;
    private static final int HIT_EXTERNAL = 12;
    private static final int HIT_DELETE = 13;
    private static final int HIT_NAME = 16;
    private static final int HIT_FRAME = 23;
    private static final int HIT_EXPORT = 24;
    private static final int HIT_SPLIT = 25;
    private static final int HIT_MUTE = 26;
    private static final int HIT_SEG_UP = 30;
    private static final int HIT_SEG_DOWN = 31;
    private static final int HIT_RESET_EDIT = 32;
    private static final int HIT_SAVE_EDIT = 33;
    private static final int HIT_REVEAL = 34;
    private static final int HIT_ENTER_EDIT = 35;
    private static final int HIT_TRIM_LEFT = 36;
    private static final int HIT_TRIM_RIGHT = 37;
    private static final int HIT_SEG_DEL_BASE = 300;
    private static final int HIT_PLAY = 40;
    private static final int HIT_PREV = 41;
    private static final int HIT_NEXT = 42;
    private static final int HIT_BACK = 43;
    private static final int HIT_FORWARD = 44;
    private static final int HIT_SPEED = 45;
    private static final int HIT_LOOP = 46;
    private static final int HIT_TIMELINE = 47;
    private static final int HIT_VOLUME = 50;
    private static final int HIT_VOLUME_SLIDER = 51;
    private static final int SEG_VISIBLE = 4;
    private static final long MIN_PART_MS = 80L;

    // Base layout rectangles (right panel widened for extra editing/export tools).
    private static final float PREVIEW_X = 24, PREVIEW_Y = 82, PREVIEW_W = 644, PREVIEW_H = 374;
    private static final float SIDE_X = 684, SIDE_Y = 82, SIDE_W = 332, SIDE_H = 514;
    private static final float TRACK_X1 = 40, TRACK_X2 = 652, TRACK_Y = 497, TRACK_H = 12;
    private static final float TRACK_OX = TRACK_X1 - 12f, TRACK_OY = TRACK_Y - 10f;
    private static final float TRACK_OW = (TRACK_X2 - TRACK_X1) + 24f, TRACK_OH = TRACK_H + 20f;
    private static final float TRACK_DENSITY = 2f;
    private static final int TRACK_TEX_W = Math.round(TRACK_OW * TRACK_DENSITY);
    private static final int TRACK_TEX_H = Math.round(TRACK_OH * TRACK_DENSITY);
    private static final float CONTROLS_Y = 528, CONTROL_H = 30;
    private static final float VOL_X = 486, VOL_W = 144;
    private static final float[] SPEEDS = {0.25f, 0.5f, 1.0f, 2.0f};

    private final Screen parent;
    private final ClipLibrary.Clip clip;
    private boolean editMode;

    // Fonts / metrics (same bundled Inter faces as the main GUI).
    private static final Font[] BASE_FONTS = new Font[3];
    private static boolean fontsLoaded;
    private static Graphics2D metricsGraphics;

    // Panel texture.
    private NativeImageBackedTexture uiTexture;
    private NativeImage uiImage;
    private BufferedImage canvas;
    private int texW, texH;
    private int panelX, panelY, panelW, panelH;
    private boolean dirty = true;
    private long lastPaint;
    private boolean started;
    private final java.util.List<HitRect> hits = new java.util.ArrayList<>();

    private record HitRect(int id, float x, float y, float w, float h) {
    }
    private volatile boolean closed;

    // Loading / source.
    private volatile int loadState; // 0 loading, 1 ready, 2 error
    private volatile int loadProgress;
    private volatile String loadError = "";
    private volatile ClipFrameSource pendingSource;
    private volatile File pendingAudioWav;
    private volatile File pendingAudioTemp;
    private File audioTempFile;
    private volatile boolean nativeLoading;
    private ClipFrameSource source;
    private ExecutorService loader;
    private ExecutorService decodePool;
    private volatile ClipAudio audio;
    private volatile float volume = 0.8f;
    private volatile boolean muted;
    private final FrameCache cache = new FrameCache(36, 72L * 1024 * 1024);
    private final AtomicInteger pendingCount = new AtomicInteger();
    private final ConcurrentLinkedQueue<Decoded> results = new ConcurrentLinkedQueue<>();

    // Video frame texture.
    private NativeImage frameImage;
    private NativeImageBackedTexture frameTexture;
    private int frameW, frameH;
    private NativeImage trackImage;
    private NativeImageBackedTexture trackTexture;
    private BufferedImage trackCanvas;
    private long trackKey = Long.MIN_VALUE;
    private int currentFrameIndex = -1;
    private int uploadedFrameIndex = -1;
    private int[] latestPixels;
    private int latestPixelW, latestPixelH;

    // Playback.
    private boolean playing;
    private boolean loop = true;
    private int speedIndex = 2;
    private long playheadMs;
    private long lastTickNs;

    // Editing: non-destructive segment sequence (parts of the original clip in source time ms).
    private ClipFrameSource rawSource;
    private long rawDurationMs = 1L;
    private final java.util.List<long[]> segments = new java.util.ArrayList<>();
    private File previewAudioTemp;
    private int segScroll;
    private File lastSavedFile;
    private String lastSavedName = "";
    private String nameBuffer = "";
    private boolean editingName;
    private long caretBlinkStart;
    private boolean busy;
    private long deleteArmedUntil;
    private int dragging; // 0 none, 1 playhead, 4 volume
    private double mouseXCache, mouseYCache;

    private record Decoded(int index, int[] pixels, String error) {
    }

    public ClipPlayerScreen(Screen parent, ClipLibrary.Clip clip, boolean editMode) {
        super(Text.literal("Replay & Rollback viewer"));
        this.parent = parent;
        this.clip = clip;
        this.editMode = editMode;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void init() {
        if (started) return;
        started = true;
        ensureFonts();
        this.nameBuffer = defaultOutputName();
        startLoading();
    }

    private String defaultOutputName() {
        String n = clip.name();
        int dot = n.lastIndexOf('.');
        return ClipLibrary.sanitize(dot > 0 ? n.substring(0, dot) : n) + (editMode ? "_edit" : "_clip");
    }

    private void startLoading() {
        this.loadState = 0;
        this.loadProgress = 0;
        this.loadError = "";
        this.nativeLoading = clip.ownMov();
        this.loader = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "ReplayRollback-viewer-loader");
            t.setDaemon(true);
            return t;
        });
        this.decodePool = new ThreadPoolExecutor(2, 2, 1L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16), r -> {
            Thread t = new Thread(r, "ReplayRollback-viewer-decode");
            t.setDaemon(true);
            return t;
        });
        loader.execute(() -> {
            ClipFrameSource made = null;
            File wav = null;
            File wavTemp = null;
            try {
                if (clip.ownMov()) {
                    made = new MovFrameSource(clip.file());
                    if (MovFile.read(clip.file()).hasAudio) {
                        try {
                            File dir = new File(System.getProperty("java.io.tmpdir", "."), "replayrollback-viewer");
                            //noinspection ResultOfMethodCallIgnored
                            dir.mkdirs();
                            File temp = File.createTempFile("rr-mov-audio-", ".wav", dir);
                            if (MovAudio.extractWav(clip.file(), temp)) {
                                wav = temp;
                                wavTemp = temp;
                            } else {
                                //noinspection ResultOfMethodCallIgnored
                                temp.delete();
                            }
                        } catch (Throwable ignored) {
                            wav = null;
                        }
                    }
                } else {
                    FfmpegFinder.FfmpegInfo ff = FfmpegFinder.resolve();
                    if (ff == null) {
                        failLoad(Lang.tr("rr.viewer.err_no_ffmpeg"));
                        return;
                    }
                    File dir = FfmpegFrameExtractor.prepareDir(clip.file());
                    try {
                        FfmpegFrameExtractor.extractFrames(ff.path(), clip.file(), dir, n -> loadProgress = n);
                        File wavFile = FfmpegFrameExtractor.extractAudio(ff.path(), clip.file(), dir);
                        made = new ExtractedFrameSource(dir, FfmpegFrameExtractor.PREVIEW_FPS, true);
                        if (wavFile != null) wav = wavFile;
                    } catch (Throwable t) {
                        FfmpegFrameExtractor.deleteRecursively(dir);
                        throw t;
                    }
                }
                if (closed) {
                    if (made != null) made.close();
                    if (wavTemp != null) {
                        //noinspection ResultOfMethodCallIgnored
                        wavTemp.delete();
                    }
                    return;
                }
                pendingAudioWav = wav;
                pendingAudioTemp = wavTemp;
                pendingSource = made;
                if (closed) {
                    // The screen was closed while loading: never leak the prepared source/temp folder.
                    pendingSource = null;
                    pendingAudioWav = null;
                    pendingAudioTemp = null;
                    made.close();
                    if (wavTemp != null) {
                        //noinspection ResultOfMethodCallIgnored
                        wavTemp.delete();
                    }
                }
            } catch (Throwable t) {
                if (made != null) made.close();
                if (wavTemp != null) {
                    //noinspection ResultOfMethodCallIgnored
                    wavTemp.delete();
                }
                String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                failLoad(nativeLoading ? Lang.tr("rr.viewer.err_open", msg) : Lang.tr("rr.viewer.err_extract", msg));
            }
        });
    }

    private void failLoad(String message) {
        if (closed) return;
        loadError = message == null ? "?" : message;
        loadState = 2;
    }

    private void adoptSource() {
        ClipFrameSource s = pendingSource;
        if (s == null) return;
        pendingSource = null;
        rawSource = s;
        rawDurationMs = Math.max(1L, s.durationMs());
        segments.clear();
        segments.add(new long[]{0L, rawDurationMs});
        segScroll = 0;
        source = s;
        loadState = 1;
        cache.clear();
        pendingCount.set(0);
        results.clear();
        playheadMs = 0L;
        currentFrameIndex = -1;
        uploadedFrameIndex = -1;
        File wav = pendingAudioWav;
        pendingAudioWav = null;
        File wavTemp = pendingAudioTemp;
        pendingAudioTemp = null;
        if (audioTempFile != null && audioTempFile != wavTemp) {
            //noinspection ResultOfMethodCallIgnored
            audioTempFile.delete();
        }
        audioTempFile = wavTemp;
        if (audio != null) {
            try {
                audio.close();
            } catch (Throwable ignored) {
            }
            audio = null;
        }
        if (wav != null) {
            ClipAudio a = ClipAudio.open(wav);
            audio = a;
            if (a != null) a.setVolume(muted ? 0f : volume);
            else if (wavTemp != null) {
                //noinspection ResultOfMethodCallIgnored
                wavTemp.delete();
                audioTempFile = null;
            }
        }
        requestFrame(s.frameIndexAt(0), true);
        dirty = true;
    }

    private void cleanup() {
        closed = true;
        try {
            if (audio != null) audio.close();
        } catch (Throwable ignored) {
        }
        audio = null;
        if (decodePool != null) decodePool.shutdownNow();
        if (loader != null) loader.shutdownNow();
        ClipFrameSource s = rawSource;
        rawSource = null;
        source = null;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
        if (pendingSource != null) {
            try {
                pendingSource.close();
            } catch (Throwable ignored) {
            }
            pendingSource = null;
        }
        if (previewAudioTemp != null) {
            //noinspection ResultOfMethodCallIgnored
            previewAudioTemp.delete();
            previewAudioTemp = null;
        }
        if (audioTempFile != null) {
            //noinspection ResultOfMethodCallIgnored
            audioTempFile.delete();
            audioTempFile = null;
        }
        File pt = pendingAudioTemp;
        pendingAudioTemp = null;
        pendingAudioWav = null;
        if (pt != null) {
            //noinspection ResultOfMethodCallIgnored
            pt.delete();
        }
        if (frameTexture != null) {
            try {
                MinecraftClient c = MinecraftClient.getInstance();
                if (c != null) c.getTextureManager().destroyTexture(FRAME_TEX);
                else frameTexture.close();
            } catch (Throwable ignored) {
            }
            frameTexture = null;
            frameImage = null;
        }
        if (trackTexture != null) {
            try {
                MinecraftClient c = MinecraftClient.getInstance();
                if (c != null) c.getTextureManager().destroyTexture(TRACK_TEX);
                else trackTexture.close();
            } catch (Throwable ignored) {
            }
            trackTexture = null;
            trackImage = null;
            trackCanvas = null;
            trackKey = Long.MIN_VALUE;
        }
    }

    @Override
    public void removed() {
        cleanup();
        if (uiTexture != null) {
            try {
                MinecraftClient c = MinecraftClient.getInstance();
                if (c != null) c.getTextureManager().destroyTexture(UI_TEX);
                else uiTexture.close();
            } catch (Throwable ignored) {
            }
            uiTexture = null;
        }
        super.removed();
    }

    @Override
    public void close() {
        if (editingName) commitName();
        if (parent instanceof ReplayRollbackScreen main) {
            main.refreshClipsNow();
        }
        if (this.client != null) this.client.setScreen(parent);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    // ------------------------------------------------------------------ playback engine

    private void requestFrame(int index, boolean allowWhenBusy) {
        ClipFrameSource s = source;
        if (s == null || index < 0 || index >= s.frameCount()) return;
        if (cache.contains(index)) return;
        if (!allowWhenBusy && pendingCount.get() >= 6) return;
        if (pendingCount.get() >= 6) return;
        if (!pendingAdd(index)) return;
        pendingCount.incrementAndGet();
        try {
            decodePool.execute(() -> {
                int[] px = null;
                String err = null;
                try {
                    px = s.decodeFrame(index);
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                } finally {
                    results.add(new Decoded(index, px, err));
                    pendingCount.decrementAndGet();
                }
            });
        } catch (Throwable rejected) {
            pendingRemove(index);
            pendingCount.decrementAndGet();
        }
    }

    private final java.util.Set<Integer> pendingSet = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private boolean pendingAdd(int index) {
        return pendingSet.add(index);
    }

    private void pendingRemove(int index) {
        pendingSet.remove(index);
    }

    private void pollDecoded() {
        Decoded d;
        while ((d = results.poll()) != null) {
            pendingRemove(d.index());
            if (d.pixels() != null) {
                cache.put(d.index(), d.pixels());
            } else if (d.error() != null && loadError.isEmpty() && source != null && uploadedFrameIndex == -1) {
                loadError = Lang.tr("rr.viewer.err_decode", d.error());
                dirty = true;
            }
        }
    }

    private void tickPlayback() {
        ClipFrameSource s = source;
        if (s == null) return;
        long dur = Math.max(1L, s.durationMs());
        long now = System.nanoTime();
        if (playing) {
            if (lastTickNs == 0L) lastTickNs = now;
            double deltaMs = (now - lastTickNs) / 1_000_000.0 * SPEEDS[speedIndex];
            lastTickNs = now;
            playheadMs += Math.round(deltaMs);
            if (playheadMs >= dur) {
                if (loop) {
                    playheadMs = 0L;
                    if (audio != null) audio.restartAt(0L, muted ? 0f : volume);
                } else {
                    playheadMs = dur;
                    playing = false;
                    if (audio != null) audio.pause();
                }
            }
        } else {
            lastTickNs = 0L;
        }
        if (playheadMs < 0) playheadMs = 0;
        if (playheadMs > dur) playheadMs = dur;
        currentFrameIndex = s.frameIndexAt(playheadMs);
        int[] px = cache.get(currentFrameIndex);
        if (px != null && uploadedFrameIndex != currentFrameIndex) {
            uploadFrame(px, s.width(), s.height(), currentFrameIndex);
        } else if (px == null) {
            requestFrame(currentFrameIndex, true);
        }
        if (playing || px == null) {
            int lookahead = playing ? 4 : 1;
            for (int d = 1; d <= lookahead; d++) {
                int next = currentFrameIndex + d;
                if (next >= s.frameCount()) break;
                requestFrame(next, false);
            }
        }
        syncAudio();
    }

    private void syncAudio() {
        ClipAudio a = audio;
        if (a == null) return;
        try {
            if (playing && SPEEDS[speedIndex] == 1.0f) {
                if (a.isPaused()) {
                    if (Math.abs(a.positionMs() - playheadMs) > 220L) a.restartAt(playheadMs, muted ? 0f : volume);
                    a.play();
                } else if (Math.abs(a.positionMs() - playheadMs) > 260L) {
                    a.restartAt(playheadMs, muted ? 0f : volume);
                    a.play();
                }
            } else {
                a.pause();
            }
            a.setVolume(muted ? 0f : volume);
        } catch (Throwable ignored) {
        }
    }

    private void uploadFrame(int[] px, int w, int h, int index) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) return;
        try {
            if (frameTexture == null || frameImage == null || frameW != w || frameH != h) {
                if (frameTexture != null) {
                    try {
                        client.getTextureManager().destroyTexture(FRAME_TEX);
                    } catch (Throwable ignored) {
                    }
                }
                frameImage = new NativeImage(NativeImage.Format.RGBA, w, h, false);
                frameTexture = new LoopTexture("ReplayRollback viewer frame", frameImage);
                client.getTextureManager().registerTexture(FRAME_TEX, frameTexture);
                frameW = w;
                frameH = h;
            }
            if (px.length < w * h) return;
            TexUpload.uploadArgb(frameImage, px, w, h);
            frameTexture.upload();
            uploadedFrameIndex = index;
            latestPixels = px;
            latestPixelW = w;
            latestPixelH = h;
        } catch (Throwable t) {
            loadError = Lang.tr("rr.viewer.err_decode", t.getClass().getSimpleName());
        }
    }

    private void togglePlay() {
        if (source == null) return;
        if (playing) {
            playing = false;
            if (audio != null) audio.pause();
        } else {
            long dur = Math.max(1L, source.durationMs());
            if (playheadMs >= dur - 5L) playheadMs = 0L;
            playing = true;
            lastTickNs = 0L;
            if (audio != null && SPEEDS[speedIndex] == 1.0f) {
                audio.restartAt(playheadMs, muted ? 0f : volume);
                audio.play();
            }
        }
        dirty = true;
    }

    private void seekTo(long ms) {
        long dur = source != null ? Math.max(1L, source.durationMs()) : 1L;
        playheadMs = Math.max(0L, Math.min(dur, ms));
        lastTickNs = 0L;
        if (audio != null) {
            if (playing && SPEEDS[speedIndex] == 1.0f) {
                audio.restartAt(playheadMs, muted ? 0f : volume);
                audio.play();
            } else {
                audio.pause();
                audio.setPosition(playheadMs);
            }
        }
        dirty = true;
    }

    private void stepFrame(int dir) {
        if (source == null) return;
        playing = false;
        if (audio != null) audio.pause();
        int idx = source.frameIndexAt((long) Math.floor(playheadMs));
        idx = Math.max(0, Math.min(source.frameCount() - 1, idx + dir));
        seekTo(source.frameStartMs(idx) + (dir < 0 ? 0 : 0));
        dirty = true;
    }

    private void cycleSpeed() {
        speedIndex = (speedIndex + 1) % SPEEDS.length;
        lastTickNs = 0L;
        if (audio != null) {
            if (playing && SPEEDS[speedIndex] == 1.0f) {
                audio.restartAt(playheadMs, muted ? 0f : volume);
                audio.play();
            } else {
                audio.pause();
            }
        }
        dirty = true;
    }

    /** Called by {@link HotkeyManager} for configured viewer keys (0 play, 1 prev, 2 next, 3 back, 4 fwd, 5 speed). */
    public void performViewerAction(int slot) {
        switch (slot) {
            case 0 -> togglePlay();
            case 1 -> stepFrame(-1);
            case 2 -> stepFrame(1);
            case 3 -> seekTo(playheadMs - 1000L);
            case 4 -> seekTo(playheadMs + 1000L);
            case 5 -> cycleSpeed();
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------ editing actions

    private void commitName() {
        editingName = false;
        String clean = ClipLibrary.sanitize(nameBuffer);
        nameBuffer = clean.isEmpty() ? defaultOutputName() : clean;
        dirty = true;
    }

    /** Merges adjacent ranges; saving split-then-kept halves must not duplicate the boundary frame. */
    private long[][] mergedRanges() {
        List<long[]> out = new ArrayList<>();
        for (long[] seg : segments) {
            if (seg == null || seg.length < 2) continue;
            long a = Math.max(0L, Math.min(rawDurationMs, Math.min(seg[0], seg[1])));
            long b = Math.min(rawDurationMs, Math.max(seg[0], seg[1]));
            if (b <= a) continue;
            if (!out.isEmpty() && a <= out.get(out.size() - 1)[1] + 1L) {
                long[] prev = out.get(out.size() - 1);
                if (b > prev[1]) prev[1] = b;
            } else {
                out.add(new long[]{a, b});
            }
        }
        if (out.isEmpty() && rawSource != null) out.add(new long[]{0L, rawDurationMs});
        return out.toArray(new long[0][]);
    }

    private boolean isFullOriginal() {
        if (rawSource == null) return true;
        long[][] m = mergedRanges();
        return m.length == 1 && m[0][0] <= 1L && m[0][1] >= rawDurationMs - 1L;
    }

    private void refreshPreview() {
        if (rawSource == null) return;
        boolean playingNow = playing;
        if (!editMode || isFullOriginal()) {
            source = rawSource;
        } else {
            source = new SegmentFrameSource(rawSource, segments);
        }
        long newDur = Math.max(1L, source.durationMs());
        if (playheadMs > newDur) playheadMs = Math.max(0L, newDur - 1L);
        int maxScroll = Math.max(0, segments.size() - SEG_VISIBLE);
        segScroll = Math.max(0, Math.min(maxScroll, segScroll));
        reopenAudioForPreview();
        if (audio != null) {
            audio.setVolume(muted ? 0f : volume);
            if (playingNow && SPEEDS[speedIndex] == 1.0f) {
                audio.restartAt(playheadMs, muted ? 0f : volume);
                audio.play();
            } else if (!playingNow) {
                audio.pause();
                audio.setPosition(playheadMs);
            }
        }
        uploadedFrameIndex = -1;
        currentFrameIndex = -1;
        requestFrame(source.frameIndexAt(playheadMs), true);
        dirty = true;
    }

    private void reopenAudioForPreview() {
        if (audio != null) {
            try {
                audio.close();
            } catch (Throwable ignored) {
            }
            audio = null;
        }
        File wav = null;
        if (!editMode || rawSource == null || isFullOriginal()) {
            if (previewAudioTemp != null) {
                //noinspection ResultOfMethodCallIgnored
                previewAudioTemp.delete();
                previewAudioTemp = null;
            }
            wav = audioTempFile;
        } else if (audioTempFile != null && audioTempFile.isFile()) {
            try {
                if (previewAudioTemp == null) {
                    File dir = new File(System.getProperty("java.io.tmpdir", "."), "replayrollback-viewer");
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                    previewAudioTemp = File.createTempFile("rr-preview-audio-", ".wav", dir);
                }
                if (WavUtil.concatRanges(audioTempFile, mergedRanges(), previewAudioTemp)) wav = previewAudioTemp;
            } catch (Throwable t) {
                wav = null;
            }
        }
        if (wav != null && wav.isFile()) {
            ClipAudio a = ClipAudio.open(wav);
            audio = a;
            if (a != null) a.setVolume(muted ? 0f : volume);
        }
    }

    private void splitAtPlayhead() {
        if (busy || source == null || rawSource == null || loadState != 1) return;
        long dur = Math.max(1L, source.durationMs());
        long pos = Math.max(0L, Math.min(dur, playheadMs));
        if (pos < MIN_PART_MS || pos > dur - MIN_PART_MS) {
            Notifier.info("rr.viewer.split_edge");
            return;
        }
        long acc = 0L;
        for (int i = 0; i < segments.size(); i++) {
            long[] seg = segments.get(i);
            long len = seg[1] - seg[0];
            if (pos > acc + MIN_PART_MS && pos < acc + len - MIN_PART_MS) {
                long cutAt = seg[0] + (pos - acc);
                segments.set(i, new long[]{seg[0], cutAt});
                segments.add(i + 1, new long[]{cutAt, seg[1]});
                segScroll = Math.max(0, Math.min(Math.max(0, segments.size() - SEG_VISIBLE), i));
                refreshPreview();
                Notifier.success("rr.notify.edit.split", segments.size(), Lang.duration(source.durationMs()));
                clickSound();
                return;
            }
            acc += len;
        }
        Notifier.info("rr.viewer.split_edge");
    }

    private void deleteSegment(int idx) {
        if (busy || idx < 0 || idx >= segments.size()) return;
        if (segments.size() <= 1) {
            Notifier.info("rr.viewer.cannot_delete_last");
            return;
        }
        long before = 0L;
        for (int i = 0; i < idx; i++) before += segments.get(i)[1] - segments.get(i)[0];
        long removed = segments.get(idx)[1] - segments.get(idx)[0];
        segments.remove(idx);
        long newDur = 0L;
        for (long[] r : segments) newDur += r[1] - r[0];
        if (playheadMs >= before && playheadMs < before + removed) playheadMs = Math.min(before, Math.max(0L, newDur - 1L));
        else if (playheadMs >= before + removed) playheadMs = Math.max(0L, playheadMs - removed);
        if (playheadMs > newDur - 1L) playheadMs = Math.max(0L, newDur - 1L);
        refreshPreview();
        clickSound();
    }

    private void resetSegments() {
        if (rawSource == null || busy) return;
        segments.clear();
        segments.add(new long[]{0L, rawDurationMs});
        segScroll = 0;
        refreshPreview();
        clickSound();
    }

    /** Returns the pieces of the current sequence inside the result-time range [fromRes, toRes). */
    private List<long[]> sliceSegments(long fromRes, long toRes) {
        List<long[]> out = new ArrayList<>();
        long acc = 0L;
        for (long[] seg : segments) {
            long len = Math.max(0L, seg[1] - seg[0]);
            long r0 = acc;
            long r1 = acc + len;
            long a = Math.max(fromRes, r0);
            long b = Math.min(toRes, r1);
            if (b > a) {
                long srcA = seg[0] + (a - r0);
                long srcB = seg[0] + (b - r0);
                if (srcB > srcA) out.add(new long[]{srcA, srcB});
            }
            acc = r1;
        }
        return out;
    }

    /** Quick trim: keepRight=true removes everything before the playhead, false removes everything after. */
    private void trimToSide(boolean keepRight) {
        if (busy || source == null || rawSource == null || loadState != 1) return;
        long dur = Math.max(1L, source.durationMs());
        long pos = Math.max(0L, Math.min(dur, playheadMs));
        if (pos < MIN_PART_MS || dur - pos < MIN_PART_MS) {
            Notifier.info("rr.viewer.split_edge");
            return;
        }
        List<long[]> next = keepRight ? sliceSegments(pos, dur) : sliceSegments(0L, pos);
        if (next.isEmpty()) return;
        segments.clear();
        segments.addAll(next);
        segScroll = 0;
        playheadMs = keepRight ? 0L : Math.max(0L, pos - 1L);
        refreshPreview();
        Notifier.success("rr.notify.edit.trimmed", Lang.duration(source.durationMs()));
        clickSound();
    }

    private void scrollSegments(int delta) {
        int max = Math.max(0, segments.size() - SEG_VISIBLE);
        int next = Math.max(0, Math.min(max, segScroll + delta));
        if (next != segScroll) {
            segScroll = next;
            dirty = true;
        }
    }

    private void rememberSaved(File saved) {
        if (saved == null) return;
        lastSavedFile = saved.getAbsoluteFile();
        lastSavedName = saved.getName();
        dirty = true;
    }

    private void revealSaved() {
        if (lastSavedFile == null || !lastSavedFile.isFile()) {
            Notifier.error("rr.notify.reveal.failed", lastSavedName == null ? "" : lastSavedName);
            lastSavedFile = null;
            dirty = true;
            return;
        }
        if (!ClipLibrary.revealFile(lastSavedFile)) Notifier.error("rr.notify.reveal.failed", lastSavedName);
    }

    private void saveEditedClip() {
        if (busy || rawSource == null || loadState != 1) return;
        if (editingName) commitName();
        long[][] ranges = mergedRanges();
        if (ranges.length == 0) {
            Notifier.error("rr.viewer.cannot_delete_last");
            return;
        }
        String custom = nameBuffer == null || nameBuffer.isBlank() ? null : nameBuffer.trim();
        boolean hasAudio = audioTempFile != null && audioTempFile.isFile();
        busy = true;
        dirty = true;
        RecordingManager.get().saveEditAsync(clip, ranges, custom, hasAudio, saved -> {
            busy = false;
            rememberSaved(saved);
            dirty = true;
        });
    }

    private void requestDelete() {
        long now = System.currentTimeMillis();
        if (now <= deleteArmedUntil) {
            deleteArmedUntil = 0L;
            // Release every handle before deleting: on Windows an open RandomAccessFile (our
            // native MOV frame source) or an open Java Sound clip makes File.delete() fail.
            closeClipHandlesForDelete();
            boolean ok = ClipLibrary.delete(clip);
            if (ok) {
                Notifier.success("rr.notify.clip.deleted", clip.name());
                close();
            } else {
                Notifier.error("rr.notify.clip.delete_failed", clip.name());
                reloadAfterDeleteFailure();
            }
        } else {
            deleteArmedUntil = now + 3000L;
            dirty = true;
        }
    }

    private void closeClipHandlesForDelete() {
        playing = false;
        try {
            if (audio != null) audio.close();
        } catch (Throwable ignored) {
        }
        audio = null;
        ClipFrameSource s = rawSource;
        rawSource = null;
        source = null;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
        ClipFrameSource ps = pendingSource;
        pendingSource = null;
        if (ps != null) {
            try {
                ps.close();
            } catch (Throwable ignored) {
            }
        }
        if (audioTempFile != null) {
            //noinspection ResultOfMethodCallIgnored
            audioTempFile.delete();
            audioTempFile = null;
        }
        if (previewAudioTemp != null) {
            //noinspection ResultOfMethodCallIgnored
            previewAudioTemp.delete();
            previewAudioTemp = null;
        }
        File pt = pendingAudioTemp;
        pendingAudioTemp = null;
        pendingAudioWav = null;
        if (pt != null) {
            //noinspection ResultOfMethodCallIgnored
            pt.delete();
        }
        if (decodePool != null) decodePool.shutdownNow();
        if (loader != null) loader.shutdownNow();
        decodePool = null;
        loader = null;
        pendingSet.clear();
        pendingCount.set(0);
        results.clear();
        cache.clear();
    }

    private void reloadAfterDeleteFailure() {
        closed = false;
        source = null;
        rawSource = null;
        segments.clear();
        audio = null;
        pendingSource = null;
        pendingAudioWav = null;
        pendingAudioTemp = null;
        audioTempFile = null;
        previewAudioTemp = null;
        uploadedFrameIndex = -1;
        currentFrameIndex = -1;
        latestPixels = null;
        initStartedAgain();
        dirty = true;
    }

    private void initStartedAgain() {
        started = true;
        closed = false;
        startLoading();
    }

    private void saveFramePng() {
        if (busy) return;
        // Prefer the frame exactly under the playhead (may be decoded already after a seek).
        int[] px = latestPixels;
        int pw = latestPixelW, ph = latestPixelH;
        if (source != null) {
            int[] cached = cache.get(source.frameIndexAt(playheadMs));
            if (cached != null) px = cached;
        }
        if (px == null || pw <= 0 || ph <= 0) {
            Notifier.error("rr.notify.frame.failed", Lang.tr("rr.viewer.err_no_frame"));
            return;
        }
        String n = clip.name();
        int dot = n.lastIndexOf('.');
        String base = dot > 0 ? n.substring(0, dot) : n;
        busy = true;
        dirty = true;
        final int[] frameToSave = px;
        RecordingManager.get().saveFrameAsync(frameToSave, pw, ph, base, playheadMs, saved -> {
            busy = false;
            rememberSaved(saved);
            dirty = true;
        });
    }

    private void exportClip() {
        if (busy) return;
        ModConfig cfg = ConfigManager.get();
        boolean ff = FfmpegFinder.resolve(false) != null;
        String ext = ff ? cfg.format : "mov";
        busy = true;
        dirty = true;
        RecordingManager.get().exportAsync(clip, ext, null, saved -> {
            busy = false;
            rememberSaved(saved);
            dirty = true;
        });
    }

    private void applyMute() {
        if (busy) return;
        busy = true;
        dirty = true;
        RecordingManager.get().stripAudioAsync(clip, null, saved -> {
            busy = false;
            rememberSaved(saved);
            dirty = true;
        });
    }

    private void switchMode(boolean edit) {
        if (editMode == edit) return;
        if (editingName) commitName();
        editMode = edit;
        playing = false;
        if (audio != null) audio.pause();
        if (edit) {
            if (segments.isEmpty() && rawSource != null) segments.add(new long[]{0L, rawDurationMs});
            nameBuffer = defaultOutputName();
        }
        refreshPreview();
        dirty = true;
    }

    // ------------------------------------------------------------------ layout / fonts / helpers

    private void updateLayout() {
        float scaleW = this.width * 0.74f / (float) BASE_W;
        float scaleH = this.height * 0.84f / (float) BASE_H;
        float scale = Math.max(0.25f, Math.min(1.0f, Math.min(scaleW, scaleH)));
        this.panelW = Math.max(260, Math.round(BASE_W * scale));
        this.panelH = Math.max(160, Math.round(BASE_H * scale));
        this.panelX = (this.width - this.panelW) / 2;
        this.panelY = (this.height - this.panelH) / 2;
    }

    private float toBaseX(double mx) {
        return (float) ((mx - panelX) * (double) BASE_W / Math.max(1, panelW));
    }

    private float toBaseY(double my) {
        return (float) ((my - panelY) * (double) BASE_H / Math.max(1, panelH));
    }

    private int toScreenX(float bx) {
        return Math.round(panelX + bx * panelW / (float) BASE_W);
    }

    private int toScreenY(float by) {
        return Math.round(panelY + by * panelH / (float) BASE_H);
    }

    private static synchronized void ensureFonts() {
        if (fontsLoaded) return;
        fontsLoaded = true;
        String[] names = {"sans-regular.ttf", "sans-medium.ttf", "sans-semibold.ttf"};
        for (int i = 0; i < names.length; i++) {
            Font loaded = null;
            try (InputStream in = ClipPlayerScreen.class.getResourceAsStream("/assets/replayrollback/fonts/" + names[i])) {
                if (in != null) loaded = Font.createFont(Font.TRUETYPE_FONT, in);
            } catch (FontFormatException | java.io.IOException ignored) {
            }
            if (loaded == null) loaded = new Font(Font.SANS_SERIF, i == 2 ? Font.BOLD : Font.PLAIN, 12);
            BASE_FONTS[i] = loaded;
        }
    }

    private static Font font(int weight, float size) {
        return BASE_FONTS[Math.max(0, Math.min(2, weight))].deriveFont(size);
    }

    private static String safeText(String s) {
        return UiText.safe(s);
    }

    private static Font uiFont(String text, int weight, float size) {
        String s = safeText(text);
        Font base = font(weight, size);
        if (!s.isEmpty() && base.canDisplayUpTo(s) != -1) {
            return new Font(Font.SANS_SERIF, weight == 0 ? Font.PLAIN : Font.BOLD, 1).deriveFont(size);
        }
        return base;
    }

    private static Graphics2D metricsGraphics() {
        if (metricsGraphics == null) {
            BufferedImage scratch = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
            metricsGraphics = scratch.createGraphics();
            metricsGraphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            metricsGraphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        }
        return metricsGraphics;
    }

    private static Color col(int argb) {
        return new Color(argb, true);
    }

    private static void box(Graphics2D g, float x, float y, float w, float h, float radius, int argb) {
        g.setColor(col(argb));
        if (radius <= 0f) g.fill(new java.awt.geom.Rectangle2D.Float(x, y, w, h));
        else g.fill(new RoundRectangle2D.Float(x, y, w, h, radius * 2f, radius * 2f));
    }

    private static void frame(Graphics2D g, float x, float y, float w, float h, float radius, float stroke, int argb) {
        g.setColor(col(argb));
        g.setStroke(new BasicStroke(stroke));
        g.draw(new RoundRectangle2D.Float(x, y, w, h, radius * 2f, radius * 2f));
    }

    private static void text(Graphics2D g, String s, float x, float baseline, float size, int weight, int argb) {
        if (s == null || s.isEmpty()) return;
        String t = safeText(s);
        g.setFont(uiFont(t, weight, size));
        g.setColor(col(argb));
        g.drawString(t, x, baseline);
    }

    private static float textWidth(Graphics2D g, String s, float size, int weight) {
        if (s == null || s.isEmpty()) return 0f;
        String t = safeText(s);
        g.setFont(uiFont(t, weight, size));
        return g.getFontMetrics().stringWidth(t);
    }

    private static String trim(Graphics2D g, String s, float maxW, float size, int weight) {
        if (s == null) return "";
        String t = safeText(s);
        g.setFont(uiFont(t, weight, size));
        if (g.getFontMetrics().stringWidth(t) <= maxW) return t;
        String ellipsis = "...";
        float ew = textWidth(g, ellipsis, size, weight);
        int end = t.length();
        while (end > 0) {
            end = t.offsetByCodePoints(end, -1);
            String cand = t.substring(0, end).stripTrailing();
            if (textWidth(g, cand, size, weight) + ew <= maxW) return cand + ellipsis;
        }
        return ellipsis;
    }

    private static void textFit(Graphics2D g, String s, float x, float baseline, float maxW, float size, int weight, int argb) {
        if (s == null || s.isEmpty()) return;
        String t = safeText(s);
        float fs = size;
        float min = Math.min(size, 10.5f);
        g.setFont(uiFont(t, weight, fs));
        while (fs > min && g.getFontMetrics().stringWidth(t) > maxW) {
            fs -= 0.5f;
            g.setFont(uiFont(t, weight, fs));
        }
        if (g.getFontMetrics().stringWidth(t) > maxW) t = trim(g, t, maxW, fs, weight);
        g.setColor(col(argb));
        g.drawString(t, x, baseline);
    }

    private static void textFitCentered(Graphics2D g, String s, float cx, float baseline, float maxW, float size, int weight, int argb) {
        if (s == null || s.isEmpty()) return;
        String t = safeText(s);
        float fs = size;
        float min = Math.min(size, 10.0f);
        g.setFont(uiFont(t, weight, fs));
        while (fs > min && g.getFontMetrics().stringWidth(t) > maxW) {
            fs -= 0.5f;
            g.setFont(uiFont(t, weight, fs));
        }
        if (g.getFontMetrics().stringWidth(t) > maxW) t = trim(g, t, maxW, fs, weight);
        float w = g.getFontMetrics().stringWidth(t);
        g.setColor(col(argb));
        g.drawString(t, cx - w / 2f, baseline);
    }

    /** Word-wraps {@code text} into lines no wider than {@code maxW}; returns used line count. */
    private static int paragraph(Graphics2D g, String text, float x, float firstBaseline, float lineH, float maxW, float size, int weight, int argb, int maxLines) {
        if (text == null || text.isEmpty()) return 0;
        String t = safeText(text);
        g.setFont(uiFont(t, weight, size));
        g.setColor(col(argb));
        String[] words = t.split(" ");
        StringBuilder line = new StringBuilder();
        int lines = 0;
        float y = firstBaseline;
        for (String w : words) {
            String candidate = line.length() == 0 ? w : line + " " + w;
            if (g.getFontMetrics().stringWidth(candidate) > maxW && line.length() > 0) {
                g.drawString(line.toString(), x, y);
                lines++;
                y += lineH;
                if (lines >= maxLines) return lines;
                line.setLength(0);
                line.append(w);
            } else {
                line.setLength(0);
                line.append(candidate);
            }
        }
        if (line.length() > 0 && lines < maxLines) {
            g.drawString(trim(g, line.toString(), maxW, size, weight), x, y);
            lines++;
        }
        return lines;
    }

    /** Word-wraps text into at most maxLines lines (ellipsis when it does not fit). */
    private static java.util.List<String> wrapLines(Graphics2D g, String text, float maxW, float size, int weight, int maxLines) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text == null || text.isEmpty() || maxLines <= 0) return out;
        String t = safeText(text);
        g.setFont(uiFont(t, weight, size));
        var fm = g.getFontMetrics();
        String[] words = t.trim().split("\\s+");
        StringBuilder line = new StringBuilder();
        int idx = 0;
        while (idx < words.length) {
            String w = words[idx];
            if (w.isEmpty()) {
                idx++;
                continue;
            }
            if (fm.stringWidth(w) > maxW) w = trim(g, w, maxW, size, weight);
            String cand = line.length() == 0 ? w : line + " " + w;
            if (fm.stringWidth(cand) <= maxW) {
                line.setLength(0);
                line.append(cand);
                idx++;
            } else if (line.length() > 0) {
                out.add(line.toString());
                line.setLength(0);
                if (out.size() >= maxLines) {
                    if (idx < words.length) out.set(out.size() - 1, trim(g, out.get(out.size() - 1) + "...", maxW, size, weight));
                    return out;
                }
            } else {
                out.add(w);
                idx++;
                if (out.size() >= maxLines) {
                    if (idx < words.length) out.set(out.size() - 1, trim(g, w + "...", maxW, size, weight));
                    return out;
                }
            }
        }
        if (line.length() > 0 && out.size() < maxLines) out.add(line.toString());
        return out;
    }

    private static void drawLines(Graphics2D g, java.util.List<String> lines, float x, float firstBaseline, float lineH, float size, int weight, int argb) {
        if (lines == null || lines.isEmpty()) return;
        g.setColor(col(argb));
        float y = firstBaseline;
        for (String raw : lines) {
            String t = safeText(raw);
            g.setFont(uiFont(t, weight, size));
            g.drawString(t, x, y);
            y += lineH;
        }
    }

    private static void drawBtn(Graphics2D g, float x, float y, float w, float h, String label, boolean hovered, boolean primary, boolean danger, boolean disabled, int accent, int accentLight) {
        float r = Math.min(h / 2f, 15f);
        if (disabled) {
            box(g, x, y, w, h, r, 0xFF16161D);
            textFitCentered(g, label, x + w / 2f, y + h / 2f + 4.5f, w - 14f, 13f, 2, 0xFF555869);
            return;
        }
        if (primary) {
            box(g, x, y, w, h, r, hovered ? accentLight : accent);
            textFitCentered(g, label, x + w / 2f, y + h / 2f + 4.5f, w - 14f, 13.5f, 2, Theme.BG);
        } else if (danger) {
            box(g, x, y, w, h, r, hovered ? 0xFF3A2028 : Theme.CARD_ON);
            frame(g, x + 0.5f, y + 0.5f, w - 1f, h - 1f, r, 1.1f, hovered ? Theme.RED : 0xFF4A2A34);
            textFitCentered(g, label, x + w / 2f, y + h / 2f + 4.5f, w - 12f, 13f, 2, hovered ? 0xFFFFB3B3 : 0xFFE9A0A8);
        } else {
            box(g, x, y, w, h, r, hovered ? Theme.BOX_HOVER : Theme.CARD_ON);
            if (hovered) frame(g, x + 0.5f, y + 0.5f, w - 1f, h - 1f, r, 1.1f, accent);
            textFitCentered(g, label, x + w / 2f, y + h / 2f + 4.5f, w - 12f, 13f, 2, hovered ? accentLight : Theme.TEXT);
        }
    }

    // ------------------------------------------------------------------ texture

    private boolean ensureUiTexture(int w, int h) {
        if (uiTexture != null && texW == w && texH == h) return false;
        if (uiTexture != null) {
            try {
                uiTexture.close();
            } catch (Throwable ignored) {
            }
        }
        texW = w;
        texH = h;
        canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        uiImage = new NativeImage(NativeImage.Format.RGBA, w, h, false);
        LoopTexture tex = new LoopTexture("Replay & Rollback viewer UI", uiImage);
        uiTexture = tex;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null) client.getTextureManager().registerTexture(UI_TEX, tex);
        return true;
    }

    // ------------------------------------------------------------------ render

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float deltaTicks) {
    }

    private int hoverId = -1;

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float deltaTicks) {
        this.updateLayout();
        MinecraftClient client = MinecraftClient.getInstance();
        int guiScale = client != null && client.getWindow() != null ? Math.max(1, client.getWindow().getScaleFactor()) : 1;
        double pixelScale = Math.min(1.6, Math.max(0.5, (double) panelW * guiScale / BASE_W));
        int wantW = Math.max(520, (int) Math.round(BASE_W * pixelScale));
        int wantH = Math.max(310, (int) Math.round(BASE_H * pixelScale));
        if (ensureUiTexture(wantW, wantH)) dirty = true;

        if (loadState == 0) {
            if (pendingSource != null) adoptSource();
        } else if (loadState == 1 && source == null && pendingSource != null) {
            adoptSource();
        }
        pollDecoded();
        if (source != null) tickPlayback();

        int hit = hit(mouseX, mouseY);
        if (hit != hoverId) {
            hoverId = hit;
            dirty = true;
        }
        long now = System.currentTimeMillis();
        long interval = (loadState == 0 || busy) ? 150L : (playing ? 900L : 1200L);
        if (dirty || now - lastPaint > interval) {
            paintPanel();
            dirty = false;
            lastPaint = now;
        }
        RenderCompat.drawPanel(context, UI_TEX, panelX, panelY, panelW, panelH, texW, texH);

        // Draw the video frame inside the preview rectangle (above the panel texture).
        if (source != null && frameTexture != null && uploadedFrameIndex >= 0) {
            int[] rect = videoBaseRect(source.width(), source.height());
            int sx = toScreenX(rect[0]);
            int sy = toScreenY(rect[1]);
            int sw = Math.max(1, toScreenX(rect[0] + rect[2]) - sx);
            int sh = Math.max(1, toScreenY(rect[1] + rect[3]) - sy);
            RenderCompat.drawPanel(context, FRAME_TEX, sx, sy, sw, sh, frameW, frameH);
        }
        // Anti-aliased timeline overlay (rounded progress, line and circle knob) drawn from its own
        // small high-resolution texture so playback never repaints the full UI texture.
        drawTimelineOverlay(context, client);
    }

    private void ensureTrackTexture(MinecraftClient client) {
        if (trackTexture != null) return;
        if (client == null || client.getTextureManager() == null) return;
        trackCanvas = new BufferedImage(TRACK_TEX_W, TRACK_TEX_H, BufferedImage.TYPE_INT_ARGB);
        trackImage = new NativeImage(NativeImage.Format.RGBA, TRACK_TEX_W, TRACK_TEX_H, false);
        trackTexture = new LoopTexture("ReplayRollback viewer timeline", trackImage);
        client.getTextureManager().registerTexture(TRACK_TEX, trackTexture);
        trackKey = Long.MIN_VALUE;
    }

    private long trackKeyOf(long dur, long pos, int accent, int accentLight, int accentDark) {
        long h = 1125899906842597L;
        h = 31L * h + pos;
        h = 31L * h + dur;
        h = 31L * h + (editMode ? 1 : 0);
        h = 31L * h + accent;
        h = 31L * h + accentLight;
        h = 31L * h + accentDark;
        if (editMode && rawSource != null) {
            h = 31L * h + segments.size();
            for (long[] seg : segments) {
                h = 31L * h + seg[0];
                h = 31L * h + seg[1];
            }
        }
        return h;
    }

    private void drawTimelineOverlay(DrawContext context, MinecraftClient client) {
        if (source == null || loadState != 1 || client == null) return;
        ensureTrackTexture(client);
        if (trackTexture == null || trackCanvas == null || trackImage == null) return;
        long dur = Math.max(1L, source.durationMs());
        long pos = Math.max(0L, Math.min(dur, playheadMs));
        ModConfig cfg = ConfigManager.get();
        int accent = Theme.accent(cfg.accent);
        int accentLight = Theme.accentLight(cfg.accent);
        int accentDark = Theme.accentDark(cfg.accent);
        long key = trackKeyOf(dur, pos, accent, accentLight, accentDark);
        if (key != trackKey) {
            Graphics2D g = trackCanvas.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                // Opaque panel-coloured backdrop so the overlay hides the static timeline baked into the UI texture.
                g.setColor(col(Theme.BG));
                g.fillRect(0, 0, TRACK_TEX_W, TRACK_TEX_H);
                g.scale(TRACK_DENSITY, TRACK_DENSITY);
                g.translate(-TRACK_OX, -TRACK_OY);
                drawTimeline(g, cfg, accent, accentLight, accentDark, dur, pos);
            } finally {
                g.dispose();
            }
            int[] pixels = ((DataBufferInt) trackCanvas.getRaster().getDataBuffer()).getData();
            TexUpload.uploadArgb(trackImage, pixels, TRACK_TEX_W, TRACK_TEX_H);
            trackTexture.upload();
            trackKey = key;
        }
        int sx = toScreenX(TRACK_OX);
        int sy = toScreenY(TRACK_OY);
        int sw = Math.max(1, toScreenX(TRACK_OX + TRACK_OW) - sx);
        int sh = Math.max(1, toScreenY(TRACK_OY + TRACK_OH) - sy);
        RenderCompat.drawPanel(context, TRACK_TEX, sx, sy, sw, sh, TRACK_TEX_W, TRACK_TEX_H);
    }

    private static int[] videoBaseRect(int vw, int vh) {
        float maxW = PREVIEW_W - 28f, maxH = PREVIEW_H - 28f;
        float ar = vh > 0 ? (float) vw / (float) vh : 16f / 9f;
        float w = maxW, h = w / ar;
        if (h > maxH) {
            h = maxH;
            w = h * ar;
        }
        return new int[]{Math.round(PREVIEW_X + (PREVIEW_W - w) / 2f), Math.round(PREVIEW_Y + (PREVIEW_H - h) / 2f), Math.round(w), Math.round(h)};
    }

    private void paintPanel() {
        Graphics2D g = canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.scale((double) texW / BASE_W, (double) texH / BASE_H);
        java.awt.Composite old = g.getComposite();
        g.setComposite(java.awt.AlphaComposite.Clear);
        g.fillRect(0, 0, BASE_W, BASE_H);
        g.setComposite(old);
        paintUi(g);
        g.dispose();

        int[] pixels = ((DataBufferInt) canvas.getRaster().getDataBuffer()).getData();
        TexUpload.uploadArgb(uiImage, pixels, texW, texH);
        uiTexture.upload();
    }

    private void paintUi(Graphics2D g) {
        hits.clear();
        hitAdd(HIT_CLOSE, 976f, 20f, 40f, 40f);
        ModConfig cfg = ConfigManager.get();
        int accent = Theme.accent(cfg.accent);
        int accentLight = Theme.accentLight(cfg.accent);
        int accentDark = Theme.accentDark(cfg.accent);

        box(g, 0, 0, BASE_W, BASE_H, PANEL_RADIUS, Theme.BG);
        frame(g, 0.6f, 0.6f, BASE_W - 1.2f, BASE_H - 1.2f, PANEL_RADIUS - 0.6f, 1.2f, 0xFF1F1F29);

        // Header.
        text(g, Lang.tr(editMode ? "rr.viewer.mode_edit" : "rr.viewer.mode_view"), 26f, 40f, 22f, 2, accentLight);
        text(g, "Replay & Rollback", 26f + textWidth(g, Lang.tr(editMode ? "rr.viewer.mode_edit" : "rr.viewer.mode_view"), 22f, 2) + 12f, 40f, 13f, 1, Theme.DIM);
        textFit(g, clip.name(), 26f, 62f, 880f, 13.5f, 1, Theme.MUTED);

        // Close X.
        boolean ch = hoverId == HIT_CLOSE;
        if (ch) box(g, 978f, 22f, 34f, 34f, 12f, Theme.CARD_HOVER);
        g.setColor(col(ch ? accentLight : Theme.MUTED));
        g.setStroke(new BasicStroke(2.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Float(989f, 33f, 1001f, 45f));
        g.draw(new Line2D.Float(1001f, 33f, 989f, 45f));

        // Preview container.
        box(g, PREVIEW_X, PREVIEW_Y, PREVIEW_W, PREVIEW_H, 18f, 0xFF0A0A0F);
        frame(g, PREVIEW_X + 0.5f, PREVIEW_Y + 0.5f, PREVIEW_W - 1f, PREVIEW_H - 1f, 18f, 1.2f, 0xFF22222D);
        if (loadState == 0 || (source == null && loadState != 2)) {
            String status = nativeLoading ? Lang.tr("rr.viewer.loading_native") : Lang.tr("rr.viewer.extracting", loadProgress);
            textFitCentered(g, status, PREVIEW_X + PREVIEW_W / 2f, PREVIEW_Y + PREVIEW_H / 2f - 4f, 580f, 16f, 2, accentLight);
            // Animated loading dots bar.
            float t = (System.currentTimeMillis() % 1200L) / 1200f;
            box(g, PREVIEW_X + 220f, PREVIEW_Y + PREVIEW_H / 2f + 22f, 228f, 4f, 2f, Theme.SLIDER_BG);
            float fill = 40f + (float) (0.55 * Math.abs(Math.sin(t * Math.PI * 2.0)) * 188f);
            box(g, PREVIEW_X + 220f, PREVIEW_Y + PREVIEW_H / 2f + 22f, fill, 4f, 2f, accent);
        } else if (loadState == 2) {
            int lines = paragraph(g, loadError, PREVIEW_X + 46f, PREVIEW_Y + PREVIEW_H / 2f - 16f, 20f, PREVIEW_W - 92f, 15f, 2, 0xFFFF9AA8, 4);
            if (lines > 0) textFitCentered(g, clip.name(), PREVIEW_X + PREVIEW_W / 2f, PREVIEW_Y + PREVIEW_H / 2f + 84f, 500f, 12.5f, 1, Theme.DIM);
        } else if (frameTexture == null) {
            textFitCentered(g, source != null && loadError != null && !loadError.isEmpty() ? loadError : Lang.tr("rr.viewer.err_no_frame"),
                    PREVIEW_X + PREVIEW_W / 2f, PREVIEW_Y + PREVIEW_H / 2f, 560f, 15f, 2, Theme.MUTED);
        }

        // Timeline block.
        long dur = source != null ? Math.max(1L, source.durationMs()) : 1L;
        long pos = Math.max(0L, Math.min(dur, playheadMs));
        text(g, Lang.tr("rr.viewer.timeline"), 26f, 482f, 13.5f, 2, Theme.MUTED);
        String time = Lang.duration(pos) + " / " + Lang.duration(dur);
        float tw = textWidth(g, time, 15f, 2);
        text(g, time, TRACK_X2 - tw, 482f, 15f, 2, Theme.TEXT);
        if (source != null) {
            String fpsInfo = String.format(Locale.ROOT, "%.0f fps", source.fps()) + "  |  " + Lang.tr("rr.viewer.frames", source.frameIndexAt(pos) + 1, source.frameCount());
            textFit(g, fpsInfo, 150f, 482f, TRACK_X2 - 150f - tw - 20f, 12.5f, 1, Theme.DIM);
        }

        drawTimeline(g, cfg, accent, accentLight, accentDark, dur, pos);

        // Controls row.
        drawIconButton(g, 34f, CONTROLS_Y, 54f, CONTROL_H, hoverId == HIT_PLAY, accent, accentLight, playing ? 1 : 0);
        hitAdd(HIT_PLAY, 34f, CONTROLS_Y, 54f, CONTROL_H);
        drawIconButton(g, 94f, CONTROLS_Y, 34f, CONTROL_H, hoverId == HIT_PREV, accent, accentLight, 2);
        hitAdd(HIT_PREV, 94f, CONTROLS_Y, 34f, CONTROL_H);
        drawIconButton(g, 134f, CONTROLS_Y, 34f, CONTROL_H, hoverId == HIT_NEXT, accent, accentLight, 3);
        hitAdd(HIT_NEXT, 134f, CONTROLS_Y, 34f, CONTROL_H);
        drawIconButton(g, 174f, CONTROLS_Y, 34f, CONTROL_H, hoverId == HIT_BACK, accent, accentLight, 4);
        hitAdd(HIT_BACK, 174f, CONTROLS_Y, 34f, CONTROL_H);
        drawIconButton(g, 214f, CONTROLS_Y, 34f, CONTROL_H, hoverId == HIT_FORWARD, accent, accentLight, 5);
        hitAdd(HIT_FORWARD, 214f, CONTROLS_Y, 34f, CONTROL_H);
        drawIconButton(g, 254f, CONTROLS_Y, 52f, CONTROL_H, hoverId == HIT_SPEED, accent, accentLight, 6);
        hitAdd(HIT_SPEED, 254f, CONTROLS_Y, 52f, CONTROL_H);
        drawIconButton(g, 312f, CONTROLS_Y, 34f, CONTROL_H, hoverId == HIT_LOOP, accent, accentLight, loop ? 7 : 8);
        hitAdd(HIT_LOOP, 312f, CONTROLS_Y, 34f, CONTROL_H);
        drawIconButton(g, 352f, CONTROLS_Y, 34f, CONTROL_H, hoverId == HIT_VOLUME, accent, accentLight, (muted || audio == null) ? 10 : 9);
        hitAdd(HIT_VOLUME, 352f, CONTROLS_Y, 34f, CONTROL_H);
        hitAdd(HIT_VOLUME_SLIDER, VOL_X - 8f, 533f, VOL_W + 16f, 20f);

        // Volume slider.
        boolean audioOk = audio != null;
        String volLabel = audioOk ? Lang.tr("rr.viewer.volume") : Lang.tr("rr.viewer.no_audio");
        textFit(g, volLabel, 404f, 548f, VOL_X - 412f, 12.5f, 2, audioOk ? Theme.MUTED : Theme.DIM);
        float vx = VOL_X, vw = VOL_W;
        box(g, vx, 543f, vw, 4.5f, 2.25f, Theme.SLIDER_BG);
        float vt = audioOk && !muted ? volume : 0f;
        box(g, vx, 543f, Math.max(4.5f, vw * vt), 4.5f, 2.25f, audioOk ? accent : Theme.TRACK_OFF);
        float knobX = vx + vw * vt;
        // Plain round thumb.
        g.setColor(col(audioOk ? Theme.withAlpha(0xFF000000, 110) : Theme.withAlpha(0xFF000000, 50)));
        g.fill(new Ellipse2D.Float(knobX - 7.5f, 537.5f, 15f, 15f));
        g.setColor(col(audioOk ? 0xFFD2D3E2 : Theme.DIM));
        g.fill(new Ellipse2D.Float(knobX - 6.5f, 538.5f, 13f, 13f));

        // Hover/control hint line + key hint.
        String hoverText = hoverLabel(hoverId);
        if (hoverText != null) textFit(g, hoverText, 26f, 588f, 620f, 12.5f, 1, accentLight);
        else textFit(g, Lang.tr(cfg.keyViewerPlay == 32 && cfg.keyViewerNextFrame == 262 ? "rr.viewer.controls_hint" : "rr.hint.viewer_custom"), 26f, 588f, 624f, 12.5f, 1, Theme.DIM);

        // Right sidebar card.
        paintSidebar(g, cfg, accent, accentLight, accentDark, dur, pos);
    }

    private String hoverLabel(int id) {
        if (id >= HIT_SEG_DEL_BASE && id < HIT_SEG_DEL_BASE + 64) return Lang.tr("rr.viewer.hover_delete_part");
        return switch (id) {
            case HIT_PLAY -> Lang.keyName(ConfigManager.get().keyViewerPlay) + ": " + Lang.tr(playing ? "rr.viewer.btn_pause" : "rr.viewer.btn_play");
            case HIT_PREV -> Lang.keyName(ConfigManager.get().keyViewerPrevFrame) + ": " + Lang.tr("rr.viewer.btn_prev");
            case HIT_NEXT -> Lang.keyName(ConfigManager.get().keyViewerNextFrame) + ": " + Lang.tr("rr.viewer.btn_next");
            case HIT_BACK -> Lang.keyName(ConfigManager.get().keyViewerSeekBack) + ": " + Lang.tr("rr.viewer.btn_back");
            case HIT_FORWARD -> Lang.keyName(ConfigManager.get().keyViewerSeekForward) + ": " + Lang.tr("rr.viewer.btn_forward");
            case HIT_SPEED -> Lang.keyName(ConfigManager.get().keyViewerSpeed) + ": " + Lang.tr("rr.viewer.btn_speed");
            case HIT_LOOP -> Lang.tr(loop ? "rr.viewer.loop_on" : "rr.viewer.loop_off");
            case HIT_VOLUME, HIT_VOLUME_SLIDER -> Lang.tr("rr.viewer.btn_volume");
            case HIT_FRAME -> Lang.tr("rr.viewer.hover_frame");
            case HIT_EXPORT -> Lang.tr("rr.viewer.hover_export");
            case HIT_SPLIT -> Lang.tr("rr.viewer.hover_split");
            case HIT_RESET_EDIT -> Lang.tr("rr.viewer.hover_reset_edit");
            case HIT_SAVE_EDIT -> Lang.tr("rr.viewer.hover_save_edit");
            case HIT_REVEAL -> Lang.tr("rr.viewer.hover_reveal");
            case HIT_ENTER_EDIT -> Lang.tr("rr.viewer.hover_enter_edit");
            case HIT_TRIM_LEFT -> Lang.tr("rr.viewer.hover_trim_left");
            case HIT_TRIM_RIGHT -> Lang.tr("rr.viewer.hover_trim_right");
            case HIT_MUTE -> Lang.tr("rr.viewer.hover_mute");
            case HIT_TIMELINE, HIT_NAME, HIT_SEG_UP, HIT_SEG_DOWN -> null;
            default -> null;
        };
    }

    private void drawTimeline(Graphics2D g, ModConfig cfg, int accent, int accentLight, int accentDark, long dur, long pos) {
        float x1 = TRACK_X1, x2 = TRACK_X2, y = TRACK_Y, h = TRACK_H, r = h / 2f;
        box(g, x1, y, x2 - x1, h, r, Theme.SLIDER_BG);
        if (editMode && source != null && rawSource != null && loadState == 1) {
            // Compact sequence timeline: each remaining part is a block; deleting a part closes the gap.
            long total = 0L;
            for (long[] seg : segments) total += Math.max(1L, seg[1] - seg[0]);
            if (total > 0) {
                float acc = 0f;
                for (int i = 0; i < segments.size(); i++) {
                    long len = Math.max(1L, segments.get(i)[1] - segments.get(i)[0]);
                    float bw = Math.max(1.5f, (x2 - x1) * (len / (float) total));
                    float sx = x1 + acc;
                    float w = Math.max(1.5f, Math.min(bw - (i < segments.size() - 1 ? 1.5f : 0f), x2 - sx));
                    if (w > 0.5f) box(g, sx, y, w, h, Math.min(r, w / 2f), accentDark);
                    acc += bw;
                }
            }
        } else if (source != null && dur > 0) {
            float px = x1 + (x2 - x1) * Math.max(0f, Math.min(1f, pos / (float) dur));
            if (px > x1 + 0.5f) box(g, x1, y, Math.max(h, px - x1), h, r, Theme.withAlpha(accent, 180));
        }
        if (source != null && loadState == 1) {
            // Smooth anti-aliased playhead line + plain circle thumb (Java2D, drawn at 2x density).
            float px = x1 + (x2 - x1) * Math.max(0f, Math.min(1f, dur > 0 ? pos / (float) dur : 0f));
            float cy = y + h / 2f;
            g.setPaint(new java.awt.Color(accentLight, true));
            g.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new Line2D.Float(px, y - 2.5f, px, y + h + 2.5f));
            // Soft neutral drop shadow + solid round thumb.
            g.setPaint(new java.awt.Color(0, 0, 0, 70));
            g.fill(new Ellipse2D.Float(px - 8.6f, cy - 8.3f, 17.2f, 17.2f));
            g.setPaint(new java.awt.Color(0, 0, 0, 50));
            g.fill(new Ellipse2D.Float(px - 9.4f, cy - 8.0f, 18.8f, 18.0f));
            g.setPaint(new java.awt.Color(accentLight, true));
            g.fill(new Ellipse2D.Float(px - 6.8f, cy - 6.8f, 13.6f, 13.6f));
        }
    }

    private static float timeToTrack(double ms, long dur) {
        double t = dur <= 0 ? 0.0 : Math.max(0.0, Math.min(1.0, ms / dur));
        return (float) (TRACK_X1 + t * (TRACK_X2 - TRACK_X1));
    }

    private long trackToTime(float baseX, long dur) {
        float t = (baseX - TRACK_X1) / (TRACK_X2 - TRACK_X1);
        t = Math.max(0f, Math.min(1f, t));
        return Math.round(t * dur);
    }

    private void drawIconButton(Graphics2D g, float x, float y, float w, float h, boolean hovered, int accent, int accentLight, int icon) {
        boolean active = icon == 7 || icon == 6 || icon == 1;
        box(g, x, y, w, h, Math.min(h / 2f, 12f), hovered ? Theme.BOX_HOVER : (active ? 0xFF1D2A31 : Theme.CARD_ON));
        frame(g, x + 0.5f, y + 0.5f, w - 1f, h - 1f, Math.min(h / 2f, 12f), 1.1f, hovered ? accent : Theme.CARDLINE);
        float cx = x + w / 2f, cy = y + h / 2f;
        int color = hovered ? accentLight : Theme.TEXT;
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(col(color));
        g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (icon) {
            case 0 -> { // play triangle
                g2.setColor(col(hovered ? accentLight : accentLight));
                Path2D p = new Path2D.Float();
                p.moveTo(cx - 6f, cy - 8f); p.lineTo(cx + 9f, cy); p.lineTo(cx - 6f, cy + 8f); p.closePath();
                g2.fill(p);
            }
            case 1 -> { // pause bars
                g2.setColor(col(Theme.RED));
                g2.fill(new RoundRectangle2D.Float(cx - 8f, cy - 8f, 5.5f, 16f, 2f, 2f));
                g2.fill(new RoundRectangle2D.Float(cx + 2.5f, cy - 8f, 5.5f, 16f, 2f, 2f));
            }
            case 2 -> { // step back
                g2.fill(new java.awt.geom.Rectangle2D.Float(cx - 7f, cy - 7f, 2.5f, 14f));
                Path2D p = new Path2D.Float(); p.moveTo(cx + 6f, cy - 7f); p.lineTo(cx - 3f, cy); p.lineTo(cx + 6f, cy + 7f); p.closePath(); g2.fill(p);
            }
            case 3 -> { // step forward
                g2.fill(new java.awt.geom.Rectangle2D.Float(cx + 4.5f, cy - 7f, 2.5f, 14f));
                Path2D p = new Path2D.Float(); p.moveTo(cx - 6f, cy - 7f); p.lineTo(cx + 3f, cy); p.lineTo(cx - 6f, cy + 7f); p.closePath(); g2.fill(p);
            }
            case 4 -> { // seek back double triangle
                Path2D p = new Path2D.Float(); p.moveTo(cx + 6f, cy - 6f); p.lineTo(cx - 1f, cy); p.lineTo(cx + 6f, cy + 6f); p.closePath(); g2.fill(p);
                Path2D q = new Path2D.Float(); q.moveTo(cx - 1f, cy - 6f); q.lineTo(cx - 8f, cy); q.lineTo(cx - 1f, cy + 6f); q.closePath(); g2.fill(q);
            }
            case 5 -> { // seek forward double triangle
                Path2D p = new Path2D.Float(); p.moveTo(cx - 6f, cy - 6f); p.lineTo(cx + 1f, cy); p.lineTo(cx - 6f, cy + 6f); p.closePath(); g2.fill(p);
                Path2D q = new Path2D.Float(); q.moveTo(cx + 1f, cy - 6f); q.lineTo(cx + 8f, cy); q.lineTo(cx + 1f, cy + 6f); q.closePath(); g2.fill(q);
            }
            case 6 -> { // speed text
                g2.dispose();
                textFitCentered(g, formatSpeed(), cx, cy + 4.5f, w - 8f, 13f, 2, hovered ? accentLight : Theme.TEXT);
                return;
            }
            case 7 -> { // loop on
                g2.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(new java.awt.geom.Arc2D.Float(cx - 8f, cy - 7f, 16f, 14f, 40, 280, java.awt.geom.Arc2D.OPEN));
                Path2D p = new Path2D.Float(); p.moveTo(cx + 2f, cy - 9f); p.lineTo(cx + 8.5f, cy - 5.5f); p.lineTo(cx + 2f, cy - 1.5f); p.closePath(); g2.fill(p);
            }
            case 8 -> { // loop off
                g2.setColor(col(Theme.DIM));
                g2.draw(new java.awt.geom.Arc2D.Float(cx - 8f, cy - 7f, 16f, 14f, 40, 280, java.awt.geom.Arc2D.OPEN));
                g2.draw(new Line2D.Float(cx - 7f, cy + 7f, cx + 7f, cy - 7f));
            }
            case 9 -> { // volume on
                Path2D sp = new Path2D.Float(); sp.moveTo(cx - 9f, cy - 3f); sp.lineTo(cx - 4f, cy - 3f); sp.lineTo(cx + 2f, cy - 8f); sp.lineTo(cx + 2f, cy + 8f); sp.lineTo(cx - 4f, cy + 3f); sp.lineTo(cx - 9f, cy + 3f); sp.closePath(); g2.fill(sp);
                g2.draw(new java.awt.geom.Arc2D.Float(cx + 2f, cy - 5f, 8f, 10f, -60, 120, java.awt.geom.Arc2D.OPEN));
            }
            case 10 -> { // muted
                Path2D sp = new Path2D.Float(); sp.moveTo(cx - 9f, cy - 3f); sp.lineTo(cx - 4f, cy - 3f); sp.lineTo(cx + 2f, cy - 8f); sp.lineTo(cx + 2f, cy + 8f); sp.lineTo(cx - 4f, cy + 3f); sp.lineTo(cx - 9f, cy + 3f); sp.closePath(); g2.fill(sp);
                g2.setColor(col(Theme.RED));
                g2.draw(new Line2D.Float(cx + 5f, cy - 4f, cx + 11f, cy + 4f));
                g2.draw(new Line2D.Float(cx + 11f, cy - 4f, cx + 5f, cy + 4f));
            }
            default -> {
            }
        }
        g2.dispose();
    }

    private String formatSpeed() {
        float s = SPEEDS[speedIndex];
        if (s == Math.rint(s)) return (int) s + "x";
        return String.format(Locale.ROOT, "%.2fx", s).replace("0x", "x");
    }

    private void hitAdd(int id, float x, float y, float w, float h) {
        hits.add(new HitRect(id, x, y, w, h));
    }

    private void paintSidebar(Graphics2D g, ModConfig cfg, int accent, int accentLight, int accentDark, long dur, long pos) {
        float x = SIDE_X, y = SIDE_Y, w = SIDE_W, h = SIDE_H;
        box(g, x, y, w, h, 20f, Theme.CARD_OFF);
        frame(g, x + 0.5f, y + 0.5f, w - 1f, h - 1f, 20f, 1.2f, 0xFF242431);

        // Mode switch: the only place that switches between watching and editing.
        float segY = y + 14f, segH = 30f, segGap = 6f;
        float segW = (w - 28f - segGap) / 2f;
        float vx = x + 14f, ex = vx + segW + segGap;
        boolean viewSel = !editMode, editSel = editMode;
        boolean hv = hoverId == HIT_MODE_VIEW, he = hoverId == HIT_MODE_EDIT;
        if (viewSel) {
            box(g, vx, segY, segW, segH, 13f, accent);
        } else {
            box(g, vx, segY, segW, segH, 13f, hv ? Theme.BOX_HOVER : Theme.CARD_ON);
            frame(g, vx + 0.5f, segY + 0.5f, segW - 1f, segH - 1f, 12.5f, 1.1f, Theme.CARDLINE);
        }
        textFitCentered(g, Lang.tr("rr.viewer.mode_view"), vx + segW / 2f, segY + 19.5f, segW - 12f, 13f, 2, viewSel ? Theme.BG : (hv ? accentLight : Theme.MUTED));
        hitAdd(HIT_MODE_VIEW, vx, segY, segW, segH);
        if (editSel) {
            box(g, ex, segY, segW, segH, 13f, accent);
        } else {
            box(g, ex, segY, segW, segH, 13f, he ? Theme.BOX_HOVER : Theme.CARD_ON);
            frame(g, ex + 0.5f, segY + 0.5f, segW - 1f, segH - 1f, 12.5f, 1.1f, Theme.CARDLINE);
        }
        textFitCentered(g, Lang.tr("rr.viewer.mode_edit"), ex + segW / 2f, segY + 19.5f, segW - 12f, 13f, 2, editSel ? Theme.BG : (he ? accentLight : Theme.MUTED));
        hitAdd(HIT_MODE_EDIT, ex, segY, segW, segH);

        float left = x + 14f, maxW = w - 28f;
        float cy = y + 76f;
        boolean hasSource = source != null && loadState == 1;
        boolean ffmpegOk = FfmpegFinder.resolve(false) != null;
        String exportFmt = (ffmpegOk ? cfg.format : "mov").toUpperCase(Locale.ROOT);

        if (!editMode) {
            // ---- View mode: file info, playback extras, hints ----
            textFit(g, clip.name(), left, cy, maxW, 12.5f, 2, Theme.TEXT);
            cy += 16f;
            textFit(g, Lang.tr("rr.viewer.info_size", Lang.size(clip.size())) + "  |  " + Lang.tr("rr.viewer.info_date", Lang.dateTime(clip.modified())), left, cy, maxW, 11.3f, 1, Theme.MUTED);
            cy += 16f;
            if (source != null) {
                textFit(g, Lang.tr("rr.viewer.source_size", source.width(), source.height(), source.frameCount(), Lang.duration(source.durationMs())), left, cy, maxW, 11.3f, 1, Theme.MUTED);
                cy += 15f;
                textFit(g, Lang.tr(source.kind().equals("mov") ? "rr.viewer.source_native" : "rr.viewer.source_ffmpeg", String.format(Locale.ROOT, "%.0f", source.fps())), left, cy, maxW, 11.3f, 1, accentLight);
                cy += 15f;
            } else if (loadState == 0) {
                List<String> wait = wrapLines(g, nativeLoading ? Lang.tr("rr.viewer.loading_native") : Lang.tr("rr.viewer.extracting", loadProgress), maxW, 11.5f, 1, 2);
                drawLines(g, wait, left, cy, 14.5f, 11.5f, 1, accentLight);
                cy += wait.size() * 14.5f + 0.5f;
            } else {
                List<String> err = wrapLines(g, Lang.tr("rr.viewer.err_no_ffmpeg"), maxW, 11.2f, 1, 2);
                drawLines(g, err, left, cy, 14.5f, 11.2f, 1, Theme.AMBER);
                cy += err.size() * 14.5f + 1f;
            }
            String audioText;
            int audioColor;
            if (audio != null) {
                audioText = Lang.tr("rr.viewer.audio_wav") + "  |  " + Lang.tr("rr.viewer.volume") + " " + Math.round((muted ? 0 : volume) * 100) + "%";
                audioColor = Theme.GREEN;
            } else if (loadState == 0) {
                audioText = Lang.tr("rr.viewer.audio_loading");
                audioColor = Theme.DIM;
            } else if (clip.hasAudio()) {
                audioText = Lang.tr("rr.viewer.audio_unavailable");
                audioColor = Theme.AMBER;
            } else {
                audioText = Lang.tr("rr.viewer.no_audio");
                audioColor = Theme.DIM;
            }
            textFit(g, audioText, left, cy, maxW, 11.3f, 1, audioColor);
            cy += 12f;
            box(g, left, cy, maxW, 1f, 0f, Theme.LINE);
            cy += 14f;

            boolean hExt = hoverId == HIT_EXTERNAL;
            drawBtn(g, left, cy, maxW, 34f, Lang.tr("rr.viewer.btn_external"), hExt, true, false, false, accent, accentLight);
            hitAdd(HIT_EXTERNAL, left, cy, maxW, 34f);
            cy += 40f;
            boolean hCut = hoverId == HIT_ENTER_EDIT;
            drawBtn(g, left, cy, maxW, 30f, Lang.tr("rr.viewer.btn_split_enter"), hCut, false, false, !hasSource, accent, accentLight);
            hitAdd(HIT_ENTER_EDIT, left, cy, maxW, 30f);
            cy += 36f;
            boolean hFrame = hoverId == HIT_FRAME;
            drawBtn(g, left, cy, maxW, 30f, busy ? Lang.tr("rr.viewer.busy") : Lang.tr("rr.viewer.btn_frame"), hFrame, false, false, !hasSource || busy, accent, accentLight);
            hitAdd(HIT_FRAME, left, cy, maxW, 30f);
            cy += 36f;
            boolean hExp = hoverId == HIT_EXPORT;
            drawBtn(g, left, cy, maxW, 30f, Lang.tr("rr.viewer.btn_export_fmt", exportFmt), hExp && !busy, false, false, busy || !hasSource, accent, accentLight);
            hitAdd(HIT_EXPORT, left, cy, maxW, 30f);
            cy += 36f;
            boolean armed = System.currentTimeMillis() <= deleteArmedUntil;
            boolean hDel = hoverId == HIT_DELETE;
            drawBtn(g, left, cy, maxW, 30f, Lang.tr(armed ? "rr.viewer.btn_delete_confirm" : "rr.viewer.btn_delete"), armed || hDel, false, true, false, accent, accentLight);
            hitAdd(HIT_DELETE, left, cy, maxW, 30f);
            cy += 46f;
            text(g, Lang.tr("rr.viewer.section_hints"), left, cy, 12f, 2, Theme.MUTED);
            cy += 19f;
            List<String> tip = wrapLines(g, Lang.tr("rr.viewer.view_tip"), maxW, 11.8f, 1, 3);
            drawLines(g, tip, left, cy, 16.5f, 11.8f, 1, Theme.DIM);
        } else {
            // ---- Edit mode: segment sequence editor (split, delete parts, gaps close themselves) ----
            textFit(g, Lang.tr("rr.viewer.info_size", Lang.size(clip.size())) + "  |  " + Lang.tr("rr.viewer.info_date", Lang.dateTime(clip.modified())), left, cy, maxW, 11.3f, 1, Theme.MUTED);
            cy += 15f;
            if (source != null) {
                textFit(g, Lang.tr("rr.viewer.source_size", source.width(), source.height(), source.frameCount(), Lang.duration(source.durationMs())), left, cy, maxW, 11.3f, 1, Theme.MUTED);
            } else {
                textFit(g, Lang.tr("rr.viewer.audio_loading"), left, cy, maxW, 11.3f, 1, Theme.DIM);
            }
            cy += 15f;
            String audioLine = audio != null
                    ? Lang.tr("rr.viewer.audio_wav") + "  |  " + Lang.tr("rr.viewer.volume") + " " + Math.round((muted ? 0 : volume) * 100) + "%"
                    : (clip.hasAudio() ? Lang.tr("rr.viewer.audio_unavailable") : Lang.tr("rr.viewer.no_audio"));
            textFit(g, audioLine, left, cy, maxW, 11.3f, 1, audio != null ? Theme.GREEN : Theme.DIM);
            cy += 11f;
            box(g, left, cy, maxW, 1f, 0f, Theme.LINE);
            cy += 9f;

            text(g, Lang.tr("rr.viewer.section_edit"), left, cy + 9f, 12.5f, 2, accentLight);
            String cnt = Lang.tr("rr.viewer.parts_count", segments.size());
            boolean needArrows = segments.size() > SEG_VISIBLE;
            float rightEdge = left + maxW;
            float arrowW = 16f;
            if (needArrows) {
                float secW = textWidth(g, Lang.tr("rr.viewer.section_edit"), 12.5f, 2);
                textFit(g, cnt, left + secW + 10f, cy + 9f, maxW - secW - 10f - (arrowW * 2f + 6f), 10.8f, 1, Theme.MUTED);
                float ay = cy - 2f;
                boolean canUp = segScroll > 0;
                boolean canDown = segScroll < segments.size() - SEG_VISIBLE;
                boolean hu = hoverId == HIT_SEG_UP && canUp;
                boolean hd = hoverId == HIT_SEG_DOWN && canDown;
                float ux = rightEdge - arrowW * 2f - 2f, dx = rightEdge - arrowW;
                box(g, ux, ay, arrowW, 16f, 5f, hu ? Theme.BOX_HOVER : Theme.FIELD_BG);
                box(g, dx, ay, arrowW, 16f, 5f, hd ? Theme.BOX_HOVER : Theme.FIELD_BG);
                textFitCentered(g, "▲", ux + arrowW / 2f, ay + 11.6f, arrowW, 8.5f, 2, canUp ? (hu ? accentLight : Theme.TEXT) : Theme.withAlpha(Theme.MUTED, 110));
                textFitCentered(g, "▼", dx + arrowW / 2f, ay + 11.6f, arrowW, 8.5f, 2, canDown ? (hd ? accentLight : Theme.TEXT) : Theme.withAlpha(Theme.MUTED, 110));
                hitAdd(HIT_SEG_UP, ux, ay, arrowW, 16f);
                hitAdd(HIT_SEG_DOWN, dx, ay, arrowW, 16f);
            } else {
                float cw = Math.min(textWidth(g, cnt, 10.8f, 1), maxW - 110f);
                textFit(g, cnt, rightEdge - cw, cy + 9f, cw + 2f, 10.8f, 1, Theme.MUTED);
            }
            cy += 18f;

            int maxScroll = Math.max(0, segments.size() - SEG_VISIBLE);
            segScroll = Math.max(0, Math.min(maxScroll, segScroll));
            for (int row = 0; row < SEG_VISIBLE; row++) {
                int idx = segScroll + row;
                float ry = cy + row * 26f;
                if (idx >= segments.size()) break;
                long[] sg = segments.get(idx);
                boolean canDel = segments.size() > 1 && !busy;
                int delId = HIT_SEG_DEL_BASE + idx;
                boolean hDel = hoverId == delId && canDel;
                box(g, left, ry, maxW, 24f, 8f, hDel ? Theme.CARD_HOVER : Theme.FIELD_BG);
                box(g, left + 4f, ry + 4f, 16f, 16f, 5f, Theme.mix(Theme.CARD_ON, accent, 0.25f));
                textFitCentered(g, Integer.toString(idx + 1), left + 12f, ry + 15.4f, 14f, 10.3f, 2, accentLight);
                String range = Lang.duration(sg[0]) + " – " + Lang.duration(sg[1]);
                textFit(g, range, left + 26f, ry + 15.4f, maxW - 26f - 56f, 11.3f, 2, Theme.TEXT);
                String len = Lang.duration(sg[1] - sg[0]);
                float lw2 = Math.min(textWidth(g, len, 10.8f, 1), 42f);
                textFit(g, len, left + maxW - 28f - lw2 - 4f, ry + 15.4f, lw2 + 2f, 10.8f, 1, Theme.MUTED);
                float bx = left + maxW - 24f, by = ry + 2f;
                if (hDel) box(g, bx - 1f, by - 1f, 22f, 22f, 7f, 0xFF3A2028);
                g.setColor(col(hDel ? 0xFFFFB3B3 : (canDel ? Theme.MUTED : Theme.withAlpha(Theme.MUTED, 70))));
                g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                float ccx = bx + 10f, ccy = by + 10f, d = 4.2f;
                g.draw(new Line2D.Float(ccx - d, ccy - d, ccx + d, ccy + d));
                g.draw(new Line2D.Float(ccx + d, ccy - d, ccx - d, ccy + d));
                hitAdd(delId, bx - 2f, by - 2f, 24f, 24f);
            }
            cy += SEG_VISIBLE * 26f + 2f;

            boolean disabled = busy || !hasSource;
            float resetW = 82f, splitW = maxW - resetW - 6f;
            boolean hSplit = hoverId == HIT_SPLIT && !disabled;
            drawBtn(g, left, cy, splitW, 30f, Lang.tr("rr.viewer.btn_split_here"), hSplit, true, false, disabled, accent, accentLight);
            hitAdd(HIT_SPLIT, left, cy, splitW, 30f);
            boolean hReset = hoverId == HIT_RESET_EDIT && !disabled && !isFullOriginal();
            drawBtn(g, left + splitW + 6f, cy, resetW, 30f, Lang.tr("rr.viewer.btn_reset_edit"), hReset, false, false, disabled || isFullOriginal(), accent, accentLight);
            hitAdd(HIT_RESET_EDIT, left + splitW + 6f, cy, resetW, 30f);
            cy += 36f;
            // Quick trims: remove everything left or right of the playhead.
            float trimW = (maxW - 6f) / 2f;
            boolean hTL = hoverId == HIT_TRIM_LEFT && !disabled;
            drawBtn(g, left, cy, trimW, 26f, Lang.tr("rr.viewer.btn_trim_left"), hTL, false, false, disabled, accent, accentLight);
            hitAdd(HIT_TRIM_LEFT, left, cy, trimW, 26f);
            boolean hTR = hoverId == HIT_TRIM_RIGHT && !disabled;
            drawBtn(g, left + trimW + 6f, cy, trimW, 26f, Lang.tr("rr.viewer.btn_trim_right"), hTR, false, false, disabled, accent, accentLight);
            hitAdd(HIT_TRIM_RIGHT, left + trimW + 6f, cy, trimW, 26f);
            cy += 35f;

            // Output file name.
            text(g, Lang.tr("rr.viewer.name"), left, cy + 4f, 11f, 2, Theme.MUTED);
            cy += 8f;
            boolean hName = hoverId == HIT_NAME;
            box(g, left, cy, maxW, 27f, 9f, Theme.FIELD_BG);
            if (editingName || hName) frame(g, left + 0.5f, cy + 0.5f, maxW - 1f, 26f, 8.5f, 1.2f, editingName ? accent : Theme.withAlpha(accent, 130));
            String shownName = nameBuffer == null || nameBuffer.isEmpty() ? Lang.tr("rr.viewer.name_hint") : nameBuffer;
            String tailText = trimTail(g, shownName, maxW - 16f, 12f, 1);
            text(g, tailText, left + 8f, cy + 18f, 12f, 1, nameBuffer == null || nameBuffer.isEmpty() ? Theme.DIM : (editingName ? Theme.WHITE : Theme.TEXT));
            if (editingName && ((System.currentTimeMillis() - caretBlinkStart) / 530L) % 2 == 0) {
                float cx = left + 8f + textWidth(g, tailText, 12f, 1) + 1f;
                box(g, cx, cy + 5.5f, 1.4f, 15.5f, 0.7f, accentLight);
            }
            hitAdd(HIT_NAME, left, cy, maxW, 27f);
            cy += 32f;

            // Save the edited result.
            boolean hSave = hoverId == HIT_SAVE_EDIT && !disabled;
            drawBtn(g, left, cy, maxW, 32f, busy ? Lang.tr("rr.viewer.busy") : Lang.tr("rr.viewer.btn_save_edit"), hSave, true, false, disabled, accent, accentLight);
            hitAdd(HIT_SAVE_EDIT, left, cy, maxW, 32f);
            cy += 38f;

            // Secondary row: muted copy + delete the source clip.
            float halfW = (maxW - 6f) / 2f;
            boolean hMute = hoverId == HIT_MUTE && !disabled;
            drawBtn(g, left, cy, halfW, 24f, Lang.tr("rr.viewer.btn_mute"), hMute, false, false, disabled, accent, accentLight);
            hitAdd(HIT_MUTE, left, cy, halfW, 24f);
            boolean armed = System.currentTimeMillis() <= deleteArmedUntil;
            boolean hDel = hoverId == HIT_DELETE;
            drawBtn(g, left + halfW + 6f, cy, halfW, 24f, Lang.tr(armed ? "rr.viewer.btn_delete_confirm" : "rr.viewer.btn_delete"), armed || hDel, false, true, false, accent, accentLight);
            hitAdd(HIT_DELETE, left + halfW + 6f, cy, halfW, 24f);
        }

        // Saved file bar: click to reveal the freshly saved clip in Explorer/Finder.
        if (lastSavedFile != null && lastSavedFile.isFile()) {
            float barH = 40f, by = y + h - barH - 12f;
            box(g, left, by, maxW, barH, 10f, Theme.mix(Theme.FIELD_BG, Theme.GREEN, 0.10f));
            frame(g, left + 0.5f, by + 0.5f, maxW - 1f, barH - 1f, 9.5f, 1.1f, Theme.withAlpha(Theme.GREEN, 110));
            float btnW = 96f;
            textFit(g, Lang.tr("rr.viewer.saved_at", lastSavedName), left + 9f, by + 15f, maxW - 18f - btnW - 4f, 10.6f, 2, Theme.TEXT);
            String dir = lastSavedFile.getParent() == null ? "" : lastSavedFile.getParent();
            textFit(g, dir, left + 9f, by + 29f, maxW - 18f - btnW - 4f, 9.2f, 1, Theme.DIM);
            float bx = left + maxW - 10f - btnW;
            boolean hRev = hoverId == HIT_REVEAL;
            drawBtn(g, bx, by + 8f, btnW, 24f, Lang.tr("rr.viewer.btn_reveal"), hRev, false, false, false, accent, accentLight);
            hitAdd(HIT_REVEAL, bx, by + 8f, btnW, 24f);
            hitAdd(HIT_REVEAL, left, by, maxW - btnW - 12f, barH);
        }
    }

    private static String trimTail(Graphics2D g, String s, float maxW, float size, int weight) {
        if (s == null) return "";
        String t = safeText(s);
        g.setFont(uiFont(t, weight, size));
        if (g.getFontMetrics().stringWidth(t) <= maxW) return t;
        int start = 0;
        while (start < t.length() - 1) {
            start++;
            String cand = "..." + t.substring(start);
            if (textWidth(g, cand, size, weight) <= maxW) return cand;
        }
        return "...";
    }

    // ------------------------------------------------------------------ input

    private int hit(double mouseX, double mouseY) {
        float bx = toBaseX(mouseX), by = toBaseY(mouseY);
        if (bx < 0 || bx >= BASE_W || by < 0 || by >= BASE_H) return -2;
        if (bx >= 30f && bx <= 668f && by >= TRACK_Y - 16f && by <= TRACK_Y + TRACK_H + 16f) {
            return HIT_TIMELINE;
        }
        for (int i = hits.size() - 1; i >= 0; i--) {
            HitRect r = hits.get(i);
            if (bx >= r.x() && bx <= r.x() + r.w() && by >= r.y() && by <= r.y() + r.h()) return r.id();
        }
        return -1;
    }

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        mouseXCache = click.x();
        mouseYCache = click.y();
        if (click.button() != 0) {
            // Configured mouse-button viewer actions (Mouse 4/5/RMB...) work anywhere in the viewer.
            HotkeyManager.dispatchViewerKey(this, HotkeyManager.MOUSE_CODE_BASE + click.button());
            return true;
        }
        float bx = toBaseX(click.x()), by = toBaseY(click.y());
        int id = hit(click.x(), click.y());
        if (id == -2) {
            if (editingName) commitName();
            return super.mouseClicked(click, doubled);
        }
        if (editingName && id != HIT_NAME) commitName();
        if (id == -1) {
            // Allow configured mouse-button viewer actions on empty areas.
            if (HotkeyManager.dispatchViewerKey(this, HotkeyManager.MOUSE_CODE_BASE + click.button())) return true;
            return true;
        }
        if (id == HIT_CLOSE) {
            clickSound();
            close();
            return true;
        }
        if (id == HIT_MODE_VIEW) {
            switchMode(false);
            clickSound();
            return true;
        }
        if (id == HIT_MODE_EDIT) {
            switchMode(true);
            clickSound();
            return true;
        }
        if (id == HIT_EXTERNAL) {
            if (!ClipLibrary.openFile(clip.file())) Notifier.error("rr.notify.external.failed", clip.name());
            clickSound();
            return true;
        }
        if (id == HIT_DELETE) {
            requestDelete();
            return true;
        }
        if (id == HIT_FRAME) {
            saveFramePng();
            clickSound();
            return true;
        }
        if (id == HIT_EXPORT) {
            exportClip();
            clickSound();
            return true;
        }
        if (id == HIT_ENTER_EDIT) {
            switchMode(true);
            clickSound();
            return true;
        }
        if (id == HIT_SPLIT) {
            splitAtPlayhead();
            return true;
        }
        if (id == HIT_TRIM_LEFT) {
            trimToSide(true);
            return true;
        }
        if (id == HIT_TRIM_RIGHT) {
            trimToSide(false);
            return true;
        }
        if (id == HIT_RESET_EDIT) {
            resetSegments();
            return true;
        }
        if (id == HIT_SAVE_EDIT) {
            saveEditedClip();
            clickSound();
            return true;
        }
        if (id == HIT_REVEAL) {
            revealSaved();
            clickSound();
            return true;
        }
        if (id == HIT_SEG_UP) {
            scrollSegments(-1);
            clickSound();
            return true;
        }
        if (id == HIT_SEG_DOWN) {
            scrollSegments(1);
            clickSound();
            return true;
        }
        if (id >= HIT_SEG_DEL_BASE && id < HIT_SEG_DEL_BASE + 64) {
            deleteSegment(id - HIT_SEG_DEL_BASE);
            return true;
        }
        if (id == HIT_MUTE) {
            applyMute();
            clickSound();
            return true;
        }
        if (id == HIT_PLAY) {
            togglePlay();
            clickSound();
            return true;
        }
        if (id == HIT_PREV) {
            stepFrame(-1);
            clickSound();
            return true;
        }
        if (id == HIT_NEXT) {
            stepFrame(1);
            clickSound();
            return true;
        }
        if (id == HIT_BACK) {
            seekTo(playheadMs - 1000L);
            clickSound();
            return true;
        }
        if (id == HIT_FORWARD) {
            seekTo(playheadMs + 1000L);
            clickSound();
            return true;
        }
        if (id == HIT_SPEED) {
            cycleSpeed();
            clickSound();
            return true;
        }
        if (id == HIT_LOOP) {
            loop = !loop;
            clickSound();
            dirty = true;
            return true;
        }
        if (id == HIT_VOLUME) {
            if (audio == null) {
                Notifier.info("rr.viewer.no_audio");
            } else {
                muted = !muted;
                syncAudio();
            }
            clickSound();
            dirty = true;
            return true;
        }
        if (id == HIT_VOLUME_SLIDER) {
            if (audio == null) {
                Notifier.info("rr.viewer.no_audio");
            } else {
                dragging = 4;
                updateVolumeFromMouse(bx);
                clickSound();
            }
            dirty = true;
            return true;
        }
        if (id == HIT_TIMELINE) {
            if (source == null) return true;
            long dur = Math.max(1L, source.durationMs());
            dragging = 1;
            updateTimelineDrag(bx);
            clickSound();
            return true;
        }
        if (id == HIT_NAME) {
            editingName = true;
            caretBlinkStart = System.currentTimeMillis();
            clickSound();
            dirty = true;
            return true;
        }
        dirty = true;
        return true;
    }

    private void updateTimelineDrag(float bx) {
        if (source == null) return;
        long dur = Math.max(1L, source.durationMs());
        long t = trackToTime(bx, dur);
        if (dragging == 1) seekTo(t);
        dirty = true;
    }

    private void updateVolumeFromMouse(float bx) {
        float t = (bx - VOL_X) / VOL_W;
        volume = Math.max(0f, Math.min(1f, t));
        muted = volume <= 0.001f;
        if (audio != null) audio.setVolume(muted ? 0f : volume);
        dirty = true;
    }

    @Override
    public boolean mouseDragged(Click click, double offsetX, double offsetY) {
        if (click.button() != 0) return super.mouseDragged(click, offsetX, offsetY);
        mouseXCache = click.x();
        mouseYCache = click.y();
        float bx = toBaseX(click.x());
        if (dragging == 1) {
            updateTimelineDrag(bx);
            return true;
        }
        if (dragging == 4) {
            updateVolumeFromMouse(bx);
            return true;
        }
        return super.mouseDragged(click, offsetX, offsetY);
    }

    @Override
    public boolean mouseReleased(Click click) {
        if (dragging != 0) {
            dragging = 0;
            dirty = true;
            return true;
        }
        return super.mouseReleased(click);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (verticalAmount != 0.0 && !editingName) {
            if (editMode && segments.size() > SEG_VISIBLE) {
                float bx = toBaseX(mouseX), by = toBaseY(mouseY);
                if (bx >= SIDE_X && bx <= SIDE_X + SIDE_W && by >= SIDE_Y && by <= SIDE_Y + SIDE_H) {
                    scrollSegments(verticalAmount > 0 ? -1 : 1);
                    return true;
                }
            }
            seekTo(playheadMs + (verticalAmount > 0 ? 1000L : -1000L));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(KeyInput input) {
        int key = input.key();
        int mods = input.modifiers();
        boolean ctrl = (mods & GLFW.GLFW_MOD_CONTROL) != 0;
        if (editingName) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                editingName = false;
                nameBuffer = defaultOutputName();
                dirty = true;
                return true;
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                commitName();
                clickSound();
                return true;
            }
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                if (!nameBuffer.isEmpty()) {
                    int cp = nameBuffer.codePointBefore(nameBuffer.length());
                    nameBuffer = nameBuffer.substring(0, nameBuffer.length() - Character.charCount(cp));
                }
                dirty = true;
                return true;
            }
            if (key == GLFW.GLFW_KEY_DELETE) {
                nameBuffer = "";
                dirty = true;
                return true;
            }
            if (ctrl && key == GLFW.GLFW_KEY_V) {
                try {
                    MinecraftClient c = MinecraftClient.getInstance();
                    if (c != null && c.getWindow() != null) {
                        String s = GLFW.glfwGetClipboardString(c.getWindow().getHandle());
                        if (s != null) {
                            s = s.replace('\n', ' ').replace('\r', ' ');
                            if (nameBuffer.length() < 48) nameBuffer += s.length() > 48 - nameBuffer.length() ? s.substring(0, 48 - nameBuffer.length()) : s;
                            dirty = true;
                        }
                    }
                } catch (Throwable ignored) {
                }
                return true;
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }
        if (HotkeyManager.dispatchViewerKey(this, key)) return true;
        if (key == GLFW.GLFW_KEY_SPACE) {
            // Fallback when the user unbound the viewer play key: Space still toggles playback.
            if (ConfigManager.get().keyViewerPlay == 0) {
                togglePlay();
                return true;
            }
        }
        return super.keyPressed(input);
    }

    @Override
    public boolean charTyped(CharInput input) {
        int cp = input.codepoint();
        if (!editingName || cp < 32 || cp == 127 || cp == 167) return editingName;
        if (nameBuffer.length() < 48) {
            nameBuffer += new String(Character.toChars(cp));
            dirty = true;
        }
        return true;
    }

    private void clickSound() {
        if (!ConfigManager.get().clickSound) return;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.getSoundManager() == null) return;
            Object sound = net.minecraft.sound.SoundEvents.UI_BUTTON_CLICK;
            net.minecraft.client.sound.PositionedSoundInstance instance = null;
            for (java.lang.reflect.Method m : net.minecraft.client.sound.PositionedSoundInstance.class.getMethods()) {
                if (!m.getName().equals("ui") || m.getParameterCount() != 2) continue;
                if (!m.getParameterTypes()[0].isInstance(sound)) continue;
                try {
                    instance = (net.minecraft.client.sound.PositionedSoundInstance) m.invoke(null, sound, 1.0f);
                } catch (Throwable ignored) {
                }
                if (instance != null) break;
            }
            if (instance != null) client.getSoundManager().play(instance);
        } catch (Throwable ignored) {
        }
    }

    private static final class LoopTexture extends NativeImageBackedTexture {
        LoopTexture(String name, NativeImage image) {
            super(() -> name, image);
        }
    }
}
