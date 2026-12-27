package dev.replayrollback.util;

import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/** Chat notifications for saves, errors and hotkey actions (there is no HUD overlay). */
public final class Notifier {
    public enum Kind {INFO, SUCCESS, ERROR}

    public static final class Notice {
        public final String text;
        public final Kind kind;
        public final long created;
        public final long expires;

        Notice(String text, Kind kind, long created, long expires) {
            this.text = text;
            this.kind = kind;
            this.created = created;
            this.expires = expires;
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("replayrollback");

    private Notifier() {
    }

    public static void push(Kind kind, String text) {
        if (text == null || text.isBlank()) return;
        if (text.length() > 220) text = text.substring(0, 217) + "...";
        LOGGER.info("[ReplayRollback] {}", text);
        sendToChat(kind, text);
    }

    private static void sendToChat(Kind kind, String text) {
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.player != null) {
                char section = '\u00A7';
                String color = kind == Kind.ERROR ? section + "c" : kind == Kind.SUCCESS ? section + "a" : section + "b";
                Text message = Text.literal(section + "8[" + section + "bRR" + section + "8] " + color + text);
                client.execute(() -> {
                    try {
                        if (client.player != null) client.player.sendMessage(message, false);
                    } catch (Throwable ignored) {
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    public static List<Notice> active() {
        return new ArrayList<>();
    }

    public static void clear() {
    }

    public static void info(String key, Object... args) {
        push(Kind.INFO, Lang.tr(key, args));
    }

    public static void success(String key, Object... args) {
        push(Kind.SUCCESS, Lang.tr(key, args));
    }

    public static void error(String key, Object... args) {
        push(Kind.ERROR, Lang.tr(key, args));
    }

    public static void errorText(String text) {
        push(Kind.ERROR, text);
    }

    public static void successText(String text) {
        push(Kind.SUCCESS, text);
    }

    public static void infoText(String text) {
        push(Kind.INFO, text);
    }
}
