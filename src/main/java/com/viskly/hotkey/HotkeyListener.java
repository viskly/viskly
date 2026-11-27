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
     * Told by the session when a recording begins and when it ends, however it ends.
     * Between the two the adapter has to deliver {@link Callbacks#onCancel()} whether or
     * not the shortcut is down: a hands-free recording runs with no key held, and Escape
     * must still be able to throw it away. Outside the two it should not be looking at
     * keys at all.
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

        /** Escape while recording: throw the audio away, do not call the model. */
        void onCancel();
    }
}
