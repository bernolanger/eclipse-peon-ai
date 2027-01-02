package org.sterl.llmpeon.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.junit.After;
import org.junit.Test;
import org.sterl.llmpeon.parts.PeonConstants;
import org.sterl.llmpeon.parts.notifications.ActionType;
import org.sterl.llmpeon.parts.notifications.NotificationAction;
import org.sterl.llmpeon.parts.notifications.PeonEvent;
import org.sterl.llmpeon.parts.notifications.PeonNotifier;

/**
 * The repeat-until-the-user-is-back contract: a profile with {@code repeatUntilActive}
 * starts its timer WHEN THE SOUND STARTS PLAYING; if no Eclipse input event arrives during
 * the interval, the sound plays again and the timer restarts — stopping the moment the user
 * is active, at the profile's time cap (or, without one, after an attempt cap) so it can
 * never loop forever (org.sterl.llmpeon/docs/event-hooks.md).
 *
 * <p>The seams the repeat needs are overridden: {@code execute} records instead of playing,
 * the active check comes from the test. The INTERVAL is NOT a seam — it is a stored
 * per-profile setting, so the fast-round tests write {@code "repeatIntervalMillis":20} into
 * the profile JSON. No sound device, no display, no real waits. The store is the REAL plugin
 * node (isolated PDE test workspace), removed in {@code @After}.</p>
 */
public class PeonNotifierRepeatTest {

    /** Generous wait window for the (short-interval) repeat job to reach its expected state. */
    private static final long AWAIT_MILLIS = 5000;
    /** Margin proving the loop STOPPED — several intervals, so a runaway repeat shows up. */
    private static final long QUIET_MILLIS = 300;
    /** The elapsed handed to fire() — none of these profiles carries a duration gate, and a
     *  NEGATIVE elapsed means "duration unknown", which the gate never suppresses. */
    private static final long UNKNOWN_ELAPSED = -1;

    @After
    public void cleanUpStore() {
        node().remove(PeonConstants.PREF_EVENT_PROFILES);
    }

    // UC-EVENTHOOK-42
    @Test
    public void repeatsOnlySoundsUntilTheUserIsBack() throws Exception {
        // GIVEN the active profile repeats, DONE carries a SOUND and a NOTIFY — and the
        // user comes back after the THIRD sound execution
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"repeatUntilActive":true,
                   "repeatIntervalMillis":20,"DONE":[
                   {"type":"SOUND","sound":"bundled:done"},
                   {"type":"NOTIFY","title":"Peon"}]}}}
                """);
        var notifier = new RepeatRecordingNotifier();
        notifier.returnAfterSounds = 3; // initial play + 2 repeats

        // WHEN the event fires
        notifier.fire(PeonEvent.DONE, UNKNOWN_ELAPSED);

        // THEN the sounds repeat (at least initial + 2 rounds) — asserted by STABILITY, not
        // by an exact count: the initial job and the repeat job run asynchronously. The
        // wait ORDER makes it deterministic: NOTIFY is the initial list's LAST action, so
        // once it is recorded the initial job can never add a sound again; from then on the
        // sound count is pinned. What is PINNED: repeats happened, the loop STOPPED once the
        // user is back (the 3rd sound flips the fake's flag), and the NOTIFY never repeats.
        // Without the repeat feature the first assertion fails; without the stop-on-return
        // the count would keep growing to the cap across the second quiet window.
        awaitCount(notifier, ActionType.NOTIFY, 1);
        awaitCount(notifier, ActionType.SOUND, 3);
        Thread.sleep(QUIET_MILLIS);
        int afterFirstQuiet = notifier.countOf(ActionType.SOUND);
        Thread.sleep(QUIET_MILLIS);
        assertTrue("the repeats must have happened (had " + afterFirstQuiet + ")",
                afterFirstQuiet >= 3);
        assertEquals("the repeat must stop when the user is back",
                afterFirstQuiet, notifier.countOf(ActionType.SOUND));
        assertEquals("the NOTIFY must never repeat", 1, notifier.countOf(ActionType.NOTIFY));
    }

    // UC-EVENTHOOK-43
    @Test
    public void doesNotRepeatWhenTheUserIsBackDuringTheInterval() throws Exception {
        // GIVEN the toggle on — and the user ACTIVE during the first interval: the single
        // play is enough (the timer starts with the playback, finds activity, stops)
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"repeatUntilActive":true,
                   "repeatIntervalMillis":20,"DONE":[
                   {"type":"SOUND","sound":"bundled:done"}]}}}
                """);
        var notifier = new RepeatRecordingNotifier();
        notifier.userBack = true; // the user is at the computer the whole time

        notifier.fire(PeonEvent.DONE, UNKNOWN_ELAPSED);

        awaitCount(notifier, ActionType.SOUND, 1);
        Thread.sleep(QUIET_MILLIS);
        assertEquals("a user at the computer must never be nagged",
                1, notifier.countOf(ActionType.SOUND));
    }

    // UC-EVENTHOOK-44
    @Test
    public void doesNotRepeatWithoutTheProfileToggle() throws Exception {
        // GIVEN no repeatUntilActive flag on the profile — the single play is all there is
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"DONE":[
                   {"type":"SOUND","sound":"bundled:done"}]}}}
                """);
        var notifier = new RepeatRecordingNotifier();

        notifier.fire(PeonEvent.DONE, UNKNOWN_ELAPSED);

        awaitCount(notifier, ActionType.SOUND, 1);
        Thread.sleep(QUIET_MILLIS);
        assertEquals("without the toggle nothing repeats", 1, notifier.countOf(ActionType.SOUND));
    }

    // UC-EVENTHOOK-44
    @Test
    public void doesNotRepeatAnEventWithoutSounds() throws Exception {
        // GIVEN the toggle on, but the event's list has NO sound — a NOTIFY must not
        // become a nagging loop (and no repeat timer starts at all)
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"repeatUntilActive":true,"DONE":[
                   {"type":"NOTIFY","title":"Peon"}]}}}
                """);
        var notifier = new RepeatRecordingNotifier();

        notifier.fire(PeonEvent.DONE, UNKNOWN_ELAPSED);

        awaitCount(notifier, ActionType.NOTIFY, 1);
        Thread.sleep(QUIET_MILLIS);
        assertEquals("an event without sounds never repeats", 1, notifier.countOf(ActionType.NOTIFY));
    }

    // UC-EVENTHOOK-45
    @Test
    public void theRepeatGivesUpAtTheAttemptCap() throws Exception {
        // GIVEN the user NEVER comes back and the cap is 3 — the feature must stop on its own
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"repeatUntilActive":true,
                   "repeatIntervalMillis":20,"DONE":[
                   {"type":"SOUND","sound":"bundled:done"}]}}}
                """);
        var notifier = new RepeatRecordingNotifier();
        notifier.maxAttempts = 3; // userBack stays false — the activity check never trips

        notifier.fire(PeonEvent.DONE, UNKNOWN_ELAPSED);

        // THEN initial play + exactly 3 repeat rounds — then silence, forever
        awaitCount(notifier, ActionType.SOUND, 4);
        Thread.sleep(QUIET_MILLIS);
        assertEquals("the attempt cap must end the repeat", 4, notifier.countOf(ActionType.SOUND));
    }

    // UC-EVENTHOOK-47
    @Test
    public void theRepeatReplaysTheDeduplicatedSoundList() throws Exception {
        // GIVEN the profile repeats and DONE carries the SAME sound twice plus a different
        // one — every repeat round must replay it ONCE, like the initial fire (whose
        // duplicates are dropped in fireActions)
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"repeatUntilActive":true,
                   "repeatIntervalMillis":20,"DONE":[
                   {"type":"SOUND","sound":"bundled:done"},
                   {"type":"SOUND","sound":"bundled:done"},
                   {"type":"SOUND","sound":"bundled:error"}]}}}
                """);
        var notifier = new RepeatRecordingNotifier();
        notifier.maxAttempts = 2; // userBack stays false — the cap ends the loop

        notifier.fire(PeonEvent.DONE, UNKNOWN_ELAPSED);

        // THEN initial (done + error = 2) + 2 capped rounds (2 each) = 6 — an unfiltered
        // repeat list would replay the duplicate too and reach 8
        awaitCount(notifier, ActionType.SOUND, 6);
        Thread.sleep(QUIET_MILLIS);
        assertEquals("each repeat round must replay the deduplicated list", 6,
                notifier.countOf(ActionType.SOUND));
    }

    // UC-EVENTHOOK-46
    @Test
    public void theRepeatStopsAtTheTimeCap() throws Exception {
        // GIVEN the user NEVER comes back, a 20 ms interval and a 1 s time cap — the
        // attempt cap (10, the fake's default) sits far below the cap's round count, so
        // ONLY the cap can end the loop. (The cap is generous on purpose: the repeat job
        // detects the first playback by polling every 100 ms, so a cap near that
        // granularity would race the detection.)
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"repeatUntilActive":true,
                   "repeatIntervalMillis":20,"repeatDurationMillis":1000,
                   "DONE":[{"type":"SOUND","sound":"bundled:done"}]}}}
                """);
        var notifier = new RepeatRecordingNotifier(); // userBack stays false, maxAttempts stays 10

        notifier.fire(PeonEvent.DONE, UNKNOWN_ELAPSED);

        // THEN far more rounds than the attempt cap's 10 play — rounds run every 20 ms
        // from the first playback (detected within ~100 ms) until the 1 s cap — then
        // silence forever
        awaitCount(notifier, ActionType.SOUND, 20);
        Thread.sleep(800); // the 1 s cap (measured from the first playback) has expired
        int afterCap = notifier.countOf(ActionType.SOUND);
        Thread.sleep(QUIET_MILLIS);
        assertEquals("the repeat must be silent once the cap hit",
                afterCap, notifier.countOf(ActionType.SOUND));
        assertTrue("the time cap must allow far more rounds than the attempt cap (had "
                + afterCap + ")", afterCap >= 20);
    }

    // ---------------------------------------------------------------- recording seam

    /** Records executions; drives the fake's active answer and the attempt cap. */
    private static class RepeatRecordingNotifier extends PeonNotifier {

        final List<NotificationAction> executed = new ArrayList<>();
        /** Flips to true once {@code returnAfterSounds} sounds ran — or never (cap test). */
        volatile boolean userBack = false;
        volatile int returnAfterSounds = Integer.MAX_VALUE;
        volatile int maxAttempts = 10;

        RepeatRecordingNotifier() {
            super(() -> null);
        }

        @Override
        protected void execute(NotificationAction action, PeonEvent event) {
            synchronized (executed) {
                executed.add(action);
            }
            if (action.type() == ActionType.SOUND && countOf(ActionType.SOUND) >= returnAfterSounds) {
                userBack = true; // the user is back at the computer
            }
        }

        int countOf(ActionType type) {
            synchronized (executed) {
                return (int) executed.stream().filter(a -> a.type() == type).count();
            }
        }

        @Override
        protected boolean hasUserBeenActiveSince(long millis) {
            return userBack;
        }

        @Override
        protected int maxRepeatAttempts() {
            return maxAttempts;
        }
    }

    private static void awaitCount(RepeatRecordingNotifier notifier, ActionType type, int count)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + AWAIT_MILLIS;
        while (System.currentTimeMillis() < deadline
                && notifier.countOf(type) < count) {
            Thread.sleep(10);
        }
        assertTrue("timed out waiting for " + count + " " + type + " executions (had "
                + notifier.countOf(type) + ")", notifier.countOf(type) >= count);
    }

    private static org.eclipse.core.runtime.preferences.IEclipsePreferences node() {
        return InstanceScope.INSTANCE.getNode(PeonConstants.PLUGIN_ID);
    }
}
