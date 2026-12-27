package dev.replayrollback;

import dev.replayrollback.config.ConfigManager;
import dev.replayrollback.input.HotkeyManager;
import dev.replayrollback.record.RecordingManager;
import dev.replayrollback.rollback.RollbackManager;
import dev.replayrollback.util.FfmpegFinder;
import dev.replayrollback.util.FfmpegInstaller;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Replay & Rollback — client-side Fabric mod for recording, instant replay (last N seconds),
 * clip viewing/editing/export, state snapshots/rollback and the ClickGUI on L.
 */
public final class ReplayRollbackMod implements ClientModInitializer {
    public static final String MOD_ID = "replayrollback";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitializeClient() {
        ConfigManager.get();
        LOGGER.info("[ReplayRollback] Config: {}", ConfigManager.file());

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            guardTick("hotkeys", () -> HotkeyManager.onTick(client));
            guardTick("recording", () -> RecordingManager.get().onTick(client));
            guardTick("rollback", () -> RollbackManager.get().onTick(client));
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            try {
                RecordingManager.get().shutdown();
            } catch (Throwable t) {
                LOGGER.warn("[ReplayRollback] Shutdown failed", t);
            }
        });

        // Portable ffmpeg gives normal MP4 (H.264 + AAC) recordings; install it once in the background.
        if (ConfigManager.get().ffmpegAutoInstall) {
            try {
                if (FfmpegFinder.resolve() == null) FfmpegInstaller.installAsync(false);
            } catch (Throwable t) {
                LOGGER.warn("[ReplayRollback] Could not start ffmpeg auto-install: {}", t.toString());
            }
        }
    }

    private static void guardTick(String part, Runnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            LOGGER.error("[ReplayRollback] Tick error in " + part + " (ignored to protect the game)", t);
        }
    }
}
