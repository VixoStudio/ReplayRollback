package dev.replayrollback.mixin;

import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Writes the movement-tracking fields vanilla uses to decide which C2S movement packet to send.
 * After a rollback we send one exact Full/Look packet ourselves and then synchronise these fields so
 * the next tick does not emit a duplicate (delta) packet that would fight our rollback.
 * Field names are identical in Yarn 1.21.11 and 1.21.10.
 */
@Mixin(ClientPlayerEntity.class)
public interface ClientPlayerEntityAccessor {
    @Accessor("lastXClient")
    void rr$setLastXClient(double value);

    @Accessor("lastYClient")
    void rr$setLastYClient(double value);

    @Accessor("lastZClient")
    void rr$setLastZClient(double value);

    @Accessor("lastYawClient")
    void rr$setLastYawClient(float value);

    @Accessor("lastPitchClient")
    void rr$setLastPitchClient(float value);

    @Accessor("lastOnGround")
    void rr$setLastOnGround(boolean value);

    @Accessor("lastHorizontalCollision")
    void rr$setLastHorizontalCollision(boolean value);

    @Accessor("ticksSinceLastPositionPacketSent")
    void rr$setTicksSinceLastPosition(int value);
}
