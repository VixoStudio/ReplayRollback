package dev.replayrollback.mixin;

import dev.replayrollback.capture.FrameCapture;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures the finished frame (world + HUD + GUI) right before the main framebuffer is presented.
 * 1.21.11: MinecraftClient.render(boolean) -> Framebuffer.blitToScreen() -> CommandEncoder.presentTexture.
 */
@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {
    @Inject(method = "render(Z)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gl/Framebuffer;blitToScreen()V", shift = At.Shift.BEFORE))
    private void replayrollback$captureFrame(boolean tick, CallbackInfo ci) {
        FrameCapture.onFrame((MinecraftClient) (Object) this);
    }
}
