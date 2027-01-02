package org.sterl.llmpeon.parts.notifications;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One entry of an event's action list. Flat by design — every field but {@link #type()} is
 * optional and type-specific; {@code null}/blank means <em>unset</em> and the executor skips
 * it or falls back to the event default (never a fabricated value).
 *
 * <p>JSON shape (inside an {@code event.profiles} profile):
 * {@code {"type":"SOUND","sound":"bundled:done"}} — nulls are not written. TTS may carry
 * {@code "language":"en"} (ISO code); absent = the system voice.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record NotificationAction(
        ActionType type,
        /** SOUND — {@code bundled:<name>} or an absolute WAV path. */
        @Nullable String sound,
        /** PROGRAM — command line. */
        @Nullable String command,
        /** NOTIFY — notification title; empty = "Peon AI". */
        @Nullable String title,
        /** NOTIFY/TTS — spoken/shown text; empty = the event's default message. */
        @Nullable String message,
        /** TTS — ISO language code (e.g. {@code de}, {@code en}); null/blank = the system voice. */
        @Nullable String language) {

    public static NotificationAction sound(String sound) {
        return new NotificationAction(ActionType.SOUND, sound, null, null, null, null);
    }

    /** The system bell — carries no fields. */
    public static NotificationAction beep() {
        return new NotificationAction(ActionType.BEEP, null, null, null, null, null);
    }

    public static NotificationAction program(String command) {
        return new NotificationAction(ActionType.PROGRAM, null, command, null, null, null);
    }

    public static NotificationAction notification(String title, String message) {
        return new NotificationAction(ActionType.NOTIFY, null, null, title, message, null);
    }

    /** Blank language means "system voice" — normalized to {@code null} so it is never stored. */
    public static NotificationAction tts(String message, @Nullable String language) {
        String lang = language == null || language.isBlank() ? null : language.trim();
        return new NotificationAction(ActionType.TTS, null, null, null, message, lang);
    }

    public static NotificationAction focus() {
        return new NotificationAction(ActionType.FOCUS, null, null, null, null, null);
    }

    /** The action's display text for the preference table — what the user actually configured. */
    public String detail() {
        if (type == null) return "(invalid)";
        return switch (type) {
            case SOUND -> sound == null || sound.isBlank() ? "(unset)" : sound;
            case BEEP -> "";
            case PROGRAM -> command == null || command.isBlank() ? "(unset)" : command;
            case NOTIFY -> (title == null || title.isBlank() ? "" : title + " — ")
                    + (message == null || message.isBlank() ? "(default text)" : message);
            case TTS -> (message == null || message.isBlank() ? "(default text)" : message)
                    + (language == null ? "" : " (" + language + ")");
            case FOCUS -> "";
        };
    }
}
