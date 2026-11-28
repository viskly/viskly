// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TransferRateTest {

    private static final long SECOND = 1_000_000_000L;

    @Test
    void nothingIsClaimedBeforeTwoLooksASecondApart() {
        TransferRate rate = new TransferRate();
        rate.sample(0, 0);
        rate.sample(SECOND / 10, 5_000_000);

        assertThat(rate.bytesPerSecond()).isZero();
        assertThat(TransferRate.speed(0)).isEmpty();
        assertThat(TransferRate.remaining(0, 1_000_000)).isEmpty();
    }

    @Test
    void theFirstFullSecondIsTakenAsItIs() {
        TransferRate rate = new TransferRate();
        rate.sample(0, 100_000_000);
        rate.sample(SECOND, 103_000_000);

        assertThat(rate.bytesPerSecond()).isEqualTo(3_000_000);
    }

    @Test
    void oneSlowSecondMovesItByAThirdAndNoFurther() {
        TransferRate rate = new TransferRate();
        rate.sample(0, 0);
        rate.sample(SECOND, 4_000_000);
        rate.sample(2 * SECOND, 4_000_000); // a second in which nothing came

        assertThat(rate.bytesPerSecond()).isEqualTo(2_800_000);
    }

    @Test
    void aLastingChangeIsFollowedWithinAFewSeconds() {
        TransferRate rate = new TransferRate();
        long bytes = 0;
        rate.sample(0, bytes);
        rate.sample(SECOND, bytes += 4_000_000);
        for (int second = 2; second <= 9; second++) {
            rate.sample(second * SECOND, bytes += 1_000_000);
        }

        assertThat(rate.bytesPerSecond()).isBetween(1_000_000L, 1_250_000L);
    }

    @Test
    void aResumedTransferStartsItsMeasurementAgain() {
        TransferRate rate = new TransferRate();
        rate.sample(0, 0);
        rate.sample(SECOND, 9_000_000);
        rate.restart();
        rate.sample(60 * SECOND, 9_000_000);

        assertThat(rate.bytesPerSecond()).isZero();

        rate.sample(61 * SECOND, 9_500_000);
        assertThat(rate.bytesPerSecond()).isEqualTo(500_000);
    }

    @Test
    void speedIsInTheUnitThatReadsWithoutCounting() {
        assertThat(TransferRate.speed(3_240_000)).isEqualTo("3.2 MB/s");
        assertThat(TransferRate.speed(480_400)).isEqualTo("480 kB/s");
        assertThat(TransferRate.speed(200)).isEqualTo("1 kB/s");
    }

    @Test
    void theTimeLeftIsNeverToTheSecond() {
        assertThat(TransferRate.remaining(1_000_000, 30_000_000)).isEqualTo("less than a minute left");
        assertThat(TransferRate.remaining(1_000_000, 61_000_000)).isEqualTo("about 2 min left");
        assertThat(TransferRate.remaining(1_000_000, 600_000_000)).isEqualTo("about 10 min left");
        assertThat(TransferRate.remaining(100_000, 720_000_000)).isEqualTo("about 2 h left");
        assertThat(TransferRate.remaining(100_000, 800_000_000)).isEqualTo("about 2 h 14 min left");
        assertThat(TransferRate.remaining(1_000_000, 0)).isEmpty();
    }
}
