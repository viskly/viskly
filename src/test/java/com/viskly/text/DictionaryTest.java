// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.text.Dictionary.Entry;

class DictionaryTest {

    @TempDir
    Path dir;

    private Path file() {
        return dir.resolve("dictionary.tsv");
    }

    private Dictionary loadFrom(String content) throws IOException {
        Files.writeString(file(), content);
        return new Dictionary(file());
    }

    @Test
    void withoutAFileThereIsNothingToDoAndNothingIsCreated() {
        Dictionary dictionary = new Dictionary(file());
        String text = "Nothing to change here.";

        assertThat(dictionary.entries()).isEmpty();
        assertThat(dictionary.apply(text)).isSameAs(text);
        assertThat(dictionary.hint()).isEmpty();
        assertThat(file()).doesNotExist();
    }

    @Test
    void aTranscriptWithoutAnyEntryInItComesBackUntouched() throws IOException {
        Dictionary dictionary = loadFrom("Viskly\nwhisper flow\tWispr Flow\n");
        String text = "Nothing to change here.";

        assertThat(dictionary.apply(text)).isSameAs(text);
    }

    @Test
    void aRuleReplacesWhatTheModelHeardWhateverItsCase() throws IOException {
        Dictionary dictionary = loadFrom("whisper flow\tWispr Flow\n");

        assertThat(dictionary.apply("I tried Whisper Flow and WHISPER  FLOW, then whisper flow."))
                .isEqualTo("I tried Wispr Flow and Wispr Flow, then Wispr Flow.");
    }

    @Test
    void polishLettersAreMatchedInEitherCase() throws IOException {
        Dictionary dictionary = loadFrom("żółta łódź\tŻółta Łódź sp. z o.o.\nświęty mikołaj\tŚw. Mikołaj\n");

        assertThat(dictionary.apply("Faktura dla ŻÓŁTA ŁÓDŹ i żółta łódź, a potem Święty Mikołaj."))
                .isEqualTo("Faktura dla Żółta Łódź sp. z o.o. i Żółta Łódź sp. z o.o., a potem Św. Mikołaj.");
    }

    @Test
    void aRuleAppliesToWholeWordsOnly() throws IOException {
        Dictionary dictionary = loadFrom("ala\tAla\n");

        // "skała" is the case the ASCII idea of a word gets wrong: it sees a boundary
        // between "ł" and "a".
        assertThat(dictionary.apply("ala i skala, skała, alabaster, łala, ala2, ala."))
                .isEqualTo("Ala i skala, skała, alabaster, łala, ala2, Ala.");
    }

    @Test
    void theLongestRuleWinsWhereTwoStartAtTheSameWord() throws IOException {
        Dictionary dictionary = loadFrom("whisper\tWhisper\nwhisper flow\tWispr Flow\nwhisper flow pro\tWispr Flow Pro\n");

        assertThat(dictionary.apply("whisper, whisper flow and whisper flow pro"))
                .isEqualTo("Whisper, Wispr Flow and Wispr Flow Pro");
    }

    @Test
    void aRuleNeverSeesWhatAnotherOneWrote() throws IOException {
        Dictionary dictionary = loadFrom("java\tJava Script\nscript\tskrypt\nab\tab ab\n");

        assertThat(dictionary.apply("java and a script, ab")).isEqualTo("Java Script and a skrypt, ab ab");
    }

    @Test
    void aPlainTermFixesTheCasing() throws IOException {
        Dictionary dictionary = loadFrom("Viskly\niPhone\nŁukasz\nkubectl\n");

        assertThat(dictionary.apply("viskly on my Iphone, VISKLY for łukasz. Kubectl and visklyish."))
                .isEqualTo("Viskly on my iPhone, Viskly for Łukasz. kubectl and visklyish.");
    }

    @Test
    void theLaterOfTwoLinesForTheSamePhraseWins() throws IOException {
        Dictionary dictionary = loadFrom("kuba\tCuba\nKuba\tKuba Nowak\n");

        assertThat(dictionary.apply("kuba")).isEqualTo("Kuba Nowak");
    }

    @Test
    void commentsBlankLinesAndMalformedLinesAreSkippedWithoutStoppingAnything() throws IOException {
        Dictionary dictionary = loadFrom("""
                \uFEFF# a byte order mark, as some editors put first
                Viskly

                a\tb\tc
                \t
                heard\t\twritten
                   # indented comment
                ok\tOK\t
                \tKraków
                """);

        assertThat(dictionary.entries()).containsExactly(
                new Entry("", "Viskly"), new Entry("ok", "OK"), new Entry("", "Kraków"));
        assertThat(dictionary.apply("a heard ok krakÓw")).isEqualTo("a heard OK Kraków");
    }

    @Test
    void aFileThatIsNotUtf8LosesALetterNotTheWholeDictionary() throws IOException {
        Files.write(file(), new byte[] {'V', 'i', 's', 'k', 'l', 'y', '\n', (byte) 0xB3, (byte) 0xF3, 'd', '\n'});
        Dictionary dictionary = new Dictionary(file());

        assertThat(dictionary.entries()).hasSize(2);
        assertThat(dictionary.apply("viskly")).isEqualTo("Viskly");
    }

    @Test
    void theHintListsSpellingsNewestLast() throws IOException {
        Dictionary dictionary = loadFrom("Viskly\nwhisper flow\tWispr Flow\nwispr\tWispr Flow\nŁukasz\n");

        assertThat(dictionary.hint()).isEqualTo("Viskly, Wispr Flow, Łukasz");

        dictionary.add("", "Kraków");
        assertThat(dictionary.hint()).isEqualTo("Viskly, Wispr Flow, Łukasz, Kraków");
    }

    @Test
    void theHintStopsAtTheLimitAndKeepsTheNewest() throws IOException {
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            content.append("Term").append(i).append('\n');
        }
        Dictionary dictionary = loadFrom(content.toString());

        String hint = dictionary.hint();

        assertThat(hint.length()).isLessThanOrEqualTo(Dictionary.HINT_LIMIT).isGreaterThan(Dictionary.HINT_LIMIT - 12);
        assertThat(hint).endsWith(", Term298, Term299").doesNotContain("Term0,").doesNotStartWith(",")
                .doesNotStartWith(" ");
        assertThat(hint.split(", ")).allMatch(word -> word.matches("Term\\d{3}"));
    }

    @Test
    void oneOverlongTermDoesNotEmptyTheHint() throws IOException {
        Dictionary dictionary = loadFrom("Viskly\n" + "x".repeat(700) + "\n");

        assertThat(dictionary.hint()).isEqualTo("Viskly");
    }

    @Test
    void entriesSurviveARoundTripThroughTheFile() {
        Dictionary dictionary = new Dictionary(file());

        dictionary.add("", "Viskly");
        dictionary.add("whisper flow", "Wispr Flow");
        dictionary.add(null, "Żółć");

        Dictionary reloaded = new Dictionary(file());
        assertThat(reloaded.entries()).containsExactly(
                new Entry("", "Viskly"), new Entry("whisper flow", "Wispr Flow"), new Entry("", "Żółć"));
        assertThat(reloaded.entries().get(0).isTerm()).isTrue();
        assertThat(reloaded.entries().get(1).isTerm()).isFalse();
        assertThat(reloaded.apply("viskly, whisper flow, żółć")).isEqualTo("Viskly, Wispr Flow, Żółć");
        assertThat(reloaded.file()).isEqualTo(file());
        assertThat(dir.resolve("dictionary.tsv.new")).doesNotExist();
    }

    @Test
    void aNewFileExplainsItselfAndReadsBackWithoutWarnings() throws IOException {
        Dictionary dictionary = new Dictionary(file());

        dictionary.add("", "Viskly");

        assertThat(Files.readAllLines(file()).getFirst()).startsWith("# Viskly dictionary");
        assertThat(Files.readAllLines(file()).getLast()).isEqualTo("Viskly");
        assertThat(new Dictionary(file()).entries()).containsExactly(new Entry("", "Viskly"));
    }

    @Test
    void addingReplacesTheEntryForTheSamePhraseAndKeepsTheRestOfTheFile() throws IOException {
        Dictionary dictionary = loadFrom("# clients\nkuba\tCuba\n\nbroken\tline\there\nViskly\n");

        dictionary.add("Kuba", "Kuba Nowak");
        dictionary.add("", "viskly");

        assertThat(Files.readString(file()))
                .isEqualTo("# clients\n\nbroken\tline\there\nKuba\tKuba Nowak\nviskly\n");
        assertThat(dictionary.entries()).containsExactly(new Entry("Kuba", "Kuba Nowak"), new Entry("", "viskly"));
    }

    @Test
    void removingTakesOutThatEntryOnly() throws IOException {
        Dictionary dictionary = loadFrom("# clients\nViskly\nwhisper flow\tWispr Flow\n");

        dictionary.remove(new Entry("whisper flow", "Wispr Flow"));
        dictionary.remove(new Entry("", "not there"));

        assertThat(Files.readString(file())).isEqualTo("# clients\nViskly\n");
        assertThat(dictionary.entries()).containsExactly(new Entry("", "Viskly"));
        assertThat(dictionary.apply("whisper flow")).isEqualTo("whisper flow");
    }

    @Test
    void whatCannotBeStoredIsNotAdded() {
        Dictionary dictionary = new Dictionary(file());

        dictionary.add("heard", "  ");
        dictionary.add("", null);
        dictionary.add("#tag", "Tag");
        dictionary.add("", "#tag");
        assertThat(dictionary.entries()).isEmpty();
        assertThat(file()).doesNotExist();

        dictionary.add("two\tfields\n", "one\r\nline");
        dictionary.add("same", "same");
        assertThat(new Dictionary(file()).entries())
                .containsExactly(new Entry("two fields", "one line"), new Entry("", "same"));
    }

    @Test
    void anEditMadeByHandAppliesWithoutARestart() throws IOException {
        Dictionary dictionary = loadFrom("Viskly\n");
        assertThat(dictionary.apply("kraków")).isEqualTo("kraków");

        Files.writeString(file(), "Viskly\nKraków\n");
        // File systems keep whole seconds at worst; the edit must not hide behind the clock.
        Files.setLastModifiedTime(file(), FileTime.from(Instant.now().plusSeconds(5)));

        assertThat(dictionary.apply("kraków")).isEqualTo("Kraków");
        dictionary.add("", "Łódź");
        assertThat(Files.readString(file())).isEqualTo("Viskly\nKraków\nŁódź\n");
    }
}
