package dev.replayrollback.media;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Iterator;

/**
 * Fast RGBA -> JPEG / PNG encoder built on ImageIO. Instances are NOT thread-safe:
 * create one per worker thread and reuse it (buffers are kept alive between frames).
 */
public final class JpegCodec {
    private BufferedImage image;
    private int[] pixels;
    private ImageWriter writer;
    private ImageWriteParam param;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream(256 * 1024);

    /** Encodes top-down RGBA bytes (length >= w*h*4) into a baseline JPEG. */
    public byte[] encodeRgba(byte[] rgba, int w, int h, float quality) throws IOException {
        if (rgba == null || rgba.length < w * h * 4) throw new IOException("rgba buffer too small");
        if (image == null || image.getWidth() != w || image.getHeight() != h) {
            image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        }
        int p = 0;
        for (int i = 0, n = w * h; i < n; i++) {
            int r = rgba[p] & 0xFF;
            int g = rgba[p + 1] & 0xFF;
            int b = rgba[p + 2] & 0xFF;
            pixels[i] = (r << 16) | (g << 8) | b;
            p += 4;
        }
        if (writer == null) {
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (!writers.hasNext()) throw new IOException("no JPEG writer in this JRE");
            writer = writers.next();
            param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        }
        float q = Math.max(0.3f, Math.min(0.98f, quality));
        param.setCompressionQuality(q);
        out.reset();
        try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(stream);
            writer.write(null, new IIOImage(image, null, null), param);
        }
        return out.toByteArray();
    }

    /** Writes a PNG from top-down RGBA bytes. */
    public static void writePng(byte[] rgba, int w, int h, File target) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] px = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        int p = 0;
        for (int i = 0, n = w * h; i < n; i++) {
            int r = rgba[p] & 0xFF;
            int g = rgba[p + 1] & 0xFF;
            int b = rgba[p + 2] & 0xFF;
            int a = rgba[p + 3] & 0xFF;
            px[i] = (a << 24) | (r << 16) | (g << 8) | b;
            p += 4;
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        if (!ImageIO.write(img, "png", target)) throw new IOException("no PNG writer in this JRE");
    }
}
