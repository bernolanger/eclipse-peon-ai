package org.sterl.llmpeon.parts.notifications;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.jspecify.annotations.Nullable;

/**
 * Fires the configured action lists of a {@link PeonEvent}. {@link #fire} is safe from the UI
 * thread AND job threads — it only schedules a Job; the actions run sequentially on that Job
 * thread ({@code FOCUS} and {@code BEEP} marshal themselves to the UI thread).
 *
 * <p>Every action runs in its own try/catch: one broken action logs and the list continues —
 * a notification failure must never endanger the agent turn it reports on.</p>
 */
public class PeonNotifier {

    private static final ILog LOG = Platform.getLog(PeonNotifier.class);

    private static final int PROGRAM_TIMEOUT_SECONDS = 30;
    /** Cap for program output in the log — a chatty program must not flood the log. */
    private static final int OUTPUT_CAP_BYTES = 8192;

    /** Serializes playback — one sound plays at a time, so a rapid second fire cannot start
     *  over a still-playing first one (the invariant the old clip cache guaranteed). */
    private static final Object SOUND_LOCK = new Object();

    /**
     * Sounds that are currently PLAYING or already QUEUED behind {@link #SOUND_LOCK}. A
     * second request for the SAME sound while it is in flight is DROPPED — one sound must
     * not be able to spam the system (a runaway loop firing the same sound plays it once);
     * a DIFFERENT sound still queues and plays after. LIVE STATE, not a cache: every entry
     * removes itself when its play finishes, so the set is bounded by the number of
     * in-flight sounds.
     */
    private static final Set<Path> SOUNDS_IN_FLIGHT = ConcurrentHashMap.newKeySet();

    /** Extracted copies of the bundled sounds, keyed by name, so a repeated play reuses the
     *  temp file instead of re-extracting. The key space is FINITE — the bundled sounds are a
     *  fixed small set shipped with the plugin — so this map cannot grow without bound (the
     *  bound is the resource set itself); the temp files delete on JVM exit. */
    private static final ConcurrentHashMap<String, Path> BUNDLED_SOUND_FILES =
            new ConcurrentHashMap<>();

    private final Supplier<Shell> shellSupplier;

    /**
     * @param shellSupplier the shell of the window that owns the events (for {@code FOCUS});
     *        {@code null}/disposed shells are handled — FOCUS then does nothing.
     */
    public PeonNotifier(Supplier<Shell> shellSupplier) {
        this.shellSupplier = shellSupplier;
    }

    /** Fire-and-forget with the STORED configuration. Never throws — config problems log,
     *  they do not propagate.
     *
     * @param elapsedMillis how long the triggering work took (the chat turn's age) — the
     *        profile's minimum-duration gate compares against it. EVERYTHING below the
     *        threshold is suppressed completely — short turnarounds must not be answered
     *        with sounds; a question inside the threshold is visible in the chat anyway.
     *        A negative value means "duration unknown" — never gated.
     */
    public void fire(PeonEvent event, long elapsedMillis) {
        List<NotificationAction> actions;
        boolean repeatUntilActive;
        long repeatIntervalMillis;
        long repeatDurationMillis;
        try {
            var profiles = EventProfiles.load();
            long minDuration = profiles.minDurationMillis();
            if (minDuration > 0 && elapsedMillis >= 0 && elapsedMillis < minDuration) {
                LOG.info("Suppressing " + event + " notification: the work took " + elapsedMillis
                        + " ms, the profile's minimum is " + minDuration + " ms");
                return;
            }
            actions = profiles.actionsFor(event);
            repeatUntilActive = profiles.repeatUntilActive();
            repeatIntervalMillis = profiles.repeatIntervalMillis();
            repeatDurationMillis = profiles.repeatDurationMillis();
        } catch (Exception e) {
            LOG.warn("Cannot load event notification config for " + event, e);
            return;
        }
        // the repeat timer starts WHEN THE SOUND STARTS PLAYING — the initial job stamps
        // that moment, the repeat job waits for it
        var playbackStarted = new AtomicLong(0L);
        fireActions(event, actions, playbackStarted);
        if (repeatUntilActive) {
            scheduleRepeat(event, actions, playbackStarted, repeatIntervalMillis,
                    repeatDurationMillis);
        }
    }

    /**
     * Fires an explicit action list. The preference page's Test button uses this to audition
     * its WORKING COPY — {@link #fire} reads the stored configuration, which is still the
     * defaults until the user saves.
     */
    public void fireActions(PeonEvent event, List<NotificationAction> actions) {
        fireActions(event, actions, null);
    }

    /**
     * Fires the list; when {@code playbackStarted} is given, the moment the FIRST sound
     * starts playing is stamped into it (0 until then) — the repeat-until-back timer
     * starts there, never before.
     */
    private void fireActions(
            PeonEvent event, List<NotificationAction> actions, @Nullable AtomicLong playbackStarted) {
        if (actions.isEmpty()) return;
        Job.create("Peon notification: " + event.getLabel(), monitor -> {
            // the SAME sound repeated within ONE fire plays ONCE: the list runs SEQUENTIALLY,
            // so the in-flight dedupe in playSound never sees the repeats as overlapping (same
            // shape as the system beep, which the X server collapses) — without this Set three
            // identical "play sound" actions would triple-play. Different sounds all play.
            Set<String> soundsFired = new HashSet<>();
            for (NotificationAction action : actions) {
                try {
                    if (playbackStarted != null && action != null && action.type() == ActionType.SOUND) {
                        playbackStarted.compareAndSet(0L, System.currentTimeMillis());
                    }
                    if (action != null && action.type() == ActionType.SOUND) {
                        String sound = action.sound();
                        if (sound != null && !sound.isBlank() && !soundsFired.add(sound)) {
                            LOG.info("Dropping duplicate sound within one notification: " + sound);
                            continue;
                        }
                    }
                    execute(action, event);
                } catch (Exception e) {
                    LOG.warn("Notification action failed on " + event + ": " + action.type(), e);
                }
            }
            return Status.OK_STATUS;
        }).schedule();
    }

    // ---------------------------------------------------------------- repeat-until-back

    /** The repeat gives up after this many rounds when NO time cap is set ("ein paar Mal" —
     *  never an infinite loop). With a duration cap set, the cap replaces this bound. */
    private static final int MAX_REPEAT_ATTEMPTS = 10;
    /** How long the repeat job waits for the initial sound to START before giving up —
     *  the initial play is near-instant; a job that never gets there was cancelled or
     *  failed before the sound. */
    private static final long PLAYBACK_START_WAIT_MILLIS = 30_000L;

    /** The running repeat job — only ONE repeat at a time; a newer fire cancels the older
     *  one, so two events can never alternate their sounds. */
    private static volatile @Nullable Job repeatJob;

    /**
     * Schedules the repeat for a profile whose flag is set. ONLY the SOUND actions repeat —
     * a PROGRAM must never run twice, a repeated FOCUS would steal focus over and over, and
     * NOTIFY/TTS would nag. The timer starts WHEN THE INITIAL SOUND STARTS PLAYING
     * ({@code playbackStarted}): if no Eclipse input event arrives during the interval, the
     * sound plays again and the timer restarts — until the first activity, the time cap, or
     * job cancel (Eclipse shutdown).
     *
     * @param intervalMillis  pause between two rounds — the profile's setting, default
     *                        {@link EventProfiles#DEFAULT_REPEAT_INTERVAL_MILLIS} applied
     *                        upstream
     * @param durationCapMillis the profile's "for Y" bound measured from the FIRST
     *                        playback; {@code <= 0} = no cap (the attempt cap bounds it)
     */
    private void scheduleRepeat(
            PeonEvent event, List<NotificationAction> actions, AtomicLong playbackStarted,
            long intervalMillis, long durationCapMillis) {
        // same sound once per repeat round — the rounds must match the initial fire,
        // whose duplicate sounds are dropped (see fireActions)
        var seenSounds = new HashSet<String>();
        List<NotificationAction> sounds = actions.stream()
                .filter(a -> a != null && a.type() == ActionType.SOUND
                        && a.sound() != null && !a.sound().isBlank())
                .filter(a -> seenSounds.add(a.sound()))
                .toList();
        if (sounds.isEmpty()) return;
        var job = Job.create("Peon notification repeat: " + event.getLabel(), monitor -> {
            long windowStart;
            try {
                windowStart = awaitFirstPlayback(playbackStarted, monitor);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Status.OK_STATUS;
            }
            if (windowStart == 0) return Status.OK_STATUS; // no playback — nothing to repeat
            long firstPlayback = windowStart; // the "for Y" cap measures from HERE
            int attempt = 0;
            while (true) {
                try {
                    if (!sleepUntil(windowStart + intervalMillis, monitor)) {
                        return Status.OK_STATUS; // cancelled (shutdown)
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return Status.OK_STATUS;
                }
                if (hasUserBeenActiveSince(windowStart)) return Status.OK_STATUS; // back at the computer
                long now = System.currentTimeMillis();
                if (durationCapMillis > 0) {
                    // the user's "for Y" bound REPLACES the attempt cap when set
                    if (now - firstPlayback >= durationCapMillis) return Status.OK_STATUS;
                } else if (++attempt > maxRepeatAttempts()) {
                    return Status.OK_STATUS; // no cap set — the attempt cap is the guarantee
                }
                windowStart = now; // the replay starts — timer restarts
                for (NotificationAction action : sounds) {
                    try {
                        execute(action, event);
                    } catch (Exception e) {
                        LOG.warn("Notification action failed on " + event + ": " + action.type(), e);
                    }
                }
            }
        });
        var previous = repeatJob;
        if (previous != null) previous.cancel();
        repeatJob = job;
        job.schedule();
    }

    /**
     * Waits until the initial sound STARTS playing (the repeat timer starts there).
     * Returns that moment, or 0 when no playback begins in time (the initial job was
     * cancelled or never reached the sound).
     */
    private static long awaitFirstPlayback(AtomicLong playbackStarted, IProgressMonitor monitor)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + PLAYBACK_START_WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            if (monitor.isCanceled()) return 0;
            long start = playbackStarted.get();
            if (start > 0) return start;
            Thread.sleep(100L);
        }
        return 0;
    }

    /** Sleeps until {@code deadlineMillis} in 1 s chunks — a cancelled job wakes early. */
    private static boolean sleepUntil(long deadlineMillis, IProgressMonitor monitor)
            throws InterruptedException {
        while (System.currentTimeMillis() < deadlineMillis) {
            if (monitor.isCanceled()) return false;
            Thread.sleep(Math.min(1000L, deadlineMillis - System.currentTimeMillis()));
        }
        return !monitor.isCanceled();
    }

    // ---------------------------------------------------------------- test seams

    /** Seam: has the user touched Eclipse since {@code millis}? */
    protected boolean hasUserBeenActiveSince(long millis) {
        return UserActivityTracker.hasActivitySince(millis);
    }

    /** Seam: how many repeat rounds before the feature gives up (only while NO time cap
     *  is set — a duration cap replaces this bound). The interval itself is NOT a seam:
     *  it is a stored per-profile setting, tests store it in the profile JSON. */
    protected int maxRepeatAttempts() {
        return MAX_REPEAT_ATTEMPTS;
    }

    /**
     * Executes one action. {@code protected} seam: tests subclass this to record dispatch
     * without real OS side effects.
     */
    protected void execute(NotificationAction action, PeonEvent event) throws Exception {
        if (action == null || action.type() == null) return;
        switch (action.type()) {
            case SOUND -> playSound(action);
            case BEEP -> beep();
            case PROGRAM -> runProgram(action);
            case NOTIFY -> showNotification(action, event);
            case TTS -> speak(action, event);
            case FOCUS -> focusWindow();
        }
    }

    // ---------------------------------------------------------------- actions

    private void playSound(NotificationAction action) {
        String sound = action.sound();
        if (sound == null || sound.isBlank()) return; // empty = unset, never a fabricated sound
        Path file = soundFile(sound);
        if (file == null) return; // missing file already logged
        // the SAME sound while it is still playing or queued -> drop this request (one sound
        // must not be able to spam the system); a DIFFERENT sound is not dropped — it queues
        // behind the current one and plays after (SOUND_LOCK)
        if (!SOUNDS_IN_FLIGHT.add(file)) {
            LOG.info("Dropping duplicate sound request, still playing or queued: " + file);
            return;
        }
        try {
            synchronized (SOUND_LOCK) {
                playWithSystemPlayer(file);
            }
        } finally {
            SOUNDS_IN_FLIGHT.remove(file);
        }
    }

    /**
     * Resolves a sound reference to a playable file: {@code bundled:<name>} is extracted from
     * the plugin resources to a temp file (cached — the key space is finite), anything else is
     * a .wav path that must exist. {@code null} when the sound is missing (logged there).
     */
    private static @Nullable Path soundFile(String sound) {
        if (sound.startsWith(EventActions.BUNDLED_SOUND_PREFIX)) {
            return bundledSoundFile(sound);
        }
        var file = new File(sound);
        if (!file.isFile()) {
            LOG.warn("Notification sound file not found: " + sound);
            return null;
        }
        return file.toPath();
    }

    /** Extracts a bundled sound to a temp file once; later plays reuse the extracted file. */
    private static Path bundledSoundFile(String sound) {
        String name = sound.substring(EventActions.BUNDLED_SOUND_PREFIX.length());
        return BUNDLED_SOUND_FILES.computeIfAbsent(name, n -> {
            var url = PeonNotifier.class.getResource(EventActions.SOUND_RESOURCE_DIR + n + ".wav");
            if (url == null) {
                LOG.warn("Bundled notification sound not found: " + sound);
                return null; // computeIfAbsent stores nothing for null — re-checked next play
            }
            try {
                Path file = Files.createTempFile("peon-sound-" + n + "-", ".wav");
                file.toFile().deleteOnExit();
                try (var in = url.openStream()) {
                    Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                }
                return file;
            } catch (IOException e) {
                LOG.warn("Cannot extract bundled notification sound: " + sound, e);
                return null;
            }
        });
    }

    /**
     * Plays the file through the platform's NATIVE audio player: paplay/pw-play (PulseAudio/
     * PipeWire — the same API every other desktop program uses) with aplay as the direct-ALSA
     * last resort on Linux; afplay (CoreAudio) on macOS; System.Media.SoundPlayer on Windows.
     * Java Sound's OWN playback is deliberately avoided on Linux: libjsound opens ALSA
     * directly and fights PipeWire/PulseAudio for the card — the modern desktop default —
     * a conflict that can leave the audio stack in an error state. {@code protected} seam:
     * tests record the file instead of launching a real player.
     */
    protected void playWithSystemPlayer(Path file) {
        if (isWindows()) {
            runCommand("powershell", "-NoProfile", "-Command", windowsSoundScript(file));
        } else if (isMac()) {
            runCommand("afplay", file.toString());
        } else {
            // first installed tool of the family wins — a start failure means "not installed",
            // not "run failed" (same chain semantics as the TTS tools)
            for (String tool : new String[] { "paplay", "pw-play", "aplay" }) {
                if (tryStart(linuxSoundCommand(tool, file))) return;
            }
            LOG.warn("No sound player found (tried paplay, pw-play, aplay)");
        }
    }

    /**
     * The Linux sound-play command — every candidate takes the file path as its only argument.
     * Package-private for tests.
     */
    static String[] linuxSoundCommand(String tool, Path file) {
        return new String[] { tool, file.toString() };
    }

    /**
     * The Windows sound script: System.Media.SoundPlayer (System.Windows.Forms) with PlaySync —
     * blocks until the sound is done, like the old Clip wait. Package-private for tests.
     */
    static String windowsSoundScript(Path file) {
        return "Add-Type -AssemblyName System.Windows.Forms; "
                + "(New-Object System.Media.SoundPlayer " + powershellQuote(file.toString())
                + ").PlaySync()";
    }

    /**
     * The system bell — SWT marshals it to the UI thread like {@code FOCUS} does. No display
     * (headless) or a disposed one: the bell simply does not sound; a notification failure
     * must never endanger the agent turn.
     */
    private void beep() {
        var display = Display.getDefault();
        if (display == null || display.isDisposed()) return;
        display.asyncExec(() -> {
            if (!display.isDisposed()) display.beep();
        });
    }

    private void runProgram(NotificationAction action) {
        String command = action.command();
        if (command == null || command.isBlank()) return; // empty = unset
        if (isWindows()) {
            runCommand("cmd", "/c", command);
        } else {
            runCommand("sh", "-c", command);
        }
    }

    private void showNotification(NotificationAction action, PeonEvent event) {
        String title = blankTo(action.title(), "Peon AI");
        String message = blankTo(action.message(), event.getDefaultMessage());
        if (isWindows()) {
            runCommand("powershell", "-NoProfile", "-Command", balloonScript(title, message));
        } else if (isMac()) {
            runCommand("osascript", "-e",
                    "display notification " + appleScript(message) + " with title "
                            + appleScript(title));
        } else {
            // Linux: notify-send first, then the freedesktop D-Bus API directly. Each
            // candidate runs through runForError, so a failure — or "not installed" —
            // hands over to the next, and only when BOTH fail does the log get one line
            // with both errors. Fire-and-forget hid everything before: dbus-send exits 0
            // even when the daemon rejects the call — nothing visible, nothing in the log.
            String notifySendError = runForError("notify-send", title, message);
            if (notifySendError == null) return;
            String dbusError = runForError(dbusNotifyCommand(title, message, notifyAppNameFirst()));
            if (dbusError == null) return;
            LOG.warn("Could not show the notification — notify-send: " + notifySendError
                    + "; dbus-send: " + dbusError);
        }
    }

    private void speak(NotificationAction action, PeonEvent event) {
        String message = blankTo(action.message(), event.getDefaultMessage());
        String language = action.language(); // null/blank = the system voice
        boolean hasLanguage = language != null && !language.isBlank();
        if (isWindows()) {
            runCommand("powershell", "-NoProfile", "-Command",
                    windowsSpeakScript(message, hasLanguage ? language : null));
        } else if (isMac()) {
            if (!hasLanguage) {
                runCommand("say", message);
                return;
            }
            // macOS voices are named, not language-coded: resolve one whose locale
            // matches. No match → the system voice, with a log line (the tool must not
            // silently speak the wrong language).
            String voice = macVoiceForLanguage(language);
            if (voice == null) {
                LOG.warn("No macOS voice for language '" + language
                        + "' — speaking with the system voice");
                runCommand("say", message);
            } else {
                runCommand("say", "-v", voice, message);
            }
        } else {
            // Linux: first installed tool of the family wins — a start failure means
            // "not installed", not "run failed". The language is a flag each tool
            // understands natively (spd-say -l / espeak -v); an invalid code makes the
            // tool exit non-zero, which finishAndLog reports.
            for (String tool : new String[] { "spd-say", "espeak-ng", "espeak" }) {
                if (tryStart(linuxSpeakCommand(tool, message, hasLanguage ? language : null)))
                    return;
            }
            LOG.warn("No text-to-speech tool found (tried spd-say, espeak-ng, espeak)");
        }
    }

    /**
     * The Linux speak command: {@code spd-say} takes the language as {@code -l <ISO code>},
     * {@code espeak-ng}/{@code espeak} as {@code -v <voice>} (language codes are valid
     * espeak voice names). {@code null} language = no flag = the tool's default voice.
     * Package-private for tests.
     */
    static String[] linuxSpeakCommand(String tool, String message, @Nullable String language) {
        if (language == null) return new String[] { tool, message };
        String flag = tool.equals("spd-say") ? "-l" : "-v";
        return new String[] { tool, flag, language, message };
    }

    /**
     * The Windows speak script: System.Speech speaks with the default voice; when a
     * language is given, the first installed voice whose culture matches it (two-letter,
     * case-insensitive) is selected — no match keeps the default voice. Package-private
     * for tests.
     */
    static String windowsSpeakScript(String message, @Nullable String language) {
        String synthesizer = "(New-Object System.Speech.Synthesis.SpeechSynthesizer)";
        if (language == null) {
            return "Add-Type -AssemblyName System.Speech; " + synthesizer + ".Speak("
                    + powershellQuote(message) + ")";
        }
        return "Add-Type -AssemblyName System.Speech; $s = " + synthesizer + "; "
                + "$v = $s.GetInstalledVoices() | Where-Object { $_.Enabled"
                + " -and $_.VoiceInfo.Culture.TwoLetterISOLanguageName -ieq "
                + powershellQuote(language) + " } | Select-Object -First 1; "
                + "if ($v) { $s.SelectVoice($v.VoiceInfo.Name) }; "
                + "$s.Speak(" + powershellQuote(message) + ")";
    }

    /** Runs {@code say -v '?'} and resolves a voice whose locale matches the language. */
    private @Nullable String macVoiceForLanguage(String language) {
        Path outputFile = null;
        try {
            outputFile = Files.createTempFile("peon-say-voices-", ".out");
            var process = new ProcessBuilder("say", "-v", "?")
                    .redirectOutput(ProcessBuilder.Redirect.to(outputFile.toFile()))
                    .start();
            if (!process.waitFor(PROGRAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return macVoiceNameForLanguage(Files.readString(outputFile), language);
        } catch (Exception e) {
            return null; // best-effort — the caller falls back to the system voice
        } finally {
            if (outputFile != null) {
                try {
                    Files.deleteIfExists(outputFile);
                } catch (IOException ignored) {
                    // not worth a log line
                }
            }
        }
    }

    /**
     * Resolves a voice name from {@code say -v '?'} output: each line is
     * {@code <voice name…> <locale> [# description]}; the first voice whose locale token
     * equals the language or extends it with a region ({@code de}, {@code de_DE},
     * {@code de-DE} all match {@code de}; {@code da_DK} does not match {@code de}) wins.
     * Multi-word voice names are kept (everything before the locale token). {@code null}
     * when no voice matches. Package-private for tests.
     */
    static @Nullable String macVoiceNameForLanguage(String sayVoicesOutput, String language) {
        String wanted = language.toLowerCase();
        for (String line : sayVoicesOutput.split("\n")) {
            int comment = line.indexOf('#'); // descriptions may contain anything
            String head = comment < 0 ? line : line.substring(0, comment);
            String[] tokens = head.strip().split("\\s+");
            for (int i = 0; i < tokens.length; i++) {
                String locale = tokens[i].toLowerCase();
                if (locale.equals(wanted)
                        || (locale.length() > wanted.length() + 1
                                && locale.startsWith(wanted)
                                && (locale.charAt(wanted.length()) == '_'
                                        || locale.charAt(wanted.length()) == '-'))) {
                    return String.join(" ", Arrays.copyOfRange(tokens, 0, i));
                }
            }
        }
        return null;
    }

    private void focusWindow() {
        Shell shell = shellSupplier.get();
        if (shell == null || shell.isDisposed()) return;
        shell.getDisplay().asyncExec(() -> {
            if (!shell.isDisposed()) shell.forceActive();
        });
    }

    // ---------------------------------------------------------------- process helpers

    /** A started command plus the temp file its (capped) output lands in. */
    private record StartedCommand(Process process, Path outputFile) {}

    /**
     * Runs the command to completion (bounded), logs a non-zero exit with an output excerpt.
     * Output is redirected to a temp file — reading the pipe inline could deadlock a program
     * that outlives the pipe buffer, and the file makes the 30 s timeout honest.
     */
    private void runCommand(String... command) {
        try {
            finishAndLog(startCommand(command), command[0]);
        } catch (IOException e) {
            LOG.warn("Notification command failed to start: " + command[0], e);
        }
    }

    /**
     * Starts a command and waits for it. {@code false} ONLY when the executable does not
     * exist — the Linux fallback chains treat "not installed" as "try the next candidate".
     * A command that started but failed is logged by {@link #finishAndLog}.
     */
    private boolean tryStart(String... command) {
        try {
            finishAndLog(startCommand(command), command[0]);
            return true;
        } catch (IOException e) {
            return false; // not installed — next candidate
        }
    }

    /**
     * Runs a command to completion and reports its outcome: {@code null} on exit 0,
     * otherwise a short error description (non-zero exit + capped output excerpt, or
     * "not installed" when the executable does not exist). stderr is merged so a
     * rejected D-Bus call lands in the excerpt. The caller decides whether the error
     * is final or handed to the next candidate of a fallback chain.
     */
    private String runForError(String... command) {
        Path outputFile = null;
        try {
            outputFile = Files.createTempFile("peon-notification-", ".out");
            var builder = new ProcessBuilder(command);
            builder.redirectOutput(ProcessBuilder.Redirect.to(outputFile.toFile()));
            builder.redirectErrorStream(true);
            var process = builder.start();
            if (!process.waitFor(PROGRAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "timed out after " + PROGRAM_TIMEOUT_SECONDS + "s";
            }
            int exit = process.exitValue();
            return exit == 0 ? null : "exit " + exit + outputExcerpt(outputFile);
        } catch (IOException e) {
            return "not installed";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        } finally {
            if (outputFile != null) {
                try {
                    Files.deleteIfExists(outputFile);
                } catch (IOException ignored) {
                    // a temp file we could not delete is not worth a log line
                }
            }
        }
    }

    private StartedCommand startCommand(String... command) throws IOException {
        var output = Files.createTempFile("peon-notification-", ".out");
        var builder = new ProcessBuilder(command);
        builder.redirectOutput(ProcessBuilder.Redirect.to(output.toFile()));
        return new StartedCommand(builder.start(), output);
    }

    private void finishAndLog(StartedCommand started, String label) {
        try {
            boolean finished;
            try {
                finished = started.process().waitFor(PROGRAM_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                started.process().destroyForcibly();
                LOG.warn("Interrupted while waiting for notification command: " + label, e);
                return;
            }
            if (!finished) {
                started.process().destroyForcibly();
                LOG.warn("Notification command timed out after " + PROGRAM_TIMEOUT_SECONDS
                        + "s: " + label);
                return;
            }
            int exit = started.process().exitValue();
            if (exit != 0) {
                LOG.warn("Notification command exited with " + exit + ": " + label
                        + outputExcerpt(started.outputFile()));
            }
        } finally {
            try {
                Files.deleteIfExists(started.outputFile());
            } catch (IOException ignored) {
                // a temp file we could not delete is not worth a log line
            }
        }
    }

    private static String outputExcerpt(Path file) {
        try (var in = Files.newInputStream(file)) {
            var bytes = in.readNBytes(OUTPUT_CAP_BYTES);
            var excerpt = new String(bytes, StandardCharsets.UTF_8).strip();
            return excerpt.isEmpty() ? "" : " — output: " + excerpt;
        } catch (IOException e) {
            return "";
        }
    }

    // ---------------------------------------------------------------- small helpers

    private static String blankTo(@Nullable String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean isWindows() {
        return Platform.OS_WIN32.equals(Platform.getOS());
    }

    private static boolean isMac() {
        return Platform.OS_MACOSX.equals(Platform.getOS());
    }

    /** Wraps {@code value} as an AppleScript string literal. */
    private static String appleScript(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** Wraps {@code value} as a PowerShell single-quoted string literal. */
    private static String powershellQuote(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    /**
     * The freedesktop {@code Notify} call via {@code dbus-send} — the same D-Bus API
     * notify-send uses, for desktops without libnotify-bin. {@code --print-reply} is what
     * makes a rejected call visible: without it dbus-send exits 0 even when the daemon
     * answers UnknownMethod — a silent failure.
     *
     * <p>Values pass through verbatim (dbus-send takes everything after {@code type:} as
     * the value — verified with dbus-monitor), so title/message need no escaping. The
     * hints dict MUST be typed {@code dict:string:variant:} — an empty
     * {@code dict:string:} is rejected as malformed.</p>
     *
     * @param appNameFirst {@code true} when the daemon exports {@code Notify} with
     *        {@code app_name} before {@code replaces_id} (KDE quirk — see
     *        {@link #notifyAppNameFirst}); {@code false} is the freedesktop spec order.
     */
    private static String[] dbusNotifyCommand(String title, String message, boolean appNameFirst) {
        String appName = "string:Peon AI";
        String replacesId = "uint32:0";
        String first = appNameFirst ? appName : replacesId;
        String second = appNameFirst ? replacesId : appName;
        return new String[] {
                "dbus-send", "--session", "--print-reply",
                "--dest=org.freedesktop.Notifications",
                "/org/freedesktop/Notifications",
                "org.freedesktop.Notifications.Notify",
                first,                  // replaces_id (spec) or app_name (KDE)
                second,                 // app_name (spec) or replaces_id (KDE)
                "string:",              // app_icon (empty)
                "string:" + title,      // summary
                "string:" + message,    // body
                "array:string:",        // actions
                "dict:string:variant:", // hints
                "int32:5000",           // expire_timeout — like the Windows balloon
        };
    }

    /**
     * True when the notification daemon exports {@code Notify} with {@code app_name}
     * before {@code replaces_id}. The freedesktop spec has {@code replaces_id} first,
     * but KDE Plasma's plasmashell swaps the two. Hardcoding either order would break
     * the other family of daemons, so the exported signature is detected per call.
     * Any introspection problem yields {@code false} — spec order, the safe default.
     */
    private boolean notifyAppNameFirst() {
        Path outputFile = null;
        try {
            outputFile = Files.createTempFile("peon-dbus-introspect-", ".out");
            var process = new ProcessBuilder("dbus-send", "--session", "--print-reply",
                    "--dest=org.freedesktop.Notifications",
                    "/org/freedesktop/Notifications",
                    "org.freedesktop.DBus.Introspectable.Introspect")
                    .redirectOutput(ProcessBuilder.Redirect.to(outputFile.toFile()))
                    .start();
            if (!process.waitFor(PROGRAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            return "s".equals(firstInArgType(Files.readString(outputFile), "Notify"));
        } catch (Exception e) {
            return false; // best-effort detection — spec order is the safe default
        } finally {
            if (outputFile != null) {
                try {
                    Files.deleteIfExists(outputFile);
                } catch (IOException ignored) {
                    // not worth a log line
                }
            }
        }
    }

    /**
     * The type of the first {@code direction="in"} argument of the named method in
     * introspection XML, or {@code ""} when the method (or any input argument) is
     * absent. Attribute order within a tag is irrelevant — QtDBus writes
     * {@code direction} first, GDBus writes {@code name}/{@code type} first.
     * Package-private for tests (the test bundle is a fragment of this plugin).
     */
    static String firstInArgType(String introspectionXml, String method) {
        int m = introspectionXml.indexOf("<method name=\"" + method + "\">");
        if (m < 0) return "";
        int end = introspectionXml.indexOf("</method>", m);
        String block = end < 0 ? introspectionXml.substring(m) : introspectionXml.substring(m, end);
        int pos = 0;
        while (true) {
            int arg = block.indexOf("<arg ", pos);
            if (arg < 0) return "";
            int argEnd = block.indexOf('>', arg);
            if (argEnd < 0) return "";
            String tag = block.substring(arg, argEnd);
            if (tag.contains("direction=\"in\"")) {
                int type = tag.indexOf("type=\"");
                if (type < 0) return "";
                int valStart = type + "type=\"".length();
                int valEnd = tag.indexOf('"', valStart);
                return valEnd < 0 ? "" : tag.substring(valStart, valEnd);
            }
            pos = argEnd;
        }
    }

    /** PowerShell balloon tip — the no-module Windows notification (Windows PowerShell 5.1+). */
    private static String balloonScript(String title, String message) {
        return """
                Add-Type -AssemblyName System.Windows.Forms
                Add-Type -AssemblyName System.Drawing
                $icon = New-Object System.Windows.Forms.NotifyIcon
                $icon.Icon = [System.Drawing.SystemIcons]::Information
                $icon.BalloonTipTitle = %s
                $icon.BalloonTipText = %s
                $icon.Visible = $true
                $icon.ShowBalloonTip(5000)
                Start-Sleep -Seconds 7
                $icon.Dispose()
                """.formatted(powershellQuote(title), powershellQuote(message));
    }
}
