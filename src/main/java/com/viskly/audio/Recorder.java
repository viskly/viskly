// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import java.util.function.Consumer;

/**
 * What the dictation session needs from a microphone, and nothing else. The session
 * depends on this rather than on {@link MicrophoneCapture}, so its state machine can be
 * tested without an input device.
 */
public interface Recorder {

    /** Why a recording ended before {@link #stopRecording()} was called. */
    enum CutShort {
        /** The pre-allocated buffer is full: {@code viskly.audio.max-seconds} was reached. */
        LIMIT,
        /** The input stopped delivering audio, typically because the device was unplugged. */
        DEVICE_LOST
    }

    /**
     * Starts collecting samples. Called from the hotkey thread, so it must not block.
     *
     * @param onCutShort told once if the recording ends by itself. What was collected is
     *                   kept and {@link #stopRecording()} still returns it. Never called
     *                   on the thread that reads the line, so the callee is free to call
     *                   {@link #stopRecording()} straight away.
     * @return false when there is no open input to record from; nothing was started
     */
    boolean startRecording(Consumer<CutShort> onCutShort);

    /** Ends the recording and hands back the collected samples, mono, in [-1, 1]. */
    float[] stopRecording();
}
