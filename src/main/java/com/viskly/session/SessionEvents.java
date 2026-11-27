// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import com.viskly.audio.Recorder;

/**
 * Dictation session events. The session calls nothing directly — it publishes.
 * That way the audio thread never waits on the interface, and tests need neither
 * a microphone nor a screen.
 */
public final class SessionEvents {

    private SessionEvents() {
    }

    /** The microphone started collecting samples. The on-screen indicator must appear now. */
    public record RecordingStarted() {
    }

    /**
     * The recording became hands-free: the shortcut was tapped twice, no key is held any
     * more, and it runs until the shortcut is pressed again, Escape, or the length limit.
     * Always after a {@link RecordingStarted}; the microphone has been collecting since the
     * first tap.
     */
    public record RecordingLatched() {
    }

    /**
     * The microphone stopped by itself: the length limit was reached or the device went
     * away. Nothing more is being recorded from this moment, whatever the key is doing.
     *
     * @param keyHeld true when the shortcut is still down. The audio so far is kept and
     *                transcribed when the key comes up, so the indicator should stop
     *                claiming to listen but the dictation is not over. False in a
     *                hands-free recording, where nobody holds a key: the transcription
     *                starts at once and {@link RecordingStopped} follows immediately.
     */
    public record RecordingCutShort(Recorder.CutShort reason, boolean keyHeld) {
    }

    /** The recording is over and the audio is in hand, whichever way it ended. */
    public record RecordingStopped(int millis, int samples) {
    }

    /**
     * The model is done. {@code text} is what gets delivered, {@code raw} what the model
     * returned before the dictionary and the clean-up touched it. {@code asrMillis} is the
     * transcription time alone.
     */
    public record TranscriptReady(String text, String raw, int asrMillis, int audioMillis) {

        /** For a transcript nothing has processed: what was heard is what is delivered. */
        public TranscriptReady(String text, int asrMillis, int audioMillis) {
            this(text, text, asrMillis, audioMillis);
        }

        /** How many times faster than real time the model ran. */
        public double realtimeFactor() {
            return asrMillis == 0 ? 0 : (double) audioMillis / asrMillis;
        }
    }

    /** Recording discarded — too short, empty, or cancelled. */
    public record DictationDiscarded(String reason) {
    }

    /** Text recognised, but it never reached the frontmost window. Needs the user. */
    public record TextNotPasted(String reason) {
    }

    /** Someone tried to dictate before the model was on disk. */
    public record ModelMissing() {
    }

    /**
     * The shortcut was pressed while the previous dictation is still being transcribed or
     * delivered. Nothing is recorded and nothing is queued: one dictation at a time. The
     * press used to vanish without a trace, and with it whatever the user went on to say.
     */
    public record DictationBusy() {
    }

    /** The shortcut was pressed and there is no open input to record from. */
    public record MicrophoneUnavailable() {
    }
}
