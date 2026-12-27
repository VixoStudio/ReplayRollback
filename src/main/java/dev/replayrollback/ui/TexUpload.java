package dev.replayrollback.ui;

import dev.replayrollback.mixin.NativeImageAccessor;
import net.minecraft.client.texture.NativeImage;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/**
 * Fast ARGB int[] -> RGBA NativeImage upload. Writes converted pixels straight into the native
 * buffer through a single bulk IntBuffer.put instead of hundreds of thousands of per-pixel
 * setColorArgb calls on the render thread. Falls back to setColorArgb when the accessor is absent
 * (e.g. headless previews without mixins).
 */
public final class TexUpload {
    private static final Logger LOGGER = LoggerFactory.getLogger("replayrollback");
    private static int[] scratch = new int[0];
    private static boolean bulkUnavailable;

    private TexUpload() {
    }

    public static synchronized void uploadArgb(NativeImage image, int[] argb, int w, int h) {
        if (image == null || argb == null || w <= 0 || h <= 0) return;
        int n = w * h;
        if (argb.length < n) return;
        if (!bulkUnavailable) {
            try {
                long ptr = ((NativeImageAccessor) (Object) image).getPointer();
                if (ptr == 0L) throw new IllegalStateException("NativeImage pointer is null");
                if (scratch.length < n) scratch = new int[n];
                int[] tmp = scratch;
                for (int i = 0; i < n; i++) {
                    int c = argb[i];
                    // ARGB -> ABGR: memory bytes become R, G, B, A (little-endian int).
                    tmp[i] = (c & 0xFF00FF00) | ((c & 0xFF) << 16) | ((c >>> 16) & 0xFF);
                }
                ByteBuffer bb = MemoryUtil.memByteBuffer(ptr, n * 4).order(ByteOrder.LITTLE_ENDIAN);
                IntBuffer ib = bb.asIntBuffer();
                ib.put(tmp, 0, n);
                return;
            } catch (Throwable t) {
                bulkUnavailable = true;
                LOGGER.warn("[ReplayRollback] Bulk texture upload unavailable, using safe per-pixel path: {}", t.toString());
            }
        }
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) image.setColorArgb(x, y, argb[row + x]);
        }
    }
}
