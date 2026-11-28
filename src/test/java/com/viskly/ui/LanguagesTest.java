// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.viskly.ui.Languages.Language;

/** The language list: what the settings hold comes back out of it unchanged. */
class LanguagesTest {

    @Test
    void autoDetectComesFirstAndStoresAuto() {
        List<Language> options = Languages.options("pl");

        assertThat(options.getFirst()).isEqualTo(Languages.AUTO);
        assertThat(options.getFirst().code()).isEqualTo("auto");
        assertThat(options.getFirst().label()).isEqualTo("Auto-detect");
    }

    @Test
    void everyOfferedCodeSurvivesTheRoundTrip() {
        for (Language language : Languages.options("auto")) {
            assertThat(Languages.of(language.code())).isEqualTo(language);
        }
    }

    @Test
    void theLanguagesTheWindowPromisesAreThere() {
        List<String> codes = Languages.options("auto").stream().map(Language::code).toList();

        assertThat(codes).contains("pl", "en", "de", "fr", "es", "it", "pt", "nl", "cs", "sk",
                "uk", "ru", "sv", "no", "da", "fi", "hu", "ro", "bg", "hr", "sr", "sl", "lt",
                "lv", "et", "el", "tr", "ja", "ko", "zh", "hi", "ar", "he");
        assertThat(codes).doesNotHaveDuplicates();
    }

    @Test
    void aKnownCodeIsShownByNameWithTheCode() {
        assertThat(Languages.of("pl").label()).isEqualTo("Polish (pl)");
    }

    @Test
    void caseAndSpaceAroundAKnownCodeDoNotMakeItUnknown() {
        assertThat(Languages.of(" PL ")).isEqualTo(Languages.of("pl"));
        assertThat(Languages.of("Auto")).isEqualTo(Languages.AUTO);
    }

    @Test
    void nothingStoredMeansAutoDetect() {
        assertThat(Languages.of("")).isEqualTo(Languages.AUTO);
        assertThat(Languages.of(null)).isEqualTo(Languages.AUTO);
    }

    @Test
    void anUnknownCodeIsKeptAsItIsAndOfferedAsAnEntryOfItsOwn() {
        Language stored = Languages.of("yue");

        assertThat(stored.code()).isEqualTo("yue");
        assertThat(stored.label()).isEqualTo("yue (set in the file)");
        assertThat(Languages.options("yue")).contains(stored);
        assertThat(Languages.options("yue").getLast()).isEqualTo(stored);
        // The entry the window selects is the one it would save again.
        assertThat(Languages.of(stored.code()).code()).isEqualTo("yue");
    }

    @Test
    void aKnownCodeAddsNothingToTheList() {
        assertThat(Languages.options("pl")).hasSameSizeAs(Languages.options("auto"));
    }

    @Test
    void theListIsInAlphabeticalOrderAfterAutoDetect() {
        List<String> names = Languages.options("auto").stream().skip(1).map(Language::name).toList();

        assertThat(names).isSorted();
    }
}
