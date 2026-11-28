// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import com.viskly.session.TapGesture.Action;

class TapGestureTest {

    private final AtomicLong now = new AtomicLong(10_000);
    private final TapGesture gesture = new TapGesture(now::get);

    private void after(long millis) {
        now.addAndGet(millis);
    }

    @Test
    void aPlainHoldStartsOnThePressAndFinishesOnTheRelease() {
        assertThat(gesture.press()).isEqualTo(Action.START);
        assertThat(gesture.held()).isTrue();
        after(2_000);
        assertThat(gesture.release(true)).isEqualTo(Action.FINISH);
        assertThat(gesture.held()).isFalse();
        assertThat(gesture.latched()).isFalse();
    }

    @Test
    void aHoldOfExactlyTheTapLengthIsAHoldNotATap() {
        gesture.press();
        after(TapGesture.TAP_MILLIS);
        assertThat(gesture.release(true)).isEqualTo(Action.FINISH);
    }

    @Test
    void aTapWaitsForASecondOneInsteadOfFinishing() {
        gesture.press();
        after(120);
        assertThat(gesture.release(true)).isEqualTo(Action.AWAIT_SECOND_TAP);
        assertThat(gesture.awaitingSecondTap()).isTrue();
        assertThat(gesture.millisUntilExpiry()).isEqualTo(280);
    }

    @Test
    void twoTapsInTimeLatchTheRecordingOnceTheSecondOneIsReleased() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(150);

        assertThat(gesture.press()).as("not yet: it may turn out to be a hold").isEqualTo(Action.NONE);
        assertThat(gesture.latched()).isFalse();
        assertThat(gesture.held()).as("the key is down").isTrue();
        after(80);
        assertThat(gesture.release(true)).isEqualTo(Action.LATCH);
        assertThat(gesture.latched()).isTrue();
        assertThat(gesture.held()).isFalse();
    }

    @Test
    void theSecondTapStillCountsAtTheVeryEndOfTheWindow() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(TapGesture.DOUBLE_TAP_MILLIS - 100);

        assertThat(gesture.press()).isEqualTo(Action.NONE);
        after(TapGesture.TAP_MILLIS - 1);
        assertThat(gesture.release(true)).isEqualTo(Action.LATCH);
    }

    @Test
    void aTapFollowedByAPressThatIsHeldIsAHoldAndItsReleaseFinishes() {
        // Tap, then press again and keep the key down while speaking: the hand is on the
        // key, so letting go has to end it. Latched, the microphone stayed open with no
        // key held until another press or the five minute limit.
        gesture.press();
        after(100);
        gesture.release(true);
        after(150);
        gesture.press();
        after(4_000);

        assertThat(gesture.held()).isTrue();
        assertThat(gesture.latched()).isFalse();
        assertThat(gesture.release(true)).isEqualTo(Action.FINISH);
        assertThat(gesture.latched()).isFalse();
        assertThat(gesture.press()).as("and the gesture is ready for the next dictation").isEqualTo(Action.START);
    }

    @Test
    void aSecondPressHeldForExactlyTheTapLengthIsAHoldNotATap() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(150);
        gesture.press();
        after(TapGesture.TAP_MILLIS);

        assertThat(gesture.release(true)).isEqualTo(Action.FINISH);
    }

    @Test
    void theWindowClosingWhileTheSecondPressIsDownChangesNothing() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(250);
        gesture.press();
        after(200); // 450 ms after the first press: the timer for a lone tap fires now

        assertThat(gesture.expire()).isEqualTo(Action.NONE);
        assertThat(gesture.awaitingSecondTap()).isFalse();
        assertThat(gesture.release(true)).isEqualTo(Action.LATCH);
    }

    @Test
    void aRecordingThatStoppedByItselfIsFinishedByTheReleaseWhateverThePressWas() {
        // The microphone went away 100 ms into a press: there is nothing left to latch
        // and no second tap worth waiting for.
        gesture.press();
        after(100);
        gesture.recordingStopped();
        assertThat(gesture.release(true)).isEqualTo(Action.FINISH);

        gesture.press();
        after(100);
        gesture.release(true);
        after(100);
        gesture.press();
        after(50);
        gesture.recordingStopped();
        after(50);
        assertThat(gesture.release(true)).isEqualTo(Action.FINISH);
        assertThat(gesture.latched()).isFalse();
    }

    @Test
    void aLatchedRecordingIsFinishedByTheNextPressAndItsReleaseMeansNothing() {
        latch();
        after(45_000);

        assertThat(gesture.press()).isEqualTo(Action.FINISH);
        assertThat(gesture.latched()).isFalse();
        after(90);
        assertThat(gesture.release(true)).isEqualTo(Action.NONE);
        // and the gesture is ready for the next dictation
        after(1_000);
        assertThat(gesture.press()).isEqualTo(Action.START);
    }

    @Test
    void aRepeatedPressWhileTheSecondTapIsStillDownDoesNotFinish() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(120);
        gesture.press();

        assertThat(gesture.press()).isEqualTo(Action.NONE);
        after(60);
        assertThat(gesture.release(true)).isEqualTo(Action.LATCH);
    }

    @Test
    void aLatchedRecordingOutlastsTheTapWindow() {
        latch();
        after(TapGesture.DOUBLE_TAP_MILLIS * 3);
        assertThat(gesture.expire()).isEqualTo(Action.NONE);
        assertThat(gesture.latched()).isTrue();
    }

    @Test
    void aLoneTapIsDiscardedWhenTheWindowCloses() {
        gesture.press();
        after(100);
        gesture.release(true);

        after(200);
        assertThat(gesture.expire()).as("too early").isEqualTo(Action.NONE);
        assertThat(gesture.awaitingSecondTap()).isTrue();

        after(100);
        assertThat(gesture.millisUntilExpiry()).isZero();
        assertThat(gesture.expire()).isEqualTo(Action.DISCARD);
        assertThat(gesture.awaitingSecondTap()).isFalse();
        assertThat(gesture.expire()).as("twice").isEqualTo(Action.NONE);
    }

    @Test
    void aSlowSecondTapIsAnOrdinaryHold() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(300);
        assertThat(gesture.expire()).isEqualTo(Action.DISCARD);

        after(200);
        assertThat(gesture.press()).isEqualTo(Action.START);
        after(3_000);
        assertThat(gesture.release(true)).isEqualTo(Action.FINISH);
    }

    @Test
    void aSlowSecondTapIsAnOrdinaryHoldEvenWhenTheTimerIsLate() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(TapGesture.DOUBLE_TAP_MILLIS); // 500 ms after the first press, expire() never came

        assertThat(gesture.press()).isEqualTo(Action.RESTART);
        assertThat(gesture.held()).isTrue();
        assertThat(gesture.expire()).as("the late timer").isEqualTo(Action.NONE);
        after(3_000);
        assertThat(gesture.release(true)).isEqualTo(Action.FINISH);
    }

    @Test
    void withHandsFreeOffATapSimplyFinishes() {
        gesture.press();
        after(100);
        assertThat(gesture.release(false)).isEqualTo(Action.FINISH);
        after(100);
        assertThat(gesture.press()).as("never a latch").isEqualTo(Action.START);
    }

    @Test
    void duplicateEventsAreIgnored() {
        assertThat(gesture.release(true)).as("release with nothing held").isEqualTo(Action.NONE);
        gesture.press();
        assertThat(gesture.press()).as("press while held").isEqualTo(Action.NONE);
        assertThat(gesture.expire()).as("timer while held").isEqualTo(Action.NONE);
    }

    @Test
    void resetForgetsALatchSoTheNextPressStartsAfresh() {
        latch();
        gesture.reset();

        assertThat(gesture.latched()).isFalse();
        assertThat(gesture.release(true)).as("the release Escape left behind").isEqualTo(Action.NONE);
        assertThat(gesture.press()).isEqualTo(Action.START);
    }

    private void latch() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(120);
        gesture.press();
        after(80);
        assertThat(gesture.release(true)).isEqualTo(Action.LATCH);
    }
}
