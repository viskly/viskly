// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

/**
 * Pre-allocated sample buffer. Recording must not allocate or grow while it runs —
 * a GC pause in the middle of a sentence is audible in the transcript.
 *
 * <p>The price is memory held for the life of the process, whether anyone dictates or
 * not: 16 kHz is 64 kB per second, so the default 300 s is 4 800 000 floats, 19.2 MB.
 * (At the 60 s this started with it was 3.8 MB.) Handing a full recording to the model
 * copies it once more for as long as the transcription runs.
 */
public final class PcmBuffer {

    private final float[] samples;
    private int size;
    private boolean signal;

    public PcmBuffer(int sampleRate, int maxSeconds) {
        this.samples = new float[sampleRate * maxSeconds];
    }

    public void reset() {
        size = 0;
        signal = false;
    }

    /**
     * Appends a 16-bit little-endian PCM frame, normalising to the [-1, 1] range
     * whisper.cpp expects. Anything past the end of the buffer is dropped.
     *
     * @return false when the buffer is full (the dictation length limit)
     */
    public boolean append(byte[] pcm16le, int length) {
        int frames = Math.min(length / 2, samples.length - size);
        for (int i = 0; i < frames; i++) {
            int lo = pcm16le[i * 2] & 0xFF;
            int hi = pcm16le[i * 2 + 1];
            short value = (short) ((hi << 8) | lo);
            signal |= value != 0;
            samples[size++] = value / 32768f;
        }
        return size < samples.length;
    }

    /** A copy of the collected samples — the model gets its own array, the buffer is reused. */
    public float[] toArray() {
        float[] copy = new float[size];
        System.arraycopy(samples, 0, copy, 0, size);
        return copy;
    }

    /**
     * True when samples arrived and every one of them was exactly zero. A microphone in a
     * silent room still delivers noise in the lowest bits; a run of pure zeros is a line
     * that is open but muted, which is what macOS hands an application without the
     * Microphone consent.
     */
    public boolean isDigitalSilence() {
        return size > 0 && !signal;
    }

    public int size() {
        return size;
    }

    public int millis(int sampleRate) {
        return (int) (size * 1000L / sampleRate);
    }
}
