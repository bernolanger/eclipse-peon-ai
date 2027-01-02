package org.sterl.llmpeon.parts.config;

import java.util.List;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.sterl.llmpeon.parts.notifications.ActionType;
import org.sterl.llmpeon.parts.notifications.EventActions;
import org.sterl.llmpeon.parts.notifications.NotificationAction;
import org.sterl.llmpeon.parts.notifications.PeonEvent;
import org.sterl.llmpeon.parts.notifications.PeonNotifier;

/**
 * Add/Edit dialog for one {@link NotificationAction} — the target {@link PeonEvent} plus the
 * action type, with one panel per type (only the selected type's panel is visible). When
 * editing, the event combo allows moving the action to another event. The button bar carries
 * a <b>Test</b> button that auditions the current action (for the dialog's selected event)
 * without closing the dialog. {@code null} result = cancelled.
 */
class ActionEditDialog extends Dialog {

    /** The bundled default sounds — must match the files in {@code resources/sounds/}. */
    private static final String[] BUNDLED_SOUNDS = { "question", "done", "error" };
    private static final String CUSTOM_SOUND_LABEL = "Custom file…";

    /** Id of the custom Test button (not a JFace standard id — same scheme as AgentMemoryDialog's Forget). */
    static final int TEST_ID = IDialogConstants.CLIENT_ID + 1;

    /** What the dialog returns: the target event and the configured action. */
    record Result(PeonEvent event, NotificationAction action) {}

    private final NotificationAction existing; // null = add, non-null = edit (pre-filled)
    private final PeonEvent initialEvent;      // pre-selected event (selected row, or Question)
    private final Shell ownerShell;            // the shell that opened the dialog (FOCUS target)
    private Result result;

    private Combo eventCombo;
    private Combo typeCombo;
    private Composite soundPanel;
    private Combo bundledCombo;
    private Text soundFileText;
    private Composite programPanel;
    private Text commandText;
    private Composite notifyPanel;
    private Text titleText;
    private Text notifyMessageText;
    private Composite ttsPanel;
    private Text ttsMessageText;
    private Text ttsLanguageText;

    ActionEditDialog(Shell parentShell, NotificationAction existing, PeonEvent initialEvent) {
        super(parentShell);
        this.existing = existing;
        this.initialEvent = initialEvent;
        this.ownerShell = parentShell;
        // resizable + minimum size: the type panels differ in height, and a fixed
        // small shell clips the sound panel's custom-file field
        setShellStyle(getShellStyle() | SWT.RESIZE);
    }

    /** Opens the dialog; the chosen event + action, or {@code null} when the user cancelled. */
    static Result open(Shell parentShell, NotificationAction existing, PeonEvent initialEvent) {
        var dialog = new ActionEditDialog(parentShell, existing, initialEvent);
        return dialog.open() == IDialogConstants.OK_ID ? dialog.result : null;
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        var area = (Composite) super.createDialogArea(parent);
        area.setLayout(new GridLayout(1, false));

        var eventRow = new Composite(area, SWT.NONE);
        eventRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        eventRow.setLayout(new GridLayout(2, false));
        new Label(eventRow, SWT.NONE).setText("Event:");
        eventCombo = new Combo(eventRow, SWT.READ_ONLY | SWT.DROP_DOWN);
        eventCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        for (PeonEvent event : PeonEvent.values()) eventCombo.add(event.getLabel());
        eventCombo.select(initialEvent.ordinal());

        var typeRow = new Composite(area, SWT.NONE);
        typeRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        typeRow.setLayout(new GridLayout(2, false));
        new Label(typeRow, SWT.NONE).setText("Type:");
        typeCombo = new Combo(typeRow, SWT.READ_ONLY | SWT.DROP_DOWN);
        typeCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        for (ActionType type : ActionType.values()) typeCombo.add(type.getLabel());
        typeCombo.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> updatePanels()));
        typeCombo.select(0);

        soundPanel = buildSoundPanel(area);
        programPanel = buildProgramPanel(area);
        notifyPanel = buildNotifyPanel(area);
        ttsPanel = buildTtsPanel(area);

        if (existing != null) prefill(existing);
        updatePanels();
        return area;
    }

    private Composite buildSoundPanel(Composite grid) {
        var panel = rowPanel(grid);
        new Label(panel, SWT.NONE).setText("Sound:");
        bundledCombo = new Combo(panel, SWT.READ_ONLY | SWT.DROP_DOWN);
        bundledCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        for (String name : BUNDLED_SOUNDS) bundledCombo.add(name + " (bundled)");
        bundledCombo.add(CUSTOM_SOUND_LABEL);
        bundledCombo.select(0);
        // Browse first, text second — grid placement is creation order, so this puts the
        // (wide) file field in column 1 directly below the combo instead of the narrow
        // label column. Enabling it on "Custom file…" is the only state change.
        var browse = new Button(panel, SWT.PUSH);
        browse.setText("Browse…");
        browse.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> browseForSoundFile()));
        soundFileText = new Text(panel, SWT.BORDER);
        soundFileText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        soundFileText.setEnabled(false);
        bundledCombo.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> updateSoundFileEnabled()));
        return panel;
    }

    /**
     * The path field is live only for "Custom file…" — derived from the combo's SELECTION,
     * never from its Selection event: programmatic {@code Combo.select()} fires no event, so
     * prefill/browse would otherwise leave the field disabled (opening a custom-sound action
     * for editing showed a non-editable field).
     */
    private void updateSoundFileEnabled() {
        soundFileText.setEnabled(bundledCombo.getSelectionIndex() == BUNDLED_SOUNDS.length);
    }

    private Composite buildProgramPanel(Composite grid) {
        var panel = rowPanel(grid);
        new Label(panel, SWT.NONE).setText("Command:");
        commandText = borderedText(panel);
        return panel;
    }

    private Composite buildNotifyPanel(Composite grid) {
        var panel = rowPanel(grid);
        new Label(panel, SWT.NONE).setText("Title:");
        titleText = borderedText(panel);
        new Label(panel, SWT.NONE).setText("Message:");
        notifyMessageText = borderedText(panel);
        hint(panel, "Empty message = the event's default text.");
        return panel;
    }

    private Composite buildTtsPanel(Composite grid) {
        var panel = rowPanel(grid);
        new Label(panel, SWT.NONE).setText("Text:");
        ttsMessageText = borderedText(panel);
        hint(panel, "Empty text = the event's default message.");
        new Label(panel, SWT.NONE).setText("Language:");
        ttsLanguageText = borderedText(panel);
        hint(panel, "ISO code (e.g. de, en, fr); empty = the system voice.");
        return panel;
    }

    private static Composite rowPanel(Composite grid) {
        var panel = new Composite(grid, SWT.NONE);
        panel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        panel.setLayout(new GridLayout(2, false));
        return panel;
    }

    private static Text borderedText(Composite parent) {
        var text = new Text(parent, SWT.BORDER);
        text.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        return text;
    }

    private static void hint(Composite panel, String text) {
        var label = new Label(panel, SWT.NONE);
        label.setText(text);
        var data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        data.horizontalSpan = 2;
        label.setLayoutData(data);
    }

    private void prefill(NotificationAction action) {
        if (action.type() != null) typeCombo.select(action.type().ordinal());
        if (action.type() == ActionType.SOUND && action.sound() != null) {
            if (action.sound().startsWith(EventActions.BUNDLED_SOUND_PREFIX)) {
                var name = action.sound().substring(EventActions.BUNDLED_SOUND_PREFIX.length());
                for (int i = 0; i < BUNDLED_SOUNDS.length; i++) {
                    if (BUNDLED_SOUNDS[i].equals(name)) {
                        bundledCombo.select(i);
                        updateSoundFileEnabled();
                        return;
                    }
                }
            }
            bundledCombo.select(BUNDLED_SOUNDS.length); // "Custom file…"
            soundFileText.setText(action.sound());
            updateSoundFileEnabled();
        }
        if (action.command() != null) commandText.setText(action.command());
        if (action.title() != null) titleText.setText(action.title());
        if (action.message() != null) {
            if (action.type() == ActionType.TTS) ttsMessageText.setText(action.message());
            else notifyMessageText.setText(action.message());
        }
        if (action.language() != null) ttsLanguageText.setText(action.language());
    }

    private void updatePanels() {
        if (soundPanel == null) return; // the type combo's listener fires before the panels exist
        var type = ActionType.values()[typeCombo.getSelectionIndex()];
        setVisible(soundPanel, type == ActionType.SOUND);
        setVisible(programPanel, type == ActionType.PROGRAM);
        setVisible(notifyPanel, type == ActionType.NOTIFY);
        setVisible(ttsPanel, type == ActionType.TTS);
        soundPanel.getParent().layout(true, true);
    }

    private static void setVisible(Composite panel, boolean visible) {
        panel.setVisible(visible);
        var data = (GridData) panel.getLayoutData();
        data.exclude = !visible;
    }

    private void browseForSoundFile() {
        var fileDialog = new FileDialog(getShell(), SWT.OPEN);
        fileDialog.setText("Select notification sound");
        fileDialog.setFilterExtensions(new String[] { "*.wav", "*.*" });
        var path = fileDialog.open();
        if (path != null) {
            bundledCombo.select(BUNDLED_SOUNDS.length); // "Custom file…"
            soundFileText.setText(path);
            updateSoundFileEnabled();
        }
    }

    @Override
    protected void okPressed() {
        result = new Result(PeonEvent.values()[eventCombo.getSelectionIndex()], currentAction());
        super.okPressed();
    }

    /** Builds the action from the current field state — shared by OK and Test. */
    private NotificationAction currentAction() {
        var type = ActionType.values()[typeCombo.getSelectionIndex()];
        return switch (type) {
            case SOUND -> selectedSound();
            case BEEP -> NotificationAction.beep();
            case PROGRAM -> NotificationAction.program(commandText.getText().trim());
            case NOTIFY -> NotificationAction.notification(titleText.getText().trim(),
                    notifyMessageText.getText().trim());
            case TTS -> NotificationAction.tts(ttsMessageText.getText().trim(),
                    ttsLanguageText.getText().trim());
            case FOCUS -> NotificationAction.focus();
        };
    }

    /**
     * Button bar: Test is created BEFORE OK/Cancel so it sits left of the standard pair
     * (ButtonBarLayout places the first-created leftmost — same placement as
     * AgentMemoryDialog's Forget button). Unlike them it must NOT close the dialog.
     */
    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        var testButton = createButton(parent, TEST_ID, "Test", false);
        testButton.setToolTipText("Runs this action for the selected event — the dialog stays open.");
        super.createButtonsForButtonBar(parent); // OK + Cancel
    }

    @Override
    protected void buttonPressed(int buttonId) {
        if (buttonId == TEST_ID) {
            testCurrent();
            return; // the dialog stays open — Test must not close it
        }
        super.buttonPressed(buttonId);
    }

    /** Auditions the current dialog state: this one action, for the dialog's selected event. */
    private void testCurrent() {
        var event = PeonEvent.values()[eventCombo.getSelectionIndex()];
        fireCurrent(event, currentAction());
    }

    /**
     * Fires the audition through a real {@link PeonNotifier}. Protected seam: tests subclass
     * the dialog to record what Test fires without real OS side effects.
     */
    protected void fireCurrent(PeonEvent event, NotificationAction action) {
        new PeonNotifier(() -> ownerShell).fireActions(event, List.of(action));
    }

    private NotificationAction selectedSound() {
        int selection = bundledCombo.getSelectionIndex();
        if (selection == BUNDLED_SOUNDS.length) { // "Custom file…"
            var path = soundFileText.getText().trim();
            return NotificationAction.sound(path.isEmpty() ? null : path);
        }
        return NotificationAction.sound(
                EventActions.BUNDLED_SOUND_PREFIX + BUNDLED_SOUNDS[selection]);
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText(existing == null ? "Add notification action" : "Edit notification action");
        shell.setMinimumSize(480, 300);
    }
}
