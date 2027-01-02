package org.sterl.llmpeon.parts.notifications;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Test;

/**
 * The sound-playback contract (Java Sound's direct ALSA access can fight PipeWire/PulseAudio
 * for the sound card): a SOUND action is resolved to a file — bundled sounds are extracted
 * from the plugin resources, .wav paths must exist — and handed to the platform's NATIVE
 * audio player, never to Java Sound. The player launch itself is a {@code protected} seam,
 * so these tests record the resolved file instead of launching a real player; no test
 * touches a sound device. A second request for the SAME sound while it is playing or queued
 * is DROPPED — one sound must not spam the system; a DIFFERENT sound queues and plays after.
 *
 * <p>Fragment-host test: it lives in the mirrored package next to the seam it overrides.</p>
 */
public class PeonNotifierSoundTest {

    /** Every file handed to the player, in play order (copy-on-write: the fire-dedupe test
     *  watches a Job thread record while the test thread polls). */
    private final List<Path> played = new CopyOnWriteArrayList<>();
    private Path soundDir;

    @After
    public void forgetFixtures() throws Exception {
        if (soundDir != null) deleteRecursively(soundDir);
    }

    // UC-EVENTHOOK-6
    @Test
    public void aBundledSoundIsExtractedAndHandedToThePlayer() throws Exception {
        var notifier = recordingNotifier();

        // WHEN a bundled sound plays
        notifier.execute(NotificationAction.sound("bundled:done"), PeonEvent.DONE);

        // THEN the player got an EXTRACTED, existing wav — named after the sound
        assertEquals(1, played.size());
        Path file = played.get(0);
        assertTrue("extracted file name: " + file,
                file.getFileName().toString().startsWith("peon-sound-done-"));
        assertTrue("the extracted file must exist and not be empty",
                Files.isRegularFile(file) && Files.size(file) > 0);
    }

    // UC-EVENTHOOK-6
    @Test
    public void replayingABundledSoundReusesTheExtractedFile() throws Exception {
        var notifier = recordingNotifier();
        var action = NotificationAction.sound("bundled:done");

        // WHEN the same bundled sound plays twice
        notifier.execute(action, PeonEvent.DONE);
        notifier.execute(action, PeonEvent.DONE);

        // THEN both plays used the SAME extracted file — no re-extraction per play
        assertEquals(2, played.size());
        assertEquals(played.get(0), played.get(1));
    }

    // UC-EVENTHOOK-12
    @Test
    public void theSameSoundWhileItPlaysIsDroppedAndADifferentSoundQueues() throws Exception {
        // GIVEN a player that BLOCKS on the first file — that sound is "playing"
        var playerEntered = new CountDownLatch(1);
        var releasePlayer = new CountDownLatch(1);
        var recorded = new CopyOnWriteArrayList<Path>();
        var notifier = new PeonNotifier(() -> null) {
            @Override
            protected void playWithSystemPlayer(Path file) {
                recorded.add(file);
                if (recorded.size() == 1) {
                    playerEntered.countDown();
                    try {
                        releasePlayer.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        };
        var done = NotificationAction.sound("bundled:done");
        var error = NotificationAction.sound("bundled:error");
        var playing = fireThread(notifier, done, "sound-playing");
        var dropped = fireThread(notifier, done, "sound-duplicate");
        var queued = fireThread(notifier, error, "sound-other");
        try {
            // WHEN "done" starts playing …
            playing.start();
            assertTrue("the player must start", playerEntered.await(10, TimeUnit.SECONDS));
            // … and the SAME sound is fired again …
            dropped.start();
            dropped.join(5000);
            // THEN the duplicate is DROPPED — it does not queue up behind the playing sound …
            assertFalse("a duplicate sound while it plays must be dropped", dropped.isAlive());
            assertEquals(1, recorded.size());
            // … while a DIFFERENT sound is not dropped: it QUEUES behind the current one
            queued.start();
            queued.join(300);
            assertTrue("a different sound must queue, not be dropped", queued.isAlive());
            assertEquals(1, recorded.size());
            // WHEN the playing sound finishes …
            releasePlayer.countDown();
            playing.join(10000);
            queued.join(10000);
            // THEN "done" played exactly ONCE and the different sound played after it
            assertFalse(playing.isAlive());
            assertFalse(queued.isAlive());
            assertEquals(2, recorded.size());
            assertTrue("the queued sound is the different one: " + recorded,
                    recorded.get(1).getFileName().toString().contains("peon-sound-error-"));
        } finally {
            releasePlayer.countDown(); // never leave the playing thread hanging on a failure
        }
    }

    // UC-EVENTHOOK-13
    @Test
    public void theSameSoundRepeatedWithinOneFirePlaysOnceAndDifferentSoundsAllPlay()
            throws Exception {
        var notifier = recordingNotifier();

        // WHEN one fire carries the SAME sound three times and a different sound once
        // (the list runs sequentially, so each identical play would otherwise start
        // after the previous one had finished — triple-play)
        notifier.fireActions(PeonEvent.DONE, List.of(
                NotificationAction.sound("bundled:done"),
                NotificationAction.sound("bundled:done"),
                NotificationAction.sound("bundled:error"),
                NotificationAction.sound("bundled:done")));

        // THEN exactly two sounds reach the player — done once, error once. The fire runs
        // in an async Job: wait for both plays, then a QUIET window proves nothing more
        // comes (with the bug all four play back-to-back within milliseconds).
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline && played.size() < 2) {
            Thread.sleep(10);
        }
        assertTrue("the two distinct sounds must play (had " + played.size() + ")",
                played.size() >= 2);
        Thread.sleep(300);
        assertEquals("the duplicate sounds within one fire must play ONCE", 2, played.size());
        assertTrue("the first play is done: " + played,
                played.get(0).getFileName().toString().contains("peon-sound-done-"));
        assertTrue("the second play is the different sound: " + played,
                played.get(1).getFileName().toString().contains("peon-sound-error-"));
    }

    // UC-EVENTHOOK-7
    @Test
    public void aCustomWavPathIsHandedToThePlayerAsIs() throws Exception {
        var notifier = recordingNotifier();
        soundDir = Files.createTempDirectory("peon-sounds");
        var wav = soundDir.resolve("chime.wav");
        Files.write(wav, new byte[] { 1, 2, 3 });
        var action = NotificationAction.sound(wav.toString());

        notifier.execute(action, PeonEvent.DONE);

        assertEquals(List.of(wav), played);
    }

    // UC-EVENTHOOK-8
    @Test
    public void aMissingSoundFileIsNeverPlayed() throws Exception {
        var notifier = recordingNotifier();

        // GIVEN a .wav path that does not exist …
        notifier.execute(NotificationAction.sound("/does/not/exist.wav"), PeonEvent.DONE);
        // … and a bundled sound that is not in the plugin
        notifier.execute(NotificationAction.sound("bundled:no-such-sound"), PeonEvent.DONE);
        // … and a blank sound reference
        notifier.execute(NotificationAction.sound("  "), PeonEvent.DONE);

        // THEN the player was never launched (each miss is logged instead)
        assertTrue("a missing/blank sound must not reach the player", played.isEmpty());
    }

    // UC-EVENTHOOK-9
    @Test
    public void theLinuxPlayerCommandTakesTheFilePath() {
        assertEquals(new String[] { "paplay", "/tmp/x.wav" },
                PeonNotifier.linuxSoundCommand("paplay", Path.of("/tmp/x.wav")));
        assertEquals(new String[] { "aplay", "/tmp/x.wav" },
                PeonNotifier.linuxSoundCommand("aplay", Path.of("/tmp/x.wav")));
    }

    // UC-EVENTHOOK-10
    @Test
    public void theWindowsScriptPlaysSyncAndQuotesThePath() {
        String script = PeonNotifier.windowsSoundScript(Path.of("C:\\sounds\\my chime.wav"));

        assertTrue("must play synchronously: " + script, script.contains("PlaySync()"));
        assertTrue("must load the assembly: " + script,
                script.contains("Add-Type -AssemblyName System.Windows.Forms"));
        assertTrue("must single-quote the path: " + script,
                script.contains("'C:\\sounds\\my chime.wav'"));
    }

    // ---------------------------------------------------------------- fakes

    /** A notifier that records the file instead of launching a real audio player. */
    private PeonNotifier recordingNotifier() {
        return new PeonNotifier(() -> null) {
            @Override
            protected void playWithSystemPlayer(Path file) {
                played.add(file);
            }
        };
    }

    /**
     * Creates (does NOT start) a thread that fires the action — the caller controls the start
     * order. {@code execute} throws checked exceptions, which a {@link Runnable} may not.
     */
    private static Thread fireThread(PeonNotifier notifier, NotificationAction action, String name) {
        return new Thread(name) {
            @Override
            public void run() {
                try {
                    notifier.execute(action, PeonEvent.DONE);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        };
    }

    private static void deleteRecursively(Path dir) throws Exception {
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.delete(p);
                } catch (Exception ignored) {
                    // best effort — a leftover temp dir must not fail the test
                }
            });
        }
    }
}
