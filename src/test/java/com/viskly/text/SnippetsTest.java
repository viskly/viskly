// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.text.Snippets.Snippet;

class SnippetsTest {

    /** Five past nine in the evening in Warsaw, already the next day in UTC+3 and beyond. */
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-03-07T20:05:30Z"), ZoneId.of("Europe/Warsaw"));

    @TempDir
    Path dir;

    private Path file() {
        return dir.resolve("snippets.tsv");
    }

    private Snippets loadFrom(String content) throws IOException {
        Files.writeString(file(), content);
        return new Snippets(file(), CLOCK);
    }

    @Test
    void withoutAFileNothingExpandsAndNothingIsCreated() {
        Snippets snippets = new Snippets(file(), CLOCK);

        assertThat(snippets.all()).isEmpty();
        assertThat(snippets.expand("my address")).isEmpty();
        assertThat(file()).doesNotExist();
    }

    @Test
    void theWholeUtteranceExpandsWhateverItsCaseAndPunctuation() throws IOException {
        Snippets snippets = loadFrom("my address\tul. Długa 5, 31-147 Kraków\n");

        assertThat(snippets.expand("my address")).contains("ul. Długa 5, 31-147 Kraków");
        assertThat(snippets.expand("My address.")).contains("ul. Długa 5, 31-147 Kraków");
        assertThat(snippets.expand("  MY  ADDRESS?! ")).contains("ul. Długa 5, 31-147 Kraków");
        assertThat(snippets.expand("My address...")).contains("ul. Długa 5, 31-147 Kraków");
        assertThat(snippets.expand("my address,")).contains("ul. Długa 5, 31-147 Kraków");
    }

    @Test
    void aLongRunOfPunctuationInTheMiddleOfATranscriptCostsNoTime() throws IOException {
        Snippets snippets = loadFrom("my address\tul. Długa 5\n");
        // A model stuck on one token writes this. As a regular expression anchored at the
        // end, stripping the tail tried again from every position of the run: 80,000
        // characters took two minutes, with the session's thread inside it.
        String stuck = "so" + "... ".repeat(25_000) + "on";
        assertThat(stuck.length()).isEqualTo(100_004);

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertThat(snippets.expand(stuck)).isEmpty();
            assertThat(Snippets.normalise(stuck)).startsWith("so... ...").endsWith("... on");
            assertThat(Snippets.normalise("My  Address" + " .!?…,\t".repeat(20_000))).isEqualTo("my address");
        });
    }

    @Test
    void onlyTheEndOfWhatWasSaidLosesItsPunctuation() {
        assertThat(Snippets.normalise("  Dr. Who?  ")).isEqualTo("dr. who");
        assertThat(Snippets.normalise("...")).isEmpty();
        assertThat(Snippets.normalise("")).isEmpty();
        assertThat(Snippets.normalise("a\n\tb …")).isEqualTo("a b");
    }

    @Test
    void aTriggerInsideALongerSentenceIsLeftAlone() throws IOException {
        Snippets snippets = loadFrom("my address\tul. Długa 5\n");

        assertThat(snippets.expand("Send it to my address.")).isEmpty();
        assertThat(snippets.expand("my address is new")).isEmpty();
        assertThat(snippets.expand("my. address")).isEmpty();
        assertThat(snippets.expand("")).isEmpty();
        assertThat(snippets.expand("...")).isEmpty();
    }

    @Test
    void polishTriggersMatchInEitherCase() throws IOException {
        Snippets snippets = loadFrom("Żółta stopka.\tZ poważaniem\\nŁukasz\n");

        assertThat(snippets.expand("ŻÓŁTA STOPKA")).contains("Z poważaniem\nŁukasz");
    }

    @Test
    void escapesInTheFileBecomeLineBreaksAndTabs() throws IOException {
        Snippets snippets = loadFrom("signature\tBest regards,\\nJan\\tKowalski\\\\n C:\\dir \\x\\\n");

        assertThat(snippets.expand("Signature.")).contains("Best regards,\nJan\tKowalski\\n C:\\dir \\x\\");
    }

    @Test
    void dateAndTimeAreFilledInFromTheClock() throws IOException {
        Snippets snippets = loadFrom("stamp\t{{date}} at {{time}}, {{date}} {{clipboard}} {{ date }}\n");

        assertThat(snippets.expand("stamp")).contains("2026-03-07 at 21:05, 2026-03-07 {{clipboard}} {{ date }}");
        assertThat(snippets.all()).containsExactly(
                new Snippet("stamp", "{{date}} at {{time}}, {{date}} {{clipboard}} {{ date }}"));
    }

    @Test
    void theDateIsTheLocalOne() throws IOException {
        Files.writeString(file(), "today\t{{date}} {{time}}\n");
        Clock tokyo = Clock.fixed(Instant.parse("2026-03-07T20:05:30Z"), ZoneId.of("Asia/Tokyo"));

        assertThat(new Snippets(file(), tokyo).expand("today")).contains("2026-03-08 05:05");
    }

    @Test
    void commentsBlankLinesAndMalformedLinesAreSkippedWithoutStoppingAnything() throws IOException {
        Snippets snippets = loadFrom("""
                # my snippets

                no tab here
                \tno trigger
                no text\t
                ...\tonly punctuation for a trigger
                ok\tfine\twith a second tab
                """);

        assertThat(snippets.all()).containsExactly(new Snippet("ok", "fine\twith a second tab"));
        assertThat(snippets.expand("no tab here")).isEmpty();
        assertThat(snippets.expand("OK")).contains("fine\twith a second tab");
    }

    @Test
    void theLaterOfTwoLinesForTheSameTriggerWins() throws IOException {
        Snippets snippets = loadFrom("hello\tfirst\nHello.\tsecond\n");

        assertThat(snippets.expand("hello")).contains("second");
    }

    @Test
    void snippetsSurviveARoundTripThroughTheFile() throws IOException {
        Snippets snippets = new Snippets(file(), CLOCK);
        String text = "Dzień dobry,\n\n\tdziękuję za wiadomość.\r\nC:\\new\\table {{date}}";

        snippets.add("powitanie", text);
        snippets.add("my address", "ul. Długa 5");

        Snippets reloaded = new Snippets(file(), CLOCK);
        String stored = "Dzień dobry,\n\n\tdziękuję za wiadomość.\nC:\\new\\table {{date}}";
        assertThat(reloaded.all()).containsExactly(
                new Snippet("powitanie", stored), new Snippet("my address", "ul. Długa 5"));
        assertThat(reloaded.expand("Powitanie."))
                .contains("Dzień dobry,\n\n\tdziękuję za wiadomość.\nC:\\new\\table 2026-03-07");
        assertThat(reloaded.file()).isEqualTo(file());
        assertThat(Files.readAllLines(file()).getFirst()).startsWith("# Viskly snippets");
        assertThat(Files.readAllLines(file())).hasSize(7); // five of header, one line per snippet
        assertThat(dir.resolve("snippets.tsv.new")).doesNotExist();
    }

    @Test
    void addingReplacesTheSnippetWithTheSameTriggerAndKeepsTheRestOfTheFile() throws IOException {
        Snippets snippets = loadFrom("# mine\nhello\tfirst\nbroken line\nother\tthing\n");

        snippets.add("Hello!", "second");

        assertThat(Files.readString(file())).isEqualTo("# mine\nbroken line\nother\tthing\nHello!\tsecond\n");
        assertThat(snippets.expand("hello")).contains("second");
    }

    @Test
    void removingTakesOutThatSnippetOnly() throws IOException {
        Snippets snippets = loadFrom("# mine\nhello\tfirst\\nline\nother\tthing\n");

        snippets.remove(new Snippet("hello", "first\nline"));
        snippets.remove(new Snippet("not", "there"));

        assertThat(Files.readString(file())).isEqualTo("# mine\nother\tthing\n");
        assertThat(snippets.expand("hello")).isEmpty();
        assertThat(snippets.all()).containsExactly(new Snippet("other", "thing"));
    }

    @Test
    void whatCannotBeStoredIsNotAdded() {
        Snippets snippets = new Snippets(file(), CLOCK);

        snippets.add("", "text");
        snippets.add(null, "text");
        snippets.add("?!", "text");
        snippets.add("trigger", " \n ");
        snippets.add("trigger", null);
        snippets.add("#trigger", "text");
        assertThat(snippets.all()).isEmpty();
        assertThat(file()).doesNotExist();

        snippets.add("two\twords\n", "text");
        assertThat(new Snippets(file(), CLOCK).all()).containsExactly(new Snippet("two words", "text"));
    }
}
