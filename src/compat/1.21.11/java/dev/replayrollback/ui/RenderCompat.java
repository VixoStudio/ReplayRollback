package dev.replayrollback.ui;

import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Identifier;

/** 1.21.11 / 1.21.10 bridge: draws the Java2D-painted panel texture as a GUI quad (GUI_TEXTURED). */
public final class RenderCompat {
    private RenderCompat() {
    }

    public static void drawPanel(DrawContext context, Identifier texture, int x, int y, int w, int h, int texW, int texH) {
        context.drawTexture(RenderPipelines.GUI_TEXTURED, texture, x, y, 0f, 0f, w, h, texW, texH, texW, texH, 0xFFFFFFFF);
    }
}
