package org.sterl.llmpeon.parts.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Table;
import org.junit.After;
import org.junit.Test;
import org.sterl.llmpeon.parts.PeonConstants;
import org.sterl.llmpeon.parts.notifications.EventProfiles;
import org.sterl.llmpeon.test.AbstractSwtUiTest;

/**
 * The page is DECOUPLED from the quick switcher: the combo selects the profile to EDIT —
 * always a real profile, default the FIRST one alphabetically; NONE is a quick-switcher
 * state, never a page entry. Saving never changes which profile FIRES — except Remove of
 * the firing profile, which drops it to None. Remove asks for confirmation first — the
 * tests drive the seam, the real modal dialog would block the UI thread inside their
 * ui() call.
 *
 * <p>Fragment-host test: it lives in the mirrored package like {@link ActionEditDialogTest}.</p>
 */
public class EventNotificationPreferenceViewTest extends AbstractSwtUiTest {

    /** The profile names the page asked to remove — pins the confirmation to the EDITED
     *  profile, never to another one. */
    private final List<String> askedToRemove = new ArrayList<>();

    @After
    public void cleanUpStore() {
        node().remove(PeonConstants.PREF_EVENT_PROFILES);
    }

    // UC-EVENTHOOK-28
    @Test
    public void theComboSelectsTheFirstProfileRegardlessOfTheFiringOne() {
        ui(() -> {
            node().put(PeonConstants.PREF_EVENT_PROFILES, """
                    {"active":"office","profiles":{
                       "office":{},"home":{"DONE":[{"type":"BEEP"}]}}}
                    """);
            var contents = openPage().getControl();
            var combo = findCombo(contents);
            assertNotNull("the page must carry the profile combo", combo);
            // THEN the combo lists the profiles ALPHABETICALLY — no "None" entry ...
            assertEquals(2, combo.getItemCount());
            assertEquals("home", combo.getItem(0));
            assertEquals("office", combo.getItem(1));
            // ... and selects the FIRST one — the firing profile ("office") is irrelevant;
            // the table shows the EDITED profile's actions (home's BEEP row)
            assertEquals(0, combo.getSelectionIndex());
            assertEquals(1, findTable(contents).getItemCount());
            return null;
        });
    }

    // UC-EVENTHOOK-29
    @Test
    public void pickingAProfileSwitchesTheEditingTargetOnly() {
        ui(() -> {
            node().put(PeonConstants.PREF_EVENT_PROFILES, """
                    {"active":"office","profiles":{
                       "office":{"DONE":[{"type":"BEEP"}]},"home":{}}}
                    """);
            var contents = openPage().getControl();
            var combo = findCombo(contents);
            var table = findTable(contents);
            // GIVEN the first profile (home, alphabetically) has no actions
            assertEquals(0, table.getItemCount());
            // WHEN "office" is picked — a programmatic select fires no Selection event,
            // so the user click is simulated (the widget-test idiom)
            combo.select(1);
            combo.notifyListeners(SWT.Selection, new Event());
            // THEN the table shows the newly selected profile's lists (office's BEEP)
            assertEquals(1, table.getItemCount());
            return null;
        });
    }

    // UC-EVENTHOOK-30
    @Test
    public void savingThePagePreservesTheStoredFiringProfile() {
        ui(() -> {
            node().put(PeonConstants.PREF_EVENT_PROFILES, """
                    {"active":"home","profiles":{"office":{},"home":{}}}
                    """);
            var page = openPage();
            var combo = findCombo(page.getControl());
            // WHEN the user picks another profile as the editing target ("office") ...
            combo.select(1);
            combo.notifyListeners(SWT.Selection, new Event());
            // ... and saves
            page.performOk();
            // THEN the quick switcher's choice is untouched — "home" still fires
            assertEquals("home", EventProfiles.load().active());
            return null;
        });
    }

    // UC-EVENTHOOK-31
    @Test
    public void removingTheFiringProfileOnThePageFallsToNone() {
        ui(() -> {
            node().put(PeonConstants.PREF_EVENT_PROFILES, """
                    {"active":"home","profiles":{"office":{},"home":{}}}
                    """);
            var page = openPage();
            // GIVEN the combo edits "home" (the first one) — which is also the firing profile
            assertEquals(0, findCombo(page.getControl()).getSelectionIndex());
            assertEquals("home", findCombo(page.getControl()).getItem(0));
            // WHEN the profile bar's Remove deletes it (the confirmation is CONFIRMED —
            // and asked for exactly the EDITED profile) and the page saves
            findProfileRemoveButton(page.getControl())
                    .notifyListeners(SWT.Selection, new Event());
            assertEquals(List.of("home"), askedToRemove);
            page.performOk();
            // THEN the firing profile is gone and NOTHING fires until the quick switcher
            // picks one (removing the firing profile → None — no sibling takes over)
            var reloaded = EventProfiles.load();
            assertNull(reloaded.active());
            assertEquals(List.of("office"), reloaded.names());
            return null;
        });
    }

    // UC-EVENTHOOK-31
    @Test
    public void removingAnotherProfileKeepsTheFiringOne() {
        ui(() -> {
            node().put(PeonConstants.PREF_EVENT_PROFILES, """
                    {"active":"home","profiles":{"office":{},"home":{}}}
                    """);
            var page = openPage();
            var combo = findCombo(page.getControl());
            // GIVEN the combo switches to "office" (the other profile) while "home" fires
            combo.select(1);
            combo.notifyListeners(SWT.Selection, new Event());
            assertEquals("office", combo.getItem(combo.getSelectionIndex()));
            // WHEN the profile bar's Remove deletes the edited "office" (confirmed — and
            // asked for exactly that profile) and the page saves
            findProfileRemoveButton(page.getControl())
                    .notifyListeners(SWT.Selection, new Event());
            assertEquals(List.of("office"), askedToRemove);
            page.performOk();
            // THEN the firing profile survives untouched
            var reloaded = EventProfiles.load();
            assertEquals("home", reloaded.active());
            assertEquals(List.of("home"), reloaded.names());
            return null;
        });
    }

    // UC-EVENTHOOK-31
    @Test
    public void cancellingTheRemovalKeepsTheProfile() {
        ui(() -> {
            node().put(PeonConstants.PREF_EVENT_PROFILES, """
                    {"active":"home","profiles":{"office":{},"home":{}}}
                    """);
            var page = openPage(false); // the confirmation is DECLINED this time
            // WHEN Remove is clicked and the question declined …
            findProfileRemoveButton(page.getControl())
                    .notifyListeners(SWT.Selection, new Event());
            assertEquals(List.of("home"), askedToRemove);
            page.performOk();
            // THEN the profile survives — the confirmation is the only thing standing
            // between the click and the deletion (honest test: without the confirmation
            // the click would delete here and this assertion fails)
            var reloaded = EventProfiles.load();
            assertEquals(List.of("home", "office"), reloaded.names());
            assertEquals("home", reloaded.active());
            return null;
        });
    }

    // UC-EVENTHOOK-49
    @Test
    public void theRepeatToggleEditsTheSelectedProfileOnly() {
        ui(() -> {
            // GIVEN home carries the repeat flag, office does not
            node().put(PeonConstants.PREF_EVENT_PROFILES, """
                    {"active":"home","profiles":{
                       "office":{},
                       "home":{"repeatUntilActive":true}}}
                    """);
            var page = openPage();
            var toggle = findRepeatToggle(page.getControl());
            var combo = findCombo(page.getControl());
            // THEN the combo edits "home" (first alphabetically) — and the checkbox shows
            // HOME's flag
            assertEquals(0, combo.getSelectionIndex());
            assertTrue("the toggle mirrors the edited profile's flag", toggle.getSelection());

            // WHEN the test switches to "office" and checks the toggle there …
            combo.select(1);
            combo.notifyListeners(SWT.Selection, new Event());
            assertFalse("office has no flag — the toggle must follow the edited profile",
                    toggle.getSelection());
            toggle.setSelection(true);
            toggle.notifyListeners(SWT.Selection, new Event());
            page.performOk();

            // THEN the store carries the flag for office too — and home KEPT its flag
            // (checking office must not touch the other profile) …
            var reloaded = EventProfiles.load();
            assertTrue(reloaded.repeatUntilActive("office"));
            assertTrue(reloaded.repeatUntilActive("home"));
            // … and the page never changed WHICH profile fires
            assertEquals("home", reloaded.active());
            return null;
        });
    }

    // UC-EVENTHOOK-41
    @Test
    public void theTimingFormEditsTheSelectedProfileOnly() {
        ui(() -> {
            // GIVEN home carries a 30 s minimum-duration gate, office no timing settings
            node().put(PeonConstants.PREF_EVENT_PROFILES, """
                    {"active":"home","profiles":{
                       "office":{},
                       "home":{"minDurationMillis":30000}}}
                    """);
            var page = openPage();
            var contents = page.getControl();
            var minSpinner = findFirstSpinner(contents);
            var combo = findCombo(contents);
            // THEN the combo edits "home" (first alphabetically) — and the spinner shows
            // HOME's gate in the largest evenly-dividing unit (30 seconds)
            assertEquals(0, combo.getSelectionIndex());
            assertEquals(30, minSpinner.getSelection());

            // WHEN the test switches to "office" and sets a 5 s gate there …
            combo.select(1);
            combo.notifyListeners(SWT.Selection, new Event());
            assertEquals("office has no gate — the form must reset", 0,
                    minSpinner.getSelection());
            minSpinner.setSelection(5);
            minSpinner.notifyListeners(SWT.Modify, new Event());
            page.performOk();

            // THEN the store carries the gate for office too — and home KEPT its 30 s …
            var reloaded = EventProfiles.load();
            assertEquals(5000, reloaded.minDurationMillis("office"));
            assertEquals(30000, reloaded.minDurationMillis("home"));
            // … and the page never changed WHICH profile fires
            assertEquals("home", reloaded.active());
            return null;
        });
    }

    // ---------------------------------------------------------------- helpers

    /** Opens a fresh page whose Remove confirmation is CONFIRMED. */
    private EventNotificationPreferenceView openPage() {
        return openPage(true);
    }

    /**
     * Opens a fresh page whose Remove confirmation is answered by the test instead of the
     * real modal dialog — {@code MessageDialog.openConfirm} blocks the UI thread inside
     * the test's {@code ui()} call, so the seam is driven directly (both branches).
     */
    private EventNotificationPreferenceView openPage(boolean confirmRemoval) {
        var page = new EventNotificationPreferenceView() {
            @Override
            boolean confirmProfileRemoval(String name) {
                askedToRemove.add(name);
                return confirmRemoval;
            }
        };
        page.createControl(shell); // public IDialogPage entry — builds contents + button bar
        return page;
    }

    /** The profile bar's Remove button — scoped to the combo's row so the action-bar
     *  "Remove" (same label) is never the one clicked. */
    private static Button findProfileRemoveButton(Control contents) {
        var combo = findCombo(contents);
        return findButton((Composite) combo.getParent(), "Remove");
    }

    /** The per-profile repeat toggle — the only CHECK button in the page; it lives in the
     *  timing form, so the search starts at the contents root, not the profile bar. */
    private static Button findRepeatToggle(Control contents) {
        return findButton((Composite) contents, "Repeat sounds until I'm back");
    }

    /** The first Spinner in the contents tree — the timing form's minimum-duration field
     *  (the form is built before the action table, so the layout order is deterministic). */
    private static Spinner findFirstSpinner(Control control) {
        if (control instanceof Spinner spinner) return spinner;
        if (control instanceof Composite composite) {
            for (var child : composite.getChildren()) {
                var found = findFirstSpinner(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Button findButton(Composite parent, String text) {
        for (var child : parent.getChildren()) {
            if (child instanceof Button button && text.equals(button.getText())) return button;
            if (child instanceof Composite composite) {
                var found = findButton(composite, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Combo findCombo(Control control) {
        if (control instanceof Combo combo) return combo;
        if (control instanceof Composite composite) {
            for (var child : composite.getChildren()) {
                var found = findCombo(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Table findTable(Control control) {
        if (control instanceof Table table) return table;
        if (control instanceof Composite composite) {
            for (var child : composite.getChildren()) {
                var found = findTable(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static org.eclipse.core.runtime.preferences.IEclipsePreferences node() {
        return InstanceScope.INSTANCE.getNode(PeonConstants.PLUGIN_ID);
    }
}
