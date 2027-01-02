package org.sterl.llmpeon.parts.config;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.sterl.llmpeon.parts.notifications.EventProfiles;
import org.sterl.llmpeon.parts.notifications.NotificationAction;
import org.sterl.llmpeon.parts.notifications.PeonEvent;
import org.sterl.llmpeon.parts.notifications.PeonNotifier;

/**
 * "Peon event hooks" — named PROFILES of event → action lists (sound, system beep, program,
 * OS notification, TTS, focus window). The top bar manages the profiles (new/rename/remove/
 * duplicate); the combo selects the profile to EDIT (always a real profile — NONE lives in
 * the quick switcher only), the table below shows its actions, one row per action grouped
 * by event. The page is DECOUPLED from the quick switcher: it never changes which profile
 * FIRES ({@code active}) — OK/Apply preserves the stored one — except Remove, which drops
 * the firing profile to NONE (after a confirmation — the deletion is irreversible). The
 * working copy is saved on OK/Apply, discarded on Cancel.
 *
 * <p>{@code Test} fires the selected row's event through the real {@link PeonNotifier} —
 * the user hears the configuration before leaving the page.</p>
 */
public class EventNotificationPreferenceView extends PreferencePage implements IWorkbenchPreferencePage {

    /** One table row — (event, action) pairs in event → list order. */
    private record Row(PeonEvent event, int index, NotificationAction action) {}

    private EventProfiles model;
    /** The profile the combo selects — the one being EDITED. Never the firing profile
     *  by necessity: the quick switcher decides what fires. Always a real profile name
     *  (the model keeps at least one profile — {@code load()} falls back to the defaults);
     *  set on open, on combo picks and on New/Duplicate (which select the new profile
     *  for editing). NOT persisted. */
    private String editing;
    private final List<Row> rows = new ArrayList<>();
    private Table table;
    private Combo profileCombo;
    private Button repeatButton;
    /** The timing form: minimum-duration gate + the repeat's interval and time cap.
     *  Each field is a spinner + a unit combo; the {@code *Value} mirrors the millis
     *  currently shown, so a unit switch can re-express it. */
    private Spinner minDurationSpinner;
    private Combo minDurationUnit;
    private long minDurationValue;
    private Spinner repeatIntervalSpinner;
    private Combo repeatIntervalUnit;
    private long repeatIntervalValue;
    private Spinner repeatDurationSpinner;
    private Combo repeatDurationUnit;
    private long repeatDurationValue;
    /** Guards the form listeners while the fields are filled from the model — a
     *  programmatic change would otherwise write the placeholder value back. */
    private boolean updatingForm;
    private Button removeProfileButton;
    private Button editButton;
    private Button removeButton;
    private Button upButton;
    private Button downButton;

    public EventNotificationPreferenceView() {
        setDescription("Play sounds, run programs or show notifications when the agent "
                + "asks a question, finishes, fails, is stopped or hits a rate limit.");
    }

    @Override
    public void init(IWorkbench workbench) {}

    @Override
    protected Control createContents(Composite parent) {
        model = EventProfiles.load();
        // the combo always starts on a REAL profile (the first one) — the page's selection
        // is an editing target, never the firing profile, and is not persisted. The model
        // guarantees at least one profile (load() falls back to the defaults).
        editing = model.names().get(0);
        rebuildRows();

        var root = new Composite(parent, SWT.NONE);
        root.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        root.setLayout(new GridLayout(2, false));

        // ---- profile bar (row 0, spans both columns)
        var profileRow = new Composite(root, SWT.NONE);
        var profileRowData = new GridData(SWT.FILL, SWT.TOP, true, false);
        profileRowData.horizontalSpan = 2;
        profileRow.setLayoutData(profileRowData);
        profileRow.setLayout(new GridLayout(4, false));
        new Label(profileRow, SWT.NONE).setText("Profile:");
        profileCombo = new Combo(profileRow, SWT.READ_ONLY | SWT.DROP_DOWN);
        profileCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        profileCombo.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            // a user pick switches WHICH PROFILE IS EDITED — never the firing profile
            // (only the quick switcher changes that). The combo already shows the pick,
            // so only the table + buttons follow (no combo refresh: no re-entrancy).
            // NONE is NOT a combo entry — it lives in the quick switcher only.
            editing = profileCombo.getItem(profileCombo.getSelectionIndex());
            refreshTimingForm();
            rebuildRows();
            renderRows();
            table.deselectAll();
            updateButtons();
        }));
        var profileButtons = new Composite(profileRow, SWT.NONE);
        profileButtons.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
        profileButtons.setLayout(new GridLayout(4, false));
        addButton(profileButtons, "New…", e -> newProfile());
        addButton(profileButtons, "Rename…", e -> renameProfile());
        removeProfileButton = addButton(profileButtons, "Remove", e -> removeProfile());
        addButton(profileButtons, "Duplicate", e -> duplicateProfile());
        // ---- timing form (row 1, spans both columns): the duration gate + the
        // repeat's interval/cap as a form with selectable units; the repeat toggle moved
        // HERE from the profile bar and enables its fields
        buildTimingForm(root);
        refreshProfileCombo();

        // ---- table + action buttons (row 1)
        var tableComposite = new Composite(root, SWT.NONE);
        tableComposite.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        tableComposite.setLayout(new GridLayout(1, false));

        table = new Table(tableComposite, SWT.BORDER | SWT.SINGLE | SWT.FULL_SELECTION);
        table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        for (String column : new String[] { "Event", "#", "Action", "Details" }) {
            new TableColumn(table, SWT.NONE).setText(column);
        }
        table.getColumn(0).setWidth(110);
        table.getColumn(1).setWidth(30);
        table.getColumn(2).setWidth(140);
        table.getColumn(3).setWidth(280);
        table.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> updateButtons()));
        // double-click on a row = edit it (widgetDefaultSelected is SWT's double-click signal)
        table.addSelectionListener(new org.eclipse.swt.events.SelectionAdapter() {
            @Override
            public void widgetDefaultSelected(org.eclipse.swt.events.SelectionEvent e) {
                editSelected();
            }
        });

        var buttons = new Composite(root, SWT.NONE);
        buttons.setLayoutData(new GridData(SWT.FILL, SWT.TOP, false, false));
        buttons.setLayout(new GridLayout(1, false));
        addButton(buttons, "Add…", e -> add());
        editButton = addButton(buttons, "Edit…", e -> editSelected());
        removeButton = addButton(buttons, "Remove", e -> removeSelected());
        upButton = addButton(buttons, "Up", e -> moveSelected(-1));
        downButton = addButton(buttons, "Down", e -> moveSelected(1));
        var testButton = addButton(buttons, "Test", e -> testSelected());
        testButton.setToolTipText("Fires the selected event, so all its actions are run in order");

        renderRows();
        updateButtons();
        return root;
    }

    // ---------------------------------------------------------------- timing form

    private static final String[] TIME_UNITS = { "seconds", "minutes", "hours" };
    private static final long[] TIME_UNIT_MILLIS = { 1_000L, 60_000L, 3_600_000L };

    /** Builds the two form rows: the minimum-duration gate — everything below it is
     *  suppressed, short turnarounds stay silent — and the repeat toggle with its
     *  interval/cap fields. Every change writes straight into the working copy, saved
     *  with OK/Apply like the rest of the page. */
    private void buildTimingForm(Composite root) {
        var form = new Composite(root, SWT.NONE);
        var formData = new GridData(SWT.FILL, SWT.TOP, true, false);
        formData.horizontalSpan = 2;
        form.setLayoutData(formData);
        form.setLayout(new GridLayout(1, false));

        // row 1: the duration gate — 0 = play immediately, never suppress
        var minRow = new Composite(form, SWT.NONE);
        minRow.setLayout(new GridLayout(3, false));
        new Label(minRow, SWT.NONE).setText("Play sound only when the task takes longer than");
        minDurationSpinner = timeSpinner(minRow);
        minDurationSpinner.setToolTipText("0 = play immediately — no waiting");
        minDurationUnit = timeUnitCombo(minRow);
        minDurationSpinner.addModifyListener(e -> {
            if (updatingForm) return;
            minDurationValue = minDurationSpinner.getSelection()
                    * TIME_UNIT_MILLIS[minDurationUnit.getSelectionIndex()];
            model.setMinDurationMillis(editing, minDurationValue);
        });
        minDurationUnit.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            if (updatingForm) return;
            minDurationValue = reexpressTime(minDurationSpinner, minDurationUnit, minDurationValue);
            model.setMinDurationMillis(editing, minDurationValue);
        }));

        // row 2: the repeat toggle — the checkbox on its OWN line, the interval/cap
        // fields on the line BELOW it; the fields live or die with the toggle
        var repeatRow = new Composite(form, SWT.NONE);
        repeatRow.setLayout(new GridLayout(1, false));
        repeatButton = new Button(repeatRow, SWT.CHECK);
        repeatButton.setText("Repeat sounds until I'm back");
        repeatButton.setToolTipText("Keeps playing this profile's sounds while you are away — "
                + "the timer starts with each play, and if no mouse or keyboard input arrives "
                + "in Eclipse during the interval, the sound rings again. It stops at the time "
                + "limit below (or, without one, after a few rounds), so it never rings "
                + "forever.");
        repeatButton.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            model.setRepeatUntilActive(editing, repeatButton.getSelection());
            updateRepeatFieldsEnabled();
        }));
        var repeatFields = new Composite(repeatRow, SWT.NONE);
        repeatFields.setLayout(new GridLayout(7, false));
        // indent the fields line so it lines up under the checkbox's text
        var fieldsIndent = new Label(repeatFields, SWT.NONE);
        var indentData = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        indentData.widthHint = 22;
        fieldsIndent.setLayoutData(indentData);
        new Label(repeatFields, SWT.NONE).setText("Repeat every");
        repeatIntervalSpinner = timeSpinner(repeatFields);
        repeatIntervalUnit = timeUnitCombo(repeatFields);
        new Label(repeatFields, SWT.NONE).setText("for");
        repeatDurationSpinner = timeSpinner(repeatFields);
        repeatDurationUnit = timeUnitCombo(repeatFields);
        repeatIntervalSpinner.setToolTipText("Pause between two repeat rounds");
        repeatDurationSpinner.setToolTipText("0 = no time limit — the repeat stops when you "
                + "are back at the computer (or after a few rounds)");
        repeatIntervalSpinner.addModifyListener(e -> {
            if (updatingForm) return;
            repeatIntervalValue = repeatIntervalSpinner.getSelection()
                    * TIME_UNIT_MILLIS[repeatIntervalUnit.getSelectionIndex()];
            model.setRepeatIntervalMillis(editing, repeatIntervalValue);
        });
        repeatIntervalUnit.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            if (updatingForm) return;
            repeatIntervalValue = reexpressTime(repeatIntervalSpinner, repeatIntervalUnit,
                    repeatIntervalValue);
            model.setRepeatIntervalMillis(editing, repeatIntervalValue);
        }));
        repeatDurationSpinner.addModifyListener(e -> {
            if (updatingForm) return;
            repeatDurationValue = repeatDurationSpinner.getSelection()
                    * TIME_UNIT_MILLIS[repeatDurationUnit.getSelectionIndex()];
            model.setRepeatDurationMillis(editing, repeatDurationValue);
        });
        repeatDurationUnit.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            if (updatingForm) return;
            repeatDurationValue = reexpressTime(repeatDurationSpinner, repeatDurationUnit,
                    repeatDurationValue);
            model.setRepeatDurationMillis(editing, repeatDurationValue);
        }));
    }

    /** A 0..9999 spinner for one time value. */
    private Spinner timeSpinner(Composite parent) {
        var spinner = new Spinner(parent, SWT.NONE);
        spinner.setMinimum(0);
        spinner.setMaximum(9999);
        var data = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        data.widthHint = 70;
        spinner.setLayoutData(data);
        return spinner;
    }

    /** A read-only seconds/minutes/hours combo. */
    private Combo timeUnitCombo(Composite parent) {
        var combo = new Combo(parent, SWT.READ_ONLY | SWT.DROP_DOWN);
        combo.setItems(TIME_UNITS);
        combo.select(0);
        return combo;
    }

    /** Re-expresses {@code millis} in the unit the combo NOW shows (rounded to a whole
     *  unit) and returns the millis of the rounded value. */
    private static long reexpressTime(Spinner spinner, Combo unit, long millis) {
        int index = unit.getSelectionIndex();
        int value = (int) Math.round((double) millis / TIME_UNIT_MILLIS[index]);
        spinner.setSelection(value);
        return (long) value * TIME_UNIT_MILLIS[index];
    }

    /** Fills the form from the EDITED profile — the unit shown is the largest one that
     *  divides the value evenly (90 s stays "90 seconds", 2 min shows "2 minutes"). */
    private void refreshTimingForm() {
        updatingForm = true;
        try {
            repeatButton.setSelection(model.repeatUntilActive(editing));
            minDurationValue = applyTime(minDurationSpinner, minDurationUnit,
                    model.minDurationMillis(editing));
            repeatIntervalValue = applyTime(repeatIntervalSpinner, repeatIntervalUnit,
                    model.repeatIntervalMillis(editing));
            repeatDurationValue = applyTime(repeatDurationSpinner, repeatDurationUnit,
                    model.repeatDurationMillis(editing));
        } finally {
            updatingForm = false;
        }
        updateRepeatFieldsEnabled();
    }

    /** Sets one spinner+unit pair to {@code millis} and returns them unchanged. */
    private static long applyTime(Spinner spinner, Combo unit, long millis) {
        int index = 0;
        for (int i = TIME_UNIT_MILLIS.length - 1; i > 0; i--) {
            if (millis > 0 && millis % TIME_UNIT_MILLIS[i] == 0) {
                index = i;
                break;
            }
        }
        unit.select(index);
        spinner.setSelection((int) (millis / TIME_UNIT_MILLIS[index]));
        return millis;
    }

    /** The repeat's interval/cap fields live or die with the toggle. */
    private void updateRepeatFieldsEnabled() {
        boolean on = repeatButton.getSelection();
        repeatIntervalSpinner.setEnabled(on);
        repeatIntervalUnit.setEnabled(on);
        repeatDurationSpinner.setEnabled(on);
        repeatDurationUnit.setEnabled(on);
    }

    private Button addButton(Composite parent, String label,
            java.util.function.Consumer<org.eclipse.swt.events.SelectionEvent> handler) {
        var button = new Button(parent, SWT.PUSH);
        button.setText(label);
        button.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        button.addSelectionListener(SelectionListener.widgetSelectedAdapter(handler::accept));
        return button;
    }

    // ---------------------------------------------------------------- profile management

    /** Refills the combo from the model — the PROFILES ONLY (NONE is a quick-switcher state,
     *  not a page entry) — and selects the EDITED profile. The selection always survives:
     *  the model keeps at least one profile, and every structure change re-points
     *  {@link #editing} first (New/Duplicate select the new profile, Remove falls back to
     *  the first remaining one), so the indexOf is always valid. No Selection event fires
     *  for programmatic selects — the table is re-rendered by the caller. */
    private void refreshProfileCombo() {
        var names = model.names();
        profileCombo.setItems(names.toArray(String[]::new));
        profileCombo.select(names.indexOf(editing));
        // the timing form always mirrors the EDITED profile (programmatic select does not
        // fire the combo listener)
        refreshTimingForm();
    }

    /** After ANY profile structure change: combo + table + buttons reflect the model. */
    private void afterProfileContentChange() {
        refreshProfileCombo();
        rebuildRows();
        renderRows();
        table.deselectAll();
        updateButtons();
    }

    private void newProfile() {
        promptForProfileName("New event profile", "Profile name:",
                "Profile " + (model.names().size() + 1),
                name -> !model.names().contains(name),
                name -> {
                    model.addProfile(name);
                    editing = name; // select the new profile for editing — NOT activate it
                    afterProfileContentChange();
                });
    }

    private void renameProfile() {
        promptForProfileName("Rename event profile", "Profile name:", editing,
                name -> !model.names().contains(name) || name.equals(editing),
                name -> {
                    model.renameProfile(editing, name);
                    editing = name; // keep editing the same profile under its new name
                    afterProfileContentChange();
                });
    }

    private void duplicateProfile() {
        promptForProfileName("Duplicate event profile", "New profile name:",
                editing + " copy",
                name -> !model.names().contains(name),
                name -> {
                    model.duplicateProfile(editing, name);
                    editing = name; // select the copy for editing — NOT activate it
                    afterProfileContentChange();
                });
    }

    /** Removes the SELECTED profile after the user confirmed it. If it is the FIRING one,
     *  the model drops {@code active} to NONE — the quick switcher falls back to "None" on
     *  its next store re-read (the removal itself persists with OK/Apply, like every
     *  profile change). */
    private void removeProfile() {
        if (!confirmProfileRemoval(editing)) return;
        model.removeProfile(editing);
        // the edited profile may be gone — fall back to the first remaining one (the model
        // keeps at least one profile)
        if (!model.names().contains(editing)) editing = model.names().get(0);
        afterProfileContentChange();
    }

    /**
     * The safety question before a deletion: the removal erases the profile's action
     * lists for good. Package-private TEST SEAM — the tests drive both branches without
     * a modal dialog, which would block the UI thread inside their {@code ui()} call
     * (same idea as {@code ChatTabbedPane.closeTab}'s seam).
     */
    boolean confirmProfileRemoval(String name) {
        boolean firing = name.equals(model.active());
        return MessageDialog.openConfirm(getShell(), "Remove event profile",
                "Remove profile \"" + name + "\" and all of its actions?\n"
                        + (firing ? "It is the ACTIVE profile — after saving, NOTHING fires\n"
                                + "until the quick switcher picks another one.\n" : "")
                        + "This cannot be undone.");
    }

    /**
     * The shared name prompt — blank or (for the caller) already-taken names are rejected
     * INSIDE the dialog (the validator's message shows there), so no error popups stack up.
     */
    private void promptForProfileName(String title, String message, String initial,
            Predicate<String> nameIsFree, java.util.function.Consumer<String> onOk) {
        var dialog = new InputDialog(getShell(), title, message, initial, newValue -> {
            String name = newValue == null ? "" : newValue.trim();
            if (name.isEmpty()) return "A profile name is required.";
            return nameIsFree.test(name) ? null : "A profile with this name already exists.";
        });
        if (dialog.open() == InputDialog.OK) {
            onOk.accept(dialog.getValue().trim());
        }
    }

    // ---------------------------------------------------------------- table

    private void rebuildRows() {
        rows.clear();
        var actions = model.actionsOf(editing);
        for (PeonEvent event : PeonEvent.values()) {
            var eventActions = actions.getOrDefault(event, List.of());
            for (int i = 0; i < eventActions.size(); i++) {
                rows.add(new Row(event, i, eventActions.get(i)));
            }
        }
    }

    private void renderRows() {
        table.removeAll();
        for (Row row : rows) {
            var item = new TableItem(table, SWT.NONE);
            item.setText(0, row.event().getLabel());
            item.setText(1, String.valueOf(row.index() + 1));
            item.setText(2, row.action().type() == null ? "?" : row.action().type().getLabel());
            item.setText(3, row.action().detail());
            item.setData(row);
        }
    }

    private boolean hasSelection() {
        return table.getSelectionCount() == 1
                && table.getSelection()[0].getData() instanceof Row;
    }

    private Row selectedRow() {
        return (Row) table.getSelection()[0].getData();
    }

    // ---------------------------------------------------------------- actions

    private void add() {
        // the dialog lets the user pick the target event — pre-select the selected row's event
        // (or Question when nothing is selected), so empty events stay reachable
        PeonEvent initial = hasSelection() ? selectedRow().event() : PeonEvent.QUESTION;
        var result = ActionEditDialog.open(getShell(), null, initial);
        if (result == null) return;
        model.actionsOf(editing).get(result.event()).add(result.action());
        afterChange(result.event());
    }

    private void editSelected() {
        if (!hasSelection()) return;
        var row = selectedRow();
        var result = ActionEditDialog.open(getShell(), row.action(), row.event());
        if (result == null) return;
        var actions = model.actionsOf(editing).get(row.event());
        if (result.event() == row.event()) {
            actions.set(row.index(), result.action());
        } else {
            // the event changed while editing — move the action to the target event's list
            actions.remove(row.index());
            model.actionsOf(editing).get(result.event()).add(result.action());
        }
        afterChange(result.event());
    }

    private void removeSelected() {
        if (!hasSelection()) return;
        var row = selectedRow();
        model.actionsOf(editing).get(row.event()).remove(row.index());
        afterChange(row.event());
    }

    private void moveSelected(int direction) {
        if (!hasSelection()) return;
        var row = selectedRow();
        var actions = model.actionsOf(editing).get(row.event());
        int target = row.index() + direction;
        if (target < 0 || target >= actions.size()) return;
        var moved = actions.remove(row.index());
        actions.add(target, moved);
        afterChange(row.event());
    }

    private void afterChange(PeonEvent event) {
        rebuildRows();
        renderRows();
        // keep the user on the event they edited — first row of that event
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).event() == event) {
                table.select(i);
                break;
            }
        }
        updateButtons();
    }

    private void updateButtons() {
        if (editButton == null) return; // called before the table exists
        boolean has = hasSelection();
        editButton.setEnabled(has);
        removeButton.setEnabled(has);
        if (has) {
            var row = selectedRow();
            upButton.setEnabled(row.index() > 0);
            downButton.setEnabled(row.index() < model.actionsOf(editing).getOrDefault(row.event(), List.of()).size() - 1);
        } else {
            upButton.setEnabled(false);
            downButton.setEnabled(false);
        }
        // the page always edits a real profile — the combo's selection is never NONE and
        // never stale (every structure change re-points `editing`). New/Rename/Duplicate
        // and the action table need no state gate. The LAST profile can never be removed —
        // the model would no-op, the button says so.
        removeProfileButton.setEnabled(model.names().size() > 1);
    }

    private void testSelected() {
        if (!hasSelection()) return;
        var event = selectedRow().event();
        // audition the WORKING COPY — fire() would read the stored config (still the
        // defaults until OK/Apply), which is not what the user just configured
        new PeonNotifier(this::getShell).fireActions(event, model.actionsOf(editing).get(event));
    }

    // ---------------------------------------------------------------- page lifecycle

    @Override
    public boolean performOk() {
        return saveModel();
    }

    @Override
    protected void performApply() {
        saveModel();
    }

    /**
     * Saves the working copy. A store failure shows an error dialog instead of escaping
     * into the event loop — {@link #performOk} returns false, so the page stays open with
     * the working copy intact and the user can retry.
     */
    private boolean saveModel() {
        try {
            model.save();
            return true;
        } catch (RuntimeException e) {
            String cause = e.getCause() == null ? "" : " (" + e.getCause().getMessage() + ")";
            MessageDialog.openError(getShell(), "Cannot save event profiles",
                    e.getMessage() + cause);
            return false;
        }
    }

    @Override
    protected void performDefaults() {
        model = EventProfiles.defaults();
        // the working copy (incl. active = NONE) is replaced — the editing selection
        // follows to the one profile the defaults carry
        editing = model.names().get(0);
        afterProfileContentChange();
    }
}
