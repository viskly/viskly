// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

/**
 * The model was asked and could not answer: a native error, a runtime that will not link,
 * or no model in memory at all. Not the same thing as an empty transcript, which is a
 * model that ran and heard nothing.
 *
 * <p>Until this existed both came back as an empty string, and the session could only say
 * "Nothing heard", or blame the microphone when the room happened to be silent. With the
 * Mac out of memory every dictation failed inside whisper.cpp within milliseconds and the
 * user was told, each time, that they had not spoken.
 *
 * <p>Unchecked, because the port's callers are not expected to recover: the session turns
 * it into a discarded dictation with the reason, and that is all there is to do. The
 * message is that reason, short enough for a log line and with nothing the user dictated
 * in it.
 */
public class TranscriptionFailed extends RuntimeException {

    public TranscriptionFailed(String reason) {
        super(reason);
    }

    public TranscriptionFailed(String reason, Throwable cause) {
        super(reason, cause);
    }
}
