// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.viskly.audio.Recorder;
import com.viskly.health.HealthSnapshot;
import com.viskly.health.HealthSnapshot.Fix;
import com.viskly.health.HealthSnapshot.Kind;
import com.viskly.health.HealthSnapshot.Level;
import com.viskly.health.HealthSnapshot.Problem;
import com.viskly.session.SessionEvents.TextNotPasted.Cause;

/** The wording of the notices. The menu bar item itself needs a menu bar. */
class TrayUiTest {

    static {
        // Before anything touches AWT: on macOS a test JVM that initialises it otherwise
        // puts an icon in the Dock for as long as the tests run.
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void theLimitIsGivenInMinutesWhenItIsWholeMinutes() {
        assertThat(TrayUi.duration(300)).isEqualTo("5 minutes");
        assertThat(TrayUi.duration(60)).isEqualTo("1 minute");
        assertThat(TrayUi.duration(90)).isEqualTo("90 seconds");
        assertThat(TrayUi.duration(45)).isEqualTo("45 seconds");
        assertThat(TrayUi.duration(1)).isEqualTo("1 second");
    }

    @Test
    void reachingTheLimitNamesItAndSaysWhatHappensNext() {
        assertThat(TrayUi.cutShortNotice(Recorder.CutShort.LIMIT, true, 300)).containsExactly(
                "Recording stopped at 5 minutes",
                "That is the longest a single dictation can be. "
                        + "Release the key to transcribe what was recorded.");
        assertThat(TrayUi.cutShortNotice(Recorder.CutShort.LIMIT, false, 300)[1])
                .endsWith("What was recorded is being transcribed.");
    }

    @Test
    void aLostMicrophoneIsNotBlamedOnTheLimit() {
        String[] notice = TrayUi.cutShortNotice(Recorder.CutShort.DEVICE_LOST, false, 300);

        assertThat(notice[0]).isEqualTo("The microphone stopped");
        assertThat(notice[1]).doesNotContain("minutes")
                .endsWith("What was recorded is being transcribed.");
    }

    @Test
    void aPasteWithoutAccessibilitySaysWhyAndWhatToDo() {
        assertThat(TrayUi.notPastedNotice(Cause.NO_ACCESSIBILITY)).containsExactly(
                "Viskly could not paste",
                "Viskly cannot paste without Accessibility. The text is on the clipboard: "
                        + "press Cmd+V. Open Settings > Permissions to allow it.");
    }

    @Test
    void aPasteThatFailedWithTheConsentDoesNotSendTheUserToPermissions() {
        assertThat(TrayUi.notPastedNotice(Cause.NOT_DELIVERED)[1])
                .isEqualTo("The text is on the clipboard: press Cmd+V.")
                .doesNotContain("Accessibility");
    }

    @Test
    void aClipboardThatCouldNotBeWrittenIsNotAnnouncedAsTextInTheClipboard() {
        String[] notice = TrayUi.notPastedNotice(Cause.CLIPBOARD_FAILED);
        assertThat(notice[0]).isEqualTo("Viskly could not deliver the text");
        assertThat(notice[1]).doesNotContain("Cmd+V").contains("Paste last dictation");
    }

    @Test
    void aModelThatDidNotLoadIsReportedWithTheEnginesReason() {
        assertThat(TrayUi.modelFailedNotice("The file is not a whisper.cpp model")).containsExactly(
                "Viskly could not load its model",
                "The file is not a whisper.cpp model. Opening settings to choose another.");
        assertThat(TrayUi.modelFailedNotice("Already a sentence.")[1])
                .isEqualTo("Already a sentence. Opening settings to choose another.");
        assertThat(TrayUi.modelFailedNotice(" ")[1]).isEqualTo("Opening settings to choose another.");
        assertThat(TrayUi.modelFailedNotice(null)[1]).isEqualTo("Opening settings to choose another.");
    }

    // ---------- health ----------

    private static final Problem NO_MODEL = new Problem(Kind.MODEL_MISSING, Level.BROKEN,
            "No speech model. Download one in Models", Fix.MODELS);
    private static final Problem NO_PASTE = new Problem(Kind.NO_ACCESSIBILITY, Level.DEGRADED,
            "Cannot paste without Accessibility", Fix.PERMISSIONS);
    private static final Problem OTHER_MICROPHONE = new Problem(Kind.MICROPHONE_FALLBACK,
            Level.DEGRADED, "Chosen microphone not found, using the default", Fix.GENERAL);
    private static final Problem LOADING = new Problem(Kind.MODEL_LOADING, Level.DEGRADED,
            "Loading the speech model", Fix.NONE);

    @Test
    void theIconIsGreyOnlyWhenNothingIsMissing() {
        HealthSnapshot fine = new HealthSnapshot(Level.OK, List.of(), "Parakeet TDT v3 \u00b7 auto");
        HealthSnapshot degraded = new HealthSnapshot(Level.DEGRADED, List.of(NO_PASTE), "");
        HealthSnapshot broken = new HealthSnapshot(Level.BROKEN, List.of(NO_MODEL, NO_PASTE), "");

        assertThat(TrayUi.idleColor(HealthSnapshot.UNKNOWN)).isEqualTo(TrayUi.IDLE);
        assertThat(TrayUi.idleColor(fine)).isEqualTo(TrayUi.IDLE);
        assertThat(TrayUi.idleColor(degraded)).isEqualTo(TrayUi.AMBER);
        assertThat(TrayUi.idleColor(broken)).isEqualTo(TrayUi.AMBER);
        assertThat(TrayUi.AMBER).as("recording keeps a colour of its own").isNotEqualTo(TrayUi.ACTIVE);
    }

    @Test
    void theTooltipNamesTheFirstProblem() {
        assertThat(TrayUi.idleTooltip(HealthSnapshot.UNKNOWN)).isEqualTo("Viskly");
        assertThat(TrayUi.idleTooltip(new HealthSnapshot(Level.OK, List.of(), "Parakeet TDT v3 \u00b7 auto")))
                .isEqualTo("Viskly");
        assertThat(TrayUi.idleTooltip(new HealthSnapshot(Level.BROKEN, List.of(NO_MODEL, NO_PASTE), "")))
                .isEqualTo("Viskly: No speech model. Download one in Models");
    }

    @Test
    void theMenuListsEveryProblemAndEachOpensTheSectionThatFixesIt() {
        List<TrayUi.Line> lines = TrayUi.lines(new HealthSnapshot(Level.BROKEN,
                List.of(NO_MODEL, NO_PASTE, OTHER_MICROPHONE, LOADING), "ignored while something is wrong"));

        assertThat(lines).containsExactly(
                new TrayUi.Line("No speech model. Download one in Models", SettingsWindow.MODEL),
                new TrayUi.Line("Cannot paste without Accessibility", SettingsWindow.PERMISSIONS),
                new TrayUi.Line("Chosen microphone not found, using the default", SettingsWindow.GENERAL),
                new TrayUi.Line("Loading the speech model", -1));
    }

    @Test
    void aHealthyMenuSaysOnlyWhatIsInUseAndThatLineOpensNothing() {
        assertThat(TrayUi.lines(new HealthSnapshot(Level.OK, List.of(), "Parakeet TDT v3 \u00b7 auto")))
                .containsExactly(new TrayUi.Line("Parakeet TDT v3 \u00b7 auto", -1));
        assertThat(TrayUi.lines(HealthSnapshot.UNKNOWN)).as("before the first check, nothing").isEmpty();
    }

    @Test
    void noNoticeCarriesAnEmDash() {
        for (Cause cause : Cause.values()) {
            assertThat(String.join(" ", TrayUi.notPastedNotice(cause))).doesNotContain("\u2014");
        }
        for (Recorder.CutShort reason : Recorder.CutShort.values()) {
            for (boolean held : new boolean[] {true, false}) {
                assertThat(String.join(" ", TrayUi.cutShortNotice(reason, held, 300)))
                        .doesNotContain("\u2014");
            }
        }
    }
}
