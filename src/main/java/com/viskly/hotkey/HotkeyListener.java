// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.hotkey;

/**
 * Global shortcut port.
 *
 * <p>A note for implementors: {@link Callbacks} methods may be called on the
 * system event-loop thread. Nothing in them may block.
 */
public interface HotkeyListener extends AutoCloseable {

    void listen(Callbacks callbacks);

    /** Changes the key without restarting. Named as in {@link ModifierKey}. */
    void setKey(String name);

    /**
     * Whether the shortcut is actually being received. On macOS it needs no consent, so
     * false means AppKit refused the monitor, and the log says why.
     */
    boolean isActive();

    /**
     * Told by the session when a dictation can be cancelled and when it no longer can.
     * True when the microphone has started a recording. False when that dictation is
     * discarded or cancelled, or when its text is claimed for delivery after the model
     * has run: so the span covers the recording and the transcription that follows it,
     * and ends before anything is pasted. A press the session refuses is never reported.
     *
     * <p>Between the two the adapter has to deliver {@link Callbacks#onCancel()} whether
     * or not the shortcut is down: a hands-free recording runs with no key held, the
     * model runs with none held either, and Escape must still be able to throw the
     * dictation away. Outside the two it should not be looking at keys at all.
     *
     * <p>Called on the thread the callbacks arrive on, or on a timer thread; it must not
     * block. An adapter with no separate cancel key has nothing to do here.
     */
    default void recordingInProgress(boolean recording) {
    }

    @Override
    void close();

    interface Callbacks {

        /** The shortcut went down. Every press is reported; what it means is the session's call. */
        void onPress();

        void onRelease();

        /**
         * Escape between the start of a recording and the hand-over of its text. What it
         * costs is the session's call: the audio while recording, the result while the
         * model runs.
         */
        void onCancel();
    }
}
