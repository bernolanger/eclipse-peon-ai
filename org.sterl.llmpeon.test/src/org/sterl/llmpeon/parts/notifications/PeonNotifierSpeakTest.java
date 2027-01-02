package org.sterl.llmpeon.parts.notifications;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The TTS language plumbing of {@link PeonNotifier}: without an explicit language the
 * voice falls back to the system default — a German desktop reads English text with a
 * German voice. Each platform maps the optional ISO language code differently — spd-say
 * {@code -l}, espeak {@code -v}, macOS a voice name resolved from {@code say -v '?'},
 * Windows a {@code SelectVoice} culture match — and an unset language must keep the old
 * default-voice behaviour exactly.
 *
 * <p>This is a fragment-host test: it may live in the mirrored package and call the
 * package-private command builders.</p>
 */
public class PeonNotifierSpeakTest {

    // ---------------------------------------------------------------- linux

    // UC-EVENTHOOK-19
    @Test
    public void spdSayTakesTheLanguageAsIsoFlag() {
        assertArrayEquals(new String[] { "spd-say", "-l", "en", "Task finished" },
                PeonNotifier.linuxSpeakCommand("spd-say", "Task finished", "en"));
    }

    // UC-EVENTHOOK-19
    @Test
    public void espeakTakesTheLanguageAsVoice() {
        assertArrayEquals(new String[] { "espeak-ng", "-v", "de", "Hallo" },
                PeonNotifier.linuxSpeakCommand("espeak-ng", "Hallo", "de"));
        assertArrayEquals(new String[] { "espeak", "-v", "de", "Hallo" },
                PeonNotifier.linuxSpeakCommand("espeak", "Hallo", "de"));
    }

    // UC-EVENTHOOK-19
    @Test
    public void noLanguageMeansNoFlag() {
        // GIVEN no language (null) — the tool's own default voice must be used
        assertArrayEquals(new String[] { "spd-say", "Task finished" },
                PeonNotifier.linuxSpeakCommand("spd-say", "Task finished", null));
        assertArrayEquals(new String[] { "espeak-ng", "Hallo" },
                PeonNotifier.linuxSpeakCommand("espeak-ng", "Hallo", null));
    }

    // ---------------------------------------------------------------- windows

    // UC-EVENTHOOK-20
    @Test
    public void windowsScriptWithoutLanguageUsesTheDefaultVoice() {
        String script = PeonNotifier.windowsSpeakScript("Task finished", null);
        assertTrue(script.contains(".Speak('Task finished')"));
        assertFalse("no language must not add voice selection", script.contains("SelectVoice"));
    }

    // UC-EVENTHOOK-20
    @Test
    public void windowsScriptSelectsTheVoiceByCulture() {
        String script = PeonNotifier.windowsSpeakScript("Task finished", "en");
        assertTrue("the script must enumerate installed voices",
                script.contains("GetInstalledVoices()"));
        assertTrue("the culture match must be the two-letter ISO name, case-insensitive",
                script.contains("TwoLetterISOLanguageName -ieq 'en'"));
        assertTrue("a matching voice must be selected", script.contains("SelectVoice"));
        assertTrue("the message must still be spoken",
                script.contains("$s.Speak('Task finished')"));
    }

    // ---------------------------------------------------------------- macos

    /** Real {@code say -v '?'} line shape: name, locale token, #-description. */
    private static final String SAY_VOICES = """
            Albert             en_US        # A bit older functionality
            Anna               de_DE        # German (female)
            Samantha           en_US        # Calibrate
            Yu-shu             zh_TW        # Mandarin (female)
            """;

    // UC-EVENTHOOK-21
    @Test
    public void macResolvesTheFirstVoiceOfTheLanguage() {
        assertEquals("Anna", PeonNotifier.macVoiceNameForLanguage(SAY_VOICES, "de"));
        assertEquals("Alex", PeonNotifier.macVoiceNameForLanguage(
                "Alex               en_US        # male\nAnna               de_DE\n", "en"));
    }

    // UC-EVENTHOOK-21
    @Test
    public void macRegionVariantsMatchTheBaseLanguage() {
        String voices = "Samantha en-US # Calibrate\nThomas de-DE # male\n";
        assertEquals("Samantha", PeonNotifier.macVoiceNameForLanguage(voices, "en"));
        assertEquals("Thomas", PeonNotifier.macVoiceNameForLanguage(voices, "de"));
    }

    // UC-EVENTHOOK-21
    @Test
    public void macDoesNotMatchALongerLanguageThatMerelyStartsWithTheCode() {
        // GIVEN a Danish voice and a request for German
        String voices = "Else        da_DK     # Danish (female)\n";
        // THEN "de" must not match "da_DK" — the next char after the code is neither _ nor -
        assertNull(PeonNotifier.macVoiceNameForLanguage(voices, "de"));
        // AND an exact locale token still matches
        assertEquals("Else", PeonNotifier.macVoiceNameForLanguage(
                "Else        da        # Danish\n", "da"));
    }

    // UC-EVENTHOOK-21
    @Test
    public void macKeepsMultiWordVoiceNames() {
        String voices = "Some  Long  Voice    de_DE        # synthetic\n";
        // THEN the name is kept (whitespace-normalized to single spaces — voice names
        // never carry double spaces, and say -v takes one name string)
        assertEquals("Some Long Voice", PeonNotifier.macVoiceNameForLanguage(voices, "de"));
    }

    // UC-EVENTHOOK-21
    @Test
    public void macDescriptionsAreNeverMistakenForVoices() {
        // GIVEN a description that mentions another language
        String voices = "Anna               de_DE        # speaks English and French too\n";
        // THEN only the locale column is parsed — "en"/"fr" resolve to nothing on this line
        assertEquals("Anna", PeonNotifier.macVoiceNameForLanguage(voices, "de"));
        assertNull(PeonNotifier.macVoiceNameForLanguage(voices, "fr"));
    }

    // UC-EVENTHOOK-21
    @Test
    public void macUnknownLanguageYieldsNullSoTheCallerFallsBack() {
        assertNull(PeonNotifier.macVoiceNameForLanguage(SAY_VOICES, "xx"));
    }
}
