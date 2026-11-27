// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only
package com.viskly.asr;

import org.springframework.stereotype.Component;

/**
 * The engine in use, whichever runtime that is. The session and the interface depend on
 * this and never on a concrete engine, so switching models does not reach them.
 */
@Component
public class SpeechEngine {

    private final WhisperCppEngine whisper;

    public SpeechEngine(WhisperCppEngine whisper) {
        this.whisper = whisper;
    }

    public boolean isReady() {
        return whisper.isReady();
    }

    public String transcribe(float[] samples, TranscriptionEngine.Request request) {
        return whisper.transcribe(samples, request);
    }
}
