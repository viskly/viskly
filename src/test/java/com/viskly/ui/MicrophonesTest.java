// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.viskly.audio.MicrophoneConsent;
import com.viskly.audio.MicrophoneStatus;
import com.viskly.ui.Microphones.Advice;
import com.viskly.ui.Microphones.Level;

/** The device picker's entries and what the window says for each state of the microphone. */
class MicrophonesTest {

    private static MicrophoneStatus status(boolean open, boolean fallback,
                                           MicrophoneConsent consent, boolean silent) {
        return new MicrophoneStatus(open, "", fallback, consent, silent);
    }

    // ---------- picker ----------

    @Test
    void theSystemDefaultIsAlwaysFirst() {
        assertThat(Microphones.options(List.of("USB", "Webcam"), ""))
                .containsExactly("", "USB", "Webcam");
        assertThat(Microphones.options(List.of())).containsExactly("");
    }

    @Test
    void aChosenDeviceThatIsNotPluggedInStaysInTheList() {
        assertThat(Microphones.options(List.of("USB"), "Studio"))
                .containsExactly("", "USB", "Studio");
    }

    @Test
    void theStoredAndThePickedDeviceAreBothKeptAndNeverTwice() {
        assertThat(Microphones.options(List.of("USB"), "Studio", "USB"))
                .containsExactly("", "USB", "Studio");
        assertThat(Microphones.options(List.of("USB"), "Studio", "Studio", null, " "))
                .containsExactly("", "USB", "Studio");
    }

    @Test
    void labels() {
        assertThat(Microphones.label("", List.of("USB"))).isEqualTo("System default");
        assertThat(Microphones.label("USB", List.of("USB"))).isEqualTo("USB");
        assertThat(Microphones.label("Studio", List.of("USB"))).isEqualTo("Studio (not connected)");
        // Before the devices have been listed nothing is known to be missing.
        assertThat(Microphones.label("Studio", null)).isEqualTo("Studio");
    }

    @Test
    void whatIsInUse() {
        assertThat(Microphones.inUse(new MicrophoneStatus(true, "USB", false,
                MicrophoneConsent.AUTHORIZED, false))).isEqualTo("In use: USB.");
        assertThat(Microphones.inUse(status(true, false, MicrophoneConsent.AUTHORIZED, false)))
                .isEqualTo("In use: the system default.");
        assertThat(Microphones.inUse(status(true, true, MicrophoneConsent.AUTHORIZED, false)))
                .contains("not connected").contains("system default");
        assertThat(Microphones.inUse(status(false, false, MicrophoneConsent.AUTHORIZED, false)))
                .contains("No input");
    }

    // ---------- consent ----------

    @Test
    void authorizedWithAnOpenLineIsGranted() {
        Advice advice = Microphones.advice(status(true, false, MicrophoneConsent.AUTHORIZED, false));

        assertThat(advice.level()).isEqualTo(Level.OK);
        assertThat(advice.badge()).isEqualTo("GRANTED");
        assertThat(advice.settings()).isFalse();
    }

    @Test
    void deniedSendsTheUserToSystemSettings() {
        // The line is open all the same: macOS hands over one that delivers zeros.
        Advice advice = Microphones.advice(status(true, false, MicrophoneConsent.DENIED, false));

        assertThat(advice.level()).isEqualTo(Level.MISSING);
        assertThat(advice.badge()).isEqualTo("DENIED");
        assertThat(advice.settings()).isTrue();
    }

    @Test
    void notDeterminedAsksForOneDictationAndOffersNoButton() {
        Advice advice = Microphones.advice(status(true, false, MicrophoneConsent.NOT_DETERMINED, false));

        assertThat(advice.level()).isEqualTo(Level.WAITING);
        assertThat(advice.text()).contains("shortcut");
        // Viskly is not on the list in System Settings until macOS has asked.
        assertThat(advice.settings()).isFalse();
    }

    @Test
    void restrictedCannotBeFixedHere() {
        Advice advice = Microphones.advice(status(true, false, MicrophoneConsent.RESTRICTED, false));

        assertThat(advice.level()).isEqualTo(Level.MISSING);
        assertThat(advice.settings()).isFalse();
    }

    @Test
    void authorizedWithoutALineIsAboutTheDeviceNotTheConsent() {
        Advice advice = Microphones.advice(status(false, false, MicrophoneConsent.AUTHORIZED, false));

        assertThat(advice.level()).isEqualTo(Level.MISSING);
        assertThat(advice.badge()).isEqualTo("NO INPUT");
        assertThat(advice.settings()).isFalse();
    }

    @Test
    void authorizedButSilentPointsAtTheInputLevel() {
        Advice advice = Microphones.advice(status(true, false, MicrophoneConsent.AUTHORIZED, true));

        assertThat(advice.level()).isEqualTo(Level.WAITING);
        assertThat(advice.badge()).isEqualTo("SILENT");
    }

    @Test
    void authorizedOnTheFallbackSaysSo() {
        Advice advice = Microphones.advice(status(true, true, MicrophoneConsent.AUTHORIZED, false));

        assertThat(advice.level()).isEqualTo(Level.OK);
        assertThat(advice.text()).contains("system default");
    }

    @Test
    void unknownFallsBackOnTheLineAndTheLastRecording() {
        Advice closed = Microphones.advice(status(false, false, MicrophoneConsent.UNKNOWN, false));
        Advice silent = Microphones.advice(status(true, false, MicrophoneConsent.UNKNOWN, true));
        Advice open = Microphones.advice(status(true, false, MicrophoneConsent.UNKNOWN, false));

        assertThat(closed.level()).isEqualTo(Level.MISSING);
        assertThat(closed.badge()).isEqualTo("NO INPUT");
        assertThat(silent.level()).isEqualTo(Level.MISSING);
        assertThat(silent.settings()).isTrue();
        assertThat(open.level()).isEqualTo(Level.OK);
        assertThat(open.badge()).isNotEqualTo("GRANTED");
    }

    @Test
    void theVerdictAgreesWithWhatTheStatusItselfCallsUsable() {
        for (MicrophoneConsent consent : MicrophoneConsent.values()) {
            for (boolean open : new boolean[] {true, false}) {
                for (boolean silent : new boolean[] {true, false}) {
                    MicrophoneStatus status = status(open, false, consent, silent);
                    // "Allowed but silent" is the one case shown as a warning although the
                    // consent is fine: the status cannot know the input level is at zero.
                    boolean warned = consent == MicrophoneConsent.AUTHORIZED && open && silent;
                    if (!warned) {
                        assertThat(Microphones.advice(status).level() == Level.OK)
                                .as("%s", status).isEqualTo(status.usable());
                    }
                }
            }
        }
    }

    @Test
    void noWordingUsesAnEmDash() {
        for (MicrophoneConsent consent : MicrophoneConsent.values()) {
            for (boolean open : new boolean[] {true, false}) {
                for (boolean silent : new boolean[] {true, false}) {
                    assertThat(Microphones.advice(status(open, true, consent, silent)).text())
                            .doesNotContain(String.valueOf((char) 0x2014));
                }
            }
        }
    }
}
