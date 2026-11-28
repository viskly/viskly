// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RetentionTest {

    @Test
    void theFiveChoicesAreOfferedAsTheyAre() {
        assertThat(Retention.options(0)).containsExactly(0, 7, 30, 90, 365);
        assertThat(Retention.options(30)).containsExactly(0, 7, 30, 90, 365);
    }

    @Test
    void aNumberOfDaysTypedIntoTheFileGetsItsPlaceInTheList() {
        assertThat(Retention.options(14)).containsExactly(0, 7, 14, 30, 90, 365);
        assertThat(Retention.options(730)).containsExactly(0, 7, 30, 90, 365, 730);
    }

    @Test
    void aNegativeNumberIsKeepForever() {
        assertThat(Retention.options(-5)).containsExactly(0, 7, 30, 90, 365);
    }

    @Test
    void labels() {
        assertThat(Retention.label(0)).isEqualTo("Keep forever");
        assertThat(Retention.label(1)).isEqualTo("1 day");
        assertThat(Retention.label(90)).isEqualTo("90 days");
    }
}
