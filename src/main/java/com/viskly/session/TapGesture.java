// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import java.util.function.LongSupplier;

/**
 * Turns presses and releases of the shortcut into what they mean: hold to talk, or tap
 * twice to keep recording with no key held, then press once more to finish.
 *
 * <p>Pure on purpose. It knows the time only through the clock it is given and has no
 * timer of its own: when it answers {@link Action#AWAIT_SECOND_TAP} the caller arranges
 * for {@link #expire()} to be called after {@link #millisUntilExpiry()}. Not thread-safe;
 * the session calls it under its own lock.
 *
 * <p>The hands-free gesture takes over only presses that were worth nothing before. A
 * press shorter than {@link #TAP_MILLIS} was already discarded as too short to be speech,
 * so holding to talk behaves exactly as it did.
 *
 * <p>Both taps have to be taps. The recording latches when the second press is released,
 * and only if that release comes within {@link #TAP_MILLIS} of it. A second press that is
 * held is a hand on the key: its release ends the recording like any other hold. It used
 * to latch on the way down, so a quick tap followed by holding the key while speaking left
 * the microphone open after the key came up, until some later press or the length limit,
 * and the result was pasted into whatever was frontmost by then.
 */
final class TapGesture {

    /** A press shorter than this is a tap. The same 300 ms below which nothing is transcribed. */
    static final long TAP_MILLIS = 300;
    /**
     * The second press has to arrive this long after the first one at the latest. Longer
     * feels forgiving and makes every accidental brush of the key wait before it is
     * forgotten; 400 ms is where a deliberate double tap comfortably fits.
     */
    static final long DOUBLE_TAP_MILLIS = 400;

    enum Action {
        /**
         * Nothing to do: a duplicate, the release of a press that already did its work, or
         * the second press of what may become a double tap, which its release decides.
         */
        NONE,
        /** Begin recording. */
        START,
        /** A tap. Keep recording and call {@link #expire()} when the window closes. */
        AWAIT_SECOND_TAP,
        /** The second tap came and went in time: the recording now runs without a key held. */
        LATCH,
        /** The recording is over, transcribe it. */
        FINISH,
        /** A single tap and nothing after it: throw the recording away. */
        DISCARD,
        /** A press that came too late to be a second tap: discard the tap, begin again. */
        RESTART
    }

    private enum Phase {
        IDLE,
        /** The first press is down. */
        HELD,
        /** A tap, and the window for the second press is open. */
        AWAITING,
        /** The second press is down, in time. A tap or a hold: not known until it comes up. */
        SECOND_DOWN,
        /** No key is held and the recording runs. */
        LATCHED
    }

    private final LongSupplier clock;

    private Phase phase = Phase.IDLE;
    /** When the first press went down; in SECOND_DOWN, when the second one did. */
    private long pressedAt;
    /** The microphone stopped by itself with the key down; see {@link #recordingStopped()}. */
    private boolean stopped;

    /** @param clock monotonic milliseconds */
    TapGesture(LongSupplier clock) {
        this.clock = clock;
    }

    Action press() {
        long now = clock.getAsLong();
        switch (phase) {
            case IDLE -> {
                phase = Phase.HELD;
                pressedAt = now;
                stopped = false;
                return Action.START;
            }
            case AWAITING -> {
                if (now - pressedAt <= DOUBLE_TAP_MILLIS) {
                    // Not a latch yet. Whether this is the second tap or the start of a
                    // hold shows when the key comes up, and saying "hands-free" now would
                    // have to be taken back.
                    phase = Phase.SECOND_DOWN;
                    pressedAt = now;
                    return Action.NONE;
                }
                // The timer that should have called expire() is late. The decision must
                // not depend on which of the two got here first.
                phase = Phase.HELD;
                pressedAt = now;
                return Action.RESTART;
            }
            case LATCHED -> {
                // On the way down, not on the way up: the user has finished speaking and
                // every millisecond until the release would be recorded for nothing.
                phase = Phase.IDLE;
                return Action.FINISH;
            }
            default -> {
                return Action.NONE;
            }
        }
    }

    /** @param handsFree whether a tap may start the double-tap gesture; read at the release */
    Action release(boolean handsFree) {
        boolean tap = handsFree && !stopped && clock.getAsLong() - pressedAt < TAP_MILLIS;
        switch (phase) {
            case HELD -> {
                if (tap) {
                    phase = Phase.AWAITING;
                    return Action.AWAIT_SECOND_TAP;
                }
                phase = Phase.IDLE;
                return Action.FINISH;
            }
            case SECOND_DOWN -> {
                if (tap) {
                    phase = Phase.LATCHED;
                    return Action.LATCH;
                }
                // Held, so an ordinary dictation after all. It began with the first tap
                // and the microphone has been collecting since, so nothing said is lost.
                phase = Phase.IDLE;
                return Action.FINISH;
            }
            default -> {
                return Action.NONE;
            }
        }
    }

    /** The window for the second tap may have closed. Safe to call late, early or twice. */
    Action expire() {
        if (phase == Phase.AWAITING && clock.getAsLong() - pressedAt >= DOUBLE_TAP_MILLIS) {
            phase = Phase.IDLE;
            return Action.DISCARD;
        }
        return Action.NONE;
    }

    /** How long from now until {@link #expire()} will act. Zero when it already would. */
    long millisUntilExpiry() {
        return Math.max(0, pressedAt + DOUBLE_TAP_MILLIS - clock.getAsLong());
    }

    /** The recording ended some other way: Escape, the length limit, a refused start. */
    void reset() {
        phase = Phase.IDLE;
        stopped = false;
    }

    /**
     * The microphone stopped by itself while the key is down. Whatever this press was
     * going to be, its release now ends the dictation: a recording that is over can be
     * neither latched nor left waiting for a second tap.
     */
    void recordingStopped() {
        stopped = true;
    }

    /** The shortcut is down, in a hold or in what may be the second tap; its release decides. */
    boolean held() {
        return phase == Phase.HELD || phase == Phase.SECOND_DOWN;
    }

    boolean awaitingSecondTap() {
        return phase == Phase.AWAITING;
    }

    boolean latched() {
        return phase == Phase.LATCHED;
    }
}
