// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.viskly.asr.AudioChunker.Chunk;

class AudioChunkerTest {

    private static final int RATE = 16_000;
    private static final int MAX = 20;
    private static final int SEARCH = 5;
    private static final int TAIL = RATE * AudioChunker.MIN_TAIL_MILLIS / 1000;

    /** Noise standing in for speech, with silence wherever {@code pauses} says, in seconds. */
    private static float[] speech(double seconds, double[]... pauses) {
        Random random = new Random(7);
        float[] samples = new float[(int) (seconds * RATE)];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = (random.nextFloat() - 0.5f) * 0.6f;
        }
        for (double[] pause : pauses) {
            for (int i = (int) (pause[0] * RATE); i < (int) (pause[1] * RATE); i++) {
                samples[i] = 0;
            }
        }
        return samples;
    }

    private static void assertCoversEverythingOnce(List<Chunk> chunks, int length) {
        int expected = 0;
        for (Chunk chunk : chunks) {
            assertThat(chunk.from()).isEqualTo(expected);
            assertThat(chunk.length()).isPositive();
            expected = chunk.to();
        }
        assertThat(expected).isEqualTo(length);
    }

    @Test
    void aRecordingThatFitsIsLeftInOnePiece() {
        assertThat(AudioChunker.split(speech(3), RATE, MAX, SEARCH)).containsExactly(new Chunk(0, 3 * RATE));
        assertThat(AudioChunker.split(speech(20), RATE, MAX, SEARCH)).containsExactly(new Chunk(0, 20 * RATE));
        assertThat(AudioChunker.split(new float[0], RATE, MAX, SEARCH)).containsExactly(new Chunk(0, 0));
    }

    @Test
    void aLongRecordingIsCutInsideThePauses() {
        // 50 s with a pause near 17 s and another near 35 s, each inside a search window.
        float[] samples = speech(50, new double[] {17.0, 17.4}, new double[] {35.2, 35.6});

        List<Chunk> chunks = AudioChunker.split(samples, RATE, MAX, SEARCH);

        assertThat(chunks).hasSize(3);
        assertCoversEverythingOnce(chunks, samples.length);
        assertThat(chunks.get(0).to()).isBetween((int) (17.0 * RATE), (int) (17.4 * RATE));
        assertThat(chunks.get(1).to()).isBetween((int) (35.2 * RATE), (int) (35.6 * RATE));
    }

    @Test
    void aPauseOutsideTheSearchWindowIsNotUsed() {
        // The only pause is at 5 s, far too early: cutting there would make pieces of 5 s.
        float[] samples = speech(30, new double[] {5.0, 5.5});

        List<Chunk> chunks = AudioChunker.split(samples, RATE, MAX, SEARCH);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).length()).isBetween((MAX - SEARCH) * RATE, MAX * RATE);
    }

    @Test
    void piecesStayWithinTheLimitsWhateverTheAudio() {
        Random random = new Random(11);
        for (double seconds : new double[] {20.01, 20.5, 39.9, 61, 300}) {
            float[] samples = speech(seconds);
            // A few pauses at random, as real speech has.
            for (int i = 0; i < seconds / 4; i++) {
                int at = random.nextInt(samples.length - RATE);
                java.util.Arrays.fill(samples, at, at + RATE / 4, 0f);
            }

            List<Chunk> chunks = AudioChunker.split(samples, RATE, MAX, SEARCH);

            assertCoversEverythingOnce(chunks, samples.length);
            for (Chunk chunk : chunks.subList(0, chunks.size() - 1)) {
                assertThat(chunk.length()).as("a piece of %s s", seconds)
                        .isBetween((MAX - SEARCH) * RATE, MAX * RATE);
            }
            // The last one may run over by what would otherwise be a tail too short to decode.
            assertThat(chunks.getLast().length()).as("the last piece of %s s", seconds)
                    .isLessThanOrEqualTo(MAX * RATE + TAIL);
            if (chunks.size() > 1) {
                assertThat(chunks.getLast().length()).as("the last piece of %s s", seconds).isGreaterThan(TAIL);
            }
        }
    }

    @Test
    void aRecordingJustOverTheLimitDoesNotLeaveATailTooShortToDecode() {
        // 20.04 s with its quietest point right at the limit used to come apart as 20 s
        // and 40 ms: a piece no model can do anything with but fail or invent a word.
        for (double seconds : new double[] {20.001, 20.04, 20.5, 21.0}) {
            float[] samples = speech(seconds, new double[] {19.9, 20.0});

            assertThat(AudioChunker.split(samples, RATE, MAX, SEARCH)).as("%s s", seconds)
                    .containsExactly(new Chunk(0, samples.length));
        }
    }

    @Test
    void theLastPieceOfALongRecordingIsNeverShorterThanTheTail() {
        // Pauses placed so that a cut at each of them leaves 40 ms at the very end.
        float[] samples = speech(40.04, new double[] {19.95, 20.0}, new double[] {39.95, 40.0});

        List<Chunk> chunks = AudioChunker.split(samples, RATE, MAX, SEARCH);

        assertCoversEverythingOnce(chunks, samples.length);
        assertThat(chunks).hasSize(2);
        assertThat(chunks.getLast().length()).isGreaterThan(TAIL).isLessThanOrEqualTo(MAX * RATE + TAIL);

        // And one just past that still comes apart, with a tail worth decoding.
        float[] longer = speech(41.5, new double[] {19.95, 20.0}, new double[] {39.95, 40.0});
        List<Chunk> more = AudioChunker.split(longer, RATE, MAX, SEARCH);
        assertCoversEverythingOnce(more, longer.length);
        assertThat(more).hasSize(3);
        assertThat(more.getLast().length()).isGreaterThan(TAIL);
    }

    @Test
    void silenceFromEndToEndStillComesApart() {
        float[] samples = new float[45 * RATE];

        List<Chunk> chunks = AudioChunker.split(samples, RATE, MAX, SEARCH);

        assertCoversEverythingOnce(chunks, samples.length);
        assertThat(chunks).hasSize(3);
    }
}
