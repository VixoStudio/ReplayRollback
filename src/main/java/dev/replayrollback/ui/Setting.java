package dev.replayrollback.ui;

import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;

/** Declarative description of one GUI setting (row card). */
public final class Setting {
    public enum Type {TOGGLE, SLIDER, CYCLE, KEY, TEXT, ACTION}

    public interface CycleAccess {
        int count();

        String currentLabel();

        void select(int index);
    }

    public interface TextAccess {
        String get();

        void set(String value);
    }

    public final int tab;
    public final String id;
    public final Type type;
    public final String labelKey;
    public final String fallback;
    public final String tooltipKey;
    public final String tooltipFallback;

    // TOGGLE / SLIDER / KEY
    public DoubleSupplier getter;
    public DoubleConsumer setter;
    public double min;
    public double max;
    public double step = 1;
    public int decimals = 0;
    public String suffix = "";
    /** Optional live suffix (e.g. a translated unit); evaluated on every frame so RU/EN switches instantly. */
    public java.util.function.Supplier<String> suffixSupplier;

    public CycleAccess cycle;
    public DoubleSupplier cycleIndex;
    public TextAccess text;
    public Runnable action;
    public Consumer<ReplayRollbackScreen> screenAction;
    public int maxLen = 64;
    public boolean danger;
    public int keyAction = -1;

    public Setting(int tab, String id, Type type, String fallback) {
        this.tab = tab;
        this.id = id;
        this.type = type;
        this.fallback = fallback;
        this.labelKey = "rr.opt." + id;
        this.tooltipKey = "rr.tip." + id;
        this.tooltipFallback = fallback;
    }
}
