package dev.replayrollback.media;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** JPEG frame decoding helper shared by the native MOV and ffmpeg-extracted frame sources. */
public final class FrameDecoder {
    private FrameDecoder() {
    }

    /** Decodes a JPEG into top-down ARGB pixels. */
    public static int[] decodeJpeg(byte[] jpeg, int expectedW, int expectedH) throws IOException {
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(jpeg));
        if (img == null) throw new IOException("Unsupported or corrupted image data");
        int w = img.getWidth();
        int h = img.getHeight();
        if (expectedW > 0 && expectedH > 0 && (w != expectedW || h != expectedH)) {
            // Keep the frame usable even if one sample has a different size: return its real pixels.
        }
        int[] argb = new int[w * h];
        img.getRGB(0, 0, w, h, argb, 0, w);
        return argb;
    }

    public static int[] decodeJpeg(File file) throws IOException {
        return decodeJpeg(Files.readAllBytes(file.toPath()), 0, 0);
    }

    /** Reads only the dimensions of a JPEG without keeping the pixels. */
    public static int[] readJpegSize(byte[] jpeg) throws IOException {
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(jpeg));
        if (img == null) throw new IOException("Unsupported or corrupted image data");
        return new int[]{img.getWidth(), img.getHeight()};
    }
}
