// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import java.util.ArrayList;
import java.util.List;

/**
 * Cuts a long recording into pieces a model can take one at a time, at the quietest point
 * it can find near where each piece has to end.
 *
 * <p>For the models that were trained on short utterances and have no windowing of their
 * own. Parakeet decoded in one piece gets worse and uses more memory the longer the clip
 * is; its publishers measured 66% word errors on three minutes whole against 15% in
 * pieces. A cut at a fixed position would land inside a word about as often as not, hence
 * the search for a pause.
 */
final class AudioChunker {

    /** A half-open range of samples, {@code from} inclusive to {@code to} exclusive. */
    record Chunk(int from, int to) {
        int length() {
            return to - from;
        }
    }

    /** Long enough to tell a pause from the gap inside a consonant, short enough to find one. */
    private static final int WINDOW_MILLIS = 100;
    private static final int STEP_MILLIS = 20;
    /**
     * No last piece shorter than this. A recording a few hundredths of a second over the
     * limit used to leave exactly that as a piece of its own, and a model handed forty
     * milliseconds of audio either fails or invents a word for it.
     */
    static final int MIN_TAIL_MILLIS = 1_000;

    private AudioChunker() {
    }

    /**
     * @param maxSeconds    no piece is longer than this, except the last, which may be
     *                      longer by up to {@link #MIN_TAIL_MILLIS}
     * @param searchSeconds how far back from that limit a pause is looked for, so pieces
     *                      are between {@code maxSeconds - searchSeconds} and
     *                      {@code maxSeconds} long, except the last
     * @return the pieces in order, covering every sample exactly once; one piece when the
     *         recording is short enough as it is. The last piece is longer than
     *         {@link #MIN_TAIL_MILLIS} whenever there is more than one.
     */
    static List<Chunk> split(float[] samples, int sampleRate, int maxSeconds, int searchSeconds) {
        int max = maxSeconds * sampleRate;
        int search = Math.min(searchSeconds, maxSeconds - 1) * sampleRate;
        int minTail = (int) ((long) sampleRate * MIN_TAIL_MILLIS / 1000);
        List<Chunk> chunks = new ArrayList<>();
        int from = 0;
        // A cut is made only while more than the limit plus a tail is left. Every cut
        // takes at most the limit, so what remains after it is always longer than the
        // tail; a remainder that is over the limit by less than that stays in one piece.
        while (samples.length - from > max + minTail) {
            int cut = quietestPoint(samples, from + max - search, from + max, sampleRate);
            chunks.add(new Chunk(from, cut));
            from = cut;
        }
        chunks.add(new Chunk(from, samples.length));
        return chunks;
    }

    /**
     * The middle of the window with the least energy between {@code from} and {@code to}.
     * The earliest one wins a tie, which in digital silence is the start of the pause.
     */
    private static int quietestPoint(float[] samples, int from, int to, int sampleRate) {
        int window = sampleRate * WINDOW_MILLIS / 1000;
        int step = sampleRate * STEP_MILLIS / 1000;
        int best = to;
        double least = Double.MAX_VALUE;
        for (int start = from; start + window <= to; start += step) {
            double energy = 0;
            for (int i = start; i < start + window; i++) {
                energy += samples[i] * samples[i];
            }
            if (energy < least) {
                least = energy;
                best = start + window / 2;
            }
        }
        return best;
    }
}
