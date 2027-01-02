package org.sterl.llmpeon.parts.notifications;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.jspecify.annotations.Nullable;
import org.sterl.llmpeon.parts.PeonConstants;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The {@code event.profiles} preference — NAMED SETS of event → action lists plus which
 * one is active. A profile answers "which sounds/notifications/programs run for my
 * situation": quiet at the office, playful at home, actions-only while presenting.
 *
 * <p>Profiles are ALPHABETICALLY ordered — CASE-INSENSITIVE ({@code TreeMap} with
 * {@link #PROFILE_ORDER}): the preference page's combo, the quick switcher's menu and its
 * {@link #next} cycle, and the serialized blob all follow that one order; the stored order
 * is irrelevant.</p>
 *
 * <p>JSON shape (one key, atomic):
 * {@code {"active":null,"profiles":{"Default":{"QUESTION":[…]}, …}}}. A profile may carry
 * the reserved key {@code "repeatUntilActive":true} (one toggle PER PROFILE): then its SOUND
 * actions repeat until the user is back at the computer (see {@link PeonNotifier});
 * written only when true, absent = false. The timing settings are reserved keys too —
 * {@code "minDurationMillis"} (gate: the turn must last this long before ANYTHING
 * fires), {@code "repeatIntervalMillis"} and {@code "repeatDurationMillis"} (the
 * repeat's interval and time cap) — each written only when &gt; 0, absent = unset
 * (no gate / {@link #DEFAULT_REPEAT_INTERVAL_MILLIS} / no cap).</p>
 *
 * <p>Read on every {@link PeonNotifier#fire} (events are rare; no RAM cache, no bounding
 * question) — a fresh instance each time, so instances are NEVER shared across threads;
 * the preference page holds one as its working copy and saves it on OK/Apply. Corrupt or
 * missing JSON falls back to {@link #defaults()} with a log line — notification config
 * must never throw into the chat path. Lenient per profile: one corrupt profile is
 * skipped, the others survive; unknown event keys inside a profile are filtered.
 *
 * <p>Clean break: the stored blob is authoritative once present — profiles and events
 * missing from it simply do not exist, they are NOT merged with the defaults. An
 * {@code active} name that no profile carries means NONE — no profile fires (the same
 * state as the deliberate "None" selection), it never falls back to a profile.</p>
 *
 * <p>Two UIs touch this model with DIFFERENT concerns: the quick switcher sets {@code active}
 * (what fires — {@link #setActive}, saved immediately); the preference page edits whichever
 * profile its combo selects ({@link #actionsOf}) and NEVER changes {@code active} — except
 * {@link #removeProfile}, which drops to NONE when the firing profile is the one removed.
 * The page's OK/Apply therefore preserves the stored {@code active}.</p>
 *
 * <p>Mutators assume the caller validates names (blank/duplicate) — the preference page
 * does that in its input dialogs; the model itself stays simple.</p>
 */
public final class EventProfiles {

    /**
     * The profile the bundled defaults seed. NOT the first-run active one — first run is
     * NONE (silent); the user picks a profile (or the quick switcher cycles to one).
     */
    public static final String DEFAULT_PROFILE_NAME = "Default";

    /** The label of the NONE state — the quick switcher's "no profile" entry. NOT a
     *  preference-page combo entry (the page only ever shows real profiles). */
    public static final String NONE_PROFILE_NAME = "None";

    private static final ILog LOG = Platform.getLog(EventProfiles.class);

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /**
     * The profile order — CASE-INSENSITIVE, so "home" sorts next to "Office", not after
     * "office". The tie-break is the natural string order: the page's duplicate check is
     * case-sensitive, so "home" and "Home" CAN coexist as two profiles — a plain
     * CASE_INSENSITIVE_ORDER map would treat them as the SAME key and silently overwrite one
     * (data loss). With the tie-break both survive, sorted adjacently and deterministically.
     */
    private static final Comparator<String> PROFILE_ORDER =
            String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder());
    /** The whole blob — hand-parsed so one corrupt profile cannot sink the others. */
    private static final TypeReference<Map<String, Object>> RAW_TYPE = new TypeReference<>() {};
    /** One profile's content — string keys first; an unknown event key must not fail the
     *  profile the way enum keys would, it is filtered below. */
    private static final TypeReference<Map<String, List<NotificationAction>>> PROFILE_TYPE =
            new TypeReference<>() {};
    /** The reserved key inside a profile object carrying the repeat flag — no event can be
     *  named like this (event keys are the fixed {@link PeonEvent} enum names). */
    private static final String REPEAT_KEY = "repeatUntilActive";
    /** Reserved keys carrying the per-profile timing settings — millis, written
     *  only when > 0 (0 = unset: no gate / default interval / no cap). */
    private static final String MIN_DURATION_KEY = "minDurationMillis";
    private static final String REPEAT_INTERVAL_KEY = "repeatIntervalMillis";
    private static final String REPEAT_DURATION_KEY = "repeatDurationMillis";
    /** The repeat interval used while none is stored — 60 s by design (the old
     *  10 s was a TEST value). */
    public static final long DEFAULT_REPEAT_INTERVAL_MILLIS = 60 * 1000L;

    /** The active profile — {@code null} means NONE: no profile, no actions fire. */
    @Nullable
    private String active;
    /** Case-insensitively ordered (PROFILE_ORDER) — the combo's order, the quick
     *  switcher's cycle and the "first remaining" fallback all follow it. */
    private final TreeMap<String, StoredProfile> profiles;

    /** One stored profile: its event → action lists, the per-profile repeat flag, and the
     *  timing settings (millis; 0 = unset — no gate / default interval / no cap). */
    private record StoredProfile(
            boolean repeatUntilActive,
            long minDurationMillis,
            long repeatIntervalMillis,
            long repeatDurationMillis,
            Map<PeonEvent, List<NotificationAction>> events) {}

    private EventProfiles(
            String active,
            TreeMap<String, StoredProfile> profiles) {
        this.active = active;
        this.profiles = profiles;
    }

    // ---------------------------------------------------------------- defaults / storage

    /**
     * The first-run state: one {@link #DEFAULT_PROFILE_NAME} profile carrying the bundled
     * defaults — and NOTHING active. First run is silent on purpose: the user picks a
     * profile (or cycles to one with the quick switcher) before any sound fires.
     */
    public static EventProfiles defaults() {
        var profiles = new TreeMap<String, StoredProfile>(PROFILE_ORDER);
        profiles.put(DEFAULT_PROFILE_NAME,
                new StoredProfile(false, 0, 0, 0, EventActions.editableDefaults()));
        return new EventProfiles(null, profiles);
    }

    /** The defaults serialized — written to the DefaultScope by the preference initializer. */
    public static String defaultsJson() {
        return defaults().toJson();
    }

    /** The stored profiles, or the defaults when absent or corrupt. Never null. */
    public static EventProfiles load() {
        String json = InstanceScope.INSTANCE.getNode(PeonConstants.PLUGIN_ID)
                .get(PeonConstants.PREF_EVENT_PROFILES, "");
        if (json.isBlank()) return defaults();
        try {
            Map<String, Object> raw = MAPPER.readValue(json, RAW_TYPE);
            // a TreeMap in PROFILE_ORDER — the stored order is irrelevant, profiles sort
            // case-insensitively
            var loaded = new TreeMap<String, StoredProfile>(PROFILE_ORDER);
            if (raw.get("profiles") instanceof Map<?, ?> profilesMap) {
                for (var entry : profilesMap.entrySet()) {
                    String name = String.valueOf(entry.getKey());
                    try {
                        loaded.put(name, parseProfile(name, entry.getValue()));
                    } catch (Exception e) {
                        LOG.warn("Ignoring corrupt profile '" + name + "' in "
                                + PeonConstants.PREF_EVENT_PROFILES, e);
                    }
                }
            }
            if (loaded.isEmpty()) return defaults();
            // an unknown or missing active name means NONE — never a silent fallback to a
            // profile the user did not pick (the same state as the deliberate "None")
            String active = raw.get("active") instanceof String name && loaded.containsKey(name)
                    ? name : null;
            return new EventProfiles(active, loaded);
        } catch (Exception e) {
            LOG.warn("Corrupt event.profiles config — using defaults. Fix or remove the "
                    + PeonConstants.PREF_EVENT_PROFILES + " preference.", e);
            return defaults();
        }
    }

    /** Persists the profiles as-is (the preference page's OK/Apply). */
    public void save() {
        try {
            var prefs = InstanceScope.INSTANCE.getNode(PeonConstants.PLUGIN_ID);
            prefs.put(PeonConstants.PREF_EVENT_PROFILES, toJson());
            prefs.flush();
        } catch (Exception e) {
            throw new RuntimeException("Failed to save event profiles config", e);
        }
    }

    private String toJson() {
        try {
            // per profile: the event map plus the repeat flag and the timing settings —
            // each written ONLY when set, so the common case keeps the flat
            // {"QUESTION":[…], …} shape
            var serializedProfiles = new LinkedHashMap<String, Object>();
            for (var entry : profiles.entrySet()) {
                var stored = entry.getValue();
                var profile = new LinkedHashMap<String, Object>();
                stored.events().forEach((event, list) ->
                        profile.put(event.name(), list));
                if (stored.repeatUntilActive()) profile.put(REPEAT_KEY, true);
                if (stored.minDurationMillis() > 0) {
                    profile.put(MIN_DURATION_KEY, stored.minDurationMillis());
                }
                if (stored.repeatIntervalMillis() > 0) {
                    profile.put(REPEAT_INTERVAL_KEY, stored.repeatIntervalMillis());
                }
                if (stored.repeatDurationMillis() > 0) {
                    profile.put(REPEAT_DURATION_KEY, stored.repeatDurationMillis());
                }
                serializedProfiles.put(entry.getKey(), profile);
            }
            var blob = new LinkedHashMap<String, Object>();
            blob.put("active", active);
            blob.put("profiles", serializedProfiles);
            return MAPPER.writeValueAsString(blob);
        } catch (Exception e) {
            // the profiles are in-memory values — this cannot happen, but "log OR throw"
            throw new IllegalStateException("Cannot serialize event profiles", e);
        }
    }

    /** One profile's stored content → flag + timing settings + full event map, lenient
     *  about unknown keys. */
    private static StoredProfile parseProfile(String profileName, @Nullable Object raw) {
        boolean repeat = false;
        long minDuration = 0;
        long repeatInterval = 0;
        long repeatDuration = 0;
        Map<String, Object> rest;
        if (raw == null) {
            rest = Map.of();
        } else if (raw instanceof Map<?, ?> rawMap) {
            rest = new LinkedHashMap<>();
            for (var entry : rawMap.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (REPEAT_KEY.equals(key)) {
                    repeat = Boolean.TRUE.equals(entry.getValue());
                } else if (MIN_DURATION_KEY.equals(key)) {
                    minDuration = millisOrZero(entry.getValue());
                } else if (REPEAT_INTERVAL_KEY.equals(key)) {
                    repeatInterval = millisOrZero(entry.getValue());
                } else if (REPEAT_DURATION_KEY.equals(key)) {
                    repeatDuration = millisOrZero(entry.getValue());
                } else {
                    rest.put(key, entry.getValue());
                }
            }
        } else {
            // not a profile object at all — throw so the caller skips this profile (the
            // lenient rule: one corrupt profile must not sink the others)
            throw new IllegalArgumentException("Profile content is not an object: " + raw);
        }
        Map<String, List<NotificationAction>> parsed =
                rest.isEmpty() ? Map.of() : MAPPER.convertValue(rest, PROFILE_TYPE);
        var profile = new EnumMap<PeonEvent, List<NotificationAction>>(PeonEvent.class);
        for (var entry : parsed.entrySet()) {
            PeonEvent event = eventOrNull(entry.getKey());
            if (event == null) {
                LOG.warn("Ignoring unknown event key in profile '" + profileName + "' of "
                        + PeonConstants.PREF_EVENT_PROFILES + ": " + entry.getKey());
                continue;
            }
            profile.put(event, entry.getValue() == null ? List.of() : entry.getValue());
        }
        // a stored profile may miss events — empty list, never a merge with the defaults
        for (PeonEvent event : PeonEvent.values()) {
            profile.putIfAbsent(event, List.of());
        }
        return new StoredProfile(repeat, minDuration, repeatInterval, repeatDuration, profile);
    }

    /** A stored millis value — negative or non-numeric reads as 0 (unset). */
    private static long millisOrZero(@Nullable Object value) {
        return value instanceof Number number ? Math.max(0, number.longValue()) : 0;
    }

    @Nullable
    private static PeonEvent eventOrNull(String name) {
        for (PeonEvent event : PeonEvent.values()) {
            if (event.name().equals(name)) return event;
        }
        return null;
    }

    // ---------------------------------------------------------------- runtime query

    /** The action list of one event in the ACTIVE profile — empty when it has none. */
    public List<NotificationAction> actionsFor(PeonEvent event) {
        return activeActions().getOrDefault(event, List.of());
    }

    // ---------------------------------------------------------------- working copy (page)

    /**
     * The LIVE, mutable map of the ACTIVE (firing) profile — the fire path's view. NONE
     * (no active profile) yields an empty, immutable map — nothing fires. Every stored
     * profile map carries all events.
     */
    public Map<PeonEvent, List<NotificationAction>> activeActions() {
        var profile = active == null ? null : profiles.get(active);
        return profile == null ? Map.of() : profile.events();
    }

    /**
     * The LIVE, mutable map of the NAMED profile — the preference page edits it in place
     * (the profile its combo selects, whatever is firing). Unknown or {@code null} names
     * yield an empty, immutable map — there is nothing to edit then.
     */
    public Map<PeonEvent, List<NotificationAction>> actionsOf(@Nullable String name) {
        var profile = name == null ? null : profiles.get(name);
        return profile == null ? Map.of() : profile.events();
    }

    /** Whether the ACTIVE (firing) profile repeats its sounds until the user is back —
     *  NONE (no active profile) is always {@code false}. */
    public boolean repeatUntilActive() {
        return active != null && repeatUntilActive(active);
    }

    /** The repeat flag of the NAMED profile — unknown or {@code null} names are
     *  {@code false} (nothing to repeat then). */
    public boolean repeatUntilActive(@Nullable String name) {
        var profile = name == null ? null : profiles.get(name);
        return profile != null && profile.repeatUntilActive();
    }

    /** Sets the repeat flag of the NAMED profile — unknown or {@code null} names are
     *  ignored (the page validates its combo selection before calling). */
    public void setRepeatUntilActive(@Nullable String name, boolean value) {
        var profile = name == null ? null : profiles.get(name);
        if (profile != null) {
            profiles.put(name, new StoredProfile(value, profile.minDurationMillis(),
                    profile.repeatIntervalMillis(), profile.repeatDurationMillis(),
                    profile.events()));
        }
    }

    // ---------------------------------------------------------------- timing settings

    /** The ACTIVE profile's minimum turn duration before ANYTHING fires — 0 = no gate. */
    public long minDurationMillis() {
        return minDurationMillis(active);
    }

    /** The NAMED profile's minimum turn duration — 0 (unknown profile included) = no gate. */
    public long minDurationMillis(@Nullable String name) {
        var profile = name == null ? null : profiles.get(name);
        return profile == null ? 0 : profile.minDurationMillis();
    }

    /** Sets the NAMED profile's minimum turn duration — negatives clamp to 0 (no gate). */
    public void setMinDurationMillis(@Nullable String name, long millis) {
        var profile = name == null ? null : profiles.get(name);
        if (profile != null) {
            profiles.put(name, new StoredProfile(profile.repeatUntilActive(),
                    Math.max(0, millis), profile.repeatIntervalMillis(),
                    profile.repeatDurationMillis(), profile.events()));
        }
    }

    /** The ACTIVE profile's repeat interval — the stored one, or
     *  {@link #DEFAULT_REPEAT_INTERVAL_MILLIS} while none is stored. */
    public long repeatIntervalMillis() {
        return repeatIntervalMillis(active);
    }

    /** The NAMED profile's repeat interval — the stored one, or the default while unset
     *  (unknown profiles get the default too; the repeat never runs for them anyway). */
    public long repeatIntervalMillis(@Nullable String name) {
        var profile = name == null ? null : profiles.get(name);
        long stored = profile == null ? 0 : profile.repeatIntervalMillis();
        return stored > 0 ? stored : DEFAULT_REPEAT_INTERVAL_MILLIS;
    }

    /** Sets the NAMED profile's repeat interval — negatives clamp to 0 (default applies). */
    public void setRepeatIntervalMillis(@Nullable String name, long millis) {
        var profile = name == null ? null : profiles.get(name);
        if (profile != null) {
            profiles.put(name, new StoredProfile(profile.repeatUntilActive(),
                    profile.minDurationMillis(), Math.max(0, millis),
                    profile.repeatDurationMillis(), profile.events()));
        }
    }

    /** The ACTIVE profile's repeat time cap — 0 = no cap (activity and the attempt cap
     *  bound the repeat then). */
    public long repeatDurationMillis() {
        return repeatDurationMillis(active);
    }

    /** The NAMED profile's repeat time cap — 0 (unknown profile included) = no cap. */
    public long repeatDurationMillis(@Nullable String name) {
        var profile = name == null ? null : profiles.get(name);
        return profile == null ? 0 : profile.repeatDurationMillis();
    }

    /** Sets the NAMED profile's repeat time cap — negatives clamp to 0 (no cap). */
    public void setRepeatDurationMillis(@Nullable String name, long millis) {
        var profile = name == null ? null : profiles.get(name);
        if (profile != null) {
            profiles.put(name, new StoredProfile(profile.repeatUntilActive(),
                    profile.minDurationMillis(), profile.repeatIntervalMillis(),
                    Math.max(0, millis), profile.events()));
        }
    }

    /** The profile names in combo order. */
    public List<String> names() {
        return List.copyOf(profiles.keySet());
    }

    /** The active profile's name, or {@code null} for NONE — no profile fires. */
    @Nullable
    public String active() {
        return active;
    }

    /** Sets the active profile; {@code null} selects NONE, unknown names are ignored. */
    public void setActive(@Nullable String name) {
        if (name == null || profiles.containsKey(name)) active = name;
    }

    /**
     * The name following the given one in the quick switcher's cycle — NONE is part of it:
     * {@code null → first profile → … → last profile → null}. A single profile therefore
     * alternates with NONE rather than sitting still.
     */
    @Nullable
    public String next(@Nullable String name) {
        var list = names();
        if (list.isEmpty()) return null;
        if (name == null) return list.get(0);
        int index = list.indexOf(name);
        if (index < 0) return list.get(0);
        return index == list.size() - 1 ? null : list.get(index + 1);
    }

    /** Adds a profile seeded with the bundled defaults — does NOT make it active (the
     *  quick switcher decides what fires; the page selects it for editing). */
    public void addProfile(String name) {
        profiles.put(name, new StoredProfile(false, 0, 0, 0, EventActions.editableDefaults()));
    }

    /** Copies the {@code source} profile under a new name — does NOT make the copy active.
     *  The repeat flag and the timing settings travel with the copy. */
    public void duplicateProfile(String source, String name) {
        var src = profiles.get(source);
        if (src != null) {
            profiles.put(name, new StoredProfile(src.repeatUntilActive(),
                    src.minDurationMillis(), src.repeatIntervalMillis(),
                    src.repeatDurationMillis(), copyOf(src.events())));
        }
    }

    /**
     * Renames the {@code from} profile — its position follows the new name (profiles are
     * alphabetically ordered, there is no "position" to keep). If the renamed profile is
     * the FIRING one, {@code active} follows the new name — the quick switcher must keep
     * showing the profile the user picked.
     */
    public void renameProfile(String from, String to) {
        if (from.equals(to)) return;
        var content = profiles.remove(from);
        if (content != null) profiles.put(to, content);
        if (from.equals(active)) active = to;
    }

    /**
     * Removes the {@code name} profile. If it is the FIRING one, {@code active} drops to
     * NONE — the quick switcher falls back to "None"; there is no sibling fallback. The
     * last profile can never be removed — the page disables the button, this is a no-op
     * safeguard. Unknown names are ignored.
     */
    public void removeProfile(String name) {
        if (!profiles.containsKey(name) || profiles.size() <= 1) return;
        profiles.remove(name);
        if (name.equals(active)) active = null;
    }

    private static Map<PeonEvent, List<NotificationAction>> copyOf(
            Map<PeonEvent, List<NotificationAction>> source) {
        var copy = new EnumMap<PeonEvent, List<NotificationAction>>(PeonEvent.class);
        for (var entry : source.entrySet()) {
            copy.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        return copy;
    }
}
