package org.sterl.llmpeon.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.junit.After;
import org.junit.Test;
import org.jspecify.annotations.Nullable;
import org.sterl.llmpeon.parts.PeonConstants;
import org.sterl.llmpeon.parts.notifications.ActionType;
import org.sterl.llmpeon.parts.notifications.EventActions;
import org.sterl.llmpeon.parts.notifications.NotificationAction;
import org.sterl.llmpeon.parts.notifications.PeonEvent;
import org.sterl.llmpeon.parts.notifications.PeonNotifier;

/**
 * Dispatch contract of the notifier — an event runs its configured action list in order, an
 * empty list runs nothing, one failing action never silences the rest, and the profile's
 * minimum-duration gate suppresses EVERYTHING below its threshold — including questions,
 * which are visible in the chat anyway. The {@code execute} seam is overridden by a
 * recording subclass that NEVER calls super, so no test touches a sound device or spawns a
 * program.
 */
public class PeonNotifierTest {

    /** The elapsed handed to fire() by the dispatch tests — none of their profiles carries
     *  a duration gate, and a NEGATIVE elapsed means "duration unknown", which the gate
     *  never suppresses. */
    private static final long UNKNOWN_ELAPSED = -1;

    @After
    public void cleanUpStore() {
        node().remove(PeonConstants.PREF_EVENT_PROFILES);
    }

    // UC-EVENTHOOK-2
    @Test
    public void anEventWithoutActionsRunsNothing() throws Exception {
        // GIVEN an event whose list is empty (overrides the bundled QUESTION default)
        node().put(PeonConstants.PREF_EVENT_PROFILES,
                "{\"active\":\"p\",\"profiles\":{\"p\":{\"" + PeonEvent.QUESTION.name() + "\":[]}}}");
        var recorder = new RecordingNotifier();
        recorder.expectExecutions(1); // latch arms at 1 — any single execution would flip it to 0

        // WHEN the event fires
        recorder.fire(PeonEvent.QUESTION, UNKNOWN_ELAPSED);

        // THEN nothing executes — an empty list does not even schedule a job
        assertTrue("nothing should run for an empty list",
                recorder.awaitNoExecutions(300));
        assertTrue(recorder.executed.isEmpty());
    }

    // UC-EVENTHOOK-1
    @Test
    public void actionsRunInListOrder() throws Exception {
        // GIVEN an event with three actions
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"QUESTION":[
                   {"type":"SOUND","sound":"bundled:question"},
                   {"type":"NOTIFY","title":"Peon","message":"Question waiting"},
                   {"type":"FOCUS"}]}}}
                """);
        var recorder = new RecordingNotifier();
        recorder.expectExecutions(3);

        // WHEN the event fires
        recorder.fire(PeonEvent.QUESTION, UNKNOWN_ELAPSED);

        // THEN all three run, in list order
        assertTrue("all 3 actions should run", recorder.awaitExecutions(5));
        assertEquals(List.of(
                new RecordedAction(PeonEvent.QUESTION, "bundled:question"),
                new RecordedAction(PeonEvent.QUESTION, "Question waiting"),
                new RecordedAction(PeonEvent.QUESTION, null)),
                recorder.executed);
    }

    // UC-EVENTHOOK-63
    @Test
    public void fireActionsRunsTheGivenListNotTheStoredConfig() throws Exception {
        // GIVEN a stored config that would play the bundled sound (the defaults)
        node().put(PeonConstants.PREF_EVENT_PROFILES,
                "{\"active\":\"p\",\"profiles\":{\"p\":{\"QUESTION\":[{\"type\":\"SOUND\",\"sound\":\"bundled:question\"}]}}}");
        var recorder = new RecordingNotifier();
        recorder.expectExecutions(2);

        // WHEN the preference page auditions its WORKING COPY via fireActions
        recorder.fireActions(PeonEvent.QUESTION, List.of(
                NotificationAction.sound("/tmp/peon-custom-chime.wav"),
                NotificationAction.focus()));

        // THEN exactly that list ran — the store was not consulted (fire() reads the
        // stored config, so the audition path must run the GIVEN list)
        assertTrue("both working-copy actions should run", recorder.awaitExecutions(5));
        assertEquals(List.of(
                new RecordedAction(PeonEvent.QUESTION, "/tmp/peon-custom-chime.wav"),
                new RecordedAction(PeonEvent.QUESTION, null)),
                recorder.executed);
    }

    // UC-EVENTHOOK-3
    @Test
    public void aFailingActionDoesNotSilenceTheRestOfTheList() throws Exception {
        // GIVEN a list whose FIRST action blows up inside execute()
        node().put(PeonConstants.PREF_EVENT_PROFILES, """
                {"active":"p","profiles":{"p":{"DONE":[
                   {"type":"SOUND","sound":"/does/not/exist.wav"},
                   {"type":"NOTIFY"}]}}}
                """);
        var recorder = new RecordingNotifier() {
            @Override
            protected void execute(NotificationAction action, PeonEvent event) throws Exception {
                if (action.type() == ActionType.SOUND) throw new IllegalStateException("boom");
                record(action, event);
            }
        };
        recorder.expectExecutions(1); // only the NOTIFY can ever be recorded

        // WHEN the event fires
        recorder.fire(PeonEvent.DONE, UNKNOWN_ELAPSED);

        // THEN the second action still ran — with the event's default message
        assertTrue("the NOTIFY after the failing SOUND should run", recorder.awaitExecutions(5));
        assertEquals(1, recorder.executed.size());
        assertEquals("The agent finished its task.", recorder.executed.get(0).detail());
    }

    // UC-EVENTHOOK-4
    @Test
    public void theSystemBeepActionRuns() throws Exception {
        // GIVEN an event whose list is a single BEEP action — the JSON shape carries no
        // fields at all ({"type":"BEEP"}); an unknown enum value would fail the whole
        // profile's lenient parse, so this also proves BEEP deserializes
        node().put(PeonConstants.PREF_EVENT_PROFILES,
                "{\"active\":\"p\",\"profiles\":{\"p\":{\"DONE\":[{\"type\":\"BEEP\"}]}}}");
        var recorder = new RecordingNotifier();
        recorder.expectExecutions(1);

        // WHEN the event fires
        recorder.fire(PeonEvent.DONE, UNKNOWN_ELAPSED);

        // THEN the BEEP action runs — like FOCUS it carries nothing to record
        assertTrue("the BEEP action should run", recorder.awaitExecutions(5));
        assertEquals(List.of(new RecordedAction(PeonEvent.DONE, null)), recorder.executed);
    }

    // ---------------------------------------------------------------- duration gate

    /** The gate config used by the three tests below — a 5 s minimum. */
    private static final String GATE_5S = """
            {"active":"p","profiles":{"p":{"minDurationMillis":5000,"QUESTION":[
               {"type":"SOUND","sound":"bundled:question"}]}}}
            """;

    // UC-EVENTHOOK-37
    @Test
    public void everythingBelowTheMinimumDurationIsSuppressed() throws Exception {
        // GIVEN a profile whose gate demands 5 s — and a turn that took 1 s
        node().put(PeonConstants.PREF_EVENT_PROFILES, GATE_5S);
        var recorder = new RecordingNotifier();
        recorder.expectExecutions(1); // latch arms — any single execution would flip it

        // WHEN a short turnaround fires
        recorder.fire(PeonEvent.QUESTION, 1000);

        // THEN NOTHING runs — short turnarounds must stay silent
        assertTrue("a short turnaround must stay silent",
                recorder.awaitNoExecutions(300));
        assertTrue(recorder.executed.isEmpty());
    }

    // UC-EVENTHOOK-38
    @Test
    public void aTurnReachingTheMinimumDurationFires() throws Exception {
        // GIVEN the same 5 s gate — and a turn that took exactly 5 s
        node().put(PeonConstants.PREF_EVENT_PROFILES, GATE_5S);
        var recorder = new RecordingNotifier();
        recorder.expectExecutions(1);

        // WHEN the turn reaches the threshold
        recorder.fire(PeonEvent.QUESTION, 5000);

        // THEN it fires — the gate suppresses what is BELOW the threshold; the threshold
        // itself is not below it
        assertTrue("a turn at the threshold must fire", recorder.awaitExecutions(5));
        assertEquals(1, recorder.executed.size());
    }

    // UC-EVENTHOOK-39
    @Test
    public void anUnknownDurationIsNeverGated() throws Exception {
        // GIVEN the same 5 s gate — and a fire whose duration is UNKNOWN (negative)
        node().put(PeonConstants.PREF_EVENT_PROFILES, GATE_5S);
        var recorder = new RecordingNotifier();
        recorder.expectExecutions(1);

        // WHEN the fire carries no duration
        recorder.fire(PeonEvent.QUESTION, UNKNOWN_ELAPSED);

        // THEN it fires — "unknown" never means "too short"
        assertTrue("an unknown duration must never be suppressed",
                recorder.awaitExecutions(5));
    }

    // UC-EVENTHOOK-11
    @Test
    public void theBundledDefaultSoundsExistAndParse() throws Exception {
        for (String name : new String[] { "question", "done", "error" }) {
            var url = PeonNotifier.class.getResource(EventActions.SOUND_RESOURCE_DIR + name + ".wav");
            assertNotNull("bundled sound missing: " + name, url);
            try (AudioInputStream stream = AudioSystem.getAudioInputStream(url)) {
                var format = stream.getFormat();
                assertEquals("PCM signed 16-bit, mono, 44.1 kHz for " + name,
                        AudioFormat.Encoding.PCM_SIGNED, format.getEncoding());
                assertEquals(16, format.getSampleSizeInBits());
                assertEquals(1, format.getChannels());
                assertEquals(44100f, format.getFrameRate(), 0.01f);
            }
        }
    }

    // ---------------------------------------------------------------- recording seam

    private record RecordedAction(PeonEvent event, @Nullable String detail) {}

    /** Records every dispatched action instead of executing it — never calls super. */
    private static class RecordingNotifier extends PeonNotifier {

        final List<RecordedAction> executed = new CopyOnWriteArrayList<>();
        private volatile CountDownLatch latch = new CountDownLatch(Integer.MAX_VALUE);

        RecordingNotifier() {
            super(() -> null);
        }

        /** Arms the latch for exactly {@code n} expected executions — call BEFORE fire(). */
        void expectExecutions(int n) {
            latch = new CountDownLatch(n);
        }

        boolean awaitExecutions(long seconds) throws InterruptedException {
            return latch.await(seconds, TimeUnit.SECONDS);
        }

        /** True when NOTHING ran within the window — the latch stays armed the whole time. */
        boolean awaitNoExecutions(long millis) throws InterruptedException {
            Thread.sleep(millis);
            return latch.getCount() > 0;
        }

        @Override
        protected void execute(NotificationAction action, PeonEvent event) throws Exception {
            record(action, event);
        }

        void record(NotificationAction action, PeonEvent event) {
            executed.add(new RecordedAction(event, detailOf(action, event)));
            latch.countDown();
        }

        private static @Nullable String detailOf(NotificationAction action, PeonEvent event) {
            if (action.type() == null) return null;
            return switch (action.type()) {
                case SOUND -> action.sound();
                case BEEP -> null;
                case PROGRAM -> action.command();
                case NOTIFY, TTS -> action.message() == null || action.message().isBlank()
                        ? event.getDefaultMessage() : action.message();
                case FOCUS -> null;
            };
        }
    }

    private static org.eclipse.core.runtime.preferences.IEclipsePreferences node() {
        return InstanceScope.INSTANCE.getNode(PeonConstants.PLUGIN_ID);
    }
}
