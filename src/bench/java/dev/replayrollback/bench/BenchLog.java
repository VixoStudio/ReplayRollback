package dev.replayrollback.bench;

/** Shared report sink for the offline bench/tests. */
final class BenchLog {
    private static final StringBuilder REPORT = new StringBuilder();

    private BenchLog() {
    }

    static void line(String fmt, Object... args) {
        String s = String.format(java.util.Locale.ROOT, fmt, args);
        System.out.println(s);
        REPORT.append(s).append('\n');
    }

    static void append(String s) {
        REPORT.append(s);
        if (!s.endsWith("\n")) REPORT.append('\n');
    }

    static String report() {
        return REPORT.toString();
    }
}
