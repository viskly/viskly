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
    void twoTapsInTimeLatchTheRecording() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(150);

        assertThat(gesture.press()).isEqualTo(Action.LATCH);
        assertThat(gesture.latched()).isTrue();
        assertThat(gesture.held()).isFalse();
    }

    @Test
    void theSecondTapStillCountsAtTheVeryEndOfTheWindow() {
        gesture.press();
        after(100);
        gesture.release(true);
        after(TapGesture.DOUBLE_TAP_MILLIS - 100);

        assertThat(gesture.press()).isEqualTo(Action.LATCH);
    }

    @Test
    void theReleaseOfTheSecondTapDoesNotEndALatchedRecording() {
        latch();
        after(80);
        assertThat(gesture.release(true)).isEqualTo(Action.NONE);
        assertThat(gesture.latched()).isTrue();
    }

    @Test
    void aLatchedRecordingIsFinishedByTheNextPressAndItsReleaseMeansNothing() {
        latch();
        after(80);
        gesture.release(true);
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
        latch();
        assertThat(gesture.press()).isEqualTo(Action.NONE);
        assertThat(gesture.latched()).isTrue();
    }

    @Test
    void aLatchedRecordingOutlastsTheTapWindow() {
        latch();
        gesture.release(true);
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
        assertThat(gesture.press()).isEqualTo(Action.LATCH);
    }
}
