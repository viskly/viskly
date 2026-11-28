// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WordErrorRateTest {

    @Test
    void wordErrorsIgnoreCaseAndPunctuationButNotLetters() {
        assertThat(WordErrorRate.errors("Dzień dobry, Zosiu!", "dzień dobry zosiu")).isZero();
        assertThat(WordErrorRate.errors("Zażółć gęślą jaźń.", "Zazolc gesla jazn")).isEqualTo(3);
        assertThat(WordErrorRate.errors("one two three", "one three")).isEqualTo(1);
        assertThat(WordErrorRate.errors("one two", "one two two")).isEqualTo(1);
        assertThat(WordErrorRate.errors("by December 14", "by December fourteen")).isEqualTo(1);
    }
}
