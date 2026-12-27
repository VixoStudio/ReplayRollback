package dev.replayrollback.ui;

import dev.replayrollback.audio.AudioCaptureSession;
import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.input.HotkeyManager;
import dev.replayrollback.media.ClipLibrary;
import dev.replayrollback.record.RecordingManager;
import dev.replayrollback.record.VideoRecorder;
import dev.replayrollback.rollback.RollbackManager;
import dev.replayrollback.rollback.Snapshot;
import dev.replayrollback.util.FfmpegFinder;
import dev.replayrollback.util.FrameStats;
import dev.replayrollback.util.Lang;
import dev.replayrollback.util.Notifier;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * ClickGUI (dark surface + accent) with a floating bottom navigation dock, full-width 2-column
 * card area, a live help panel for the hovered / selected setting, full-text search with section
 * badges, the clip library (watch / edit in the built-in viewer, external player, delete), rollback
 * snapshots, hotkey rebinding (keyboard + mouse, conflicts, per-key reset) and the About page.
 * The whole panel is painted with Java2D into one texture whenever something changes; every icon is
 * a vector drawn with Java2D, and text passes through {@link UiText#safe(String)} + glyph-coverage
 * fallback so no missing-glyph boxes can appear.
 */
public final class ReplayRollbackScreen extends Screen {
    private static final int BASE_W = 1040;
    private static final int BASE_H = 660;
    private static final int PANEL_RADIUS = 28;

    private static final int TAB_COUNT = SettingDefs.TAB_COUNT;
    // Full-width content above a floating bottom navigation dock (no help strip).
    private static final float CONTENT_X = 24f, CONTENT_W = 992f;
    private static final float GRID_Y = 84f;
    private static final float CARD_W = 488f, CARD_H = 68f, COL_STEP = 504f, ROW_STEP = 76f;
    private static final float CARD_RADIUS = 17f;
    private static final int VISIBLE_ROWS = 6;
    private static final int VISIBLE_CARDS = VISIBLE_ROWS * 2;
    private static final float LIST_Y = 116f, ROW_H = 62f, LIST_STEP = 68f;
    private static final float LIST_SCROLL_H = VISIBLE_ROWS * LIST_STEP - (LIST_STEP - ROW_H);
    private static final float SLIDER_MARGIN = 18f;
    private static final float SLIDER_TRACK_W = CARD_W - SLIDER_MARGIN * 2f;
    private static final float SCROLLBAR_X = 1026f;
    private static final float SCROLLBAR_H = VISIBLE_ROWS * ROW_STEP - (ROW_STEP - CARD_H);
    private static final float SEARCH_X = 742f, SEARCH_Y = 24f, SEARCH_W = 232f, SEARCH_H = 34f;
    private static final float LANG_X = 682f, LANG_Y = 24f, LANG_W = 48f, LANG_H = 34f;
    private static final float CLOSE_X = 1004f, CLOSE_Y = 41f;
    // Bottom navigation dock: 9 tabs (Sound added) in one floating rounded panel, icon above label.
    private static final float DOCK_X = 70f, DOCK_Y = 570f, DOCK_W = 900f, DOCK_H = 74f, DOCK_RADIUS = 24f;
    private static final float DOCK_TAB_W = DOCK_W / TAB_COUNT;
    private static final float DOCK_PILL_W = 88f, DOCK_PILL_H = 56f;
    private static final int[] TAB_ORDER = SettingDefs.TAB_ORDER;
    private static final float KEY_PILL_X = 18f, KEY_PILL_W = 250f;
    private static final float KEY_RESET_X = 276f, KEY_RESET_W = 92f;
    private static final float KEY_CONFLICT_X = 376f, KEY_CONFLICT_W = 94f;
    private static final float KEY_ROW2_Y = 36f, KEY_ROW2_H = 26f;

    // Hit ids.
    private static final int HIT_TAB_BASE = 10;        // 10..17 (8 tabs)
    private static final int HIT_CLOSE = 20;
    private static final int HIT_SEARCH = 21;
    private static final int HIT_SEARCH_CLEAR = 22;
    private static final int HIT_GRID_SCROLL = 23;
    private static final int HIT_CLIPS_FOLDER = 30;
    private static final int HIT_CLIPS_REFRESH = 31;
    private static final int HIT_BACK = 32;
    private static final int HIT_ABOUT_FOLDER = 33;
    private static final int HIT_ABOUT_CHECK = 34;
    private static final int HIT_LANG = 35;
    private static final int HIT_KEY_RESET_BASE = 500;  // + action 0..14
    private static final int HIT_CLIP_BASE = 2000;      // idx*5 + btn(0 watch, 1 edit, 2 external, 3 delete, 4 row)
    private static final int HIT_SNAP_BASE = 4000;      // idx*2 + btn(0 rollback, 1 delete)

    private static final int VIEW_GRID = 0;
    private static final int VIEW_SNAPSHOTS = 1;

    private static final Identifier PANEL_TEX = Identifier.of("replayrollback", "ui/panel");

    private static final Font[] BASE_FONTS = new Font[3];
    private static boolean fontsLoaded;
    private static Graphics2D metricsGraphics;

    private final Screen parent;
    private final List<Setting> allSettings = SettingDefs.all();
    @SuppressWarnings("unchecked")
    private final List<Setting>[] byTab = new List[TAB_COUNT];

    // State.
    private boolean uiReady;
    private int activeTab;
    private int view = VIEW_GRID;
    private int gridScroll;
    private int clipsScroll;
    private int snapScroll;
    private int hoverId = -1;
    private Setting hoverSetting;
    private Setting selectedSetting;
    private Setting draggingSetting;
    private int draggingCol;
    private boolean draggingScroll;
    private Setting capturingKey;
    private Setting editingField;
    private String editBuffer = "";
    private String editOriginal = "";
    private String searchText = "";
    private boolean searchFocused;
    private boolean slashJustPressed;
    private final List<Setting> searchResults = new ArrayList<>();
    private long caretBlinkStart;
    private long resetConfirmDeadline;

    // Clips state.
    private List<ClipLibrary.Clip> clips = new ArrayList<>();
    private long lastClipsRefresh;
    private String deleteArmedName = "";
    private long deleteArmedUntil;

    private boolean dirty = true;
    private long lastPaint;
    private static final Logger LOGGER = LoggerFactory.getLogger("replayrollback");
    private boolean paintErrorLogged;

    // Texture.
    private NativeImageBackedTexture texture;
    private NativeImage nativeImage;
    private BufferedImage canvas;
    private int texW;
    private int texH;
    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;

    public ReplayRollbackScreen(Screen parent) {
        super(Text.literal("Replay & Rollback"));
        this.parent = parent;
        for (int i = 0; i < TAB_COUNT; i++) byTab[i] = new ArrayList<>();
        for (Setting s : allSettings) {
            if (s.tab >= 0 && s.tab < TAB_COUNT) byTab[s.tab].add(s);
        }
    }

    @Override
    protected void init() {
        ensureFonts();
        if (!uiReady) {
            uiReady = true;
            ModConfig cfg = ConfigManager.get();
            this.activeTab = MathHelper.clamp(cfg.guiTab, 0, TAB_COUNT - 1);
            this.view = VIEW_GRID;
            this.hoverId = -1;
            this.hoverSetting = null;
            this.selectedSetting = null;
            this.draggingSetting = null;
            this.draggingScroll = false;
            this.capturingKey = null;
            this.editingField = null;
            this.searchFocused = false;
            this.searchText = "";
            this.searchResults.clear();
            this.gridScroll = 0;
            this.clipsScroll = 0;
            this.snapScroll = 0;
            this.caretBlinkStart = System.currentTimeMillis();
        }
        this.deleteArmedName = "";
        this.deleteArmedUntil = 0L;
        refreshClips();
        this.dirty = true;
    }

    // ------------------------------------------------------------------ fonts and texture

    private static synchronized void ensureFonts() {
        if (fontsLoaded) return;
        fontsLoaded = true;
        String[] names = {"sans-regular.ttf", "sans-medium.ttf", "sans-semibold.ttf"};
        for (int i = 0; i < names.length; i++) {
            Font loaded = null;
            try (InputStream in = ReplayRollbackScreen.class.getResourceAsStream("/assets/replayrollback/fonts/" + names[i])) {
                if (in != null) loaded = Font.createFont(Font.TRUETYPE_FONT, in);
            } catch (FontFormatException | java.io.IOException ignored) {
            }
            if (loaded == null) loaded = new Font(Font.SANS_SERIF, i == 2 ? Font.BOLD : Font.PLAIN, 12);
            BASE_FONTS[i] = loaded;
        }
    }

    private static Font font(int weight, float size) {
        return BASE_FONTS[MathHelper.clamp(weight, 0, 2)].deriveFont(size);
    }

    /** Falls back to the logical composite font when the bundled face lacks any glyph of the text. */
    private static Font uiFont(String safeText, int weight, float size) {
        Font base = font(weight, size);
        if (safeText != null && !safeText.isEmpty() && base.canDisplayUpTo(safeText) != -1) {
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

    // ------------------------------------------------------------------ Java2D primitives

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

    private static void circle(Graphics2D g, float cx, float cy, float radius, int argb) {
        g.setColor(col(argb));
        g.fill(new Ellipse2D.Float(cx - radius, cy - radius, radius * 2f, radius * 2f));
    }

    private static void text(Graphics2D g, String s, float x, float baseline, float size, int weight, int argb) {
        if (s == null || s.isEmpty()) return;
        String t = UiText.safe(s);
        g.setFont(uiFont(t, weight, size));
        g.setColor(col(argb));
        g.drawString(t, x, baseline);
    }

    private static float textWidth(Graphics2D g, String s, float size, int weight) {
        if (s == null || s.isEmpty()) return 0f;
        String t = UiText.safe(s);
        g.setFont(uiFont(t, weight, size));
        return g.getFontMetrics().stringWidth(t);
    }

    private static String trimToWidth(FontMetrics fm, String s, float maxW, boolean ellipsis) {
        if (fm.stringWidth(s) <= maxW) return s;
        String dots = ellipsis ? "..." : "";
        float dotsW = dots.isEmpty() ? 0f : fm.stringWidth(dots);
        int end = s.length();
        while (end > 0) {
            end = s.offsetByCodePoints(end, -1);
            String cand = s.substring(0, end).stripTrailing();
            if (fm.stringWidth(cand) + dotsW <= maxW) return cand + dots;
        }
        return dots;
    }

    private static String trim(Graphics2D g, String s, float maxW, float size, int weight) {
        if (s == null) return "";
        String t = UiText.safe(s);
        g.setFont(uiFont(t, weight, size));
        return trimToWidth(g.getFontMetrics(), t, maxW, true);
    }

    private static String tail(Graphics2D g, String s, float maxW, float size, int weight) {
        if (s == null) return "";
        String t = UiText.safe(s);
        g.setFont(uiFont(t, weight, size));
        if (g.getFontMetrics().stringWidth(t) <= maxW) return t;
        String dots = "...";
        float dotsW = g.getFontMetrics().stringWidth(dots);
        int start = 0;
        while (start < t.length()) {
            start++;
            String cand = t.substring(start);
            if (g.getFontMetrics().stringWidth(cand) + dotsW <= maxW) return dots + cand;
        }
        return dots;
    }

    private static void textFit(Graphics2D g, String s, float x, float baseline, float maxW, float size, int weight, int argb) {
        if (s == null || s.isEmpty()) return;
        String t = UiText.safe(s);
        float fs = size;
        float min = Math.min(size, 10.5f);
        g.setFont(uiFont(t, weight, fs));
        while (fs > min && g.getFontMetrics().stringWidth(t) > maxW) {
            fs -= 0.5f;
            g.setFont(uiFont(t, weight, fs));
        }
        if (g.getFontMetrics().stringWidth(t) > maxW) g.setFont(uiFont(t, weight, fs));
        if (g.getFontMetrics().stringWidth(t) > maxW) t = trimToWidth(g.getFontMetrics(), t, maxW, true);
        g.setColor(col(argb));
        g.drawString(t, x, baseline);
    }

    private static void textFitCentered(Graphics2D g, String s, float cx, float baseline, float maxW, float size, int weight, int argb) {
        if (s == null || s.isEmpty()) return;
        String t = UiText.safe(s);
        float fs = size;
        float min = Math.min(size, 10.0f);
        g.setFont(uiFont(t, weight, fs));
        while (fs > min && g.getFontMetrics().stringWidth(t) > maxW) {
            fs -= 0.5f;
            g.setFont(uiFont(t, weight, fs));
        }
        if (g.getFontMetrics().stringWidth(t) > maxW) g.setFont(uiFont(t, weight, fs));
        if (g.getFontMetrics().stringWidth(t) > maxW) t = trimToWidth(g.getFontMetrics(), t, maxW, true);
        float w = g.getFontMetrics().stringWidth(t);
        g.setColor(col(argb));
        g.drawString(t, cx - w / 2f, baseline);
    }

    /** Word-wraps text into lines no wider than maxW and draws up to maxLines lines. */
    private static int paragraph(Graphics2D g, String text, float x, float firstBaseline, float lineH, float maxW, float size, int weight, int argb, int maxLines) {
        if (text == null || text.isEmpty() || maxLines <= 0) return 0;
        String t = UiText.safe(text);
        g.setFont(uiFont(t, weight, size));
        g.setColor(col(argb));
        FontMetrics fm = g.getFontMetrics();
        String[] words = t.split(" ");
        StringBuilder line = new StringBuilder();
        int lines = 0;
        float y = firstBaseline;
        for (String w : words) {
            if (w.isEmpty()) continue;
            String candidate = line.length() == 0 ? w : line + " " + w;
            if (fm.stringWidth(candidate) > maxW && line.length() > 0) {
                g.drawString(trimToWidth(fm, line.toString(), maxW, true), x, y);
                lines++;
                y += lineH;
                if (lines >= maxLines) return lines;
                line.setLength(0);
                line.append(fm.stringWidth(w) > maxW ? trimToWidth(fm, w, maxW, true) : w);
            } else {
                line.setLength(0);
                line.append(fm.stringWidth(candidate) > maxW ? trimToWidth(fm, candidate, maxW, true) : candidate);
            }
        }
        if (line.length() > 0 && lines < maxLines) {
            g.drawString(trimToWidth(fm, line.toString(), maxW, true), x, y);
            lines++;
        }
        return lines;
    }

    /** One line of wrapped paragraph preview (returns the first line trimmed to maxW). */
    private static String firstLine(Graphics2D g, String text, float maxW, float size, int weight) {
        if (text == null || text.isEmpty()) return "";
        return trim(g, text, maxW, size, weight);
    }

    /** Word-wraps text into at most maxLines lines (ellipsis when content does not fit). */
    private static List<String> wrapLines(Graphics2D g, String text, float maxW, float size, int weight, int maxLines) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty() || maxLines <= 0) return out;
        String t = UiText.safe(text);
        g.setFont(uiFont(t, weight, size));
        FontMetrics fm = g.getFontMetrics();
        String[] words = t.trim().split("\\s+");
        StringBuilder line = new StringBuilder();
        int idx = 0;
        while (idx < words.length) {
            String w = words[idx];
            if (w.isEmpty()) {
                idx++;
                continue;
            }
            if (fm.stringWidth(w) > maxW) w = trimToWidth(fm, w, maxW, true);
            String cand = line.length() == 0 ? w : line + " " + w;
            if (fm.stringWidth(cand) <= maxW) {
                line.setLength(0);
                line.append(cand);
                idx++;
            } else if (line.length() > 0) {
                out.add(line.toString());
                line.setLength(0);
                if (out.size() >= maxLines) {
                    if (idx < words.length) {
                        out.set(out.size() - 1, trimToWidth(fm, out.get(out.size() - 1) + "...", maxW, true));
                    }
                    return out;
                }
            } else {
                out.add(w);
                idx++;
                if (out.size() >= maxLines) {
                    if (idx < words.length) out.set(out.size() - 1, trimToWidth(fm, w + "...", maxW, true));
                    return out;
                }
            }
        }
        if (line.length() > 0 && out.size() < maxLines) out.add(line.toString());
        return out;
    }

    private static void drawLines(Graphics2D g, List<String> lines, float x, float firstBaseline, float lineH, float size, int weight, int argb) {
        if (lines == null || lines.isEmpty()) return;
        g.setColor(col(argb));
        float y = firstBaseline;
        for (String raw : lines) {
            String t = UiText.safe(raw);
            g.setFont(uiFont(t, weight, size));
            g.drawString(t, x, y);
            y += lineH;
        }
    }

    private static void toggle(Graphics2D g, float x, float y, boolean on, boolean hovered, int accent, int accentLight) {
        int track = on ? (hovered ? accentLight : accent) : (hovered ? 0xFF3A3A48 : Theme.TRACK_OFF);
        box(g, x, y, 40f, 22f, 11f, track);
        box(g, x + (on ? 20f : 2f), y + 2f, 18f, 18f, 9f, on ? Theme.BG : Theme.KNOB_OFF);
    }

    private static void drawButton(Graphics2D g, float x, float y, float w, float h, String label, boolean hovered, boolean primary, boolean danger, int accent, int accentLight) {
        drawButtonIcon(g, x, y, w, h, label, 0, hovered, primary, danger, accent, accentLight);
    }

    /** Button with optional vector icon: 0 none, 1 folder, 2 refresh, 3 back chevron. */
    private static void drawButtonIcon(Graphics2D g, float x, float y, float w, float h, String label, int icon, boolean hovered, boolean primary, boolean danger, int accent, int accentLight) {
        float radius = Math.min(h / 2f, 13f);
        int textColor;
        if (primary) {
            box(g, x, y, w, h, radius, hovered ? accentLight : accent);
            textColor = Theme.BG;
        } else if (danger) {
            box(g, x, y, w, h, radius, hovered ? 0xFF3A2028 : Theme.CARD_ON);
            frame(g, x + 0.5f, y + 0.5f, w - 1f, h - 1f, radius, 1.1f, hovered ? Theme.RED : 0xFF4A2A34);
            textColor = hovered ? 0xFFFFB3B3 : 0xFFE9A0A8;
        } else {
            box(g, x, y, w, h, radius, hovered ? Theme.BOX_HOVER : Theme.CARD_ON);
            frame(g, x + 0.5f, y + 0.5f, w - 1f, h - 1f, radius, 1.1f, hovered ? accent : Theme.CARDLINE);
            textColor = hovered ? accentLight : Theme.TEXT;
        }
        float baseline = y + h / 2f + 4.4f;
        if (icon != 0) {
            int ic = primary ? Theme.BG : textColor;
            float cy = y + h / 2f;
            switch (icon) {
                case 1 -> UiIcons.drawFolder(g, x + 20f, cy, 15f, ic);
                case 2 -> UiIcons.drawRefresh(g, x + 20f, cy, 15f, ic);
                case 3 -> UiIcons.drawChevron(g, x + 20f, cy, 12f, ic, true);
                default -> {
                }
            }
            textFit(g, label, x + 34f, baseline, w - 42f, 12.8f, 2, textColor);
        } else {
            textFitCentered(g, label, x + w / 2f, baseline, w - 16f, 12.8f, 2, textColor);
        }
    }

    // ------------------------------------------------------------------ layout helpers

    private void updateLayout() {
        float scaleW = this.width * 0.90f / (float) BASE_W;
        float scaleH = this.height * 0.90f / (float) BASE_H;
        float scale = Math.max(0.22f, Math.min(1.0f, Math.min(scaleW, scaleH)));
        this.panelW = Math.max(260, Math.round(BASE_W * scale));
        this.panelH = Math.max(160, Math.round(BASE_H * scale));
        this.panelX = (this.width - this.panelW) / 2;
        this.panelY = (this.height - this.panelH) / 2;
    }

    private float toBaseX(double mouseX) {
        return (float) ((mouseX - this.panelX) * (double) BASE_W / Math.max(1, this.panelW));
    }

    private float toBaseY(double mouseY) {
        return (float) ((mouseY - this.panelY) * (double) BASE_H / Math.max(1, this.panelH));
    }

    private static float cardX(int col) {
        return CONTENT_X + col * COL_STEP;
    }

    private static float cardY(int row) {
        return GRID_Y + row * ROW_STEP;
    }

    private boolean searchActive() {
        return !searchText.isEmpty();
    }

    private boolean inGridMode() {
        if (searchActive()) return true;
        if (activeTab == SettingDefs.TAB_CLIPS || activeTab == SettingDefs.TAB_ABOUT) return false;
        if (activeTab == SettingDefs.TAB_ROLLBACK && view == VIEW_SNAPSHOTS) return false;
        return true;
    }

    private List<Setting> visibleSettings() {
        if (searchActive()) return searchResults;
        if (activeTab >= 0 && activeTab < TAB_COUNT) return byTab[activeTab];
        return List.of();
    }

    private int maxGridScroll() {
        int n = visibleSettings().size();
        int rowsTotal = (n + 1) / 2;
        return Math.max(0, rowsTotal - VISIBLE_ROWS);
    }

    private int maxClipsScroll() {
        return Math.max(0, clips.size() - VISIBLE_ROWS);
    }

    private int maxSnapScroll() {
        return Math.max(0, RollbackManager.get().count() - VISIBLE_ROWS);
    }

    private void clampScrolls() {
        if (inGridMode()) gridScroll = MathHelper.clamp(gridScroll, 0, maxGridScroll());
        clipsScroll = MathHelper.clamp(clipsScroll, 0, maxClipsScroll());
        snapScroll = MathHelper.clamp(snapScroll, 0, maxSnapScroll());
    }

    private String tabLabel(int tab) {
        if (tab < 0 || tab >= TAB_COUNT) return "";
        return Lang.trOr("rr.tab." + SettingDefs.TAB_IDS[tab], SettingDefs.TAB_FALLBACKS[MathHelper.clamp(tab, 0, SettingDefs.TAB_FALLBACKS.length - 1)]);
    }

    private String tabHint() {
        if (searchActive()) return Lang.tr("rr.ui.hint_search", searchResults.size());
        if (activeTab == SettingDefs.TAB_ROLLBACK && view == VIEW_SNAPSHOTS) return Lang.tr("rr.hint.snapshots");
        return Lang.trOr("rr.hint.tab." + SettingDefs.TAB_IDS[activeTab], "");
    }

    private String headerTitle() {
        if (searchActive()) return Lang.tr("rr.ui.search_title", searchResults.size());
        if (activeTab == SettingDefs.TAB_ROLLBACK && view == VIEW_SNAPSHOTS) return Lang.tr("rr.ui.snapshots_title");
        return tabLabel(activeTab);
    }

    // ------------------------------------------------------------------ texture

    private boolean ensureTexture(int w, int h) {
        if (this.texture != null && this.texW == w && this.texH == h) return false;
        if (this.texture != null) {
            try {
                this.texture.close();
            } catch (Throwable ignored) {
            }
        }
        this.texW = w;
        this.texH = h;
        this.canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        this.nativeImage = new NativeImage(NativeImage.Format.RGBA, w, h, false);
        LinearTexture tex = new LinearTexture("Replay & Rollback UI", this.nativeImage);
        this.texture = tex;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null) {
            client.getTextureManager().registerTexture(PANEL_TEX, tex);
        }
        return true;
    }

    // ------------------------------------------------------------------ hit testing

    private Setting settingAt(float bx, float by) {
        if (!inGridMode()) return null;
        if (bx < CONTENT_X || bx >= CONTENT_X + CONTENT_W) return null;
        if (by < GRID_Y || by >= GRID_Y + VISIBLE_ROWS * ROW_STEP) return null;
        int col = bx >= CONTENT_X + COL_STEP ? 1 : 0;
        int row = (int) ((by - GRID_Y) / ROW_STEP);
        if (row < 0 || row >= VISIBLE_ROWS) return null;
        float lx = bx - cardX(col);
        float ly = by - cardY(row);
        if (lx < 0f || lx > CARD_W || ly < 0f || ly > CARD_H) return null;
        int idx = (gridScroll + row) * 2 + col;
        List<Setting> list = visibleSettings();
        return idx >= 0 && idx < list.size() ? list.get(idx) : null;
    }

    private int hit(float x, float y) {
        if (x < 0f || x >= BASE_W || y < 0f || y >= BASE_H) return -1;
        // Bottom navigation dock.
        if (x >= DOCK_X && x <= DOCK_X + DOCK_W && y >= DOCK_Y && y <= DOCK_Y + DOCK_H) {
            int slot = MathHelper.clamp((int) ((x - DOCK_X) / DOCK_TAB_W), 0, TAB_COUNT - 1);
            return HIT_TAB_BASE + TAB_ORDER[slot];
        }
        // Header: language shortcut, search box, clear button and close.
        if (x >= LANG_X && x <= LANG_X + LANG_W && y >= LANG_Y && y <= LANG_Y + LANG_H) return HIT_LANG;
        if (x >= SEARCH_X && x <= SEARCH_X + SEARCH_W && y >= SEARCH_Y && y <= SEARCH_Y + SEARCH_H) {
            if (!searchText.isEmpty() && x >= SEARCH_X + SEARCH_W - 34f) return HIT_SEARCH_CLEAR;
            return HIT_SEARCH;
        }
        float cdx = x - CLOSE_X, cdy = y - CLOSE_Y;
        if (cdx * cdx + cdy * cdy <= 17f * 17f) return HIT_CLOSE;

        // Scrollbar gutter (kept outside the card/list column so it never covers controls).
        if (x >= SCROLLBAR_X - 6f && x <= 1038f && y >= GRID_Y - 4f && y <= GRID_Y + SCROLLBAR_H + 20f) {
            if (currentMaxScroll() > 0) return HIT_GRID_SCROLL;
        }

        if (searchActive()) return keyResetHit(x, y);
        if (activeTab == SettingDefs.TAB_CLIPS) {
            if (y >= 82f && y <= 112f) {
                if (x >= CONTENT_X && x <= CONTENT_X + 128f) return HIT_CLIPS_FOLDER;
                if (x >= CONTENT_X + 136f && x <= CONTENT_X + 228f) return HIT_CLIPS_REFRESH;
            }
            if (x >= CONTENT_X && x <= CONTENT_X + CONTENT_W) {
                for (int i = 0; i < VISIBLE_ROWS; i++) {
                    int idx = clipsScroll + i;
                    if (idx >= clips.size()) break;
                    float ry = LIST_Y + i * LIST_STEP;
                    if (y < ry || y > ry + ROW_H) continue;
                    float lx = x - CONTENT_X;
                    int btn = 4;
                    if (lx >= 692f && lx <= 776f) btn = 0;
                    else if (lx >= 782f && lx <= 850f) btn = 1;
                    else if (lx >= 856f && lx <= 888f) btn = 2;
                    else if (lx >= 894f && lx <= 980f) btn = 3;
                    return HIT_CLIP_BASE + idx * 5 + btn;
                }
            }
            return -1;
        }
        if (activeTab == SettingDefs.TAB_ROLLBACK && view == VIEW_SNAPSHOTS) {
            if (x >= CONTENT_X && x <= CONTENT_X + 108f && y >= 82f && y <= 112f) return HIT_BACK;
            if (x >= CONTENT_X && x <= CONTENT_X + CONTENT_W) {
                int count = RollbackManager.get().count();
                for (int i = 0; i < VISIBLE_ROWS; i++) {
                    int idx = snapScroll + i;
                    if (idx >= count) break;
                    float ry = LIST_Y + i * LIST_STEP;
                    if (y < ry || y > ry + ROW_H) continue;
                    float lx = x - CONTENT_X;
                    if (lx >= 760f && lx <= 864f) return HIT_SNAP_BASE + idx * 2;
                    if (lx >= 872f && lx <= 964f) return HIT_SNAP_BASE + idx * 2 + 1;
                }
            }
            return -1;
        }
        if (activeTab == SettingDefs.TAB_ABOUT) {
            if (y >= 456f && y <= 500f) {
                if (x >= CONTENT_X && x <= CONTENT_X + 176f) return HIT_ABOUT_FOLDER;
                if (x >= CONTENT_X + 188f && x <= CONTENT_X + 352f) return HIT_ABOUT_CHECK;
            }
            return -1;
        }
        return keyResetHit(x, y);
    }

    private int currentMaxScroll() {
        if (inGridMode()) return maxGridScroll();
        if (activeTab == SettingDefs.TAB_CLIPS) return maxClipsScroll();
        if (activeTab == SettingDefs.TAB_ROLLBACK && view == VIEW_SNAPSHOTS) return maxSnapScroll();
        return 0;
    }

    private int keyResetHit(float x, float y) {
        if (!inGridMode()) return -1;
        Setting s = settingAt(x, y);
        if (s == null || s.type != Setting.Type.KEY || s.keyAction < 0) return -1;
        int col = x >= CONTENT_X + COL_STEP ? 1 : 0;
        int row = (int) ((y - GRID_Y) / ROW_STEP);
        float lx = x - cardX(col);
        float ly = y - cardY(row);
        if (lx >= KEY_RESET_X && lx <= KEY_RESET_X + KEY_RESET_W && ly >= KEY_ROW2_Y && ly <= KEY_ROW2_Y + KEY_ROW2_H) {
            return HIT_KEY_RESET_BASE + s.keyAction;
        }
        return -1;
    }

    // ------------------------------------------------------------------ render loop

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float deltaTicks) {
        // Dark floating panel over the live game image; no dim layer.
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float deltaTicks) {
        this.updateLayout();
        clampScrolls();
        refreshClipsIfStale();
        MinecraftClient client = MinecraftClient.getInstance();
        int guiScale = client != null && client.getWindow() != null ? Math.max(1, client.getWindow().getScaleFactor()) : 1;
        double pixelScale = Math.min(2.0, Math.max(0.5, (double) this.panelW * guiScale / (double) BASE_W));
        int wantW = Math.max(470, (int) Math.round(BASE_W * pixelScale));
        int wantH = Math.max(300, (int) Math.round(BASE_H * pixelScale));
        if (this.ensureTexture(wantW, wantH)) this.dirty = true;

        float bx = toBaseX(mouseX), by = toBaseY(mouseY);
        int hit = hit(bx, by);
        if (hit != this.hoverId) {
            this.hoverId = hit;
            this.dirty = true;
        }
        Setting hs = settingAt(bx, by);
        if (hs != this.hoverSetting) {
            this.hoverSetting = hs;
            this.dirty = true;
        }
        long now = System.currentTimeMillis();
        boolean fast = RecordingManager.get().video().state() != VideoRecorder.State.IDLE
                || RecordingManager.get().isSavingRing()
                || ConfigManager.get().replayEnabled
                || this.capturingKey != null
                || this.searchFocused
                || this.draggingSetting != null
                || this.draggingScroll;
        long interval = fast ? 300L : 900L;
        boolean live = now - this.lastPaint > interval;
        if (this.dirty || live) {
            try {
                this.renderPanel();
            } catch (Throwable t) {
                if (!this.paintErrorLogged) {
                    this.paintErrorLogged = true;
                    LOGGER.error("[ReplayRollback] Menu paint failed; keeping the last good frame", t);
                }
            }
            this.dirty = false;
            this.lastPaint = now;
        }
        RenderCompat.drawPanel(context, PANEL_TEX, this.panelX, this.panelY, this.panelW, this.panelH, this.texW, this.texH);
    }

    private void renderPanel() {
        Graphics2D g = this.canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.scale((double) this.texW / (double) BASE_W, (double) this.texH / (double) BASE_H);
        java.awt.Composite old = g.getComposite();
        g.setComposite(java.awt.AlphaComposite.Clear);
        g.fillRect(0, 0, BASE_W, BASE_H);
        g.setComposite(old);
        try {
            this.paintUi(g);
        } finally {
            g.dispose();
        }

        int[] pixels = ((DataBufferInt) this.canvas.getRaster().getDataBuffer()).getData();
        TexUpload.uploadArgb(this.nativeImage, pixels, this.texW, this.texH);
        this.texture.upload();
    }

    // ------------------------------------------------------------------ painting: frame, sidebar, header

    private void paintUi(Graphics2D g) {
        ModConfig cfg = ConfigManager.get();
        int accent = Theme.accent(cfg.accent);
        int accentLight = Theme.accentLight(cfg.accent);
        int accentDark = Theme.accentDark(cfg.accent);

        box(g, 0f, 0f, BASE_W, BASE_H, PANEL_RADIUS, Theme.BG);
        frame(g, 0.6f, 0.6f, BASE_W - 1.2f, BASE_H - 1.2f, PANEL_RADIUS - 0.6f, 1.2f, 0xFF1F1F29);

        paintHeader(g, cfg, accent, accentLight);

        if (searchActive()) {
            paintGrid(g, cfg, searchResults, accent, accentLight, accentDark);
        } else if (activeTab == SettingDefs.TAB_CLIPS) {
            paintClips(g, cfg, accent, accentLight);
        } else if (activeTab == SettingDefs.TAB_ABOUT) {
            paintAbout(g, cfg, accent, accentLight);
        } else if (activeTab == SettingDefs.TAB_ROLLBACK && view == VIEW_SNAPSHOTS) {
            paintSnapshots(g, cfg, accent, accentLight);
        } else {
            paintGrid(g, cfg, byTab[activeTab], accent, accentLight, accentDark);
        }
        paintDock(g, cfg, accent, accentLight);
    }

    private void paintDock(Graphics2D g, ModConfig cfg, int accent, int accentLight) {
        // Floating bottom navigation dock.
        box(g, DOCK_X, DOCK_Y + 3f, DOCK_W, DOCK_H, DOCK_RADIUS, 0x66000000);
        box(g, DOCK_X, DOCK_Y, DOCK_W, DOCK_H, DOCK_RADIUS, 0xFF15151E);
        frame(g, DOCK_X + 0.5f, DOCK_Y + 0.5f, DOCK_W - 1f, DOCK_H - 1f, DOCK_RADIUS - 0.5f, 1.2f, 0xFF2A2A37);
        box(g, DOCK_X + 24f, DOCK_Y + 1.4f, DOCK_W - 48f, 1f, 0.5f, 0x22FFFFFF);
        for (int slot = 0; slot < TAB_COUNT; slot++) {
            int tab = TAB_ORDER[slot];
            float cx = DOCK_X + DOCK_TAB_W * (slot + 0.5f);
            boolean active = this.activeTab == tab && !searchActive();
            boolean hovered = this.hoverId == HIT_TAB_BASE + tab;
            float px = cx - DOCK_PILL_W / 2f, py = DOCK_Y + 8f;
            if (active) {
                box(g, px, py, DOCK_PILL_W, DOCK_PILL_H, 18f, Theme.mix(0xFF1A1A25, accent, 0.22f));
                frame(g, px + 0.5f, py + 0.5f, DOCK_PILL_W - 1f, DOCK_PILL_H - 1f, 17.5f, 1.2f, Theme.withAlpha(accent, 160));
                box(g, cx - 10f, py + 3f, 20f, 2.5f, 1.25f, accentLight);
            } else if (hovered) {
                box(g, px, py, DOCK_PILL_W, DOCK_PILL_H, 18f, Theme.CARD_HOVER);
                frame(g, px + 0.5f, py + 0.5f, DOCK_PILL_W - 1f, DOCK_PILL_H - 1f, 17.5f, 1.1f, Theme.withAlpha(accent, 90));
            }
            int iconColor = active ? accentLight : (hovered ? accentLight : Theme.MUTED);
            UiIcons.draw(g, tab, cx, DOCK_Y + 28f, 19f, iconColor);
            textFitCentered(g, tabLabel(tab), cx, DOCK_Y + 55f, DOCK_TAB_W - 4f, 10.6f, 2,
                    active ? Theme.WHITE : (hovered ? accentLight : Theme.MUTED));
        }
    }

    private void paintHeader(Graphics2D g, ModConfig cfg, int accent, int accentLight) {
        // Brand mark + live status.
        circle(g, 42f, 38f, 16f, accent);
        UiIcons.draw(g, 1, 42f, 38f, 18f, Theme.BG);
        textFit(g, "Replay & Rollback", 66f, 34f, 174f, 14.5f, 2, Theme.WHITE);

        RecordingManager rm = RecordingManager.get();
        VideoRecorder video = rm.video();
        int dotColor;
        String status;
        int statusColor;
        boolean pulse = false;
        if (video.state() == VideoRecorder.State.RECORDING) {
            dotColor = Theme.RED;
            status = Lang.tr("rr.status.rec", Lang.duration(video.elapsedMs()));
            statusColor = 0xFFFFB0B0;
            pulse = true;
        } else if (video.state() == VideoRecorder.State.STOPPING || rm.isSavingRing()) {
            dotColor = accent;
            status = Lang.tr("rr.ui.saving");
            statusColor = accentLight;
            pulse = true;
        } else if (cfg.replayEnabled) {
            dotColor = accent;
            status = Lang.tr("rr.ui.buffer_status", Lang.durationShort(rm.ring().spanAgainst(System.currentTimeMillis())), cfg.replaySeconds);
            statusColor = accentLight;
        } else {
            dotColor = Theme.DIM;
            status = Lang.tr("rr.status.idle");
            statusColor = Theme.MUTED;
        }
        if (cfg.audioMode != null && !"off".equals(cfg.audioMode)) {
            String audioTag = Lang.tr("system".equals(cfg.audioMode) ? "rr.ui.audio_pc_short"
                    : ("mic".equals(cfg.audioMode) ? "rr.ui.audio_mic_short" : "rr.ui.audio_device_short"));
            status = status + "  ·  " + audioTag;
        }
        int dotAlpha = 255;
        if (pulse) dotAlpha = (int) Math.round(130 + 120 * (0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 180.0)));
        circle(g, 68f, 51f, 3.4f, Theme.withAlpha(dotColor, dotAlpha));
        textFit(g, status, 77f, 55f, 164f, 11.3f, 2, statusColor);

        // Divider then page title + hint.
        box(g, 250f, 20f, 1f, 38f, 0f, Theme.LINE);
        float titleX = 266f;
        float titleMax = LANG_X - titleX - 12f;
        textFit(g, headerTitle(), titleX, 36f, titleMax, 21f, 2, Theme.WHITE);
        textFit(g, tabHint(), titleX, 54f, titleMax, 11.5f, 1, Theme.DIM);

        // Instant language switch (RU <-> EN); AUTO is available in the Look tab.
        boolean lh = this.hoverId == HIT_LANG;
        box(g, LANG_X, LANG_Y, LANG_W, LANG_H, 17f, lh ? Theme.CARD_HOVER : Theme.CARD_ON);
        frame(g, LANG_X + 0.5f, LANG_Y + 0.5f, LANG_W - 1f, LANG_H - 1f, 16.5f, 1.1f, lh ? Theme.withAlpha(accent, 150) : Theme.CARDLINE);
        textFitCentered(g, Lang.isRussian() ? "RU" : "EN", LANG_X + LANG_W / 2f, LANG_Y + 21.5f, LANG_W - 8f, 12.5f, 2, lh ? accentLight : Theme.TEXT);

        // Search box.
        boolean sf = this.searchFocused;
        boolean sh = this.hoverId == HIT_SEARCH || this.hoverId == HIT_SEARCH_CLEAR;
        box(g, SEARCH_X, SEARCH_Y, SEARCH_W, SEARCH_H, 17f, sf ? Theme.FIELD_BG : (sh ? Theme.CARD_HOVER : Theme.CARD_ON));
        if (sf) frame(g, SEARCH_X + 0.5f, SEARCH_Y + 0.5f, SEARCH_W - 1f, SEARCH_H - 1f, 16.5f, 1.2f, accent);
        else frame(g, SEARCH_X + 0.5f, SEARCH_Y + 0.5f, SEARCH_W - 1f, SEARCH_H - 1f, 16.5f, 1.1f, Theme.CARDLINE);
        UiIcons.drawSearch(g, SEARCH_X + 21f, SEARCH_Y + 17f, 14f, sf ? accentLight : Theme.MUTED);
        float textX = SEARCH_X + 36f;
        boolean empty = this.searchText.isEmpty();
        if (empty) {
            textFit(g, Lang.tr("rr.ui.search_placeholder"), textX, SEARCH_Y + 21.5f, SEARCH_W - 52f, 12.5f, 1, Theme.DIM);
        } else {
            String visible = tail(g, this.searchText, SEARCH_W - 76f, 13f, 1);
            text(g, visible, textX, SEARCH_Y + 21.5f, 13f, 1, Theme.TEXT);
            textX += textWidth(g, visible, 13f, 1);
        }
        if (sf && blink()) {
            box(g, textX + 2f, SEARCH_Y + 9f, 1.5f, 16f, 0.7f, accentLight);
        }
        if (!empty) {
            boolean ch = this.hoverId == HIT_SEARCH_CLEAR;
            float cx = SEARCH_X + SEARCH_W - 18f, cy = SEARCH_Y + SEARCH_H / 2f;
            if (ch) circle(g, cx, cy, 10f, Theme.CARD_HOVER);
            UiIcons.drawClose(g, cx, cy, 12f, ch ? accentLight : Theme.MUTED);
        }

        // Close button.
        boolean ch = this.hoverId == HIT_CLOSE;
        if (ch) circle(g, CLOSE_X, CLOSE_Y, 16f, Theme.CARD_HOVER);
        UiIcons.drawClose(g, CLOSE_X, CLOSE_Y, 15f, ch ? accentLight : Theme.MUTED);
    }

    // ------------------------------------------------------------------ painting: card grid

    private void paintGrid(Graphics2D g, ModConfig cfg, List<Setting> list, int accent, int accentLight, int accentDark) {
        if (list.isEmpty()) {
            if (searchActive()) {
                UiIcons.drawSearch(g, CONTENT_X + CONTENT_W / 2f, 236f, 36f, Theme.DIM);
                textFitCentered(g, Lang.tr("rr.ui.nothing_found"), CONTENT_X + CONTENT_W / 2f, 290f, CONTENT_W - 40f, 19f, 2, Theme.MUTED);
                textFitCentered(g, Lang.tr("rr.ui.nothing_found_hint"), CONTENT_X + CONTENT_W / 2f, 314f, CONTENT_W - 40f, 13.5f, 1, Theme.DIM);
            } else {
                textFitCentered(g, Lang.tr("rr.ui.nothing_found"), CONTENT_X + CONTENT_W / 2f, 260f, CONTENT_W - 40f, 18f, 2, Theme.MUTED);
            }
            return;
        }
        int maxScroll = Math.max(0, (list.size() + 1) / 2 - VISIBLE_ROWS);
        int scroll = MathHelper.clamp(this.gridScroll, 0, maxScroll);
        for (int slot = 0; slot < VISIBLE_CARDS; slot++) {
            int row = slot / 2;
            int col = slot % 2;
            int idx = (scroll + row) * 2 + col;
            if (idx >= list.size()) break;
            Setting s = list.get(idx);
            boolean hovered = this.hoverSetting == s;
            boolean selected = this.selectedSetting == s;
            paintCard(g, s, cardX(col), cardY(row), cfg, accent, accentLight, accentDark, hovered, selected);
        }
        if (maxScroll > 0) {
            int rowsTotal = (list.size() + 1) / 2;
            paintScrollbar(g, GRID_Y, SCROLLBAR_H, scroll, maxScroll, rowsTotal, VISIBLE_ROWS, accent, accentLight);
        }
    }

    private void paintScrollbar(Graphics2D g, float top, float trackH, int scroll, int maxScroll, int totalUnits, int visibleUnits, int accent, int accentLight) {
        box(g, SCROLLBAR_X, top, 6f, trackH, 3f, 0xFF1A1A24);
        if (maxScroll <= 0) return;
        float thumbH = Math.max(34f, trackH * Math.min(1f, visibleUnits / (float) Math.max(visibleUnits, totalUnits)));
        float thumbY = top + (trackH - thumbH) * (scroll / (float) Math.max(1, maxScroll));
        boolean hot = draggingScroll || hoverId == HIT_GRID_SCROLL;
        box(g, SCROLLBAR_X, thumbY, 6f, thumbH, 3f, hot ? accentLight : Theme.MUTED);
        if (hot) box(g, SCROLLBAR_X + 1.5f, thumbY + thumbH * 0.3f, 3f, thumbH * 0.4f, 1.5f, accent);
    }

    private static String formatNumber(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.0001) return String.valueOf((long) Math.rint(v));
        return String.format(Locale.ROOT, "%.2f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private String tipOf(Setting s) {
        String key = s.tooltipKey;
        if (key == null) return "";
        return Lang.trOr(key, s.fallback == null ? "" : s.fallback);
    }

    private String cardTitle(Setting s) {
        String label = Lang.trOr(s.labelKey, s.fallback);
        return searchActive() ? tabLabel(s.tab) + " · " + label : label;
    }

    /**
     * One clean row card: title plus a single control. Full explanations live in the help panel
     * below, so cards never carry tiny truncated preview lines that collide with controls.
     */
    private void paintCard(Graphics2D g, Setting s, float x, float y, ModConfig cfg, int accent, int accentLight, int accentDark, boolean hovered, boolean selected) {
        boolean hot = hovered || this.draggingSetting == s;
        boolean editing = this.editingField == s;
        boolean capturing = this.capturingKey == s;
        boolean focus = hot || selected || editing || capturing;
        int bg = (hot || editing || capturing) ? Theme.CARD_HOVER : (selected ? Theme.mix(Theme.CARD_ON, accent, 0.13f) : Theme.CARD_ON);
        box(g, x, y, CARD_W, CARD_H, CARD_RADIUS, bg);
        if (focus) {
            frame(g, x + 0.5f, y + 0.5f, CARD_W - 1f, CARD_H - 1f, CARD_RADIUS - 0.5f,
                    capturing ? 1.5f : 1.1f, capturing ? Theme.AMBER : (selected || hot ? accent : accentDark));
        } else {
            frame(g, x + 0.5f, y + 0.5f, CARD_W - 1f, CARD_H - 1f, CARD_RADIUS - 0.5f, 1f, 0xFF20202B);
        }
        String title = cardTitle(s);
        switch (s.type) {
            case TOGGLE -> {
                boolean on = s.getter.getAsDouble() > 0.5;
                textFit(g, title, x + SLIDER_MARGIN, y + 40f, CARD_W - SLIDER_MARGIN - 14f - 54f, 16f, 2, on ? Theme.TEXT : Theme.MUTED);
                toggle(g, x + CARD_W - 58f, y + 23f, on, hot, accent, accentLight);
            }
            case SLIDER -> {
                double value = MathHelper.clamp(s.getter.getAsDouble(), s.min, s.max);
                String suffix = s.suffixSupplier != null ? s.suffixSupplier.get() : (s.suffix == null ? "" : s.suffix);
                String val = formatNumber(value) + suffix;
                float vw = Math.min(textWidth(g, val, 14f, 2), 136f);
                textFit(g, title, x + SLIDER_MARGIN, y + 22f, CARD_W - SLIDER_MARGIN * 2f - vw - 12f, 15.5f, 2, Theme.TEXT);
                textFit(g, val, x + CARD_W - SLIDER_MARGIN - vw, y + 22f, vw + 4f, 14f, 2, accentLight);
                float tx = x + SLIDER_MARGIN, ty = y + 40f, th = 4.5f;
                box(g, tx, ty, SLIDER_TRACK_W, th, th / 2f, Theme.SLIDER_BG);
                float t = (float) ((value - s.min) / Math.max(0.0001, s.max - s.min));
                float fillW = Math.max(th, SLIDER_TRACK_W * t);
                box(g, tx, ty, fillW, th, th / 2f, accent);
                float cx = tx + SLIDER_TRACK_W * t;
                float cy = ty + th / 2f;
                // Plain filled round slider thumb.
                circle(g, cx, cy, 5.8f, 0xFFD2D3E2);
                String minText = formatNumber(s.min) + suffix;
                String maxText = formatNumber(s.max) + suffix;
                textFit(g, minText, tx, y + 60.5f, 150f, 10.2f, 1, Theme.DIM);
                float mw = Math.min(textWidth(g, maxText, 10.2f, 1), 150f);
                textFit(g, maxText, x + CARD_W - SLIDER_MARGIN - mw, y + 60.5f, mw + 4f, 10.2f, 1, Theme.DIM);
            }
            case CYCLE -> {
                float bw = 164f, bh = 28f;
                float px = x + CARD_W - 14f - bw;
                textFit(g, title, x + SLIDER_MARGIN, y + 40f, CARD_W - SLIDER_MARGIN - 14f - bw - 10f, 15.5f, 2, Theme.TEXT);
                box(g, px, y + 20f, bw, bh, 14f, hot ? Theme.BOX_HOVER : Theme.BOX);
                if (hot) frame(g, px + 0.5f, y + 20.5f, bw - 1f, bh - 1f, 13.5f, 1.1f, Theme.withAlpha(accent, 150));
                String label = s.cycle == null ? "-" : s.cycle.currentLabel();
                if ("look.accent".equals(s.id)) {
                    circle(g, px + 18f, y + 20f + bh / 2f, 4.5f, accent);
                    textFitCentered(g, label, px + 18f + (bw - 28f) / 2f + 4f, y + 20f + bh / 2f + 4.4f, bw - 48f, 12.5f, 2, accentLight);
                } else {
                    textFitCentered(g, label, px + bw / 2f, y + 20f + bh / 2f + 4.4f, bw - 20f, 12.5f, 2, accentLight);
                }
            }
            case KEY -> {
                textFit(g, title, x + KEY_PILL_X, y + 23.5f, CARD_W - KEY_PILL_X - 18f, 15.5f, 2, Theme.TEXT);
                float px = x + KEY_PILL_X, pw = KEY_PILL_W;
                int code = (int) Math.round(s.getter.getAsDouble());
                int other = s.keyAction >= 0 ? HotkeyManager.conflict(cfg, s.keyAction, code) : -1;
                float ry = y + KEY_ROW2_Y;
                if (capturing) {
                    box(g, px, ry, pw, KEY_ROW2_H, 13f, 0xFF3A3020);
                    frame(g, px + 0.5f, ry + 0.5f, pw - 1f, KEY_ROW2_H - 1f, 12.5f, 1.2f, Theme.AMBER);
                    textFitCentered(g, Lang.tr("rr.ui.press_key"), px + pw / 2f, ry + 16.8f, pw - 18f, 12.5f, 2, Theme.AMBER);
                } else {
                    box(g, px, ry, pw, KEY_ROW2_H, 13f, hot ? Theme.BOX_HOVER : Theme.BOX);
                    int border = other >= 0 ? Theme.withAlpha(Theme.RED, 150) : (hot ? Theme.withAlpha(accent, 150) : Theme.TRACK_OFF);
                    frame(g, px + 0.5f, ry + 0.5f, pw - 1f, KEY_ROW2_H - 1f, 12.5f, 1.1f, border);
                    int keyColor = other >= 0 ? 0xFFFFA8B0 : (code == 0 ? Theme.DIM : accentLight);
                    textFitCentered(g, Lang.keyName(code), px + pw / 2f, ry + 16.8f, pw - 18f, 12.5f, 2, keyColor);
                }
                float rx = x + KEY_RESET_X, rw = KEY_RESET_W;
                boolean rHot = hoverId == HIT_KEY_RESET_BASE + Math.max(0, s.keyAction);
                box(g, rx, ry, rw, KEY_ROW2_H, 13f, rHot ? Theme.BOX_HOVER : Theme.CARD_ON);
                frame(g, rx + 0.5f, ry + 0.5f, rw - 1f, KEY_ROW2_H - 1f, 12.5f, 1.1f, rHot ? accent : Theme.CARDLINE);
                textFitCentered(g, Lang.tr("rr.ui.reset_key"), rx + rw / 2f, ry + 16.5f, rw - 12f, 11.5f, 2, rHot ? accentLight : Theme.TEXT);
                if (other >= 0) {
                    float cx0 = x + KEY_CONFLICT_X, cw = KEY_CONFLICT_W;
                    box(g, cx0, ry, cw, KEY_ROW2_H, 13f, Theme.withAlpha(Theme.RED, 40));
                    frame(g, cx0 + 0.5f, ry + 0.5f, cw - 1f, KEY_ROW2_H - 1f, 12.5f, 1.1f, Theme.withAlpha(Theme.RED, 130));
                    textFitCentered(g, Lang.tr("rr.ui.key_conflict_short"), cx0 + cw / 2f, ry + 16.3f, cw - 10f, 10.5f, 2, 0xFFFFA8B0);
                }
            }
            case TEXT -> {
                textFit(g, title, x + SLIDER_MARGIN, y + 21f, CARD_W - SLIDER_MARGIN * 2f, 13.5f, 2, Theme.MUTED);
                float fx = x + SLIDER_MARGIN, fy = y + 27f, fw = CARD_W - SLIDER_MARGIN * 2f, fh = 27f;
                box(g, fx, fy, fw, fh, 9f, Theme.FIELD_BG);
                if (editing) frame(g, fx + 0.5f, fy + 0.5f, fw - 1f, fh - 1f, 8.5f, 1.1f, accent);
                String value = editing ? this.editBuffer : s.text.get();
                boolean blank = value == null || value.isEmpty();
                String shown = blank ? (editing ? "" : "-") : value;
                shown = tail(g, shown, fw - 16f, 13f, 1);
                text(g, shown, fx + 8f, fy + 18f, 13f, 1, blank ? Theme.DIM : (editing ? Theme.WHITE : Theme.TEXT));
                if (editing && blink()) {
                    float cx = fx + 8f + textWidth(g, shown, 13f, 1) + 1.5f;
                    box(g, cx, fy + 5f, 1.4f, 17f, 0.7f, accentLight);
                }
            }
            case ACTION -> {
                int abg = hot ? (s.danger ? 0xFF33202A : Theme.BOX_HOVER) : (s.danger ? 0xFF1A161D : Theme.CARD_ON);
                int border = s.danger ? (hot ? Theme.RED : 0xFF4A2A34) : (hot ? accent : accentDark);
                box(g, x, y, CARD_W, CARD_H, CARD_RADIUS, abg);
                frame(g, x + 0.6f, y + 0.6f, CARD_W - 1.2f, CARD_H - 1.2f, CARD_RADIUS - 0.6f, 1.2f, border);
                String label = title;
                int labelColor = s.danger ? (hot ? 0xFFFFB3B3 : 0xFFE9A0A8) : (hot ? Theme.WHITE : accentLight);
                if ("rollback.historyList".equals(s.id)) {
                    label = label + "  (" + RollbackManager.get().count() + ")";
                    textFitCentered(g, label, x + CARD_W / 2f - 10f, y + 40f, CARD_W - 64f, 16f, 2, labelColor);
                    UiIcons.drawChevron(g, x + CARD_W - 30f, y + 34f, 12f, accentLight, false);
                } else if ("look.resetConfig".equals(s.id) && System.currentTimeMillis() < resetConfirmDeadline) {
                    textFitCentered(g, Lang.tr("rr.ui.confirm_reset"), x + CARD_W / 2f, y + 40f, CARD_W - 36f, 15.5f, 2, hot ? 0xFFFFB3B3 : Theme.RED);
                } else {
                    textFitCentered(g, label, x + CARD_W / 2f, y + 40f, CARD_W - 36f, 16f, 2, labelColor);
                }
            }
        }
    }

    private boolean blink() {
        return ((System.currentTimeMillis() - this.caretBlinkStart) / 530L) % 2L == 0L;
    }

    // ------------------------------------------------------------------ painting: clips

    private void refreshClips() {
        this.clips = ClipLibrary.list(200);
        this.lastClipsRefresh = System.currentTimeMillis();
    }

    private void refreshClipsIfStale() {
        long now = System.currentTimeMillis();
        long ttl = this.activeTab == SettingDefs.TAB_CLIPS ? 2500L : 6000L;
        if (now - this.lastClipsRefresh > ttl) refreshClips();
    }

    private void drawThumb(Graphics2D g, ClipLibrary.Clip clip, float tx, float ty, float tw, float th, float radius) {
        box(g, tx, ty, tw, th, radius, Theme.FIELD_BG);
        BufferedImage thumb = ClipLibrary.thumbnail(clip);
        Shape oldClip = g.getClip();
        g.setClip(new RoundRectangle2D.Float(tx, ty, tw, th, radius * 2f, radius * 2f));
        if (thumb != null) {
            g.drawImage(thumb, (int) tx, (int) ty, (int) tw, (int) th, null);
        } else {
            UiIcons.draw(g, 4, tx + tw / 2f, ty + th / 2f, 20f, Theme.DIM);
        }
        g.setClip(oldClip);
    }

    private void paintClips(Graphics2D g, ModConfig cfg, int accent, int accentLight) {
        drawButtonIcon(g, CONTENT_X, 82f, 128f, 30f, Lang.tr("rr.clips.open_folder"), 1, this.hoverId == HIT_CLIPS_FOLDER, false, false, accent, accentLight);
        drawButtonIcon(g, CONTENT_X + 136f, 82f, 92f, 30f, Lang.tr("rr.clips.refresh"), 2, this.hoverId == HIT_CLIPS_REFRESH, false, false, accent, accentLight);
        long total = 0;
        for (ClipLibrary.Clip c : clips) total += c.size();
        String summary = Lang.tr("rr.clips.summary", clips.size(), Lang.size(total)) + "  |  " + ClipLibrary.dir().getAbsolutePath();
        textFit(g, summary, CONTENT_X + 244f, 101f, CONTENT_W - 244f, 12f, 1, Theme.MUTED);

        if (clips.isEmpty()) {
            box(g, CONTENT_X, LIST_Y + 4f, CONTENT_W, 242f, 22f, Theme.CARD_OFF);
            frame(g, CONTENT_X + 0.5f, LIST_Y + 4.5f, CONTENT_W - 1f, 241f, 21.5f, 1.1f, 0xFF22222D);
            UiIcons.draw(g, 4, CONTENT_X + CONTENT_W / 2f, LIST_Y + 82f, 44f, Theme.DIM);
            textFitCentered(g, Lang.tr("rr.clips.empty"), CONTENT_X + CONTENT_W / 2f, LIST_Y + 140f, 760f, 19f, 2, Theme.MUTED);
            textFitCentered(g, Lang.tr("rr.clips.empty_hint"), CONTENT_X + CONTENT_W / 2f, LIST_Y + 168f, 860f, 13.5f, 1, Theme.DIM);
            textFitCentered(g, Lang.tr("rr.clips.empty_hint2"), CONTENT_X + CONTENT_W / 2f, LIST_Y + 190f, 860f, 12f, 1, Theme.DIM);
            return;
        }
        int maxScroll = maxClipsScroll();
        int scroll = MathHelper.clamp(this.clipsScroll, 0, maxScroll);
        long now = System.currentTimeMillis();
        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int idx = scroll + i;
            if (idx >= clips.size()) break;
            ClipLibrary.Clip clip = clips.get(idx);
            float y = LIST_Y + i * LIST_STEP;
            int baseId = HIT_CLIP_BASE + idx * 5;
            boolean rowHover = this.hoverId == baseId + 4;
            if (rowHover) {
                box(g, CONTENT_X, y, CONTENT_W, ROW_H, 16f, Theme.mix(Theme.CARD_OFF, accent, 0.10f));
                frame(g, CONTENT_X + 0.5f, y + 0.5f, CONTENT_W - 1f, ROW_H - 1f, 15.5f, 1.1f, Theme.withAlpha(accent, 110));
            } else {
                box(g, CONTENT_X, y, CONTENT_W, ROW_H, 16f, Theme.CARD_OFF);
                frame(g, CONTENT_X + 0.5f, y + 0.5f, CONTENT_W - 1f, ROW_H - 1f, 15.5f, 1.1f, 0xFF22222D);
            }
            drawThumb(g, clip, CONTENT_X + 10f, y + 7f, 84f, 48f, 9f);
            textFit(g, clip.name(), CONTENT_X + 106f, y + 24f, 570f, 15f, 2, Theme.TEXT);
            StringBuilder meta = new StringBuilder();
            meta.append(Lang.size(clip.size())).append("  ·  ").append(Lang.dateTime(clip.modified()));
            if (clip.durationMs() > 0) meta.append("  ·  ").append(Lang.duration(clip.durationMs()));
            else meta.append("  ·  ").append(Lang.tr("rr.clips.unknown_duration"));
            meta.append("  ·  ").append(clip.ownMov() ? "MJPEG" : formatExt(clip.name()));
            if (clip.hasAudio()) meta.append("  ·  ").append(Lang.tr("rr.clips.has_audio"));
            textFit(g, meta.toString(), CONTENT_X + 106f, y + 44f, 570f, 11.8f, 1, Theme.MUTED);

            drawButton(g, CONTENT_X + 692f, y + 17f, 84f, 28f, Lang.tr("rr.clips.watch"), this.hoverId == baseId, false, false, accent, accentLight);
            drawButton(g, CONTENT_X + 782f, y + 17f, 68f, 28f, Lang.tr("rr.clips.edit"), this.hoverId == baseId + 1, false, false, accent, accentLight);
            boolean extHot = this.hoverId == baseId + 2;
            box(g, CONTENT_X + 856f, y + 17f, 32f, 28f, 12f, extHot ? Theme.BOX_HOVER : Theme.CARD_ON);
            frame(g, CONTENT_X + 856.5f, y + 17.5f, 31f, 27f, 11.5f, 1.1f, extHot ? accent : Theme.CARDLINE);
            UiIcons.drawExternal(g, CONTENT_X + 872f, y + 31f, 15f, extHot ? accentLight : Theme.TEXT);
            boolean armed = clip.name().equals(this.deleteArmedName) && now <= this.deleteArmedUntil;
            drawButton(g, CONTENT_X + 894f, y + 17f, 86f, 28f, Lang.tr(armed ? "rr.clips.confirm" : "rr.clips.delete"), armed || this.hoverId == baseId + 3, false, true, accent, accentLight);
        }
        if (maxScroll > 0) {
            paintScrollbar(g, LIST_Y, LIST_SCROLL_H, scroll, maxScroll, clips.size(), VISIBLE_ROWS, accent, accentLight);
        } else {
            box(g, SCROLLBAR_X, LIST_Y, 6f, LIST_SCROLL_H, 3f, 0xFF1A1A23);
        }
    }

    private static String formatExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 && dot + 1 < name.length() ? name.substring(dot + 1).toUpperCase(Locale.ROOT) : "?";
    }

    // ------------------------------------------------------------------ painting: snapshots

    private void paintSnapshots(Graphics2D g, ModConfig cfg, int accent, int accentLight) {
        drawButtonIcon(g, CONTENT_X, 82f, 108f, 30f, Lang.tr("rr.ui.back"), 3, this.hoverId == HIT_BACK, false, false, accent, accentLight);
        List<Snapshot> snaps = RollbackManager.get().listNewestFirst();
        RollbackManager rm = RollbackManager.get();
        String info = Lang.tr("rr.snaps.title", snaps.size()) + "  |  " + Lang.tr("rr.snaps.ticks", rm.tickHistorySize(), rm.tickHistoryCapacity());
        textFit(g, info, CONTENT_X + 122f, 97f, 360f, 13.5f, 2, Theme.TEXT);
        String sub = Lang.tr("rr.snaps.sub", cfg.snapshotIntervalSec, cfg.snapshotHistory);
        textFit(g, sub, CONTENT_X + 122f, 110f, 470f, 10.8f, 1, Theme.DIM);

        // Warning pill stays in the top bar so the list and help panel never overlap it.
        float warnW = 340f;
        float warnX = CONTENT_X + CONTENT_W - warnW;
        box(g, warnX, 82f, warnW, 30f, 15f, Theme.withAlpha(Theme.AMBER, 22));
        frame(g, warnX + 0.5f, 82.5f, warnW - 1f, 29f, 14.5f, 1.1f, Theme.withAlpha(Theme.AMBER, 90));
        textFitCentered(g, Lang.tr("rr.snaps.warning"), warnX + warnW / 2f, 101f, warnW - 24f, 11.5f, 1, Theme.AMBER);

        if (snaps.isEmpty()) {
            box(g, CONTENT_X, LIST_Y + 4f, CONTENT_W, 232f, 22f, Theme.CARD_OFF);
            frame(g, CONTENT_X + 0.5f, LIST_Y + 4.5f, CONTENT_W - 1f, 231f, 21.5f, 1.1f, 0xFF22222D);
            textFitCentered(g, Lang.tr("rr.snaps.empty"), CONTENT_X + CONTENT_W / 2f, LIST_Y + 100f, 760f, 18.5f, 2, Theme.MUTED);
            textFitCentered(g, Lang.tr("rr.snaps.empty_hint"), CONTENT_X + CONTENT_W / 2f, LIST_Y + 130f, 860f, 13.5f, 1, Theme.DIM);
        } else {
            int maxScroll = maxSnapScroll();
            int scroll = MathHelper.clamp(this.snapScroll, 0, maxScroll);
            SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
            long now = System.currentTimeMillis();
            for (int i = 0; i < VISIBLE_ROWS; i++) {
                int idx = scroll + i;
                if (idx >= snaps.size()) break;
                Snapshot s = snaps.get(idx);
                float y = LIST_Y + i * LIST_STEP;
                int baseId = HIT_SNAP_BASE + idx * 2;
                boolean hRoll = this.hoverId == baseId;
                boolean hDel = this.hoverId == baseId + 1;
                box(g, CONTENT_X, y, CONTENT_W, ROW_H, 16f, (hRoll || hDel) ? Theme.CARD_HOVER : Theme.CARD_OFF);
                frame(g, CONTENT_X + 0.5f, y + 0.5f, CONTENT_W - 1f, ROW_H - 1f, 15.5f, 1.1f, (hRoll || hDel) ? Theme.withAlpha(accent, 110) : 0xFF22222D);
                String head = fmt.format(new Date(s.timeMs)) + "  ·  " + Lang.ago(Math.max(0L, now - s.timeMs)) + "  ·  " + Lang.tr(s.manual ? "rr.snap.manual" : "rr.snap.auto");
                textFit(g, head, CONTENT_X + 16f, y + 24f, 730f, 14.5f, 2, Theme.TEXT);
                String meta = String.format(Locale.ROOT, "X %.1f  Y %.1f  Z %.1f  |  %s  |  HP %.1f  |  %s %d  |  %s %d",
                        s.x, s.y, s.z, s.shortDimension(), s.health, Lang.tr("rr.snap.food"), s.food, Lang.tr("rr.snap.slot"), s.slot + 1);
                textFit(g, meta, CONTENT_X + 16f, y + 44f, 730f, 11.8f, 1, Theme.MUTED);
                drawButton(g, CONTENT_X + 760f, y + 17f, 104f, 28f, Lang.tr("rr.snaps.rollback"), hRoll, false, false, accent, accentLight);
                drawButton(g, CONTENT_X + 872f, y + 17f, 92f, 28f, Lang.tr("rr.clips.delete"), hDel, false, true, accent, accentLight);
            }
            if (maxScroll > 0) {
                paintScrollbar(g, LIST_Y, LIST_SCROLL_H, scroll, maxScroll, snaps.size(), VISIBLE_ROWS, accent, accentLight);
            } else {
                box(g, SCROLLBAR_X, LIST_Y, 6f, LIST_SCROLL_H, 3f, 0xFF1A1A23);
            }
        }
    }

    // ------------------------------------------------------------------ painting: about

    private void paintAbout(Graphics2D g, ModConfig cfg, int accent, int accentLight) {
        // Hero card.
        box(g, CONTENT_X, 86f, CONTENT_W, 104f, 22f, Theme.CARD_OFF);
        frame(g, CONTENT_X + 0.5f, 86.5f, CONTENT_W - 1f, 103f, 21.5f, 1.1f, 0xFF22222D);
        circle(g, CONTENT_X + 46f, 138f, 23f, accent);
        UiIcons.draw(g, 0, CONTENT_X + 46f, 138f, 24f, Theme.BG);
        text(g, "Replay & Rollback", CONTENT_X + 84f, 126f, 25f, 2, Theme.WHITE);
        textFit(g, Lang.tr("rr.about.subtitle"), CONTENT_X + 84f, 148f, CONTENT_W - 112f, 13f, 1, Theme.MUTED);
        List<String> heroDesc = wrapLines(g, Lang.tr("rr.about.desc"), CONTENT_W - 112f, 12.5f, 1, 2);
        drawLines(g, heroDesc, CONTENT_X + 84f, 168f, 16f, 12.5f, 1, Theme.TEXT);

        // Feature bullets card.
        float cardY = 204f, cardH = 144f;
        float leftX = CONTENT_X, leftW = 488f, rightX = CONTENT_X + 504f, rightW = 488f;
        box(g, leftX, cardY, leftW, cardH, 20f, Theme.CARD_OFF);
        frame(g, leftX + 0.5f, cardY + 0.5f, leftW - 1f, cardH - 1f, 19.5f, 1.1f, 0xFF22222D);
        text(g, Lang.tr("rr.about.features_title"), leftX + 20f, cardY + 27f, 13.5f, 2, accentLight);
        String[] bullets = {"rr.about.line1", "rr.about.line2", "rr.about.line3", "rr.about.line4"};
        float by = cardY + 50f;
        for (String key : bullets) {
            circle(g, leftX + 24f, by - 4f, 2.6f, accent);
            textFit(g, Lang.tr(key), leftX + 36f, by, leftW - 56f, 12f, 1, Theme.TEXT);
            by += 22f;
        }

        // Tools/audio status card.
        box(g, rightX, cardY, rightW, cardH, 20f, Theme.CARD_OFF);
        frame(g, rightX + 0.5f, cardY + 0.5f, rightW - 1f, cardH - 1f, 19.5f, 1.1f, 0xFF22222D);
        text(g, Lang.tr("rr.about.tools_title"), rightX + 20f, cardY + 27f, 13.5f, 2, accentLight);
        FfmpegFinder.FfmpegInfo info = FfmpegFinder.resolve(false);
        if (info != null) {
            textFit(g, Lang.tr("rr.about.ffmpeg_ok", info.version()), rightX + 20f, cardY + 50f, rightW - 40f, 12.3f, 2, Theme.GREEN);
            textFit(g, info.path(), rightX + 20f, cardY + 68f, rightW - 40f, 11.2f, 1, Theme.MUTED);
            textFit(g, Lang.tr("rr.about.ffmpeg_line"), rightX + 20f, cardY + 85f, rightW - 40f, 11.2f, 1, Theme.MUTED);
        } else if (dev.replayrollback.util.FfmpegInstaller.isRunning()) {
            textFit(g, Lang.tr("rr.about.ffmpeg_installing"), rightX + 20f, cardY + 50f, rightW - 40f, 12.3f, 2, Theme.AMBER);
            textFit(g, Lang.tr("rr.about.ffmpeg_hint1"), rightX + 20f, cardY + 68f, rightW - 40f, 11.2f, 1, Theme.MUTED);
            textFit(g, Lang.tr("rr.about.ffmpeg_hint2"), rightX + 20f, cardY + 85f, rightW - 40f, 11.2f, 1, Theme.MUTED);
        } else {
            textFit(g, Lang.tr("rr.about.ffmpeg_missing"), rightX + 20f, cardY + 50f, rightW - 40f, 12.3f, 2, Theme.AMBER);
            textFit(g, Lang.tr("rr.about.ffmpeg_hint1"), rightX + 20f, cardY + 68f, rightW - 40f, 11.2f, 1, Theme.MUTED);
            textFit(g, Lang.tr("rr.about.ffmpeg_hint2"), rightX + 20f, cardY + 85f, rightW - 40f, 11.2f, 1, Theme.MUTED);
        }
        boolean audioOk = AudioCaptureSession.isSupported();
        textFit(g, Lang.tr(audioOk ? "rr.about.audio_ok" : "rr.about.audio_missing"), rightX + 20f, cardY + 116f, rightW - 40f, 12.2f, 2, audioOk ? Theme.GREEN : Theme.AMBER);

        // Pipeline metrics strip.
        box(g, CONTENT_X, 362f, CONTENT_W, 28f, 14f, Theme.CARD_OFF);
        FrameStats fs = FrameStats.get();
        String perf;
        if (fs.captureIssues() == 0 && fs.encodeFrames() == 0 && fs.videoFrames() == 0) {
            perf = Lang.tr("rr.about.perf_idle");
        } else {
            perf = Lang.tr("rr.about.perf_ok",
                    String.format(Locale.ROOT, "%.3f", fs.avgCaptureIssueMs()),
                    String.format(Locale.ROOT, "%.3f", fs.avgDrainMs()),
                    String.format(Locale.ROOT, "%.2f", fs.avgEncodeMs()),
                    String.format(Locale.ROOT, "%.3f", fs.avgVideoWriteMs()),
                    fs.videoDropped(), fs.ringDropped());
        }
        textFit(g, perf, CONTENT_X + 16f, 380f, CONTENT_W - 32f, 12f, 1, accentLight);

        textFit(g, Lang.tr("rr.about.credits1"), CONTENT_X, 410f, CONTENT_W, 11.5f, 1, Theme.DIM);
        textFit(g, Lang.tr("rr.about.credits2"), CONTENT_X, 426f, CONTENT_W, 11.5f, 1, Theme.DIM);
        textFit(g, Lang.tr("rr.about.credits3"), CONTENT_X, 442f, CONTENT_W, 11.5f, 1, Theme.DIM);

        drawButtonIcon(g, CONTENT_X, 460f, 176f, 34f, Lang.tr("rr.clips.open_folder"), 1, this.hoverId == HIT_ABOUT_FOLDER, false, false, accent, accentLight);
        String aboutFf = info != null ? Lang.tr("rr.opt.record.ffmpegCheck")
                : (dev.replayrollback.util.FfmpegInstaller.isRunning() ? Lang.tr("rr.about.ffmpeg_installing_btn") : Lang.tr("rr.opt.record.ffmpegInstall"));
        drawButton(g, CONTENT_X + 188f, 460f, 164f, 34f, aboutFf, this.hoverId == HIT_ABOUT_CHECK, false, false, accent, accentLight);
    }

    // ------------------------------------------------------------------ actions

    private void updateSearch() {
        this.searchResults.clear();
        String q = this.searchText.trim().toLowerCase(Locale.ROOT);
        if (!q.isEmpty()) {
            for (Setting s : allSettings) {
                String label = Lang.trOr(s.labelKey, s.fallback);
                String tip = tipOf(s);
                String tab = tabLabel(s.tab);
                String hay = (label + " " + tip + " " + s.id + " " + tab + " " + (s.fallback == null ? "" : s.fallback)).toLowerCase(Locale.ROOT);
                if (hay.contains(q)) {
                    this.searchResults.add(s);
                    if (this.searchResults.size() >= 200) break;
                }
            }
        }
        this.gridScroll = 0;
        this.dirty = true;
    }

    private void switchTab(int tab) {
        int next = MathHelper.clamp(tab, 0, TAB_COUNT - 1);
        int old = this.activeTab;
        if (!this.searchText.isEmpty()) {
            this.searchText = "";
            this.searchFocused = false;
            updateSearch();
        }
        this.activeTab = next;
        ConfigManager.get().guiTab = next;
        this.view = VIEW_GRID;
        this.gridScroll = 0;
        this.clipsScroll = 0;
        this.snapScroll = 0;
        this.capturingKey = null;
        this.draggingSetting = null;
        this.draggingScroll = false;
        this.selectedSetting = null;
        this.hoverSetting = null;
        this.hoverId = -1;
        if (editingField != null) finishTextEdit(true);
        if (next == SettingDefs.TAB_CLIPS) refreshClips();
        if (next == SettingDefs.TAB_SOUND) RecordingManager.get().scanLoopbackDevices(false);
        this.dirty = true;
        if (old != next) commitConfig();
    }

    /** Called from the Rollback tab's "Snapshot history" action card. */
    public void openSnapshots() {
        this.activeTab = SettingDefs.TAB_ROLLBACK;
        ConfigManager.get().guiTab = SettingDefs.TAB_ROLLBACK;
        this.view = VIEW_SNAPSHOTS;
        this.snapScroll = 0;
        this.selectedSetting = null;
        this.hoverSetting = null;
        this.dirty = true;
    }

    /** Opens the newest clip in the built-in viewer/editor (or reports that the clip list is empty). */
    public void openLatestClip(boolean edit) {
        refreshClips();
        if (clips.isEmpty()) {
            Notifier.info("rr.clips.empty");
            this.dirty = true;
            return;
        }
        openClip(clips.get(0), edit);
    }

    private void openClip(ClipLibrary.Clip clip, boolean edit) {
        if (this.client != null) {
            this.client.setScreen(new ClipPlayerScreen(this, clip, edit));
        }
    }

    /** Package-private refresh used by the viewer when it returns (same package). */
    void refreshClipsNow() {
        refreshClips();
        this.dirty = true;
    }

    private void commitConfig() {
        ConfigManager.save();
        this.dirty = true;
    }

    private void setSliderFromMouse(Setting s, float baseX, int col) {
        float x1 = cardX(MathHelper.clamp(col, 0, 1)) + SLIDER_MARGIN;
        double t = (baseX - x1) / SLIDER_TRACK_W;
        t = MathHelper.clamp(t, 0.0, 1.0);
        double raw = s.min + t * (s.max - s.min);
        double stepped = s.min + Math.round((raw - s.min) / s.step) * s.step;
        stepped = MathHelper.clamp(stepped, s.min, s.max);
        if (s.setter != null) s.setter.accept(stepped);
        this.dirty = true;
    }

    private void finishTextEdit(boolean commit) {
        Setting s = this.editingField;
        this.editingField = null;
        if (s == null || s.text == null) return;
        if (commit) {
            String value = this.editBuffer == null ? "" : this.editBuffer.trim();
            if (value.length() > s.maxLen) value = value.substring(0, s.maxLen);
            s.text.set(value);
            ConfigManager.save();
        }
        this.editBuffer = "";
        this.dirty = true;
    }

    private int nextCycleIndex(Setting s) {
        int count = s.cycle.count();
        if (count <= 0) return 0;
        if (s.cycleIndex != null) {
            int cur = (int) Math.round(s.cycleIndex.getAsDouble());
            return Math.floorMod(cur + 1, count);
        }
        return 0;
    }

    private void openSearchResult(Setting s) {
        openSearchResultIndex(s);
    }

    private void openSearchResultIndex(Setting s) {
        int tab = MathHelper.clamp(s.tab, 0, TAB_COUNT - 1);
        List<Setting> list = byTab[tab];
        int idx = list.indexOf(s);
        this.searchText = "";
        this.searchFocused = false;
        this.searchResults.clear();
        this.activeTab = tab;
        ConfigManager.get().guiTab = tab;
        this.view = VIEW_GRID;
        this.selectedSetting = s;
        this.hoverSetting = null;
        int row = Math.max(0, idx) / 2;
        int max = Math.max(0, (list.size() + 1) / 2 - VISIBLE_ROWS);
        this.gridScroll = MathHelper.clamp(row - 1, 0, max);
        this.dirty = true;
        commitConfig();
    }

    private void updateScrollFromMouse(float by) {
        if (inGridMode()) {
            int max = maxGridScroll();
            float travel = Math.max(1f, SCROLLBAR_H - CARD_H);
            float t = MathHelper.clamp((by - GRID_Y) / travel, 0f, 1f);
            this.gridScroll = Math.round(t * max);
        } else if (activeTab == SettingDefs.TAB_CLIPS) {
            int max = maxClipsScroll();
            float travel = Math.max(1f, LIST_SCROLL_H - ROW_H);
            float t = MathHelper.clamp((by - LIST_Y) / travel, 0f, 1f);
            this.clipsScroll = Math.round(t * max);
        } else if (activeTab == SettingDefs.TAB_ROLLBACK && view == VIEW_SNAPSHOTS) {
            int max = maxSnapScroll();
            float travel = Math.max(1f, LIST_SCROLL_H - ROW_H);
            float t = MathHelper.clamp((by - LIST_Y) / travel, 0f, 1f);
            this.snapScroll = Math.round(t * max);
        }
        this.dirty = true;
    }


    // ------------------------------------------------------------------ input: mouse

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        int button = click.button();
        if (this.capturingKey != null) {
            if (button >= 0 && button <= 7) {
                setCapturedKey(HotkeyManager.MOUSE_CODE_BASE + button);
            } else {
                this.capturingKey = null;
                this.dirty = true;
            }
            return true;
        }
        float bx = toBaseX(click.x());
        float by = toBaseY(click.y());
        boolean inside = bx >= 0f && bx < BASE_W && by >= 0f && by < BASE_H;
        if (!inside) {
            if (this.editingField != null) finishTextEdit(true);
            if (this.searchFocused) {
                this.searchFocused = false;
                this.dirty = true;
            }
            return super.mouseClicked(click, doubled);
        }
        Setting clicked = settingAt(bx, by);
        if (this.editingField != null && clicked != this.editingField) finishTextEdit(true);
        if (button != 0) return true;
        if (clicked != null && clicked == this.editingField) return true;

        int id = hit(bx, by);
        if (this.searchFocused && id != HIT_SEARCH && id != HIT_SEARCH_CLEAR) {
            this.searchFocused = false;
            this.dirty = true;
        }
        if (id != -1) {
            handleIdClick(id, bx, by);
            return true;
        }
        if (clicked != null) {
            this.selectedSetting = clicked;
            if (searchActive()) {
                openSearchResult(clicked);
                clickSound();
                return true;
            }
            handleSettingClick(clicked, bx, by);
            return true;
        }
        return true;
    }

    private void handleIdClick(int id, float bx, float by) {
        if (id == HIT_SEARCH) {
            this.searchFocused = true;
            this.caretBlinkStart = System.currentTimeMillis();
            this.dirty = true;
            return;
        }
        if (id == HIT_SEARCH_CLEAR) {
            this.searchText = "";
            updateSearch();
            this.caretBlinkStart = System.currentTimeMillis();
            clickSound();
            return;
        }
        if (id == HIT_CLOSE) {
            clickSound();
            close();
            return;
        }
        if (id == HIT_LANG) {
            ModConfig cfg = ConfigManager.get();
            cfg.langMode = Lang.isRussian() ? "en" : "ru";
            clickSound();
            commitConfig();
            return;
        }
        if (id >= HIT_TAB_BASE && id < HIT_TAB_BASE + TAB_COUNT) {
            switchTab(id - HIT_TAB_BASE);
            clickSound();
            return;
        }
        if (id == HIT_GRID_SCROLL) {
            this.draggingScroll = true;
            updateScrollFromMouse(by);
            return;
        }
        if (id >= HIT_KEY_RESET_BASE && id < HIT_KEY_RESET_BASE + HotkeyManager.ACTION_COUNT) {
            int action = id - HIT_KEY_RESET_BASE;
            HotkeyManager.resetKey(ConfigManager.get(), action);
            clickSound();
            commitConfig();
            return;
        }
        handleCustomClick(id, bx);
    }

    private void handleSettingClick(Setting s, float bx, float by) {
        switch (s.type) {
            case TOGGLE -> {
                double cur = s.getter.getAsDouble();
                if (s.setter != null) s.setter.accept(cur > 0.5 ? 0.0 : 1.0);
                clickSound();
                commitConfig();
            }
            case SLIDER -> {
                this.draggingSetting = s;
                this.draggingCol = bx >= CONTENT_X + COL_STEP ? 1 : 0;
                setSliderFromMouse(s, bx, this.draggingCol);
                clickSound();
                this.dirty = true;
            }
            case CYCLE -> {
                if (s.cycle != null && s.cycle.count() > 0) {
                    s.cycle.select(nextCycleIndex(s));
                    clickSound();
                    commitConfig();
                }
            }
            case KEY -> {
                this.capturingKey = s;
                this.caretBlinkStart = System.currentTimeMillis();
                clickSound();
                this.dirty = true;
            }
            case TEXT -> {
                this.editingField = s;
                this.editBuffer = s.text.get() == null ? "" : s.text.get();
                this.editOriginal = this.editBuffer;
                this.searchFocused = false;
                this.caretBlinkStart = System.currentTimeMillis();
                clickSound();
                this.dirty = true;
            }
            case ACTION -> {
                clickSound();
                if (s.screenAction != null) {
                    try {
                        s.screenAction.accept(this);
                    } catch (Throwable t) {
                        Notifier.errorText(t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage()));
                    }
                }
                if (s.action != null) {
                    try {
                        s.action.run();
                    } catch (Throwable t) {
                        Notifier.errorText(t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage()));
                    }
                }
                if ("look.resetConfig".equals(s.id)) this.resetConfirmDeadline = System.currentTimeMillis() + 4000L;
                this.dirty = true;
                this.lastClipsRefresh = 0L;
            }
        }
    }

    private void handleCustomClick(int id, float bx) {
        if (id == HIT_BACK) {
            this.view = VIEW_GRID;
            this.snapScroll = 0;
            clickSound();
            this.dirty = true;
            return;
        }
        if (id == HIT_CLIPS_FOLDER || id == HIT_ABOUT_FOLDER) {
            if (!ClipLibrary.openFolder()) Notifier.error("rr.notify.folder.failed");
            clickSound();
            return;
        }
        if (id == HIT_CLIPS_REFRESH) {
            refreshClips();
            clickSound();
            this.dirty = true;
            return;
        }
        if (id == HIT_ABOUT_CHECK) {
            clickSound();
            FfmpegFinder.FfmpegInfo info = FfmpegFinder.resolve(true);
            if (info == null) dev.replayrollback.util.FfmpegInstaller.installAsync(true);
            else Notifier.success("rr.notify.ffmpeg.found", info.path(), info.version());
            refreshClips();
            this.dirty = true;
            return;
        }
        if (id >= HIT_CLIP_BASE && id < HIT_SNAP_BASE) {
            refreshClipsIfStale();
            int rel = id - HIT_CLIP_BASE;
            int idx = rel / 5;
            int btn = rel % 5;
            if (idx < 0 || idx >= clips.size()) return;
            ClipLibrary.Clip clip = clips.get(idx);
            if (btn == 0 || btn == 4) {
                clickSound();
                openClip(clip, false);
            } else if (btn == 1) {
                clickSound();
                openClip(clip, true);
            } else if (btn == 2) {
                if (!ClipLibrary.openFile(clip.file())) Notifier.error("rr.notify.external.failed", clip.name());
                clickSound();
            } else {
                long now = System.currentTimeMillis();
                if (clip.name().equals(this.deleteArmedName) && now <= this.deleteArmedUntil) {
                    boolean ok = ClipLibrary.delete(clip);
                    this.deleteArmedName = "";
                    refreshClips();
                    if (ok) {
                        clickSound();
                        Notifier.success("rr.notify.clip.deleted", clip.name());
                    } else {
                        Notifier.error("rr.notify.clip.delete_failed", clip.name());
                    }
                    this.dirty = true;
                } else {
                    this.deleteArmedName = clip.name();
                    this.deleteArmedUntil = now + 3500L;
                    this.dirty = true;
                }
            }
            return;
        }
        if (id >= HIT_SNAP_BASE) {
            int rel = id - HIT_SNAP_BASE;
            int idx = rel / 2;
            int btn = rel % 2;
            List<Snapshot> snaps = RollbackManager.get().listNewestFirst();
            if (idx < 0 || idx >= snaps.size()) return;
            Snapshot snap = snaps.get(idx);
            if (btn == 0) {
                RollbackManager.get().rollbackTo(MinecraftClient.getInstance(), snap);
                clickSound();
            } else {
                RollbackManager.get().remove(snap);
                clickSound();
                Notifier.info("rr.notify.snap.removed");
            }
            this.dirty = true;
        }
    }

    @Override
    public boolean mouseDragged(Click click, double offsetX, double offsetY) {
        if (click.button() != 0) return super.mouseDragged(click, offsetX, offsetY);
        float bx = toBaseX(click.x());
        float by = toBaseY(click.y());
        if (this.draggingScroll) {
            updateScrollFromMouse(by);
            return true;
        }
        if (this.draggingSetting != null) {
            setSliderFromMouse(this.draggingSetting, bx, this.draggingCol);
            return true;
        }
        return super.mouseDragged(click, offsetX, offsetY);
    }

    @Override
    public boolean mouseReleased(Click click) {
        if (click.button() == 0) {
            if (this.draggingScroll) {
                this.draggingScroll = false;
                this.dirty = true;
                return true;
            }
            if (this.draggingSetting != null) {
                this.draggingSetting = null;
                clickSound();
                commitConfig();
                return true;
            }
        }
        return super.mouseReleased(click);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (verticalAmount == 0.0) return false;
        float bx = toBaseX(mouseX);
        float by = toBaseY(mouseY);
        if (bx < 0f || bx > BASE_W || by < 0f || by > BASE_H) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        int dir = verticalAmount > 0.0 ? -1 : 1;
        if (inGridMode()) {
            int max = maxGridScroll();
            if (max > 0) {
                this.gridScroll = MathHelper.clamp(this.gridScroll + dir, 0, max);
                this.dirty = true;
            }
            return true;
        }
        if (activeTab == SettingDefs.TAB_CLIPS) {
            int max = maxClipsScroll();
            if (max > 0) {
                this.clipsScroll = MathHelper.clamp(this.clipsScroll + dir, 0, max);
                this.dirty = true;
            }
            return true;
        }
        if (activeTab == SettingDefs.TAB_ROLLBACK && view == VIEW_SNAPSHOTS) {
            int max = maxSnapScroll();
            if (max > 0) {
                this.snapScroll = MathHelper.clamp(this.snapScroll + dir, 0, max);
                this.dirty = true;
            }
            return true;
        }
        return true;
    }

    // ------------------------------------------------------------------ input: keyboard / text

    private void setCapturedKey(int keyCode) {
        if (this.capturingKey == null) return;
        if (this.capturingKey.setter != null) this.capturingKey.setter.accept(keyCode);
        this.capturingKey = null;
        clickSound();
        commitConfig();
    }

    private static boolean isModifierKey(int key) {
        return key == GLFW.GLFW_KEY_LEFT_SHIFT || key == GLFW.GLFW_KEY_RIGHT_SHIFT
                || key == GLFW.GLFW_KEY_LEFT_CONTROL || key == GLFW.GLFW_KEY_RIGHT_CONTROL
                || key == GLFW.GLFW_KEY_LEFT_ALT || key == GLFW.GLFW_KEY_RIGHT_ALT
                || key == GLFW.GLFW_KEY_LEFT_SUPER || key == GLFW.GLFW_KEY_RIGHT_SUPER;
    }

    private void pasteInto(java.util.function.Consumer<String> sink) {
        try {
            MinecraftClient c = MinecraftClient.getInstance();
            if (c == null || c.getWindow() == null) return;
            String s = GLFW.glfwGetClipboardString(c.getWindow().getHandle());
            if (s == null || s.isEmpty()) return;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (cp < 32 || cp == 127) cp = ' ';
                sb.appendCodePoint(cp);
            }
            sink.accept(sb.toString());
        } catch (Throwable ignored) {
        }
    }

    private void scrollCurrentBy(int rows) {
        if (inGridMode()) {
            this.gridScroll = MathHelper.clamp(this.gridScroll + rows, 0, maxGridScroll());
        } else if (activeTab == SettingDefs.TAB_CLIPS) {
            this.clipsScroll = MathHelper.clamp(this.clipsScroll + rows, 0, maxClipsScroll());
        } else if (activeTab == SettingDefs.TAB_ROLLBACK && view == VIEW_SNAPSHOTS) {
            this.snapScroll = MathHelper.clamp(this.snapScroll + rows, 0, maxSnapScroll());
        }
        this.dirty = true;
    }

    @Override
    public boolean keyPressed(KeyInput input) {
        int key = input.key();
        int mods = input.modifiers();
        boolean ctrl = (mods & GLFW.GLFW_MOD_CONTROL) != 0;
        boolean shift = (mods & GLFW.GLFW_MOD_SHIFT) != 0;
        this.slashJustPressed = false;

        // 1. Key capture mode (keyboard keys; mouse buttons are captured in mouseClicked).
        if (this.capturingKey != null) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                // Esc clears the binding ("not assigned") instead of only cancelling capture.
                setCapturedKey(0);
                return true;
            }
            if (isModifierKey(key)) return true;
            if (key == GLFW.GLFW_KEY_BACKSPACE || key == GLFW.GLFW_KEY_DELETE) {
                setCapturedKey(0);
                return true;
            }
            setCapturedKey(key);
            return true;
        }

        // 2. Text field editing.
        if (this.editingField != null) {
            Setting s = this.editingField;
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                finishTextEdit(false);
                return true;
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                finishTextEdit(true);
                clickSound();
                return true;
            }
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                if (!this.editBuffer.isEmpty()) {
                    int cp = this.editBuffer.codePointBefore(this.editBuffer.length());
                    this.editBuffer = this.editBuffer.substring(0, this.editBuffer.length() - Character.charCount(cp));
                }
                this.dirty = true;
                return true;
            }
            if (key == GLFW.GLFW_KEY_DELETE) {
                this.editBuffer = "";
                this.dirty = true;
                return true;
            }
            if (ctrl && key == GLFW.GLFW_KEY_V) {
                pasteInto(str -> {
                    int room = s.maxLen - this.editBuffer.length();
                    if (room > 0) this.editBuffer += str.length() > room ? str.substring(0, room) : str;
                    this.dirty = true;
                });
                return true;
            }
            if (ctrl && key == GLFW.GLFW_KEY_A) {
                this.editBuffer = "";
                this.dirty = true;
                return true;
            }
            return true;
        }

        // 3. Search box editing.
        if (this.searchFocused) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                if (!this.searchText.isEmpty()) {
                    this.searchText = "";
                    updateSearch();
                } else {
                    this.searchFocused = false;
                    this.dirty = true;
                }
                return true;
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                if (!this.searchResults.isEmpty()) {
                    openSearchResultIndex(this.searchResults.get(0));
                    clickSound();
                } else {
                    this.searchFocused = false;
                    this.dirty = true;
                }
                return true;
            }
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                if (!this.searchText.isEmpty()) {
                    int cp = this.searchText.codePointBefore(this.searchText.length());
                    this.searchText = this.searchText.substring(0, this.searchText.length() - Character.charCount(cp));
                    updateSearch();
                }
                return true;
            }
            if (key == GLFW.GLFW_KEY_DELETE) {
                this.searchText = "";
                updateSearch();
                return true;
            }
            if (ctrl && key == GLFW.GLFW_KEY_V) {
                pasteInto(str -> {
                    int room = 48 - this.searchText.length();
                    if (room > 0) this.searchText += str.length() > room ? str.substring(0, room) : str;
                    updateSearch();
                });
                return true;
            }
            return true;
        }

        // 4. Service shortcuts (Esc / Enter / Tab / arrows / PageUp / PageDown / slash for search).
        int menuKey = ConfigManager.get().keyMenu;
        int toggleKey = menuKey > 0 && menuKey < HotkeyManager.MOUSE_CODE_BASE ? menuKey : GLFW.GLFW_KEY_RIGHT_SHIFT;
        if (key != GLFW.GLFW_KEY_ESCAPE && key == toggleKey) {
            close();
            clickSound();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (searchActive()) {
                this.searchText = "";
                updateSearch();
                return true;
            }
            close();
            return true;
        }
        if (key == GLFW.GLFW_KEY_SLASH && !ctrl) {
            this.searchFocused = true;
            this.slashJustPressed = true;
            this.caretBlinkStart = System.currentTimeMillis();
            this.dirty = true;
            return true;
        }
        if (key == GLFW.GLFW_KEY_PAGE_UP) {
            scrollCurrentBy(-VISIBLE_ROWS);
            return true;
        }
        if (key == GLFW.GLFW_KEY_PAGE_DOWN) {
            scrollCurrentBy(VISIBLE_ROWS);
            return true;
        }
        if (key == GLFW.GLFW_KEY_UP) {
            scrollCurrentBy(-1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_DOWN) {
            scrollCurrentBy(1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            int dir = shift ? -1 : 1;
            switchTab(Math.floorMod(this.activeTab + dir, TAB_COUNT));
            clickSound();
            return true;
        }
        return super.keyPressed(input);
    }

    @Override
    public boolean charTyped(CharInput input) {
        int cp = input.codepoint();
        if (this.slashJustPressed) {
            this.slashJustPressed = false;
            if (cp == '/') return true; // '/' only focuses the search box, it is not typed into it
        }
        if (cp < 32 || cp == 127 || cp == 167) return false; // control chars and section sign
        String s = new String(Character.toChars(cp));
        if (this.editingField != null) {
            Setting f = this.editingField;
            if (this.editBuffer.length() < f.maxLen) {
                this.editBuffer += s;
                this.dirty = true;
            }
            return true;
        }
        if (this.searchFocused) {
            if (this.searchText.length() < 48) {
                this.searchText += s;
                updateSearch();
            }
            return true;
        }
        if (this.capturingKey != null) return true;
        return false;
    }

    // ------------------------------------------------------------------ screen lifecycle

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        if (this.editingField != null) finishTextEdit(true);
        ConfigManager.get().guiTab = this.activeTab;
        ConfigManager.save();
        if (this.client != null) {
            this.client.setScreen(this.parent);
        }
    }

    @Override
    public void removed() {
        this.draggingSetting = null;
        this.draggingScroll = false;
        this.capturingKey = null;
        this.editingField = null;
        this.searchFocused = false;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null) client.getTextureManager().destroyTexture(PANEL_TEX);
            else if (this.texture != null) this.texture.close();
        } catch (Throwable ignored) {
        }
        this.texture = null;
        super.removed();
    }

    private void clickSound() {
        if (!ConfigManager.get().clickSound) return;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.getSoundManager() == null) return;
            Object sound = SoundEvents.UI_BUTTON_CLICK;
            PositionedSoundInstance instance = null;
            for (String name : new String[]{"ui", "master"}) {
                for (java.lang.reflect.Method method : PositionedSoundInstance.class.getMethods()) {
                    if (!method.getName().equals(name) || method.getParameterCount() != 2) continue;
                    Class<?> first = method.getParameterTypes()[0];
                    if (!first.isInstance(sound)) continue;
                    if (name.equals("ui") || first.getName().contains("RegistryEntry")) {
                        try {
                            instance = (PositionedSoundInstance) method.invoke(null, sound, 1.0f);
                        } catch (Throwable ignored) {
                        }
                        if (instance != null) break;
                    }
                }
                if (instance != null) break;
            }
            if (instance != null) client.getSoundManager().play(instance);
        } catch (Throwable ignored) {
        }
    }

    private static final class LinearTexture extends NativeImageBackedTexture {
        LinearTexture(String name, NativeImage image) {
            super(() -> name, image);
        }
    }
}
