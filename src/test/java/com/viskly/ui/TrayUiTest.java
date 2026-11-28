// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.viskly.audio.Recorder;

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
    void noNoticeCarriesAnEmDash() {
        for (Recorder.CutShort reason : Recorder.CutShort.values()) {
            for (boolean held : new boolean[] {true, false}) {
                assertThat(String.join(" ", TrayUi.cutShortNotice(reason, held, 300)))
                        .doesNotContain("\u2014");
            }
        }
    }
}
