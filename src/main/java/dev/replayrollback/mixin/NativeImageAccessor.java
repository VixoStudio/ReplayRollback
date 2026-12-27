package dev.replayrollback.mixin;

import net.minecraft.client.texture.NativeImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the native pixel pointer of {@link NativeImage} for bulk frame/UI texture uploads. */
@Mixin(NativeImage.class)
public interface NativeImageAccessor {
    @Accessor("pointer")
    long getPointer();
}
