package dev.replayrollback.capture;

import com.mojang.blaze3d.textures.GpuTexture;
import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.record.RecordingManager;
import dev.replayrollback.util.FrameStats;
import dev.replayrollback.util.Notifier;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.texture.GlTexture;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;

import java.nio.ByteBuffer;

/**
 * Asynchronous framebuffer readback.
 *
 * Hot path (render thread, once per captured frame): blit the main framebuffer texture into a cached
 * RGBA8 FBO of the target size, start glReadPixels into one of three pixel-pack buffers (PBOs) and
 * attach a GL fence — no synchronous pixel download, no allocation. Completed PBOs are polled with
 * glClientWaitSync(0) on following frames, mapped once (glMapBufferRange), row-flipped into a pooled
 * {@link RgbaFrame} and handed to {@link RecordingManager}; encoding/writing happens on workers.
 */
public final class FrameCapture {
    private static final int SLOTS = 3;
    private static final int GL_READ_FRAMEBUFFER = 36008;
    private static final int GL_DRAW_FRAMEBUFFER = 36009;
    private static final int GL_READ_FRAMEBUFFER_BINDING = 36010;
    private static final int GL_DRAW_FRAMEBUFFER_BINDING = 36006;
    private static final int GL_PIXEL_PACK_BUFFER = 35051;
    private static final int GL_PIXEL_PACK_BUFFER_BINDING = 35053;
    private static final int GL_COLOR_ATTACHMENT0 = 36064;
    private static final int GL_FRAMEBUFFER_COMPLETE = 36053;
    private static final int GL_PACK_SWAP_BYTES = 3328;
    private static final int GL_PACK_LSB_FIRST = 3329;
    private static final int GL_TEXTURE_BINDING_2D = 32873;
    private static final int GL_MAP_READ_BIT = 1;
    private static final int GL_STREAM_READ = 35041;
    private static final int GL_SYNC_GPU_COMMANDS_COMPLETE = 37143;
    private static final int GL_SYNC_FLUSH_COMMANDS_BIT = 1;
    private static final int GL_ALREADY_SIGNALED = 37146;
    private static final int GL_CONDITION_SATISFIED = 37148;
    private static final int GL_WAIT_FAILED = 37149;

    private static final FramePool POOL = new FramePool(16);

    private static int readFbo;
    private static int smallFbo;
    private static int smallTex;
    private static int texW;
    private static int texH;

    private static final int[] pbos = new int[SLOTS];
    private static final int[] pboCap = new int[SLOTS];
    private static final long[] fences = new long[SLOTS];
    private static final int[] xferW = new int[SLOTS];
    private static final int[] xferH = new int[SLOTS];
    private static final long[] xferAt = new long[SLOTS];
    private static int writeSlot;
    private static int readSlot;

    private static boolean broken;
    private static String error = "";
    private static long lastCaptureAt;
    private static long fpsWindowStart;
    private static int fpsFrames;
    private static volatile int renderedFps;
    private static boolean loggedFailure;

    private FrameCapture() {
    }

    public static int fps() {
        return renderedFps;
    }

    public static String lastError() {
        return error;
    }

    public static FramePool pool() {
        return POOL;
    }

    public static boolean isBroken() {
        return broken;
    }

    /** Called once per rendered frame by the mixin, before the framebuffer is presented. */
    public static void onFrame(MinecraftClient client) {
        long now = System.currentTimeMillis();
        countFps(now);
        RecordingManager rm = RecordingManager.get();
        // Poll completed PBO transfers every frame, even when no new capture is due (flushes tails).
        drainCompleted(rm, false, now, 0L);
        if (broken) {
            if (rm.wantsPhoto()) rm.cancelPhoto();
            return;
        }
        int wantFps = rm.desiredFps();
        boolean photo = rm.wantsPhoto();
        if (wantFps <= 0 && !photo) return;

        if (wantFps <= 0) {
            // Rare one-off PNG snapshot with no continuous consumer: issue and wait briefly for the fence.
            try {
                if (client == null || client.getFramebuffer() == null) {
                    rm.cancelPhoto();
                    return;
                }
                if (issueCapture(client, now)) {
                    boolean delivered = drainCompleted(rm, true, now, 120_000_000L);
                    if (!delivered && rm.wantsPhoto()) {
                        rm.cancelPhoto();
                        FrameStats.get().recordPboTimeout();
                        if (!loggedFailure) {
                            loggedFailure = true;
                            Notifier.errorText("Frame capture timed out waiting for the GPU readback");
                        }
                    }
                } else if (rm.wantsPhoto()) {
                    rm.cancelPhoto();
                }
            } catch (Throwable t) {
                fail(t, rm);
            }
            return;
        }

        if (now - lastCaptureAt < 1000L / wantFps - 2L) return;
        if (fences[writeSlot] != 0L) {
            // The GPU is still filling this PBO slot; skip this frame instead of stalling the render thread.
            FrameStats.get().recordPboBusySkip();
            return;
        }
        if (client == null || client.getFramebuffer() == null) return;
        try {
            lastCaptureAt = now;
            issueCapture(client, now);
        } catch (Throwable t) {
            fail(t, rm);
        }
    }

    private static void fail(Throwable t, RecordingManager rm) {
        broken = true;
        error = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
        if (!loggedFailure) {
            loggedFailure = true;
            // Called on the render thread: defer the toast to avoid chat/notification work inside the hook.
            Notifier.errorText("Frame capture failed: " + error);
        }
        if (rm != null && rm.wantsPhoto()) rm.cancelPhoto();
    }

    private static void countFps(long now) {
        if (fpsWindowStart == 0L) {
            fpsWindowStart = now;
            fpsFrames = 0;
        }
        fpsFrames++;
        long elapsed = now - fpsWindowStart;
        if (elapsed >= 1000L) {
            renderedFps = (int) Math.round(fpsFrames * 1000.0 / elapsed);
            fpsFrames = 0;
            fpsWindowStart = now;
        }
    }

    /** Desired capture size in pixels (even numbers, never upscaled). */
    public static int[] targetSize(MinecraftClient client, ModConfig cfg) {
        if (client == null || client.getFramebuffer() == null) return null;
        Framebuffer fb = client.getFramebuffer();
        int srcW = fb.textureWidth;
        int srcH = fb.textureHeight;
        if (srcW <= 0 || srcH <= 0) {
            srcW = client.getWindow() != null ? client.getWindow().getFramebufferWidth() : 0;
            srcH = client.getWindow() != null ? client.getWindow().getFramebufferHeight() : 0;
        }
        if (srcW <= 0 || srcH <= 0) return null;
        int[] crop = cropSize(srcW, srcH, cfg.aspect);
        int cw = crop[0];
        int ch = crop[1];
        int th = evenFloor(ch);
        if (cfg.captureHeight > 0) th = Math.min(evenFloor(cfg.captureHeight), th);
        th = Math.max(2, th);
        int tw = Math.max(2, (int) (Math.round((double) th * cw / ch) & ~1));
        return new int[]{tw, th};
    }

    private static int[] cropSize(int srcW, int srcH, String aspect) {
        if ("vertical".equals(aspect)) {
            int cw = Math.min(srcW, (int) Math.round(srcH * 9.0 / 16.0));
            return new int[]{Math.max(2, cw), srcH};
        }
        if ("square".equals(aspect)) {
            int c = Math.min(srcW, srcH);
            return new int[]{Math.max(2, c), Math.max(2, c)};
        }
        return new int[]{srcW, srcH};
    }

    private static int evenFloor(int v) {
        return Math.max(2, v & ~1);
    }

    /**
     * Starts an asynchronous readback into the current PBO slot. Only GPU commands are queued here;
     * the CPU-side pixels are collected later by {@link #drainCompleted}.
     */
    private static boolean issueCapture(MinecraftClient client, long nowMs) {
        Framebuffer fb = client.getFramebuffer();
        if (fb == null) return false;
        GpuTexture color = fb.getColorAttachment();
        if (!(color instanceof GlTexture glTexture)) return false;
        int srcW = fb.textureWidth;
        int srcH = fb.textureHeight;
        if (srcW <= 0 || srcH <= 0) return false;
        ModConfig cfg = ConfigManager.get();
        int[] crop = cropSize(srcW, srcH, cfg.aspect);
        int cw = Math.max(2, crop[0]);
        int ch = Math.max(2, crop[1]);
        int x0 = (srcW - cw) / 2;
        int y0 = (srcH - ch) / 2;
        int[] target = targetSize(client, cfg);
        if (target == null) return false;
        int tw = target[0];
        int th = target[1];
        if (tw > srcW * 2 || th > srcH * 4) return false;

        RecordingManager rm = RecordingManager.get();
        if (tw != texW || th != texH) {
            // Window or settings changed: finish in-flight transfers before rebuilding the target texture.
            drainCompleted(rm, true, nowMs, 150_000_000L);
            if (fences[readSlot] != 0L) {
                // Still not finished after 150 ms — do not reallocate over a pending PBO.
                FrameStats.get().recordPboBusySkip();
                return false;
            }
            ensureTarget(tw, th);
        }

        int slot = writeSlot;
        int need = tw * th * 4;
        long t0 = System.nanoTime();
        if (pbos[slot] == 0) pbos[slot] = GL15.glGenBuffers();

        int oldRead = GL11.glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int oldDraw = GL11.glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int oldPack = GL11.glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        int oldTex = GL11.glGetInteger(GL_TEXTURE_BINDING_2D);
        int oldAlign = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        int oldRowLen = GL11.glGetInteger(3330);
        int oldSkipPix = GL11.glGetInteger(3331);
        int oldSkipRows = GL11.glGetInteger(3332);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean fenceSet = false;
        try {
            if (scissor) GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GL30.glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
            GL30.glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, glTexture.getGlId(), 0);
            int status = GL30.glCheckFramebufferStatus(GL_READ_FRAMEBUFFER);
            if (status != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("read framebuffer incomplete: 0x" + Integer.toHexString(status));
            }
            GL30.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, smallFbo);
            GL30.glBlitFramebuffer(x0, y0, x0 + cw, y0 + ch, 0, 0, tw, th, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
            GL30.glBindFramebuffer(GL_READ_FRAMEBUFFER, smallFbo);
            GL15.glBindBuffer(GL_PIXEL_PACK_BUFFER, pbos[slot]);
            if (pboCap[slot] != need) {
                GL15.glBufferData(GL_PIXEL_PACK_BUFFER, (long) need, GL_STREAM_READ);
                pboCap[slot] = need;
            }
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
            GL11.glPixelStorei(GL_PACK_SWAP_BYTES, 0);
            GL11.glPixelStorei(GL_PACK_LSB_FIRST, 0);
            GL11.glPixelStorei(3330, 0);
            GL11.glPixelStorei(3331, 0);
            GL11.glPixelStorei(3332, 0);
            GL11.glReadPixels(0, 0, tw, th, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
            long fence = GL32.glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            if (fence == 0L) throw new IllegalStateException("glFenceSync returned 0");
            fences[slot] = fence;
            xferW[slot] = tw;
            xferH[slot] = th;
            xferAt[slot] = nowMs;
            fenceSet = true;
            // Kick the command stream so the fence can complete while the rest of the frame renders.
            GL11.glFlush();
        } finally {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, oldAlign);
            GL11.glPixelStorei(3330, oldRowLen);
            GL11.glPixelStorei(3331, oldSkipPix);
            GL11.glPixelStorei(3332, oldSkipRows);
            GL15.glBindBuffer(GL_PIXEL_PACK_BUFFER, oldPack);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldTex);
            GL30.glBindFramebuffer(GL_READ_FRAMEBUFFER, oldRead);
            GL30.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, oldDraw);
            if (scissor) GL11.glEnable(GL11.GL_SCISSOR_TEST);
        }
        if (fenceSet) {
            writeSlot = (slot + 1) % SLOTS;
            FrameStats.get().recordCaptureIssue(System.nanoTime() - t0, need);
        }
        return fenceSet;
    }

    /**
     * Collects finished PBO transfers in issue order. When {@code wait} is true, waits up to
     * {@code timeoutNs} for the oldest in-flight transfer (used only for PNG snapshots/resizes).
     */
    private static boolean drainCompleted(RecordingManager rm, boolean wait, long nowMs, long timeoutNs) {
        boolean deliveredAny = false;
        long deadline = wait ? System.nanoTime() + timeoutNs : 0L;
        while (fences[readSlot] != 0L) {
            int slot = readSlot;
            long fence = fences[slot];
            int status;
            if (!wait) {
                status = GL32.glClientWaitSync(fence, 0, 0L);
            } else {
                long remain = deadline - System.nanoTime();
                if (remain <= 0L) break;
                status = GL32.glClientWaitSync(fence, GL_SYNC_FLUSH_COMMANDS_BIT, Math.min(remain, 10_000_000L));
            }
            if (status == GL_ALREADY_SIGNALED || status == GL_CONDITION_SATISFIED) {
                boolean ok = finalizeSlot(rm, slot);
                readSlot = (slot + 1) % SLOTS;
                if (ok) deliveredAny = true;
            } else if (status == GL_WAIT_FAILED) {
                GL32.glDeleteSync(fence);
                fences[slot] = 0L;
                FrameStats.get().recordPboTimeout();
                readSlot = (slot + 1) % SLOTS;
            } else {
                // Still running (timeout expired with 0 ns, or wait slice elapsed).
                if (!wait) break;
                if (System.nanoTime() >= deadline) break;
            }
        }
        return deliveredAny;
    }

    /** Maps the finished PBO, copies flipped rows into a pooled frame, unmaps and hands it off. */
    private static boolean finalizeSlot(RecordingManager rm, int slot) {
        long fence = fences[slot];
        if (fence != 0L) {
            GL32.glDeleteSync(fence);
            fences[slot] = 0L;
        }
        int w = xferW[slot];
        int h = xferH[slot];
        long at = xferAt[slot];
        if (w <= 0 || h <= 0) return false;
        int need = w * h * 4;
        int oldPack = GL11.glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        long t0 = System.nanoTime();
        RgbaFrame frame = null;
        boolean ok = false;
        try {
            GL15.glBindBuffer(GL_PIXEL_PACK_BUFFER, pbos[slot]);
            ByteBuffer mapped = GL30.glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0L, need, GL_MAP_READ_BIT);
            if (mapped != null) {
                frame = POOL.acquire(w, h);
                frame.timestampMs(at);
                byte[] dst = frame.data();
                int row = w * 4;
                for (int y = 0; y < h; y++) {
                    mapped.position((h - 1 - y) * row);
                    mapped.get(dst, y * row, row);
                }
                GL15.glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
                ok = true;
            } else {
                FrameStats.get().recordPboTimeout();
            }
        } catch (Throwable t) {
            if (frame != null) {
                // Not handed to consumers yet: release the single producer reference.
                try {
                    frame.release();
                } catch (Throwable ignored) {
                }
                frame = null;
            }
            FrameStats.get().recordPboTimeout();
            if (!broken) {
                broken = true;
                error = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
                if (!loggedFailure) {
                    loggedFailure = true;
                    Notifier.errorText("Frame capture failed: " + error);
                }
            }
            ok = false;
        } finally {
            GL15.glBindBuffer(GL_PIXEL_PACK_BUFFER, oldPack);
        }
        if (ok && frame != null) {
            FrameStats.get().recordDrain(System.nanoTime() - t0, need);
            rm.onCaptured(frame, at); // takes ownership of the producer reference and releases it
            return true;
        }
        return false;
    }

    private static void ensureTarget(int w, int h) {
        if (smallFbo != 0 && readFbo != 0 && texW == w && texH == h) return;
        int oldDraw = GL11.glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int oldTex = GL11.glGetInteger(GL_TEXTURE_BINDING_2D);
        try {
            if (readFbo == 0) readFbo = GL30.glGenFramebuffers();
            if (smallFbo == 0) smallFbo = GL30.glGenFramebuffers();
            if (smallTex != 0) GL11.glDeleteTextures(smallTex);
            smallTex = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, smallTex);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, 33071);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, 33071);
            GL30.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, smallFbo);
            GL30.glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, smallTex, 0);
            texW = w;
            texH = h;
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldTex);
            GL30.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, oldDraw);
        }
    }
}
