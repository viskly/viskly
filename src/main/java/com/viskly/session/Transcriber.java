// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import com.viskly.asr.TranscriptionEngine;

/**
 * The two things the session asks of a speech engine. {@code SpeechEngine} is a class
 * that needs a model on disk to exist; this is what lets the state machine be tested
 * without one.
 */
interface Transcriber {

    boolean isReady();

    String transcribe(float[] samples, TranscriptionEngine.Request request);
}
