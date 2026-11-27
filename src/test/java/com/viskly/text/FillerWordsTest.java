// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FillerWordsTest {

    @Test
    void aTranscriptWithoutFillersComesBackUntouched() {
        String english = "Well, I like it, no doubt. It's like... you know?  Two  spaces stay.";
        String polish = "No, znaczy, to jest dobre. Żółć, źdźbło i mm 5.";

        assertThat(FillerWords.remove(english, "en")).isSameAs(english);
        assertThat(FillerWords.remove(polish, "pl")).isSameAs(polish);
    }

    @Test
    void wordsThatAreOnlySometimesFillersSurvive() {
        assertThat(FillerWords.remove("No, um, I like it, well, like this.", "en"))
                .isEqualTo("No, I like it, well, like this.");
        assertThat(FillerWords.remove("No, yyy, znaczy tak.", "pl")).isEqualTo("No, znaczy tak.");
    }

    @Test
    void aFillerOpeningTheSentenceHandsItsCapitalOn() {
        assertThat(FillerWords.remove("Um, I think so.", "en")).isEqualTo("I think so.");
        assertThat(FillerWords.remove("Uh, we should go.", "en")).isEqualTo("We should go.");
        assertThat(FillerWords.remove("Yyy, to jest dobre.", "pl")).isEqualTo("To jest dobre.");
        assertThat(FillerWords.remove("Eee no nie wiem.", "pl")).isEqualTo("No nie wiem.");
        assertThat(FillerWords.remove("Fine. Erm, next thing. Hmm... żeby to działało.", "en"))
                .isEqualTo("Fine. Next thing. Żeby to działało.");
    }

    @Test
    void aTranscriptInLowerCaseStaysInLowerCase() {
        assertThat(FillerWords.remove("um i think so", "en")).isEqualTo("i think so");
    }

    @Test
    void aFillerBetweenCommasLeavesOneComma() {
        assertThat(FillerWords.remove("I think, um, we should go.", "en")).isEqualTo("I think, we should go.");
        assertThat(FillerWords.remove("To jest, yyy, dobry pomysł.", "pl")).isEqualTo("To jest, dobry pomysł.");
        assertThat(FillerWords.remove("To jest, eeee, mmm, dobry pomysł.", "pl"))
                .isEqualTo("To jest, dobry pomysł.");
    }

    @Test
    void aFillerWithoutCommasLeavesOneSpace() {
        assertThat(FillerWords.remove("I think um we should uhh go.", "en")).isEqualTo("I think we should go.");
        assertThat(FillerWords.remove("Well um, I think so.", "en")).isEqualTo("Well, I think so.");
        assertThat(FillerWords.remove("I was, uhm... thinking.", "en")).isEqualTo("I was, thinking.");
    }

    @Test
    void aFillerEndingTheSentenceTakesItsCommaWithIt() {
        assertThat(FillerWords.remove("So, uh.", "en")).isEqualTo("So.");
        assertThat(FillerWords.remove("I think so um.", "en")).isEqualTo("I think so.");
        assertThat(FillerWords.remove("I think so, um", "en")).isEqualTo("I think so");
        assertThat(FillerWords.remove("Done. Um. Next one.", "en")).isEqualTo("Done. Next one.");
    }

    @Test
    void nothingButFillersLeavesNothing() {
        assertThat(FillerWords.remove("Um.", "en")).isEmpty();
        assertThat(FillerWords.remove("Yyy, eee...", "pl")).isEmpty();
        assertThat(FillerWords.remove("Um, uh, hmm", "auto")).isEmpty();
    }

    @Test
    void severalInARowAllGo() {
        assertThat(FillerWords.remove("Um, uh, I think so.", "en")).isEqualTo("I think so.");
        assertThat(FillerWords.remove("Yyy eee to chyba tak.", "pl")).isEqualTo("To chyba tak.");
    }

    @Test
    void elongatedAndMixedCaseVariantsCount() {
        assertThat(FillerWords.remove("to ummm jest UHmm yyyyyy eeeem hmmmm dobre", "pl"))
                .isEqualTo("to jest dobre");
    }

    @Test
    void aFillerInsideAWordIsNotOne() {
        String text = "The umbrella album, an error, a hummer, Erm's uh-huh and mm-hmm, premium summer.";
        String polish = "Rozumiem, że muzeum ma eeeeksponaty, żyyyła i herę.";

        assertThat(FillerWords.remove(text, "en")).isSameAs(text);
        assertThat(FillerWords.remove(polish, "pl")).isSameAs(polish);
    }

    @Test
    void anAcronymInCapitalsIsNotAFiller() {
        String text = "He went to the ER, then to UM in Poznań.";

        assertThat(FillerWords.remove(text, "en")).isSameAs(text);
    }

    @Test
    void shortFillersAreLeftAloneInLanguagesWhereTheyAreWords() {
        String german = "Er kommt um acht.";

        assertThat(FillerWords.remove(german, "de")).isSameAs(german);
        assertThat(FillerWords.remove("Er kommt, hmm, um acht, eee, vielleicht.", "de"))
                .isEqualTo("Er kommt, um acht, vielleicht.");
    }
}
