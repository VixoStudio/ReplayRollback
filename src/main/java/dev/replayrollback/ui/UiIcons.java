package dev.replayrollback.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

/** Small vector icons for the tab bar (drawn with Java2D, so they stay crisp at any scale). */
final class UiIcons {
    private UiIcons() {
    }

    static void draw(Graphics2D g, int tab, float cx, float cy, float s, int color) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(new Color(color, true));
        g2.setStroke(new BasicStroke(Math.max(1.2f, s * 0.15f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float r = s * 0.5f;
        switch (tab) {
            case 0 -> { // Record: filled dot + ring
                g2.fill(new Ellipse2D.Float(cx - r * 0.62f, cy - r * 0.62f, r * 1.24f, r * 1.24f));
                g2.setStroke(new BasicStroke(Math.max(1.1f, s * 0.1f)));
                g2.draw(new Ellipse2D.Float(cx - r * 0.98f, cy - r * 0.98f, r * 1.96f, r * 1.96f));
            }
            case 1 -> { // Replay: circular arrow
                float rr = r * 0.82f;
                g2.draw(new Arc2D.Float(cx - rr, cy - rr, rr * 2, rr * 2, 55, 285, Arc2D.OPEN));
                Path2D head = new Path2D.Float();
                head.moveTo(cx + rr * 0.72f, cy - rr * 0.98f);
                head.lineTo(cx + rr * 1.12f, cy - rr * 0.5f);
                head.lineTo(cx + rr * 0.52f, cy - rr * 0.34f);
                head.closePath();
                g2.fill(head);
            }
            case 2 -> { // Rollback: undo arrow
                Path2D p = new Path2D.Float();
                float rr = r * 0.82f;
                p.moveTo(cx + rr, cy - rr * 0.72f);
                p.lineTo(cx + rr * 0.1f, cy - rr * 0.72f);
                p.append(new Arc2D.Float(cx - rr, cy - rr * 0.72f, rr * 2, rr * 2, 90, -180, Arc2D.OPEN), true);
                p.lineTo(cx + rr * 0.15f, cy + rr * 0.72f);
                g2.draw(p);
                Path2D head = new Path2D.Float();
                head.moveTo(cx - rr * 0.96f, cy - rr * 0.72f);
                head.lineTo(cx - rr * 0.44f, cy - rr * 1.12f);
                head.lineTo(cx - rr * 0.44f, cy - rr * 0.32f);
                head.closePath();
                g2.fill(head);
            }
            case 3 -> { // Keys: keycap
                float q = r * 0.92f;
                g2.draw(new RoundRectangle2D.Float(cx - q, cy - q * 0.86f, q * 2, q * 1.72f, s * 0.28f, s * 0.28f));
                g2.setStroke(new BasicStroke(Math.max(1.1f, s * 0.14f)));
                g2.draw(new Line2D.Float(cx - q * 0.45f, cy + q * 0.86f, cx + q * 0.45f, cy + q * 0.86f));
                g2.fill(new Ellipse2D.Float(cx - s * 0.11f, cy - s * 0.2f, s * 0.22f, s * 0.22f));
            }
            case 4 -> { // Clips: film strip
                float q = r * 0.95f;
                g2.draw(new RoundRectangle2D.Float(cx - q, cy - q * 0.78f, q * 2.0f, q * 1.56f, s * 0.2f, s * 0.2f));
                g2.setStroke(new BasicStroke(Math.max(1.0f, s * 0.11f)));
                g2.fill(new RoundRectangle2D.Float(cx - q * 0.55f, cy - q * 0.36f, q * 0.5f, q * 0.5f, 2f, 2f));
                g2.fill(new RoundRectangle2D.Float(cx + q * 0.05f, cy - q * 0.36f, q * 0.5f, q * 0.5f, 2f, 2f));
                g2.fill(new RoundRectangle2D.Float(cx - q * 0.55f, cy + q * 0.12f, q * 1.1f, q * 0.26f, 2f, 2f));
            }
            case 5 -> { // Look: palette
                float rr = r * 0.92f;
                g2.draw(new Ellipse2D.Float(cx - rr, cy - rr, rr * 2, rr * 2));
                g2.fill(new Ellipse2D.Float(cx - rr * 0.5f, cy - rr * 0.42f, s * 0.19f, s * 0.19f));
                g2.fill(new Ellipse2D.Float(cx + rr * 0.1f, cy - rr * 0.52f, s * 0.19f, s * 0.19f));
                g2.fill(new Ellipse2D.Float(cx - rr * 0.15f, cy + rr * 0.15f, s * 0.19f, s * 0.19f));
            }
            case 6 -> { // About: info
                float rr = r * 0.92f;
                g2.draw(new Ellipse2D.Float(cx - rr, cy - rr, rr * 2, rr * 2));
                g2.setStroke(new BasicStroke(Math.max(1.3f, s * 0.16f)));
                g2.fill(new Ellipse2D.Float(cx - s * 0.1f, cy - r * 0.62f, s * 0.2f, s * 0.2f));
                g2.draw(new Line2D.Float(cx, cy - r * 0.12f, cx, cy + r * 0.52f));
            }
            case 7 -> { // Sound: equalizer bars
                float bw = Math.max(1.6f, s * 0.14f);
                float[] hs = {0.42f, 0.86f, 0.62f, 1.0f, 0.5f};
                for (int i = 0; i < hs.length; i++) {
                    float bx = cx - r * 0.82f + i * s * 0.24f;
                    float bh = s * hs[i] * 0.88f;
                    g2.fill(new RoundRectangle2D.Float(bx, cy - bh / 2f, bw, bh, bw, bw));
                }
            }
            default -> {
            }
        }
        g2.dispose();
    }

    static void drawSearch(Graphics2D g, float cx, float cy, float s, int color) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(new Color(color, true));
        g2.setStroke(new BasicStroke(Math.max(1.3f, s * 0.16f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float r = s * 0.32f;
        g2.draw(new Ellipse2D.Float(cx - s * 0.42f, cy - s * 0.46f, r * 2, r * 2));
        g2.draw(new Line2D.Float(cx + s * 0.1f, cy + s * 0.12f, cx + s * 0.44f, cy + s * 0.46f));
        g2.dispose();
    }

    static void drawPlay(Graphics2D g, float cx, float cy, float s, int color) {
        Path2D p = new Path2D.Float();
        p.moveTo(cx - s * 0.3f, cy - s * 0.42f);
        p.lineTo(cx + s * 0.44f, cy);
        p.lineTo(cx - s * 0.3f, cy + s * 0.42f);
        p.closePath();
        g.setColor(new Color(color, true));
        g.fill(p);
    }

    static void drawClose(Graphics2D g, float cx, float cy, float s, int color) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(new Color(color, true));
        g2.setStroke(new BasicStroke(Math.max(1.3f, s * 0.14f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float d = s * 0.34f;
        g2.draw(new Line2D.Float(cx - d, cy - d, cx + d, cy + d));
        g2.draw(new Line2D.Float(cx + d, cy - d, cx - d, cy + d));
        g2.dispose();
    }

    static void drawInfo(Graphics2D g, float cx, float cy, float s, int color) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(new Color(color, true));
        float r = s * 0.46f;
        g2.setStroke(new BasicStroke(Math.max(1.2f, s * 0.09f)));
        g2.draw(new Ellipse2D.Float(cx - r, cy - r, r * 2, r * 2));
        g2.fill(new Ellipse2D.Float(cx - s * 0.07f, cy - r * 0.62f, s * 0.14f, s * 0.14f));
        g2.setStroke(new BasicStroke(Math.max(1.3f, s * 0.12f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.draw(new Line2D.Float(cx, cy - r * 0.12f, cx, cy + r * 0.55f));
        g2.dispose();
    }

    static void drawChevron(Graphics2D g, float cx, float cy, float s, int color, boolean left) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(new Color(color, true));
        g2.setStroke(new BasicStroke(Math.max(1.4f, s * 0.16f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float d = s * 0.28f * (left ? -1f : 1f);
        g2.draw(new Line2D.Float(cx - d, cy - s * 0.36f, cx + d, cy));
        g2.draw(new Line2D.Float(cx + d, cy, cx - d, cy + s * 0.36f));
        g2.dispose();
    }

    static void drawTrash(Graphics2D g, float cx, float cy, float s, int color) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(new Color(color, true));
        g2.setStroke(new BasicStroke(Math.max(1.2f, s * 0.1f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float w = s * 0.3f, h = s * 0.4f;
        g2.draw(new Line2D.Float(cx - w * 1.35f, cy - h * 0.82f, cx + w * 1.35f, cy - h * 0.82f));
        g2.draw(new Line2D.Float(cx - w * 0.42f, cy - h * 0.82f, cx - w * 0.42f, cy - h * 1.15f));
        g2.draw(new Line2D.Float(cx + w * 0.42f, cy - h * 1.15f, cx + w * 0.42f, cy - h * 0.82f));
        g2.draw(new Line2D.Float(cx - w * 0.42f, cy - h * 0.82f, cx + w * 0.42f, cy - h * 0.82f));
        Path2D p = new Path2D.Float();
        p.moveTo(cx - w, cy - h * 0.7f);
        p.lineTo(cx - w * 0.8f, cy + h);
        p.lineTo(cx + w * 0.8f, cy + h);
        p.lineTo(cx + w, cy - h * 0.7f);
        g2.draw(p);
        g2.draw(new Line2D.Float(cx - w * 0.25f, cy - h * 0.3f, cx - w * 0.25f, cy + h * 0.6f));
        g2.draw(new Line2D.Float(cx + w * 0.25f, cy - h * 0.3f, cx + w * 0.25f, cy + h * 0.6f));
        g2.dispose();
    }

    static void drawExternal(Graphics2D g, float cx, float cy, float s, int color) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(new Color(color, true));
        g2.setStroke(new BasicStroke(Math.max(1.2f, s * 0.11f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float q = s * 0.34f;
        g2.draw(new Line2D.Float(cx - q, cy - q * 0.1f, cx - q, cy + q));
        g2.draw(new Line2D.Float(cx - q, cy + q, cx + q * 0.55f, cy + q));
        g2.draw(new Line2D.Float(cx + q * 0.55f, cy + q, cx + q, cy + q * 0.4f));
        g2.draw(new Line2D.Float(cx - q * 0.1f, cy + q * 0.1f, cx + q, cy - q));
        g2.draw(new Line2D.Float(cx + q * 0.28f, cy - q, cx + q, cy - q));
        g2.draw(new Line2D.Float(cx + q, cy - q, cx + q, cy - q * 0.28f));
        g2.dispose();
    }

    static void drawRefresh(Graphics2D g, float cx, float cy, float s, int color) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(new Color(color, true));
        g2.setStroke(new BasicStroke(Math.max(1.2f, s * 0.12f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float r = s * 0.34f;
        g2.draw(new Arc2D.Float(cx - r, cy - r, r * 2, r * 2, 40, 280, Arc2D.OPEN));
        Path2D head = new Path2D.Float();
        head.moveTo(cx + r * 0.62f, cy - r * 1.02f);
        head.lineTo(cx + r * 1.12f, cy - r * 0.36f);
        head.lineTo(cx + r * 0.38f, cy - r * 0.28f);
        head.closePath();
        g2.fill(head);
        g2.dispose();
    }

    static void drawFolder(Graphics2D g, float cx, float cy, float s, int color) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(new Color(color, true));
        g2.setStroke(new BasicStroke(Math.max(1.2f, s * 0.11f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float w = s * 0.42f, h = s * 0.32f;
        Path2D p = new Path2D.Float();
        p.moveTo(cx - w, cy + h);
        p.lineTo(cx - w, cy - h);
        p.lineTo(cx - w * 0.2f, cy - h);
        p.lineTo(cx + w * 0.04f, cy - h * 0.45f);
        p.lineTo(cx + w, cy - h * 0.45f);
        p.lineTo(cx + w, cy + h);
        p.closePath();
        g2.draw(p);
        g2.dispose();
    }
}
