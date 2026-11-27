// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MicrophoneStatusTest {

    @ParameterizedTest
    @EnumSource(MicrophoneConsent.class)
    void withoutAnOpenLineNothingIsUsableWhateverMacOsSays(MicrophoneConsent consent) {
        assertThat(new MicrophoneStatus(false, "", false, consent, false).usable()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = MicrophoneConsent.class, names = {"NOT_DETERMINED", "RESTRICTED", "DENIED"})
    void anOpenLineWithoutTheConsentIsNotUsable(MicrophoneConsent consent) {
        // This is the case the Permissions pane used to get wrong: the line opens anyway.
        assertThat(new MicrophoneStatus(true, "", false, consent, false).usable()).isFalse();
    }

    @Test
    void anOpenLineWithTheConsentIsUsable() {
        assertThat(new MicrophoneStatus(true, "", false, MicrophoneConsent.AUTHORIZED, false).usable()).isTrue();
        // A muted or broken microphone is not a permission problem.
        assertThat(new MicrophoneStatus(true, "", false, MicrophoneConsent.AUTHORIZED, true).usable()).isTrue();
    }

    @Test
    void whenTheConsentCannotBeReadSilenceIsTheEvidence() {
        assertThat(new MicrophoneStatus(true, "", false, MicrophoneConsent.UNKNOWN, false).usable()).isTrue();
        assertThat(new MicrophoneStatus(true, "", false, MicrophoneConsent.UNKNOWN, true).usable()).isFalse();
    }

    /**
     * The binding itself: the class, the selector and the media type resolve, and macOS
     * answers with one of its four values. It reads and never asks, so it puts up nothing.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacOsTheConsentIsReadFromAvFoundation() {
        MacMicrophoneConsent consent = new MacMicrophoneConsent();

        MicrophoneConsent first = consent.get();

        assertThat(first).isNotEqualTo(MicrophoneConsent.UNKNOWN);
        assertThat(consent.get()).as("stable between two reads").isEqualTo(first);
    }
}
