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
        /** Nothing to do: a duplicate, or the release of a press that already did its work. */
        NONE,
        /** Begin recording. */
        START,
        /** A tap. Keep recording and call {@link #expire()} when the window closes. */
        AWAIT_SECOND_TAP,
        /** The second tap came in time: the recording now runs without a key held. */
        LATCH,
        /** The recording is over, transcribe it. */
        FINISH,
        /** A single tap and nothing after it: throw the recording away. */
        DISCARD,
        /** A press that came too late to be a second tap: discard the tap, begin again. */
        RESTART
    }

    private enum Phase { IDLE, HELD, AWAITING, LATCHED }

    private final LongSupplier clock;

    private Phase phase = Phase.IDLE;
    private long pressedAt;
    /** In LATCHED: the second tap is still down, and its release means nothing. */
    private boolean latchingPressDown;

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
                return Action.START;
            }
            case AWAITING -> {
                if (now - pressedAt <= DOUBLE_TAP_MILLIS) {
                    phase = Phase.LATCHED;
                    latchingPressDown = true;
                    return Action.LATCH;
                }
                // The timer that should have called expire() is late. The decision must
                // not depend on which of the two got here first.
                phase = Phase.HELD;
                pressedAt = now;
                return Action.RESTART;
            }
            case LATCHED -> {
                if (latchingPressDown) {
                    return Action.NONE;
                }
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
        switch (phase) {
            case HELD -> {
                if (handsFree && clock.getAsLong() - pressedAt < TAP_MILLIS) {
                    phase = Phase.AWAITING;
                    return Action.AWAIT_SECOND_TAP;
                }
                phase = Phase.IDLE;
                return Action.FINISH;
            }
            case LATCHED -> {
                latchingPressDown = false;
                return Action.NONE;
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
        latchingPressDown = false;
    }

    /** The shortcut is down in an ordinary hold; its release will end the recording. */
    boolean held() {
        return phase == Phase.HELD;
    }

    boolean awaitingSecondTap() {
        return phase == Phase.AWAITING;
    }

    boolean latched() {
        return phase == Phase.LATCHED;
    }
}
