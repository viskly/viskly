// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only
package com.viskly.asr;

/**
 * Speech recognition port. The only thing the rest of the application knows
 * about an engine.
 *
 * <p>One implementation per runtime, not per model: {@link WhisperCppEngine} runs every
 * ggml file, and a second runtime brings the models whisper.cpp cannot load. Which one is
 * in use is {@link SpeechEngine}'s business; the session only ever talks to that.
 */
public interface TranscriptionEngine extends AutoCloseable {

    /**
     * @param samples mono PCM at 16 kHz, normalised to [-1, 1]
     * @return the recognised text, trimmed; empty string when nothing was recognised
     * @throws TranscriptionFailed when the model could not be run at all. Never an empty
     *                             string for that: the caller has to be able to tell a
     *                             failure from silence. Nothing else is thrown, a
     *                             {@link LinkageError} from the native side included.
     */
    String transcribe(float[] samples, Request request);

    /** False until a model is in memory. Dictation is refused rather than attempted. */
    boolean isReady();

    /** Frees the native model. Waits for a transcription in flight; never called twice. */
    @Override
    void close();

    /**
     * What the caller knows about the utterance before it is recognised.
     *
     * @param language ISO-639-1 code, or {@link #AUTO} to let the model decide. An engine
     *                 whose model detects the language by itself ignores it.
     * @param hint     words the speaker is likely to use (names, jargon), as one line of
     *                 text; empty for none. An engine that cannot take a hint ignores it.
     */
    record Request(String language, String hint) {

        public static final String AUTO = "auto";

        public Request {
            language = language == null || language.isBlank() ? AUTO : language.strip();
            hint = hint == null ? "" : hint.strip();
        }

        public boolean autoDetect() {
            return AUTO.equals(language);
        }
    }
}
