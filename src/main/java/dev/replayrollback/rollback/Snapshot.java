package dev.replayrollback.rollback;

/** Immutable player state snapshot ("anchor") used by the rollback history list. */
public final class Snapshot {
    public final long timeMs;
    public final long tick;
    public final double x;
    public final double y;
    public final double z;
    public final float yaw;
    public final float pitch;
    public final double vx;
    public final double vy;
    public final double vz;
    public final boolean onGround;
    public final float health;
    public final int food;
    public final int slot;
    public final String dimension;
    public final boolean manual;

    public Snapshot(long timeMs, long tick, double x, double y, double z, float yaw, float pitch,
                    double vx, double vy, double vz, boolean onGround, float health, int food,
                    int slot, String dimension, boolean manual) {
        this.timeMs = timeMs;
        this.tick = tick;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
        this.vx = vx;
        this.vy = vy;
        this.vz = vz;
        this.onGround = onGround;
        this.health = health;
        this.food = food;
        this.slot = slot;
        this.dimension = dimension;
        this.manual = manual;
    }

    public static Snapshot of(TickState s, String dimension, boolean manual) {
        return new Snapshot(s.timeMs, s.tick, s.x, s.y, s.z, s.yaw, s.pitch, s.vx, s.vy, s.vz,
                s.onGround, s.health, s.food, s.slot, dimension, manual);
    }

    public String shortDimension() {
        if (dimension == null) return "?";
        int colon = dimension.indexOf(':');
        String d = colon >= 0 ? dimension.substring(colon + 1) : dimension;
        if (d.equals("overworld") || d.equals("the_nether") || d.equals("the_end")) {
            return dev.replayrollback.util.Lang.tr("rr.dim." + d);
        }
        return d;
    }
}
