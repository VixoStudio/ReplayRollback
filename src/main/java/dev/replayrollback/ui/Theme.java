package dev.replayrollback.ui;

import dev.replayrollback.config.ModConfig;

/** Shared dark palette with a configurable accent for the ClickGUI and viewer. */
public final class Theme {
    public static final int BG = 0xFF111117;
    public static final int TEXT = 0xFFD2D3E2;
    public static final int MUTED = 0xFF9194AC;
    public static final int DIM = 0xFF797B92;
    public static final int LINE = 0xFF22222D;
    public static final int CARDLINE = 0xFF242431;
    public static final int CARD_ON = 0xFF1A1A23;
    public static final int CARD_OFF = 0xFF15151D;
    public static final int CARD_HOVER = 0xFF252532;
    public static final int BOX = 0xFF242430;
    public static final int BOX_HOVER = 0xFF334553;
    public static final int TRACK_OFF = 0xFF30303E;
    public static final int KNOB_OFF = 0xFF76788E;
    public static final int SLIDER_BG = 0xFF2A2A36;
    public static final int WHITE = 0xFFFFFFFF;
    public static final int RED = 0xFFFF5A5A;
    public static final int GREEN = 0xFF6BE07A;
    public static final int AMBER = 0xFFFFC857;
    public static final int FIELD_BG = 0xFF1B1B25;

    private Theme() {
    }

    public static int accent(String name) {
        if (name == null) name = "cyan";
        return switch (name) {
            case "violet" -> 0xFFA78BFA;
            case "lime" -> 0xFF9BE36B;
            case "amber" -> 0xFFF2B95C;
            case "rose" -> 0xFFF27C9B;
            case "ice" -> 0xFF8FD3F4;
            default -> 0xFF70BDD6;
        };
    }

    public static int accentLight(String name) {
        if (name == null) name = "cyan";
        return switch (name) {
            case "violet" -> 0xFFC4B5FD;
            case "lime" -> 0xFFBDF29A;
            case "amber" -> 0xFFFFD58A;
            case "rose" -> 0xFFFFA8BD;
            case "ice" -> 0xFFB9E4FA;
            default -> 0xFF9FD9EC;
        };
    }

    public static int accentDark(String name) {
        if (name == null) name = "cyan";
        return switch (name) {
            case "violet" -> 0xFF5B4BB8;
            case "lime" -> 0xFF4F8F32;
            case "amber" -> 0xFF9A6A1F;
            case "rose" -> 0xFF9C3E55;
            case "ice" -> 0xFF3F7FA8;
            default -> 0xFF2F6F86;
        };
    }

    public static int accent(ModConfig cfg) {
        return accent(cfg.accent);
    }

    public static int withAlpha(int argb, int alpha) {
        return (argb & 0x00FFFFFF) | ((Math.max(0, Math.min(255, alpha)) & 0xFF) << 24);
    }

    public static int mix(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int aa = (a >>> 24) & 0xFF, ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF, br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int ra = Math.round(aa + (ba - aa) * t);
        int rr = Math.round(ar + (br - ar) * t);
        int rg = Math.round(ag + (bg - ag) * t);
        int rb = Math.round(ab + (bb - ab) * t);
        return (ra << 24) | (rr << 16) | (rg << 8) | rb;
    }
}
