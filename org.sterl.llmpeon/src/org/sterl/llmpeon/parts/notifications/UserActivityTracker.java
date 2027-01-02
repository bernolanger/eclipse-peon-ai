package org.sterl.llmpeon.parts.notifications;

import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Listener;

/**
 * Is the user AT the computer — answered with ECLIPSE-ONLY signals: no JNA/native
 * probes; Eclipse-API activity is enough for a first version.
 *
 * <p>Every {@link SWT.MouseMove}, {@link SWT.MouseDown}, {@link SWT.MouseUp},
 * {@link SWT.KeyDown} and {@link SWT.Activate} event the display delivers (i.e. the cursor
 * is over an Eclipse widget, or Eclipse has keyboard focus) stamps the current time into
 * {@link #LAST_ACTIVITY_MILLIS}. {@link #hasActivitySince} then answers "was there Eclipse
 * input after this moment" — the repeat feature of {@link PeonNotifier} uses it: the
 * repeat timer starts with the sound's playback and stops at the first activity since.</p>
 *
 * <p>DELIBERATE LIMIT: activity in OTHER applications is invisible here — a user
 * working in the browser still counts as away until they touch Eclipse again. The
 * repeat's attempt cap bounds the noise.</p>
 *
 * <p>Filters are installed ONCE ({@link #install}, called when the chat view is created —
 * the user just interacted with the UI, so the tracker starts out assuming "active"). The
 * install is idempotent and safe from any thread (it defers to the UI thread when needed);
 * a disposed/absent display (headless) simply tracks nothing.</p>
 */
public final class UserActivityTracker {

    /** The last Eclipse input event — class load assumes "active" (Eclipse just started). */
    private static final AtomicLong LAST_ACTIVITY_MILLIS = new AtomicLong(System.currentTimeMillis());

    private static volatile boolean installed;

    private UserActivityTracker() {}

    /** True when an Eclipse input event arrived after {@code millis} — the user is back. */
    public static boolean hasActivitySince(long millis) {
        return LAST_ACTIVITY_MILLIS.get() > millis;
    }

    /**
     * Installs the input filters once — idempotent, safe from any thread (defers to the UI
     * thread when needed). Called when the chat view is created; the install also stamps
     * "active now", because opening the UI is itself user activity.
     */
    public static void install() {
        var display = Display.getDefault();
        if (display == null || display.isDisposed()) return; // headless — nothing to track
        if (display.getThread() != Thread.currentThread()) {
            display.asyncExec(UserActivityTracker::installOnUiThread);
            return;
        }
        installOnUiThread();
    }

    private static void installOnUiThread() {
        var display = Display.getDefault();
        if (display == null || display.isDisposed()) return;
        synchronized (UserActivityTracker.class) {
            if (installed) return;
            installed = true;
            LAST_ACTIVITY_MILLIS.set(System.currentTimeMillis()); // opening the UI = active
            Listener wake = event -> recordActivity();
            display.addFilter(SWT.MouseMove, wake);
            display.addFilter(SWT.MouseDown, wake);
            display.addFilter(SWT.MouseUp, wake);
            display.addFilter(SWT.KeyDown, wake);
            display.addFilter(SWT.Activate, wake);
        }
    }

    /** Stamps one Eclipse input event — the display filters' only job. */
    static void recordActivity() {
        LAST_ACTIVITY_MILLIS.set(System.currentTimeMillis());
    }

    // ---------------------------------------------------------------- test seams

    static long lastActivityForTests() {
        return LAST_ACTIVITY_MILLIS.get();
    }

    static void setLastActivityForTests(long millis) {
        LAST_ACTIVITY_MILLIS.set(millis);
    }

    static boolean isInstalledForTests() {
        return installed;
    }
}
