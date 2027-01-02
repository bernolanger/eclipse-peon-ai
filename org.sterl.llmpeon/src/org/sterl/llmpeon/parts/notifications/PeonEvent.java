package org.sterl.llmpeon.parts.notifications;

/**
 * The agent-lifecycle events a user can attach notification actions to. The enum name is the
 * JSON key within an {@code event.profiles} profile — renaming an event is a clean break, never
 * a migration.
 */
public enum PeonEvent {

    /** The agent waits for user input — {@code AskUserTool} question or shell approval. */
    QUESTION("Question", "The agent has a question for you."),

    /** An agent turn finished successfully (compaction does not fire this). */
    DONE("Task finished", "The agent finished its task."),

    /** An LLM call failed — turn or compaction alike. */
    ERROR("Error", "The agent run failed."),

    /** The user stopped the run (Stop button / cancel). */
    ABORT("Stopped", "The agent run was stopped."),

    /** The provider answered with a rate limit. */
    RATE_LIMIT("Rate limit", "The API rate limit was reached.");

    private final String label;
    private final String defaultMessage;

    PeonEvent(String label, String defaultMessage) {
        this.label = label;
        this.defaultMessage = defaultMessage;
    }

    /** Human-readable name — preference table and dialogs. */
    public String getLabel() {
        return label;
    }

    /** Fallback text for NOTIFY/TTS actions whose {@code message} is empty (empty = unset). */
    public String getDefaultMessage() {
        return defaultMessage;
    }
}
