package org.sterl.llmpeon.parts.notifications;

/** One action of an event's ordered action list. */
public enum ActionType {

    /** Play a WAV — {@code bundled:<name>} from the plugin resources or an absolute file path. */
    SOUND("Play sound"),

    /** The system bell — SWT {@code Display.beep()}; no configuration, marshalled to the UI thread. */
    BEEP("System beep"),

    /** Run a command line — {@code sh -c} on Unix, {@code cmd /c} on Windows. */
    PROGRAM("Run program"),

    /** Operating-system notification (notify-send / osascript / Windows balloon). */
    NOTIFY("Show notification"),

    /** Speak the message with the OS text-to-speech voice. */
    TTS("Speak text"),

    /** Bring the Eclipse window that owns the event to the front. */
    FOCUS("Focus window");

    private final String label;

    ActionType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
