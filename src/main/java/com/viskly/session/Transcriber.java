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

    /** Why {@link #isReady} is false; only meaningful while it is. */
    default Unready whyNotReady() {
        return Unready.MISSING;
    }

    /**
     * The three ways of having no model. They need three different things from the user:
     * a download, a few seconds of patience, or another model.
     *
     * @param reason for {@link Kind#FAILED}, why the load failed; empty otherwise
     */
    record Unready(Kind kind, String reason) {

        static final Unready MISSING = new Unready(Kind.MISSING, "");
        static final Unready LOADING = new Unready(Kind.LOADING, "");

        enum Kind { MISSING, LOADING, FAILED }

        static Unready failed(String reason) {
            return new Unready(Kind.FAILED, reason == null ? "" : reason);
        }
    }

    String transcribe(float[] samples, TranscriptionEngine.Request request);
}
