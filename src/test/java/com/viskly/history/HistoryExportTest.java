// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.session.SessionEvents;

class HistoryExportTest {

    private static final ZoneId WARSAW = ZoneId.of("Europe/Warsaw");

    /** Everything a hand-written JSON escaper gets wrong, in one string. */
    private static final String AWKWARD = "She said \"no\", then C:\\temp\\new\n"
            + "tab\there, bell\u0007, escape\u001b, nul\u0000, CR\r, form feed\f, backspace\b, "
            + "line separator\u2028paragraph separator\u2029 "
            + "zażółć gęślą jaźń, 日本語, \uD83C\uDF99\uFE0F and \uD83D\uDE00, slash / done";

    @TempDir
    Path dir;

    private HistoryStoreTest.MovableClock clock;
    private HistoryStore history;

    @BeforeEach
    void store() {
        clock = new HistoryStoreTest.MovableClock(Instant.parse("2026-11-27T21:30:00Z"));
        history = new HistoryStore(HistoryStoreTest.settings(dir), dir.resolve("history.db"), clock);
    }

    private void say(String text) {
        history.onTranscript(new SessionEvents.TranscriptReady(text, 400, 1800));
    }

    // ---------- JSON escaping ----------

    @Test
    void quotesBackslashesAndTheNamedControlsGetTheirShortEscapes() {
        assertThat(HistoryExport.jsonString("a\"b\\c\nd\re\tf\bg\fh"))
                .isEqualTo("\"a\\\"b\\\\c\\nd\\re\\tf\\bg\\fh\"");
    }

    @Test
    void everyOtherControlCharacterIsWrittenAsAUnicodeEscape() {
        assertThat(HistoryExport.jsonString("\u0000\u0001\u0007\u001b\u001f"))
                .isEqualTo("\"\\u0000\\u0001\\u0007\\u001b\\u001f\"");
        for (char c = 0; c < 0x20; c++) {
            String json = HistoryExport.jsonString("x" + c + "y");
            assertThat(json.chars().allMatch(ch -> ch >= 0x20)).as("U+%04X", (int) c).isTrue();
        }
    }

    @Test
    void theLineSeparatorsThatBreakLineReadersAreEscapedToo() {
        assertThat(HistoryExport.jsonString("a\u2028b\u2029c")).isEqualTo("\"a\\u2028b\\u2029c\"");
    }

    @Test
    void charactersOutsideTheBasicPlaneGoThroughWholeAndLoneSurrogatesAreEscaped() {
        String grin = "\uD83D\uDE00";
        assertThat(HistoryExport.jsonString("hi " + grin)).isEqualTo("\"hi " + grin + "\"");
        // One code point, four bytes of UTF-8: not two three-byte halves, not a question mark.
        assertThat(HistoryExport.jsonString(grin).getBytes(StandardCharsets.UTF_8))
                .containsExactly('"', 0xF0, 0x9F, 0x98, 0x80, '"');

        assertThat(HistoryExport.jsonString("a\uD83Db")).isEqualTo("\"a\\ud83db\"");
        assertThat(HistoryExport.jsonString("a\uDE00b")).isEqualTo("\"a\\ude00b\"");
        assertThat(HistoryExport.jsonString("\uDE00\uD83D")).isEqualTo("\"\\ude00\\ud83d\"");
        assertThat(HistoryExport.jsonString("end\uD83D")).isEqualTo("\"end\\ud83d\"");
    }

    @Test
    void ordinaryTextIncludingAccentsAndSlashesIsLeftAlone() {
        assertThat(HistoryExport.jsonString("zażółć / 日本語 'single'"))
                .isEqualTo("\"zażółć / 日本語 'single'\"");
        assertThat(HistoryExport.jsonString("")).isEqualTo("\"\"");
    }

    @Test
    void whatIsWrittenParsesBackToWhatWasSaid() throws Exception {
        // An independent parser, so the escaper is not only checked against itself.
        for (String text : List.of(AWKWARD, "", "\\", "\"", "\\\"", "\\u0041", "a\uD83Db")) {
            JSONObject parsed = new JSONObject("{\"text\":" + HistoryExport.jsonString(text) + "}");
            assertThat(parsed.getString("text")).isEqualTo(text);
        }
    }

    // ---------- JSON Lines ----------

    @Test
    void jsonLinesIsOneParsableObjectPerLineOldestFirst() throws Exception {
        say(AWKWARD);
        clock.advance(Duration.ofMinutes(5));
        say("second");
        Path target = dir.resolve("out.jsonl");

        int written = HistoryExport.write(history, target, WARSAW);

        assertThat(written).isEqualTo(2);
        // Split on the line feed alone: that is the only separator the format has, and the
        // dictation above is full of characters other tools take for one.
        String[] lines = Files.readString(target, StandardCharsets.UTF_8).split("\n", -1);
        assertThat(lines).hasSize(3);
        assertThat(lines[2]).isEmpty();
        JSONObject first = new JSONObject(lines[0]);
        assertThat(first.getString("text")).isEqualTo(AWKWARD);
        assertThat(first.getString("at")).isEqualTo("2026-11-27T21:30:00Z");
        assertThat(first.getInt("audioMillis")).isEqualTo(1800);
        assertThat(first.getInt("asrMillis")).isEqualTo(400);
        assertThat(first.getLong("id")).isEqualTo(history.recent(2).get(1).id());
        assertThat(new JSONObject(lines[1]).getString("text")).isEqualTo("second");
    }

    // ---------- Markdown ----------

    @Test
    void markdownHasAHeadingPerDayInTheGivenZone() throws IOException {
        say("late on the 27th in Warsaw");           // 22:30 local
        clock.advance(Duration.ofMinutes(45));
        say("still the 27th");                        // 23:15
        clock.advance(Duration.ofHours(1));
        say("past midnight, so the 28th");            // 00:15
        Path target = dir.resolve("out.md");

        int written = HistoryExport.write(history, target, WARSAW);

        assertThat(written).isEqualTo(3);
        assertThat(Files.readString(target, StandardCharsets.UTF_8)).isEqualTo("""
                # Viskly dictations

                ## 2026-11-27

                **22:30** late on the 27th in Warsaw

                **23:15** still the 27th

                ## 2026-11-28

                **00:15** past midnight, so the 28th
                """);
    }

    @Test
    void aDictatedLineCannotPassForAHeading() {
        assertThat(HistoryExport.markdownText("  first line\n## 2026-01-01\n  # another\nlast  "))
                .isEqualTo("first line\n\\## 2026-01-01\n\\  # another\nlast");
        assertThat(HistoryExport.markdownText("# only at the start")).isEqualTo("# only at the start");
    }

    // ---------- the file ----------

    @Test
    void theFormatFollowsTheNameAndAnUnknownExtensionBecomesMarkdown() {
        assertThat(HistoryExport.formatOf(Path.of("a.jsonl"))).isEqualTo(HistoryExport.Format.JSON_LINES);
        assertThat(HistoryExport.formatOf(Path.of("A.JSONL"))).isEqualTo(HistoryExport.Format.JSON_LINES);
        assertThat(HistoryExport.formatOf(Path.of("a.md"))).isEqualTo(HistoryExport.Format.MARKDOWN);
        assertThat(HistoryExport.formatOf(Path.of("a.txt"))).isEqualTo(HistoryExport.Format.MARKDOWN);

        assertThat(HistoryExport.withExtension(Path.of("x", "notes"))).isEqualTo(Path.of("x", "notes.md"));
        assertThat(HistoryExport.withExtension(Path.of("x", "notes.txt"))).isEqualTo(Path.of("x", "notes.txt.md"));
        assertThat(HistoryExport.withExtension(Path.of("x", "notes.md"))).isEqualTo(Path.of("x", "notes.md"));
        assertThat(HistoryExport.withExtension(Path.of("x", "notes.jsonl"))).isEqualTo(Path.of("x", "notes.jsonl"));
    }

    @Test
    void anExportReplacesTheFileThatWasThereAndLeavesNothingBeside() throws IOException {
        say("only entry");
        Path target = dir.resolve("out.md");
        Files.writeString(target, "something older");

        HistoryExport.write(history, target, WARSAW);

        assertThat(Files.readString(target)).contains("only entry").doesNotContain("something older");
        assertThat(dir.resolve("out.md.part")).doesNotExist();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(target)))
                .as("everything the user dictated, outside the private directory")
                .isEqualTo("rw-------");
    }

    @Test
    void aFailedExportLeavesThePreviousFileUntouchedAndNoPartFile() throws IOException {
        say("only entry");
        Path target = dir.resolve("out.jsonl");
        Files.writeString(target, "the export from last month");
        history.destroy();
        // Closed underneath it: the read fails after the part file has been created.
        assertThatThrownBy(() -> HistoryExport.write(history, target, WARSAW))
                .isInstanceOf(IOException.class);

        assertThat(Files.readString(target)).isEqualTo("the export from last month");
        assertThat(dir.resolve("out.jsonl.part")).doesNotExist();
    }

    @Test
    void anEmptyHistoryExportsAnEmptyDocument() throws IOException {
        assertThat(HistoryExport.write(history, dir.resolve("e.jsonl"), WARSAW)).isZero();
        assertThat(Files.readString(dir.resolve("e.jsonl"))).isEmpty();
        assertThat(HistoryExport.write(history, dir.resolve("e.md"), WARSAW)).isZero();
        assertThat(Files.readString(dir.resolve("e.md"))).isEqualTo("# Viskly dictations\n");
    }
}
