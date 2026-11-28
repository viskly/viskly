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
     * first tap. Published when the second tap is released, so it is never taken back: a
     * second press that is held instead is an ordinary recording and ends on its release.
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

    /**
     * A dictation that ended with nothing to deliver.
     *
     * @param reason what the indicator tells the user, in a word or two, before it hides.
     *               These used to reach the log and nothing else, so a dictation that came
     *               to nothing looked exactly like an application that had not heard the key.
     * @param detail the same in full, with the numbers, for the log
     */
    public record DictationDiscarded(Reason reason, String detail) {

        public enum Reason {
            /** Escape, while recording or while the model was running. */
            CANCELLED,
            /** Below the shortest recording worth giving to the model. */
            TOO_SHORT,
            /** The model ran, without an error, and returned no text. */
            NOTHING_HEARD,
            /**
             * The model returned no text and every sample was zero. A real microphone
             * never delivers that, not even in a quiet room: the input is muted, or macOS
             * is withholding it for lack of consent.
             */
            SILENT_MICROPHONE,
            /** There was text, and the clean-up removed all of it. */
            NOTHING_LEFT,
            /**
             * The model could not be run, or something failed between the model and the
             * listeners. {@code detail} carries the reason. Never used for a model that
             * ran and returned nothing: that is {@link #NOTHING_HEARD}.
             */
            ERROR
        }
    }

    /** Text recognised, but it never reached the frontmost window. Needs the user. */
    public record TextNotPasted(Cause cause) {

        public enum Cause {
            /**
             * No Accessibility consent, so the paste was never attempted. The common one:
             * every rebuild of an ad-hoc build wipes the consent.
             */
            NO_ACCESSIBILITY,
            /** The consent is there and posting the keystroke failed all the same. */
            NOT_DELIVERED,
            /** Not even the clipboard could be written. The text exists nowhere. */
            CLIPBOARD_FAILED
        }

        /** For a paste that stopped at the clipboard: which of the two reasons it was. */
        public static TextNotPasted clipboardOnly(boolean canPaste) {
            return new TextNotPasted(canPaste ? Cause.NOT_DELIVERED : Cause.NO_ACCESSIBILITY);
        }
    }

    /**
     * Someone tried to dictate and no model is installed or chosen. The settings window
     * answers this by opening on its Models section.
     */
    public record ModelMissing() {
    }

    /**
     * Someone tried to dictate while the model is still being loaded. Not {@link
     * ModelMissing}: there is nothing for the user to do but wait a few seconds, and a
     * settings window coming forward would say otherwise.
     */
    public record ModelLoading() {
    }

    /**
     * Someone tried to dictate and the model that was chosen did not load.
     *
     * @param reason why, in a sentence fit to show the user
     */
    public record ModelFailed(String reason) {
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
