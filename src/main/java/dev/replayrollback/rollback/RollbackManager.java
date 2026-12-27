package dev.replayrollback.rollback;

import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.config.ModConfig;
import dev.replayrollback.mixin.ClientPlayerEntityAccessor;
import dev.replayrollback.util.Lang;
import dev.replayrollback.util.Notifier;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Instant, tick-accurate client-side rollback.
 *
 * Every client tick the full player state is written (without allocation) into a primitive
 * {@link TickHistory} ring. F6 either jumps to the state N ticks back (optionally adding ping
 * compensation in 50 ms ticks) or to the latest saved anchor; the history list can jump to any anchor.
 * A rollback writes one exact vanilla movement packet and synchronises both the entity interpolation
 * fields and the C2S movement tracker ({@link ClientPlayerEntityAccessor}) so the next tick does not
 * emit a duplicate delta packet. Optional smooth mode interpolates over 2–10 ticks with one packet
 * per tick and cancels itself if the server rubber-bands the player.
 *
 * This is NOT a world undo: blocks, entities, inventory contents and damage are server-authoritative.
 */
public final class RollbackManager {
    private static final RollbackManager INSTANCE = new RollbackManager();
    private static final long ROLLBACK_COOLDOWN_MS = 600L;
    private static final double TELEPORT_DISTANCE_SQ = 32.0 * 32.0;
    private static final double SERVER_CORRECTION_DISTANCE_SQ = 4.0 * 4.0;
    private static final Vec3d ZERO_VELOCITY = new Vec3d(0.0, 0.0, 0.0);

    private final Deque<Snapshot> history = new ArrayDeque<>();
    private final TickHistory ticks = new TickHistory(400);
    private final TickState scratch = new TickState();
    private final TickState prev = new TickState();
    private final TickState targetState = new TickState();
    private final TickState animFrom = new TickState();
    private final TickState animTarget = new TickState();
    private final TickState animOut = new TickState();

    private ClientWorld lastWorld;
    private long lastAutoAt;
    private long tickCounter;
    private boolean wasAlive;
    private boolean wasInVehicle;
    private long suppressTeleportUntilTick = -1L;
    private long lastRollbackAt;

    // Animation state (smooth rollback) and last applied position for server-correction detection.
    private boolean animActive;
    private int animStep;
    private int animTotal;
    private int animLastTick;
    private boolean animViewOnly;
    private double appliedX;
    private double appliedY;
    private double appliedZ;

    private RollbackManager() {
    }

    public static RollbackManager get() {
        return INSTANCE;
    }

    // ------------------------------------------------------------------ tick loop

    public void onTick(MinecraftClient client) {
        ModConfig cfg = ConfigManager.get();
        ClientWorld world = client.world;
        if (world != lastWorld) {
            lastWorld = world;
            resetForWorld(client, world);
            return;
        }
        if (world == null || client.player == null) return;
        ClientPlayerEntity player = client.player;

        // Death: stale states must never be restored; clear until respawn starts a fresh history.
        if (!player.isAlive()) {
            if (wasAlive) clearHistoryAndTicks();
            wasAlive = false;
            cancelAnimation();
            return;
        }
        wasAlive = true;

        // Vehicle: positions belong to the vehicle/seat; drop stale states and pause recording.
        boolean riding = player.hasVehicle();
        if (riding) {
            if (!wasInVehicle) clearHistoryAndTicks();
            wasInVehicle = true;
        } else {
            wasInVehicle = false;
        }

        int wantCap = ModConfig.clamp(cfg.rollbackHistoryTicks, 20, 1200);
        if (ticks.capacity() != wantCap) ticks.ensureCapacity(wantCap);

        long now = System.currentTimeMillis();
        tickCounter++;

        // 1) Advance an in-flight smooth rollback for this tick (before recording the new position).
        advanceAnimation(client, cfg);

        // 2) Record this tick's state into the primitive ring.
        if (!riding && client.player != null) {
            readState(client.player, world, scratch, now);
            detectTeleportAndPush(now);
        }

        // 3) Auto anchors for the GUI history.
        if (cfg.snapshotsEnabled && now - lastAutoAt >= cfg.snapshotIntervalSec * 1000L) {
            lastAutoAt = now;
            if (!riding && client.player != null && client.player.isAlive()) {
                readState(client.player, world, scratch, now);
                pushAnchor(Snapshot.of(scratch, world.getRegistryKey().getValue().toString(), false));
            }
        }
    }

    private void resetForWorld(MinecraftClient client, ClientWorld world) {
        synchronized (history) {
            history.clear();
        }
        ticks.clear();
        cancelAnimation();
        lastAutoAt = System.currentTimeMillis();
        tickCounter = 0L;
        wasInVehicle = false;
        suppressTeleportUntilTick = -1L;
        lastRollbackAt = 0L;
        wasAlive = world != null && client.player != null && client.player.isAlive();
        appliedX = appliedY = appliedZ = 0.0;
    }

    private void clearHistoryAndTicks() {
        synchronized (history) {
            history.clear();
        }
        ticks.clear();
        cancelAnimation();
    }

    /** Called from tests/diagnostics; also used when teleporting/death/vehicle resets the session. */
    public void clear() {
        clearHistoryAndTicks();
    }

    private void readState(ClientPlayerEntity player, ClientWorld world, TickState out, long now) {
        Vec3d vel = player.getVelocity();
        out.set(now, tickCounter,
                player.getX(), player.getY(), player.getZ(),
                vel.x, vel.y, vel.z,
                player.getYaw(), player.getPitch(),
                player.getHealth(), (float) player.fallDistance,
                player.getHungerManager().getFoodLevel(),
                player.getInventory().getSelectedSlot(),
                player.isOnGround(), player.horizontalCollision);
    }

    private void detectTeleportAndPush(long now) {
        if (ticks.size() > 0 && tickCounter > suppressTeleportUntilTick) {
            ticks.copyTicksAgo(0, prev);
            if (scratch.posDistanceSq(prev) > TELEPORT_DISTANCE_SQ) {
                // A server teleport / respawn moved us far in one tick: old positions are unrelated.
                clearHistoryAndTicks();
                Notifier.info("rr.notify.rollback.teleport_cleared");
            }
        }
        ticks.push(scratch);
    }

    // ------------------------------------------------------------------ anchors (history GUI)

    public boolean addSnapshot(MinecraftClient client, boolean manual) {
        ClientPlayerEntity player = client.player;
        ModConfig cfg = ConfigManager.get();
        if (client.world == null || player == null) {
            if (manual) Notifier.error("rr.notify.rollback.no_world");
            return false;
        }
        if (!player.isAlive()) {
            if (manual) Notifier.error("rr.notify.rollback.dead");
            return false;
        }
        if (player.hasVehicle()) {
            if (manual) Notifier.error("rr.notify.rollback.vehicle");
            return false;
        }
        readState(player, client.world, scratch, System.currentTimeMillis());
        Snapshot snap = Snapshot.of(scratch, client.world.getRegistryKey().getValue().toString(), manual);
        pushAnchor(snap);
        if (manual) {
            Notifier.success("rr.notify.snap.created", String.format(Locale.ROOT, "%.1f %.1f %.1f", snap.x, snap.y, snap.z));
        }
        return true;
    }

    private void pushAnchor(Snapshot snap) {
        ModConfig cfg = ConfigManager.get();
        synchronized (history) {
            history.addLast(snap);
            int max = Math.max(3, cfg.snapshotHistory);
            while (history.size() > max) history.removeFirst();
        }
    }

    /** Newest first. */
    public List<Snapshot> listNewestFirst() {
        synchronized (history) {
            List<Snapshot> out = new ArrayList<>(history);
            Collections.reverse(out);
            return out;
        }
    }

    public int count() {
        synchronized (history) {
            return history.size();
        }
    }

    public Snapshot latest() {
        synchronized (history) {
            return history.peekLast();
        }
    }

    public long latestAgeMs() {
        Snapshot s = latest();
        return s == null ? -1L : Math.max(0L, System.currentTimeMillis() - s.timeMs);
    }

    public void remove(Snapshot snap) {
        synchronized (history) {
            history.remove(snap);
        }
    }

    public int tickHistorySize() {
        return ticks.size();
    }

    public int tickHistoryCapacity() {
        return ticks.capacity();
    }

    public long tickCounter() {
        return tickCounter;
    }

    public boolean isAnimating() {
        return animActive;
    }

    public static boolean isViewMode(ModConfig cfg) {
        return "view".equals(cfg.rollbackMode);
    }

    // ------------------------------------------------------------------ rollback entry points

    /** F6 / GUI «Откатиться»: ticks-back mode or latest anchor, depending on config. */
    public boolean rollbackLatest(MinecraftClient client) {
        ModConfig cfg = ConfigManager.get();
        ClientPlayerEntity player = client.player;
        if (client.world == null || player == null) {
            Notifier.error("rr.notify.rollback.no_world");
            return false;
        }
        if (!player.isAlive()) {
            Notifier.error("rr.notify.rollback.dead");
            return false;
        }
        if (animActive) {
            Notifier.info("rr.notify.rollback.in_progress");
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastRollbackAt < ROLLBACK_COOLDOWN_MS) {
            Notifier.info("rr.notify.rollback.cooldown");
            return false;
        }
        if (!isViewMode(cfg) && player.hasVehicle()) {
            Notifier.error("rr.notify.rollback.vehicle");
            return false;
        }
        if (ticks.size() == 0) {
            Notifier.error("rr.notify.rollback.empty");
            return false;
        }
        if ("snapshot".equals(cfg.rollbackTarget)) {
            Snapshot snap = latest();
            if (snap == null) {
                Notifier.error("rr.notify.rollback.empty");
                return false;
            }
            targetState.fromSnapshot(snap);
        } else {
            int pingMs = cfg.rollbackPingComp ? pingOf(client, player) : 0;
            int ago = RollbackPlanner.effectiveTicksAgo(cfg.rollbackBackTicks, pingMs, cfg.rollbackPingComp);
            if (ago >= ticks.size()) ago = ticks.size() - 1;
            if (!ticks.copyTicksAgo(ago, targetState)) {
                Notifier.error("rr.notify.rollback.empty");
                return false;
            }
        }
        return startRollbackTo(client, targetState, cfg.rollbackSmoothTicks, isViewMode(cfg));
    }

    /** Jumps to a specific anchor from the history list. */
    public boolean rollbackTo(MinecraftClient client, Snapshot snap) {
        if (snap == null) return false;
        ClientPlayerEntity player = client.player;
        if (client.world == null || player == null) {
            Notifier.error("rr.notify.rollback.no_world");
            return false;
        }
        if (!player.isAlive()) {
            Notifier.error("rr.notify.rollback.dead");
            return false;
        }
        String dim = client.world.getRegistryKey().getValue().toString();
        if (!dim.equals(snap.dimension)) {
            Notifier.error("rr.notify.rollback.other_world");
            return false;
        }
        if (animActive) {
            Notifier.info("rr.notify.rollback.in_progress");
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastRollbackAt < ROLLBACK_COOLDOWN_MS) {
            Notifier.info("rr.notify.rollback.cooldown");
            return false;
        }
        ModConfig cfg = ConfigManager.get();
        targetState.fromSnapshot(snap);
        return startRollbackTo(client, targetState, cfg.rollbackSmoothTicks, isViewMode(cfg));
    }

    /**
     * Starts a rollback. Instant when {@code smoothTicks <= 0}; otherwise interpolates over that many
     * ticks with one movement packet per tick.
     */
    private boolean startRollbackTo(MinecraftClient client, TickState target, int smoothTicks, boolean viewOnly) {
        ClientPlayerEntity player = client.player;
        if (client.world == null || player == null) {
            Notifier.error("rr.notify.rollback.no_world");
            return false;
        }
        if (!player.isAlive()) {
            Notifier.error("rr.notify.rollback.dead");
            return false;
        }
        if (!viewOnly && player.hasVehicle()) {
            Notifier.error("rr.notify.rollback.vehicle");
            return false;
        }
        readState(player, client.world, animFrom, System.currentTimeMillis());
        if (RollbackPlanner.isSameTarget(animFrom, target, viewOnly)) {
            Notifier.info("rr.notify.rollback.already");
            return false;
        }
        animTarget.copyFrom(target);
        animViewOnly = viewOnly;
        animTotal = RollbackPlanner.steps(smoothTicks);
        animStep = 0;
        animLastTick = (int) Math.min(Integer.MAX_VALUE, tickCounter);
        lastRollbackAt = System.currentTimeMillis();
        suppressTeleportUntilTick = Math.max(suppressTeleportUntilTick, tickCounter + animTotal + 2);
        if (animTotal <= 1) {
            animActive = true;
            applyState(client, animTarget, viewOnly, true);
            finishAnimation(client, viewOnly);
            return true;
        }
        animActive = true;
        return true;
    }

    // ------------------------------------------------------------------ smooth animation

    private void advanceAnimation(MinecraftClient client, ModConfig cfg) {
        if (!animActive) return;
        if (tickCounter <= animLastTick) return;
        ClientPlayerEntity player = client.player;
        if (client.world == null || player == null || !player.isAlive()) {
            cancelAnimation();
            return;
        }
        if (!animViewOnly) {
            double dx = player.getX() - appliedX;
            double dy = player.getY() - appliedY;
            double dz = player.getZ() - appliedZ;
            if (dx * dx + dy * dy + dz * dz > SERVER_CORRECTION_DISTANCE_SQ) {
                // The server moved/corrected us (rubber-band, teleport): stop fighting it.
                cancelAnimation();
                Notifier.info("rr.notify.rollback.cancelled");
                return;
            }
        }
        animLastTick = (int) Math.min(Integer.MAX_VALUE, tickCounter);
        animStep++;
        if (animStep >= animTotal) {
            applyState(client, animTarget, animViewOnly, true);
            finishAnimation(client, animViewOnly);
        } else {
            RollbackPlanner.fill(animFrom, animTarget, (double) animStep / (double) animTotal, animOut, animViewOnly, true);
            applyState(client, animOut, animViewOnly, false);
        }
    }

    private void finishAnimation(MinecraftClient client, boolean viewOnly) {
        animActive = false;
        animStep = 0;
        animTotal = 0;
        ClientPlayerEntity player = client.player;
        if (player == null) return;
        Notifier.success(viewOnly ? "rr.notify.rollback.view_done" : "rr.notify.rollback.done",
                String.format(Locale.ROOT, "%.1f %.1f %.1f", player.getX(), player.getY(), player.getZ()));
        if (!viewOnly) Notifier.info("rr.notify.rollback.server_note");
    }

    private void cancelAnimation() {
        animActive = false;
        animStep = 0;
        animTotal = 0;
    }

    /**
     * Applies a state to the client player and emits exactly one C2S movement packet, then syncs the
     * vanilla movement tracker so the next tick does not send a duplicate delta packet.
     */
    private void applyState(MinecraftClient client, TickState st, boolean viewOnly, boolean restoreSlot) {
        ClientPlayerEntity player = client.player;
        if (player == null) return;
        ClientPlayerEntityAccessor acc = (ClientPlayerEntityAccessor) player;
        if (viewOnly) {
            player.setYaw(st.yaw);
            player.setPitch(st.pitch);
            player.setHeadYaw(st.yaw);
            player.lastRenderYaw = st.yaw;
            player.lastRenderPitch = st.pitch;
            boolean onGround = player.isOnGround();
            boolean collision = player.horizontalCollision;
            acc.rr$setLastYawClient(st.yaw);
            acc.rr$setLastPitchClient(st.pitch);
            acc.rr$setLastOnGround(onGround);
            acc.rr$setLastHorizontalCollision(collision);
            acc.rr$setTicksSinceLastPosition(0);
            if (player.networkHandler != null) {
                player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(st.yaw, st.pitch, onGround, collision));
            }
            appliedX = player.getX();
            appliedY = player.getY();
            appliedZ = player.getZ();
            suppressTeleportUntilTick = Math.max(suppressTeleportUntilTick, tickCounter + 2);
            return;
        }
        double x = st.x;
        double y = st.y;
        double z = st.z;
        player.setPosition(x, y, z);
        player.setVelocity(ZERO_VELOCITY);
        player.setYaw(st.yaw);
        player.setPitch(st.pitch);
        player.setHeadYaw(st.yaw);
        player.setOnGround(st.onGround);
        player.horizontalCollision = st.horizontalCollision;
        player.verticalCollision = false;
        player.fallDistance = 0.0;
        player.velocityDirty = true;
        // Entity interpolation fields: move the render origin immediately (no smear across the map).
        player.lastX = x;
        player.lastY = y;
        player.lastZ = z;
        player.lastRenderX = x;
        player.lastRenderY = y;
        player.lastRenderZ = z;
        player.lastRenderYaw = st.yaw;
        player.lastRenderPitch = st.pitch;
        if (restoreSlot) {
            player.getInventory().setSelectedSlot(Math.max(0, Math.min(8, st.slot)));
        }
        acc.rr$setLastXClient(x);
        acc.rr$setLastYClient(y);
        acc.rr$setLastZClient(z);
        acc.rr$setLastYawClient(st.yaw);
        acc.rr$setLastPitchClient(st.pitch);
        acc.rr$setLastOnGround(st.onGround);
        acc.rr$setLastHorizontalCollision(st.horizontalCollision);
        acc.rr$setTicksSinceLastPosition(0);
        if (player.networkHandler != null) {
            player.networkHandler.sendPacket(new PlayerMoveC2SPacket.Full(x, y, z, st.yaw, st.pitch, st.onGround, st.horizontalCollision));
        }
        appliedX = x;
        appliedY = y;
        appliedZ = z;
        suppressTeleportUntilTick = Math.max(suppressTeleportUntilTick, tickCounter + 2);
    }

    private static int pingOf(MinecraftClient client, ClientPlayerEntity player) {
        try {
            if (client.getNetworkHandler() == null) return 0;
            PlayerListEntry entry = client.getNetworkHandler().getPlayerListEntry(player.getUuid());
            return entry == null ? 0 : Math.max(0, entry.getLatency());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** Diagnostic string for logs/tests (does not allocate on the hot path). */
    public String debugSummary() {
        return "ticks=" + ticks.size() + "/" + ticks.capacity() + " anchors=" + count() + " anim=" + (animActive ? animStep + "/" + animTotal : "off");
    }
}
