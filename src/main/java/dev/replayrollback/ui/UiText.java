package dev.replayrollback.ui;

/**
 * Text sanitising shared by the ClickGUI and the clip viewer: the bundled Inter faces (and the
 * logical fallback) are checked for glyph coverage, so typographic symbols are converted to plain
 * ASCII before drawing. This keeps the UI free of missing-glyph boxes at any language.
 */
public final class UiText {
    private UiText() {
    }

    public static String safe(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '×' -> sb.append('x');
                case '•' -> sb.append('-');
                case '→' -> sb.append('>');
                case '←' -> sb.append('<');
                case '…' -> sb.append("...");
                case '—', '–' -> sb.append('-');
                case '·' -> sb.append('|');
                case '«', '»' -> sb.append('"');
                case '‹' -> sb.append('<');
                case '›' -> sb.append('>');
                case '©' -> sb.append("(c)");
                case '’', '‘' -> sb.append('\'');
                case '“', '”' -> sb.append('"');
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
