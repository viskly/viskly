// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import java.util.Arrays;

/**
 * Trailing silence for recordings the model would otherwise refuse.
 *
 * <p>whisper.cpp 1.7.1 decodes nothing below 101 mel frames, which at 16 kHz is 16 200
 * samples or 1012.5 ms. It does not report that: it returns success and no segments, so
 * a spoken "yes" of 600 ms came back as "the model returned no text". Padding with zeros
 * moves the length over that line without adding anything to recognise.
 */
public final class SpeechPadding {

    private SpeechPadding() {
    }

    /** 1.1 s: the 1012.5 ms whisper.cpp checks for, with a margin for its own rounding. */
    public static int minimumSamples(int sampleRate) {
        return sampleRate * 11 / 10;
    }

    /**
     * @return the same array when it is long enough already, otherwise a copy followed by
     *         zeros up to {@link #minimumSamples}
     */
    public static float[] pad(float[] samples, int sampleRate) {
        int minimum = minimumSamples(sampleRate);
        return samples.length >= minimum ? samples : Arrays.copyOf(samples, minimum);
    }
}
