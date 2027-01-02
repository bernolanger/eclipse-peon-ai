package org.sterl.llmpeon.parts.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.junit.Test;
import org.sterl.llmpeon.parts.notifications.ActionType;
import org.sterl.llmpeon.parts.notifications.NotificationAction;
import org.sterl.llmpeon.parts.notifications.PeonEvent;
import org.sterl.llmpeon.test.AbstractSwtUiTest;

/**
 * The in-dialog Test button and the dialog's tolerance for a config action WITHOUT a
 * type (the table shows it as "(invalid)"): the dialog must open and yield a configured
 * action instead of crashing. The click is simulated with {@code notifyListeners} — the
 * repo's widget-test idiom — and the {@code fireCurrent} seam is overridden so no real
 * notification is fired. Headless runs skip these tests (AbstractSwtUiTest Assume).
 *
 * <p>Fragment-host test: it lives in the mirrored package to reach the package-private
 * {@link ActionEditDialog}.</p>
 */
public class ActionEditDialogTest extends AbstractSwtUiTest {

    // UC-EVENTHOOK-60
    @Test
    public void theTestButtonAuditionsTheCurrentActionAndStaysOpen() {
        ui(() -> {
            var dialog = new RecordingDialog(shell, NotificationAction.focus(), PeonEvent.DONE);
            dialog.create();
            try {
                // GIVEN the dialog's button bar
                var testButton = findButton(dialog.buttonBar(), "Test");
                // THEN the button exists and explains what it does
                assertNotNull("the dialog must carry a Test button", testButton);
                assertNotNull("Test must have a tooltip", testButton.getToolTipText());

                // WHEN the Test button is clicked
                testButton.notifyListeners(SWT.Selection, new Event());

                // THEN exactly the current action fired, for the dialog's selected event
                assertEquals(List.of(PeonEvent.DONE), dialog.firedEvents);
                assertEquals(List.of(NotificationAction.focus()), dialog.firedActions);
                // AND the dialog stayed open — Test must not close it
                assertFalse("Test must not close the dialog", dialog.getShell().isDisposed());
            } finally {
                dialog.close();
            }
            return null;
        });
    }

    // UC-EVENTHOOK-61
    @Test
    public void theTestButtonFiresTheEditedActionTypeNotAPlaceholder() {
        ui(() -> {
            var edited = NotificationAction.sound("/tmp/peon-chime.wav");
            var dialog = new RecordingDialog(shell, edited, PeonEvent.QUESTION);
            dialog.create();
            try {
                // WHEN the custom-sound action was pre-filled and Test is clicked
                findButton(dialog.buttonBar(), "Test").notifyListeners(SWT.Selection, new Event());
                // THEN the action was rebuilt from the fields (the shared currentAction()
                // path OK also uses) and fired for the selected event
                assertEquals(List.of(PeonEvent.QUESTION), dialog.firedEvents);
                assertEquals(List.of(edited), dialog.firedActions);
            } finally {
                dialog.close();
            }
            return null;
        });
    }

    // UC-EVENTHOOK-61
    @Test
    public void theTtsActionAuditionsWithItsLanguage() {
        ui(() -> {
            var tts = NotificationAction.tts("Task finished", "en");
            var dialog = new RecordingDialog(shell, tts, PeonEvent.DONE);
            dialog.create();
            try {
                // WHEN Test is clicked on a prefilled TTS action
                findButton(dialog.buttonBar(), "Test").notifyListeners(SWT.Selection, new Event());
                // THEN the audited action carries the language through the field roundtrip
                assertEquals(List.of(PeonEvent.DONE), dialog.firedEvents);
                assertEquals(List.of(tts), dialog.firedActions);
                assertEquals("en", dialog.firedActions.get(0).language());
            } finally {
                dialog.close();
            }
            return null;
        });
    }

    // UC-EVENTHOOK-61
    @Test
    public void theBeepActionRoundtripsWithoutFields() {
        ui(() -> {
            var dialog = new RecordingDialog(shell, NotificationAction.beep(), PeonEvent.DONE);
            dialog.create();
            try {
                // WHEN Test is clicked on a prefilled BEEP action
                findButton(dialog.buttonBar(), "Test").notifyListeners(SWT.Selection, new Event());
                // THEN the action rebuilt from the dialog state is the BEEP action again —
                // the type has no fields, so prefill/currentAction must not invent any
                assertEquals(List.of(PeonEvent.DONE), dialog.firedEvents);
                assertEquals(List.of(NotificationAction.beep()), dialog.firedActions);
            } finally {
                dialog.close();
            }
            return null;
        });
    }

    // UC-EVENTHOOK-62
    @Test
    public void anActionWithoutATypeOpensTheDialogWithTheDefaultType() {
        ui(() -> {
            // GIVEN a hand-edited config action WITHOUT a type — the table shows it as
            // "(invalid)"; opening its dialog must not crash (prefill's null-type guard)
            var invalid = new NotificationAction(null, "bundled:done", null, null, null, null);
            var dialog = new RecordingDialog(shell, invalid, PeonEvent.DONE);
            dialog.create(); // would throw NPE in prefill without the guard
            try {
                // WHEN Test is clicked — the dialog rebuilt an action from its default
                // (SOUND) panel instead of crashing
                findButton(dialog.buttonBar(), "Test").notifyListeners(SWT.Selection, new Event());
                // THEN a configured SOUND action fired — OK would replace the invalid one
                assertEquals(1, dialog.firedActions.size());
                assertEquals(ActionType.SOUND, dialog.firedActions.get(0).type());
                assertNotNull("the default SOUND panel must yield a sound reference",
                        dialog.firedActions.get(0).sound());
            } finally {
                dialog.close();
            }
            return null;
        });
    }

    /** Records the fire seam instead of firing real OS notifications. */
    private static class RecordingDialog extends ActionEditDialog {
        final List<PeonEvent> firedEvents = new ArrayList<>();
        final List<NotificationAction> firedActions = new ArrayList<>();

        RecordingDialog(org.eclipse.swt.widgets.Shell parentShell, NotificationAction existing,
                PeonEvent initialEvent) {
            super(parentShell, existing, initialEvent);
        }

        @Override
        protected void fireCurrent(PeonEvent event, NotificationAction action) {
            firedEvents.add(event);
            firedActions.add(action);
        }

        /** The button bar — protected in Dialog, reachable through this subclass. */
        Control buttonBar() {
            return getButtonBar();
        }
    }

    private static Button findButton(Control bar, String label) {
        // the button bar is a Composite at runtime (Dialog.createButtonBar), but its
        // declared type is Control — getChildren only exists on Composite
        if (!(bar instanceof Composite composite)) return null;
        for (var child : composite.getChildren()) {
            if (child instanceof Button button && label.equals(button.getText())) return button;
        }
        return null;
    }
}
