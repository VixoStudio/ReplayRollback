package dev.replayrollback.rollback;

/**
 * Primitive ring buffer of per-tick player states. Fixed capacity, zero allocations on push/read:
 * all fields live in parallel arrays and are overwritten in place (O(1) add, O(1) random access by
 * "ticks ago"). Used for tick-accurate instant rollback (F6).
 */
public final class TickHistory {
    private int capacity;
    private long[] timeMs;
    private long[] tick;
    private double[] x;
    private double[] y;
    private double[] z;
    private double[] vx;
    private double[] vy;
    private double[] vz;
    private float[] yaw;
    private float[] pitch;
    private float[] health;
    private float[] fallDistance;
    private int[] food;
    private int[] slot;
    private boolean[] onGround;
    private boolean[] horizontalCollision;
    private int head;
    private int size;

    public TickHistory(int capacity) {
        allocate(Math.max(4, capacity));
    }

    private void allocate(int cap) {
        this.capacity = cap;
        this.timeMs = new long[cap];
        this.tick = new long[cap];
        this.x = new double[cap];
        this.y = new double[cap];
        this.z = new double[cap];
        this.vx = new double[cap];
        this.vy = new double[cap];
        this.vz = new double[cap];
        this.yaw = new float[cap];
        this.pitch = new float[cap];
        this.health = new float[cap];
        this.fallDistance = new float[cap];
        this.food = new int[cap];
        this.slot = new int[cap];
        this.onGround = new boolean[cap];
        this.horizontalCollision = new boolean[cap];
        this.head = 0;
        this.size = 0;
    }

    public synchronized int capacity() {
        return capacity;
    }

    public synchronized int size() {
        return size;
    }

    public synchronized boolean isEmpty() {
        return size == 0;
    }

    public synchronized void clear() {
        head = 0;
        size = 0;
    }

    /** Grows (or shrinks) the ring while keeping the newest states in chronological order. */
    public synchronized void ensureCapacity(int wanted) {
        int cap = Math.max(4, wanted);
        if (cap == capacity) return;
        int oldSize = size;
        int keep = Math.min(oldSize, cap);
        long[] oTime = timeMs, oTick = tick;
        double[] oX = x, oY = y, oZ = z, oVx = vx, oVy = vy, oVz = vz;
        float[] oYaw = yaw, oPitch = pitch, oHealth = health, oFall = fallDistance;
        int[] oFood = food, oSlot = slot;
        boolean[] oGround = onGround, oCol = horizontalCollision;
        int oldHead = head;
        int oldCap = capacity;
        allocate(cap);
        int start = oldSize - keep;
        for (int i = 0; i < keep; i++) {
            int src = (oldHead + start + i) % oldCap;
            timeMs[i] = oTime[src];
            tick[i] = oTick[src];
            x[i] = oX[src];
            y[i] = oY[src];
            z[i] = oZ[src];
            vx[i] = oVx[src];
            vy[i] = oVy[src];
            vz[i] = oVz[src];
            yaw[i] = oYaw[src];
            pitch[i] = oPitch[src];
            health[i] = oHealth[src];
            fallDistance[i] = oFall[src];
            food[i] = oFood[src];
            slot[i] = oSlot[src];
            onGround[i] = oGround[src];
            horizontalCollision[i] = oCol[src];
        }
        head = 0;
        size = keep;
    }

    /** Stores a copy of {@code s} as the newest state; overwrites the oldest slot when full. */
    public synchronized void push(TickState s) {
        int tail = (head + size) % capacity;
        if (size == capacity) {
            head = (head + 1) % capacity;
        } else {
            size++;
        }
        timeMs[tail] = s.timeMs;
        tick[tail] = s.tick;
        x[tail] = s.x;
        y[tail] = s.y;
        z[tail] = s.z;
        vx[tail] = s.vx;
        vy[tail] = s.vy;
        vz[tail] = s.vz;
        yaw[tail] = s.yaw;
        pitch[tail] = s.pitch;
        health[tail] = s.health;
        fallDistance[tail] = s.fallDistance;
        food[tail] = s.food;
        slot[tail] = s.slot;
        onGround[tail] = s.onGround;
        horizontalCollision[tail] = s.horizontalCollision;
    }

    /**
     * Copies the state {@code ticksAgo} ticks before the newest one (0 = newest, clamped to size-1).
     *
     * @return false when the ring is empty
     */
    public synchronized boolean copyTicksAgo(int ticksAgo, TickState out) {
        if (size == 0) return false;
        int ago = Math.max(0, Math.min(ticksAgo, size - 1));
        int logical = size - 1 - ago;
        int idx = (head + logical) % capacity;
        out.timeMs = timeMs[idx];
        out.tick = tick[idx];
        out.x = x[idx];
        out.y = y[idx];
        out.z = z[idx];
        out.vx = vx[idx];
        out.vy = vy[idx];
        out.vz = vz[idx];
        out.yaw = yaw[idx];
        out.pitch = pitch[idx];
        out.health = health[idx];
        out.fallDistance = fallDistance[idx];
        out.food = food[idx];
        out.slot = slot[idx];
        out.onGround = onGround[idx];
        out.horizontalCollision = horizontalCollision[idx];
        return true;
    }

    /** Copies the chronological element {@code index} (0 = oldest) — used by tests/benchmarks. */
    public synchronized boolean copyChronological(int index, TickState out) {
        if (index < 0 || index >= size) return false;
        int idx = (head + index) % capacity;
        out.timeMs = timeMs[idx];
        out.tick = tick[idx];
        out.x = x[idx];
        out.y = y[idx];
        out.z = z[idx];
        out.vx = vx[idx];
        out.vy = vy[idx];
        out.vz = vz[idx];
        out.yaw = yaw[idx];
        out.pitch = pitch[idx];
        out.health = health[idx];
        out.fallDistance = fallDistance[idx];
        out.food = food[idx];
        out.slot = slot[idx];
        out.onGround = onGround[idx];
        out.horizontalCollision = horizontalCollision[idx];
        return true;
    }

    public synchronized long newestTick() {
        return size == 0 ? -1L : tick[(head + size - 1) % capacity];
    }
}
