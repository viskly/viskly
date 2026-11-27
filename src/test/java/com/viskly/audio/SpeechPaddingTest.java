// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class SpeechPaddingTest {

    /** Below this whisper.cpp 1.7.1 returns no segments: 101 mel frames of 160 samples. */
    private static final int WHISPER_MINIMUM = 16_200;

    @Test
    void everyLengthThatPassesTheSpeechGateReachesTheModelLongEnough() {
        // 300 ms is the gate in the session; anything from there up has to come out usable.
        for (int millis = 300; millis <= 1_200; millis += 7) {
            float[] padded = SpeechPadding.pad(new float[millis * 16], 16_000);
            assertThat(padded.length).as("%d ms", millis).isGreaterThan(WHISPER_MINIMUM);
        }
    }

    @Test
    void theSpeechIsKeptAndOnlySilenceIsAdded() {
        float[] spoken = new float[9_600]; // 600 ms
        Arrays.fill(spoken, 0.5f);

        float[] padded = SpeechPadding.pad(spoken, 16_000);

        assertThat(padded).hasSize(17_600);
        assertThat(Arrays.copyOf(padded, 9_600)).containsOnly(0.5f);
        assertThat(Arrays.copyOfRange(padded, 9_600, padded.length)).containsOnly(0f);
        assertThat(spoken).as("the recording itself is not touched").hasSize(9_600);
    }

    @Test
    void aRecordingThatIsLongEnoughIsHandedOnAsItIs() {
        float[] exact = new float[SpeechPadding.minimumSamples(16_000)];
        float[] longer = new float[48_000];

        assertThat(SpeechPadding.pad(exact, 16_000)).isSameAs(exact);
        assertThat(SpeechPadding.pad(longer, 16_000)).isSameAs(longer);
    }

    @Test
    void theMinimumFollowsTheSampleRate() {
        assertThat(SpeechPadding.minimumSamples(16_000)).isEqualTo(17_600);
        assertThat(SpeechPadding.minimumSamples(8_000)).isEqualTo(8_800);
    }
}
