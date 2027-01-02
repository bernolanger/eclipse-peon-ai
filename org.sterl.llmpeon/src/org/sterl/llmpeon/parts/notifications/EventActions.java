package org.sterl.llmpeon.parts.notifications;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The CONTENT of one event profile — the {@code event → ordered action list} map and the
 * bundled defaults every new profile starts from. The named collection and its storage
 * ({@code event.profiles}) live in {@link EventProfiles}.
 *
 * <p>Clean break: a stored profile is authoritative once present — events missing from it
 * get an empty list, they are NOT merged with the defaults.</p>
 */
public final class EventActions {

    /** Prefix of a bundled default sound: {@code bundled:done} → {@code /resources/sounds/done.wav}. */
    public static final String BUNDLED_SOUND_PREFIX = "bundled:";
    /** Bundle-root path of the bundled default sounds (same layout as {@code /resources/chat/}). */
    public static final String SOUND_RESOURCE_DIR = "/resources/sounds/";

    private EventActions() {}

    /** The default profile content: one bundled sound for QUESTION/DONE/ERROR, nothing else. */
    public static Map<PeonEvent, List<NotificationAction>> defaults() {
        var defaults = new EnumMap<PeonEvent, List<NotificationAction>>(PeonEvent.class);
        for (PeonEvent event : PeonEvent.values()) defaults.put(event, List.of());
        defaults.put(PeonEvent.QUESTION, List.of(NotificationAction.sound(BUNDLED_SOUND_PREFIX + "question")));
        defaults.put(PeonEvent.DONE, List.of(NotificationAction.sound(BUNDLED_SOUND_PREFIX + "done")));
        defaults.put(PeonEvent.ERROR, List.of(NotificationAction.sound(BUNDLED_SOUND_PREFIX + "error")));
        return defaults;
    }

    /**
     * Mutable copy of {@link #defaults()} — a fresh profile's lists the caller may edit
     * (a new profile, the page's Defaults button). The action records themselves are
     * immutable; only the lists are copied.
     */
    public static Map<PeonEvent, List<NotificationAction>> editableDefaults() {
        var copy = new EnumMap<PeonEvent, List<NotificationAction>>(PeonEvent.class);
        for (var entry : defaults().entrySet()) {
            copy.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        return copy;
    }
}
