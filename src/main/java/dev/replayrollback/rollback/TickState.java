package dev.replayrollback.rollback;

/**
 * Mutable flyweight holder for one player state. Reused by {@link TickHistory}, the rollback
 * planner and the animator so steady-state rollback work performs no heap allocations.
 */
public final class TickState {
    public long timeMs;
    public long tick;
    public double x;
    public double y;
    public double z;
    public double vx;
    public double vy;
    public double vz;
    public float yaw;
    public float pitch;
    public float health;
    public float fallDistance;
    public int food;
    public int slot;
    public boolean onGround;
    public boolean horizontalCollision;

    public TickState copyFrom(TickState o) {
        this.timeMs = o.timeMs;
        this.tick = o.tick;
        this.x = o.x;
        this.y = o.y;
        this.z = o.z;
        this.vx = o.vx;
        this.vy = o.vy;
        this.vz = o.vz;
        this.yaw = o.yaw;
        this.pitch = o.pitch;
        this.health = o.health;
        this.fallDistance = o.fallDistance;
        this.food = o.food;
        this.slot = o.slot;
        this.onGround = o.onGround;
        this.horizontalCollision = o.horizontalCollision;
        return this;
    }

    public TickState set(long timeMs, long tick, double x, double y, double z,
                         double vx, double vy, double vz, float yaw, float pitch,
                         float health, float fallDistance, int food, int slot,
                         boolean onGround, boolean horizontalCollision) {
        this.timeMs = timeMs;
        this.tick = tick;
        this.x = x;
        this.y = y;
        this.z = z;
        this.vx = vx;
        this.vy = vy;
        this.vz = vz;
        this.yaw = yaw;
        this.pitch = pitch;
        this.health = health;
        this.fallDistance = fallDistance;
        this.food = food;
        this.slot = slot;
        this.onGround = onGround;
        this.horizontalCollision = horizontalCollision;
        return this;
    }

    public double posDistanceSq(TickState o) {
        double dx = x - o.x;
        double dy = y - o.y;
        double dz = z - o.z;
        return dx * dx + dy * dy + dz * dz;
    }

    public TickState fromSnapshot(Snapshot s) {
        this.timeMs = s.timeMs;
        this.tick = s.tick;
        this.x = s.x;
        this.y = s.y;
        this.z = s.z;
        this.vx = s.vx;
        this.vy = s.vy;
        this.vz = s.vz;
        this.yaw = s.yaw;
        this.pitch = s.pitch;
        this.health = s.health;
        this.fallDistance = 0f;
        this.food = s.food;
        this.slot = s.slot;
        this.onGround = s.onGround;
        this.horizontalCollision = false;
        return this;
    }

    public double velocityLengthSq() {
        return vx * vx + vy * vy + vz * vz;
    }
}
