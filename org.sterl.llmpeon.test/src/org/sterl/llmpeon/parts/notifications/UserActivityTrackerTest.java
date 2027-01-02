package org.sterl.llmpeon.parts.notifications;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.sterl.llmpeon.test.AbstractSwtUiTest;

/**
 * The activity contract of {@link UserActivityTracker} (Eclipse-only activity, no native
 * probes): the "since when is the user active" query behind {@code PeonNotifier}'s repeat
 * feature, plus the one-time filter install on the real display. The SWT glue itself
 * (which event types wake the tracker) is thin by design; the logic that decides
 * "active since" is pinned here, headless-safe.
 *
 * <p>Fragment-host test: it lives in the mirrored package for the package-private test
 * seams. The timestamp is global static state — every test sets it explicitly, so order
 * does not matter.</p>
 */
public class UserActivityTrackerTest extends AbstractSwtUiTest {

    // UC-EVENTHOOK-50
    @Test
    public void hasActivitySinceIsStrictlyAfterTheMillis() {
        long now = System.currentTimeMillis();

        UserActivityTracker.setLastActivityForTests(now);
        assertTrue(UserActivityTracker.hasActivitySince(now - 1000L));
        assertFalse("an event exactly AT the millis is not 'since'",
                UserActivityTracker.hasActivitySince(now));

        UserActivityTracker.setLastActivityForTests(now - 2000L);
        assertFalse(UserActivityTracker.hasActivitySince(now - 1000L));
    }

    // UC-EVENTHOOK-50
    @Test
    public void recordActivityStampsThePresent() {
        UserActivityTracker.setLastActivityForTests(0L); // long ago — nothing since then
        assertFalse(UserActivityTracker.hasActivitySince(System.currentTimeMillis() - 1000L));

        UserActivityTracker.recordActivity(); // one Eclipse input event

        assertTrue("one input event makes the user active since a moment ago",
                UserActivityTracker.hasActivitySince(System.currentTimeMillis() - 1000L));
    }

    // UC-EVENTHOOK-50
    @Test
    public void installInstallsTheDisplayFiltersOnce() {
        // GIVEN a fresh JVM state — the install is once-per-process global state; this test
        // runs it for real on the workbench display (idempotent second call must not throw)
        ui(() -> {
            UserActivityTracker.install();
            assertTrue("install must install the display filters",
                    UserActivityTracker.isInstalledForTests());
            UserActivityTracker.install();
            return null;
        });
    }
}
