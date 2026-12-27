package dev.replayrollback.rollback;

/**
 * Pure rollback planning math (no Minecraft classes): tick offsets with ping compensation and
 * smooth interpolation of position/rotation. Kept stateless and allocation-free so it can be
 * stress-tested offline and reused by the animator.
 */
public final class RollbackPlanner {
    public static final int MIN_TICKS = 1;
    public static final int MAX_TICKS = 200;
    public static final int MAX_PING_TICKS = 20;

    private RollbackPlanner() {
    }

    /** Effective "ticks ago" target: base offset plus optional latency compensation (50 ms per tick). */
    public static int effectiveTicksAgo(int baseTicks, int pingMs, boolean pingCompensation) {
        int base = Math.max(MIN_TICKS, Math.min(MAX_TICKS, baseTicks));
        int extra = 0;
        if (pingCompensation && pingMs > 0) {
            extra = Math.max(0, Math.min(MAX_PING_TICKS, (int) Math.round(pingMs / 50.0)));
        }
        return Math.max(MIN_TICKS, Math.min(MAX_TICKS + MAX_PING_TICKS, base + extra));
    }

    /** Number of interpolation steps; 0 smooth ticks means a single instant step. */
    public static int steps(int smoothTicks) {
        int s = Math.max(0, Math.min(10, smoothTicks));
        return s <= 0 ? 1 : s;
    }

    /** Smoothstep easing: slow start/end, no overshoot. */
    public static double ease(double t) {
        if (t <= 0.0) return 0.0;
        if (t >= 1.0) return 1.0;
        return t * t * (3.0 - 2.0 * t);
    }

    /** Shortest signed angular delta in degrees, result in (-180, 180]. */
    public static float deltaAngleDegrees(float from, float to) {
        float d = (to - from) % 360.0f;
        if (d > 180.0f) d -= 360.0f;
        if (d <= -180.0f) d += 360.0f;
        return d;
    }

    public static float lerpAngle(float from, float to, double t, boolean eased) {
        double k = eased ? ease(t) : Math.max(0.0, Math.min(1.0, t));
        return (float) (from + deltaAngleDegrees(from, to) * k);
    }

    /**
     * Fills {@code out} with the interpolated state for step fraction {@code t} in [0,1].
     * At {@code t >= 1} the target is copied bit-for-bit (no floating-point drift).
     */
    public static void fill(TickState from, TickState target, double t, TickState out, boolean rotationOnly, boolean eased) {
        if (t >= 1.0) {
            out.copyFrom(target);
            return;
        }
        double k = eased ? ease(t) : Math.max(0.0, Math.min(1.0, t));
        if (rotationOnly) {
            out.copyFrom(from);
            out.yaw = lerpAngle(from.yaw, target.yaw, k, false);
            out.pitch = (float) (from.pitch + (target.pitch - from.pitch) * k);
            return;
        }
        out.timeMs = from.timeMs + (long) ((target.timeMs - from.timeMs) * k);
        out.tick = target.tick;
        out.x = from.x + (target.x - from.x) * k;
        out.y = from.y + (target.y - from.y) * k;
        out.z = from.z + (target.z - from.z) * k;
        out.vx = from.vx + (target.vx - from.vx) * k;
        out.vy = from.vy + (target.vy - from.vy) * k;
        out.vz = from.vz + (target.vz - from.vz) * k;
        out.yaw = lerpAngle(from.yaw, target.yaw, k, false);
        out.pitch = (float) (from.pitch + (target.pitch - from.pitch) * k);
        out.health = from.health;
        out.fallDistance = from.fallDistance;
        out.food = from.food;
        out.slot = from.slot;
        out.onGround = from.onGround;
        out.horizontalCollision = from.horizontalCollision;
    }

    /** True when two states are practically identical for the chosen rollback mode. */
    public static boolean isSameTarget(TickState from, TickState target, boolean rotationOnly) {
        double angleDiff = Math.abs(deltaAngleDegrees(from.yaw, target.yaw)) + Math.abs(target.pitch - from.pitch);
        if (rotationOnly) return angleDiff < 0.01;
        return from.posDistanceSq(target) < 1.0e-4 && angleDiff < 0.01;
    }
}
