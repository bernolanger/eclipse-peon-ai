package org.sterl.llmpeon.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.junit.After;
import org.junit.Test;
import org.sterl.llmpeon.parts.PeonConstants;
import org.sterl.llmpeon.parts.notifications.ActionType;
import org.sterl.llmpeon.parts.notifications.EventActions;
import org.sterl.llmpeon.parts.notifications.EventProfiles;
import org.sterl.llmpeon.parts.notifications.NotificationAction;
import org.sterl.llmpeon.parts.notifications.PeonEvent;

/**
 * The {@code event.profiles} preference contract — named sets of event → action lists,
 * the active profile, lenient reads and the page's profile operations
 * (org.sterl.llmpeon/docs/event-hooks.md).
 *
 * <p>The tests write the REAL plugin node — inside the PDE runtime workspace that is the
 * isolated test workspace; every test removes its key again in {@code @After}.</p>
 */
public class EventProfilesTest {

    @After
    public void cleanUpStore() {
        node().remove(PeonConstants.PREF_EVENT_PROFILES);
    }

    // ---------------------------------------------------------------- content (EventActions)

    // UC-EVENTHOOK-23
    @Test
    public void defaultsCarryOneBundledSoundForQuestionDoneError() {
        var defaults = EventActions.defaults();

        assertEquals("bundled:question", single(defaults, PeonEvent.QUESTION).sound());
        assertEquals("bundled:done", single(defaults, PeonEvent.DONE).sound());
        assertEquals("bundled:error", single(defaults, PeonEvent.ERROR).sound());
        assertEquals(ActionType.SOUND, single(defaults, PeonEvent.QUESTION).type());
        assertTrue("abort starts silent", defaults.get(PeonEvent.ABORT).isEmpty());
        assertTrue("rate limit starts silent", defaults.get(PeonEvent.RATE_LIMIT).isEmpty());
    }

    // UC-EVENTHOOK-23
    @Test
    public void editableDefaultsAreIndependentOfTheImmutableOnes() {
        var editable = EventActions.editableDefaults();
        editable.get(PeonEvent.QUESTION).add(NotificationAction.focus());

        assertEquals("the editable copy must not touch the defaults",
                1, EventActions.defaults().get(PeonEvent.QUESTION).size());
    }

    // UC-EVENTHOOK-22
    @Test
    public void theTtsFactoryNormalizesBlankLanguageToUnset() {
        assertNull("blank language means unset — never stored, never sent",
                NotificationAction.tts("Hallo", "   ").language());
        assertEquals("en", NotificationAction.tts("Hello", " en ").language());
    }

    // ---------------------------------------------------------------- storage

    // UC-EVENTHOOK-23
    @Test
    public void defaultsJsonRoundtripsThroughTheStore() {
        node().put(PeonConstants.PREF_EVENT_PROFILES, EventProfiles.defaultsJson());

        var loaded = EventProfiles.load();

        // THEN first run is SILENT: the Default profile exists with the bundled sounds,
        // but nothing is active — no event fires until a profile is picked
        assertEquals(List.of(EventProfiles.DEFAULT_PROFILE_NAME), loaded.names());
        assertNull("no profile is active by default", loaded.active());
        assertTrue("NONE fires nothing — not even the bundled sounds",
                loaded.actionsFor(PeonEvent.QUESTION).isEmpty());
        // AND activating the Default profile reveals its bundled lists intact
        loaded.setActive(EventProfiles.DEFAULT_PROFILE_NAME);
        assertEquals(EventActions.defaults().get(PeonEvent.QUESTION),
                loaded.actionsFor(PeonEvent.QUESTION));
        assertEquals(EventActions.defaults().get(PeonEvent.ERROR),
                loaded.actionsFor(PeonEvent.ERROR));
    }

    // UC-EVENTHOOK-55
    @Test
    public void savedProfilesSurviveARoundtrip() {
        // GIVEN two profiles, the second one active
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"home","profiles":{
                   "office":{"QUESTION":[{"type":"SOUND","sound":"bundled:done"},
                                          {"type":"PROGRAM","command":"echo hi"}],
                             "DONE":[{"type":"FOCUS"}]},
                   "home":{"DONE":[{"type":"TTS","message":"Welcome home","language":"de"}]}}}
                """);

        var loaded = EventProfiles.load();

        // THEN names are ALPHABETICALLY ordered (stored order is irrelevant) and the
        // active profile drives actionsFor
        assertEquals(List.of("home", "office"), loaded.names());
        assertEquals("home", loaded.active());
        assertTrue("home has no QUESTION — empty, never merged with office's list",
                loaded.actionsFor(PeonEvent.QUESTION).isEmpty());
        assertEquals("de", loaded.actionsFor(PeonEvent.DONE).get(0).language());

        // AND switching the active profile shows the other one's lists intact
        loaded.setActive("office");
        assertEquals(List.of(NotificationAction.sound("bundled:done"),
                NotificationAction.program("echo hi")), loaded.actionsFor(PeonEvent.QUESTION));
        assertEquals(List.of(NotificationAction.focus()), loaded.actionsFor(PeonEvent.DONE));
    }

    // UC-EVENTHOOK-25
    @Test
    public void namesAreAlphabeticallyOrderedRegardlessOfTheStoredOrder() {
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":null,"profiles":{"zebra":{},"apple":{},"Banana":{}}}
                """);

        var loaded = EventProfiles.load();

        // THEN the order is alphabetical BUT CASE-INSENSITIVE: apple < Banana < zebra —
        // a case-sensitive sort would put Banana first, so this also pins the
        // comparator itself
        assertEquals(List.of("apple", "Banana", "zebra"), loaded.names());
        // AND the quick switcher's cycle walks that same order
        assertEquals("apple", loaded.next(null));
        assertEquals("Banana", loaded.next("apple"));
        assertEquals("zebra", loaded.next("Banana"));
        assertNull("the last profile wraps to NONE", loaded.next("zebra"));
    }

    // UC-EVENTHOOK-26
    @Test
    public void caseOnlyDistinctNamesSurviveSortingAsAdjacentTies() {
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"home","profiles":{"office":{},"home":{},"Home":{}}}
                """);

        var loaded = EventProfiles.load();

        // THEN all three profiles SURVIVE — the page's duplicate check is case-sensitive,
        // so "home" and "Home" are two profiles; a plain case-insensitive map would treat
        // them as one key and silently drop one (data loss)
        assertEquals(List.of("Home", "home", "office"), loaded.names());
        // AND they sort adjacently (case-insensitive), the tie broken deterministically by
        // the natural string order (uppercase first) — and the cycle walks all three
        assertEquals("Home", loaded.next(null));
        assertEquals("home", loaded.next("Home"));
        assertEquals("office", loaded.next("home"));
        assertNull(loaded.next("office"));
    }

    // UC-EVENTHOOK-22
    @Test
    public void ttsLanguageRoundtripsAndBlankMeansUnset() {
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"DONE":[
                   {"type":"TTS","message":"Task finished","language":"en"},
                   {"type":"TTS","message":"Hallo","language":"   "},
                   {"type":"TTS","message":"Ohne Sprache"}]}}}
                """);

        var done = EventProfiles.load().actionsFor(PeonEvent.DONE);

        // THEN the set language roundtrips ...
        assertEquals("en", done.get(0).language());
        // ... a blank one stays blank in the store — every consumer treats blank as unset
        assertTrue(done.get(1).language() != null && done.get(1).language().isBlank());
        // ... and a missing one loads as null
        assertNull(done.get(2).language());
    }

    // UC-EVENTHOOK-56
    @Test
    public void corruptJsonFallsBackToDefaults() {
        node().put(PeonConstants.PREF_EVENT_PROFILES, "{ not json at all");

        var loaded = EventProfiles.load();

        assertEquals("a corrupt config must never throw into the chat path",
                List.of(EventProfiles.DEFAULT_PROFILE_NAME), loaded.names());
        assertTrue("the fallback is the silent default state — nothing fires",
                loaded.active() == null && loaded.actionsFor(PeonEvent.QUESTION).isEmpty());
    }

    // UC-EVENTHOOK-56
    @Test
    public void emptyProfilesFallBackToDefaults() {
        node().put(PeonConstants.PREF_EVENT_PROFILES, "{\"active\":\"x\",\"profiles\":{}}");

        var loaded = EventProfiles.load();

        assertEquals(List.of(EventProfiles.DEFAULT_PROFILE_NAME), loaded.names());
        assertNull(loaded.active());
    }

    // UC-EVENTHOOK-27
    @Test
    public void unknownActiveMeansNoneNotAFallback() {
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"deleted-by-hand","profiles":{"first":{"DONE":[{"type":"FOCUS"}]},
                                                        "second":{}}}
                """);

        var loaded = EventProfiles.load();

        // THEN an active name no profile carries means NONE — never a silent fallback to a
        // profile the user did not pick
        assertNull(loaded.active());
        assertTrue(loaded.actionsFor(PeonEvent.DONE).isEmpty());
        // AND the profiles themselves survive — picking one shows its lists
        loaded.setActive("first");
        assertEquals(1, loaded.actionsFor(PeonEvent.DONE).size());
    }

    // UC-EVENTHOOK-57
    @Test
    public void oneCorruptProfileDoesNotSinkTheOthers() {
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"good","profiles":{
                   "broken":"not-a-profile-object",
                   "good":{"DONE":[{"type":"FOCUS"}]}}}
                """);

        var loaded = EventProfiles.load();

        // THEN the corrupt profile is skipped, the good one survives
        assertEquals(List.of("good"), loaded.names());
        assertEquals("good", loaded.active());
        assertEquals(1, loaded.actionsFor(PeonEvent.DONE).size());
    }

    // UC-EVENTHOOK-58
    @Test
    public void unknownEventKeysAreIgnoredAndMissingEventsStayEmpty() {
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{
                   "QUESTION":[{"type":"SOUND","sound":"bundled:done","futureField":"x"}],
                   "NOT_AN_EVENT":[{"type":"FOCUS"}]}}}
                """);

        var loaded = EventProfiles.load();

        assertEquals("bundled:done", single(loaded.activeActions(), PeonEvent.QUESTION).sound());
        assertTrue("a stored profile without DONE gets an empty list — no merge",
                loaded.actionsFor(PeonEvent.DONE).isEmpty());
    }

    // UC-EVENTHOOK-48
    @Test
    public void theRepeatFlagRoundtripsPerProfile() {
        // GIVEN one profile carrying the repeat flag, one without
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"home","profiles":{
                   "office":{"repeatUntilActive":true,"DONE":[{"type":"FOCUS"}]},
                   "home":{"DONE":[{"type":"SOUND","sound":"bundled:done"}]}}}
                """);

        var loaded = EventProfiles.load();

        // THEN the flag is PER PROFILE — and the active-profile query follows the firing one
        assertTrue(loaded.repeatUntilActive("office"));
        assertFalse(loaded.repeatUntilActive("home"));
        assertFalse("unknown names are false", loaded.repeatUntilActive("nope"));
        assertFalse("NONE is false", loaded.repeatUntilActive(null));
        assertFalse("home fires — home does not repeat", loaded.repeatUntilActive());
        loaded.setActive("office");
        assertTrue("office fires — office repeats", loaded.repeatUntilActive());

        // AND saving writes the flag ONLY for the profile that carries it (the flat shape
        // stays flat — absent key = false)
        loaded.save();
        String json = node().get(PeonConstants.PREF_EVENT_PROFILES, "");
        assertEquals("exactly one repeatUntilActive key expected in:\n" + json,
                1, json.split("repeatUntilActive", -1).length - 1);

        // AND a reload keeps both flags, a setter flips one, rename/duplicate carry it
        // along, and a NEW profile starts without it
        var reloaded = EventProfiles.load();
        assertTrue(reloaded.repeatUntilActive("office"));
        assertFalse(reloaded.repeatUntilActive("home"));
        reloaded.setRepeatUntilActive("home", true);
        assertTrue(reloaded.repeatUntilActive("home"));
        reloaded.renameProfile("office", "workspace");
        assertTrue("the flag rides the rename", reloaded.repeatUntilActive("workspace"));
        reloaded.duplicateProfile("workspace", "copy");
        assertTrue("the flag rides the duplicate", reloaded.repeatUntilActive("copy"));
        reloaded.addProfile("fresh");
        assertFalse("a new profile starts silent — no repeat", reloaded.repeatUntilActive("fresh"));
    }

    // UC-EVENTHOOK-40
    @Test
    public void theTimingSettingsRoundtripPerProfile() {
        // GIVEN one profile carrying all three timing settings, one carrying none
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"home","profiles":{
                   "office":{"minDurationMillis":5000,"repeatIntervalMillis":20000,
                             "repeatDurationMillis":600000,"DONE":[{"type":"FOCUS"}]},
                   "home":{"DONE":[{"type":"SOUND","sound":"bundled:done"}]}}}
                """);

        var loaded = EventProfiles.load();

        // THEN the settings are PER PROFILE ...
        assertEquals(5000, loaded.minDurationMillis("office"));
        assertEquals(20000, loaded.repeatIntervalMillis("office"));
        assertEquals(600000, loaded.repeatDurationMillis("office"));
        // ... unset means: no gate / the DEFAULT interval / no cap ...
        assertEquals(0, loaded.minDurationMillis("home"));
        assertEquals(EventProfiles.DEFAULT_REPEAT_INTERVAL_MILLIS,
                loaded.repeatIntervalMillis("home"));
        assertEquals(0, loaded.repeatDurationMillis("home"));
        // ... and the active-profile queries follow the firing one
        assertEquals(0, loaded.minDurationMillis());
        assertEquals(EventProfiles.DEFAULT_REPEAT_INTERVAL_MILLIS, loaded.repeatIntervalMillis());
        assertEquals(0, loaded.repeatDurationMillis());
        loaded.setActive("office");
        assertEquals(5000, loaded.minDurationMillis());
        assertEquals(20000, loaded.repeatIntervalMillis());
        assertEquals(600000, loaded.repeatDurationMillis());

        // AND unknown names read as unset — never a crash
        assertEquals(0, loaded.minDurationMillis("nope"));
        assertEquals(EventProfiles.DEFAULT_REPEAT_INTERVAL_MILLIS,
                loaded.repeatIntervalMillis("nope"));
        assertEquals(0, loaded.repeatDurationMillis("nope"));
        assertEquals(0, loaded.repeatDurationMillis(null));

        // AND negatives clamp to unset
        loaded.setMinDurationMillis("home", -5);
        assertEquals(0, loaded.minDurationMillis("home"));
        loaded.setRepeatIntervalMillis("home", -1);
        assertEquals(EventProfiles.DEFAULT_REPEAT_INTERVAL_MILLIS,
                loaded.repeatIntervalMillis("home"));
        loaded.setRepeatDurationMillis("home", -1);
        assertEquals(0, loaded.repeatDurationMillis("home"));

        // AND saving writes ONLY the keys that are set: office's three, home's none
        loaded.save();
        String json = node().get(PeonConstants.PREF_EVENT_PROFILES, "");
        assertEquals("minDurationMillis written exactly once in:\n" + json,
                1, json.split("minDurationMillis", -1).length - 1);
        assertEquals("repeatIntervalMillis written exactly once in:\n" + json,
                1, json.split("repeatIntervalMillis", -1).length - 1);
        assertEquals("repeatDurationMillis written exactly once in:\n" + json,
                1, json.split("repeatDurationMillis", -1).length - 1);

        // AND a reload keeps them, rename/duplicate carry them along, and a NEW profile
        // starts unset (default interval)
        var reloaded = EventProfiles.load();
        assertEquals(5000, reloaded.minDurationMillis("office"));
        assertEquals(20000, reloaded.repeatIntervalMillis("office"));
        assertEquals(600000, reloaded.repeatDurationMillis("office"));
        reloaded.renameProfile("office", "workspace");
        assertEquals(5000, reloaded.minDurationMillis("workspace"));
        assertEquals(600000, reloaded.repeatDurationMillis("workspace"));
        reloaded.duplicateProfile("workspace", "copy");
        assertEquals(20000, reloaded.repeatIntervalMillis("copy"));
        reloaded.addProfile("fresh");
        assertEquals(0, reloaded.minDurationMillis("fresh"));
        assertEquals(EventProfiles.DEFAULT_REPEAT_INTERVAL_MILLIS,
                reloaded.repeatIntervalMillis("fresh"));
        assertEquals(0, reloaded.repeatDurationMillis("fresh"));
    }

    // UC-EVENTHOOK-40
    @Test
    public void garbageTimingValuesReadAsUnset() {
        // GIVEN negative, non-numeric and null values in the reserved keys
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{
                   "minDurationMillis":-3,
                   "repeatIntervalMillis":"not-a-number",
                   "repeatDurationMillis":null,
                   "DONE":[{"type":"FOCUS"}]}}}
                """);

        var loaded = EventProfiles.load();

        // THEN every garbage value reads as unset — no gate, DEFAULT interval, no cap
        assertEquals(0, loaded.minDurationMillis("p"));
        assertEquals(EventProfiles.DEFAULT_REPEAT_INTERVAL_MILLIS,
                loaded.repeatIntervalMillis("p"));
        assertEquals(0, loaded.repeatDurationMillis("p"));
    }

    // UC-EVENTHOOK-59
    @Test
    public void thePreferenceKeyIsPinnedAsLiteral() {
        // the workspace preference name IS the contract — renaming it has to fail here
        assertEquals("event.profiles", PeonConstants.PREF_EVENT_PROFILES);
        assertTrue("scratch sanity: node is writable",
                node().get(PeonConstants.PREF_EVENT_PROFILES + ".scratch-" + UUID.randomUUID(), "") != null);
    }

    // ---------------------------------------------------------------- profile operations

    // UC-EVENTHOOK-24
    @Test
    public void addProfileSeedsTheDefaultsAndStaysSilent() {
        var profiles = EventProfiles.defaults();

        profiles.addProfile("office");

        assertEquals(List.of("Default", "office"), profiles.names());
        // THEN adding does NOT activate — the quick switcher decides what fires
        assertNull("a new profile must not become the firing profile", profiles.active());
        assertTrue(profiles.actionsFor(PeonEvent.QUESTION).isEmpty());
        // AND the new profile carries the bundled defaults, editable without touching the seeded one
        assertEquals("bundled:question", single(profiles.actionsOf("office"), PeonEvent.QUESTION).sound());
        profiles.actionsOf("office").get(PeonEvent.QUESTION).clear();
        assertEquals("the seeded profile keeps its list",
                1, profiles.actionsOf("Default").get(PeonEvent.QUESTION).size());
    }

    // UC-EVENTHOOK-32
    @Test
    public void duplicateProfileCopiesIndependentlyWithoutActivating() {
        var profiles = EventProfiles.defaults();
        profiles.setActive(EventProfiles.DEFAULT_PROFILE_NAME);
        profiles.actionsOf("Default").get(PeonEvent.QUESTION).add(NotificationAction.focus());
        // source "Default" QUESTION: [bundled:question, focus] = 2 actions

        profiles.duplicateProfile("Default", "home");

        // THEN the copy carries the source's actions at duplicate time ...
        assertEquals(List.of("Default", "home"), profiles.names());
        assertEquals(2, profiles.actionsOf("home").get(PeonEvent.QUESTION).size());
        // ... and is NOT activated — the quick switcher keeps firing "Default"
        assertEquals("Default", profiles.active());

        // AND later edits do not leak back into the source profile
        profiles.actionsOf("home").get(PeonEvent.QUESTION).add(NotificationAction.program("echo hi"));
        assertEquals(3, profiles.actionsOf("home").get(PeonEvent.QUESTION).size());
        assertEquals("the source must keep exactly its two actions",
                2, profiles.actionsOf("Default").get(PeonEvent.QUESTION).size());
    }

    // UC-EVENTHOOK-33
    @Test
    public void renameFollowsTheFiringProfileAndResorts() {
        var profiles = EventProfiles.defaults();
        profiles.addProfile("second");
        profiles.setActive("Default");

        profiles.renameProfile("Default", "zebra");

        // THEN the renamed profile sorts under its NEW name (there is no position to keep)
        assertEquals(List.of("second", "zebra"), profiles.names());
        // AND the firing name follows the rename — the quick switcher keeps showing the
        // profile the user picked
        assertEquals("zebra", profiles.active());
    }

    // UC-EVENTHOOK-33
    @Test
    public void renameLeavesTheFiringProfileAloneWhenAnotherIsRenamed() {
        var profiles = EventProfiles.defaults();
        profiles.addProfile("second");
        profiles.setActive("second");

        profiles.renameProfile("Default", "office");

        assertEquals(List.of("office", "second"), profiles.names());
        assertEquals("second", profiles.active());
    }

    // UC-EVENTHOOK-34
    @Test
    public void removingTheFiringProfileFallsToNone() {
        var profiles = EventProfiles.defaults();
        profiles.addProfile("second");
        profiles.setActive("second");

        profiles.removeProfile("second");

        // THEN the firing profile is gone and NOTHING takes its place — the quick
        // switcher falls back to None, no sibling promotion
        assertEquals(List.of("Default"), profiles.names());
        assertNull(profiles.active());
        assertTrue(profiles.actionsFor(PeonEvent.QUESTION).isEmpty());
    }

    // UC-EVENTHOOK-34
    @Test
    public void removingAnotherProfileLeavesTheFiringOneAlone() {
        var profiles = EventProfiles.defaults();
        profiles.addProfile("second");
        profiles.setActive("second");

        profiles.removeProfile("Default");

        assertEquals(List.of("second"), profiles.names());
        assertEquals("second", profiles.active());
    }

    // UC-EVENTHOOK-35
    @Test
    public void theLastProfileCanBeNeverRemoved() {
        var profiles = EventProfiles.defaults();
        profiles.setActive(EventProfiles.DEFAULT_PROFILE_NAME);

        profiles.removeProfile("Default");

        assertEquals(List.of("Default"), profiles.names());
        assertEquals("Default", profiles.active());
    }

    // UC-EVENTHOOK-35
    @Test
    public void removeIgnoresUnknownNames() {
        var profiles = EventProfiles.defaults();
        profiles.setActive(EventProfiles.DEFAULT_PROFILE_NAME);

        profiles.removeProfile("nope");

        assertEquals(List.of("Default"), profiles.names());
        assertEquals("Default", profiles.active());
    }

    // UC-EVENTHOOK-36
    @Test
    public void setActiveIgnoresUnknownNamesAndAcceptsNone() {
        var profiles = EventProfiles.defaults();
        profiles.setActive(EventProfiles.DEFAULT_PROFILE_NAME);

        profiles.setActive("nope");

        assertEquals("Default", profiles.active());
        // AND null is a real selection — NONE
        profiles.setActive(null);
        assertNull(profiles.active());
    }

    // ---------------------------------------------------------------- quick switcher (next)

    // UC-EVENTHOOK-51
    @Test
    public void nextWalksTheCycleNoneFirstProfilesThenNoneAgain() {
        var profiles = EventProfiles.defaults();
        profiles.addProfile("office");
        profiles.addProfile("home"); // alphabetical order: Default, home, office

        // THEN NONE is part of the cycle: null → first profile, last profile → null
        assertEquals("Default", profiles.next(null));
        assertEquals("home", profiles.next("Default"));
        assertEquals("office", profiles.next("home"));
        assertNull("the last profile wraps to NONE", profiles.next("office"));
    }

    // UC-EVENTHOOK-51
    @Test
    public void nextWithOneProfileAlternatesWithNone() {
        var profiles = EventProfiles.defaults();

        // THEN a single profile does not sit still — the click alternates Default ↔ None
        assertEquals("Default", profiles.next(null));
        assertNull(profiles.next("Default"));
    }

    // UC-EVENTHOOK-52
    @Test
    public void theQuickSwitcherPathPersistsTheCycledProfile() {
        // GIVEN two stored profiles (sorted: home, office), the FIRST one active
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"home","profiles":{
                   "office":{"DONE":[{"type":"FOCUS"}]},
                   "home":{"DONE":[{"type":"SOUND","sound":"bundled:done"}]}}}}
                """);

        // WHEN the toolbar click runs its path: load, next(active), setActive, save
        var profiles = EventProfiles.load();
        assertEquals(List.of("home", "office"), profiles.names());
        profiles.setActive(profiles.next(profiles.active()));
        profiles.save();

        // THEN the cycle survives a reload — the next event runs the new profile
        var reloaded = EventProfiles.load();
        assertEquals("office", reloaded.active());
        assertEquals(ActionType.FOCUS, single(reloaded.activeActions(), PeonEvent.DONE).type());

        // AND the cycle continues past the last profile into NONE — and stays silent there
        var again = EventProfiles.load();
        again.setActive(again.next(again.active()));
        again.save();
        assertNull("the last profile wraps to NONE", EventProfiles.load().active());

        // AND one more click leaves NONE — the cycle never gets stuck, it re-enters at the
        // FIRST profile alphabetically, with its sound intact
        var third = EventProfiles.load();
        third.setActive(third.next(third.active()));
        third.save();
        var cycled = EventProfiles.load();
        assertEquals("home", cycled.active());
        assertEquals("bundled:done", single(cycled.activeActions(), PeonEvent.DONE).sound());
    }

    // ---------------------------------------------------------------- helpers

    private static NotificationAction single(Map<PeonEvent, List<NotificationAction>> config,
            PeonEvent event) {
        var actions = config.get(event);
        assertEquals("expected exactly one action for " + event, 1, actions.size());
        return actions.get(0);
    }

    private static org.eclipse.core.runtime.preferences.IEclipsePreferences node() {
        return InstanceScope.INSTANCE.getNode(PeonConstants.PLUGIN_ID);
    }
}
