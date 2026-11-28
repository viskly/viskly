// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.history;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.config.VisklyProperties;
import com.viskly.session.SessionEvents;
import com.viskly.settings.Settings;

class HistoryStoreTest {

    @TempDir
    Path dir;

    private Settings settings;
    private Path db;
    private final MovableClock clock = new MovableClock(Instant.parse("2026-11-28T12:00:00Z"));

    @BeforeEach
    void settingsWithDefaults() {
        settings = settings(dir);
        db = dir.resolve("history.db");
    }

    /**
     * Settings reads ~/.viskly/config.properties; pointed at an empty directory it takes
     * the defaults, rather than whatever the developer's own copy says.
     */
    static Settings settings(Path home) {
        String real = System.getProperty("user.home");
        try {
            System.setProperty("user.home", home.toString());
            return new Settings(new VisklyProperties(
                    Path.of("model.bin"), "pl", 0,
                    new VisklyProperties.Hotkey("RIGHT_COMMAND"),
                    new VisklyProperties.Audio(16_000, 60, 300),
                    new VisklyProperties.Inject(true, 40, 200),
                    new VisklyProperties.Ui(40),
                    new VisklyProperties.Asr(true, 96, false)));
        } finally {
            System.setProperty("user.home", real);
        }
    }

    private static void say(HistoryStore history, String text) {
        history.onTranscript(new SessionEvents.TranscriptReady(text, 400, 1800));
    }

    private static List<String> texts(List<Dictation> rows) {
        return rows.stream().map(Dictation::text).toList();
    }

    private String fileBytes() throws IOException {
        return new String(Files.readAllBytes(db), StandardCharsets.ISO_8859_1);
    }

    @Test
    void deletingEverythingLeavesNoTextInTheFile() throws IOException {
        HistoryStore history = new HistoryStore(settings, db);
        String secret = "the account number is 7719 3342";

        say(history, secret);
        assertThat(history.recent(10)).hasSize(1);

        history.clear();
        assertThat(history.recent(10)).isEmpty();
        history.destroy();
        // The point of the test: SQLite used to keep deleted rows in free pages, readable by
        // anyone who opened the file with a text editor.
        assertThat(fileBytes()).doesNotContain("7719 3342");
    }

    @Test
    void deletingOneDictationLeavesTheOthersAndNoTraceOfItInTheFile() throws IOException {
        HistoryStore history = new HistoryStore(settings, db, clock);
        say(history, "keep this one");
        clock.advance(Duration.ofSeconds(1));
        say(history, "the door code is 4471 9902");
        clock.advance(Duration.ofSeconds(1));
        say(history, "and this one");
        long doomed = history.recent(10).get(1).id();

        assertThat(history.delete(doomed)).isTrue();

        assertThat(texts(history.recent(10))).containsExactly("and this one", "keep this one");
        assertThat(history.count()).isEqualTo(2);
        assertThat(history.delete(doomed)).as("already gone").isFalse();
        history.destroy();
        assertThat(fileBytes()).doesNotContain("4471 9902").contains("keep this one");
    }

    @Test
    void searchIgnoresCaseIncludingLettersOutsideAscii() {
        HistoryStore history = new HistoryStore(settings, db, clock);
        say(history, "Jutro jadę do Łodzi, wracam w piątek");
        clock.advance(Duration.ofSeconds(1));
        say(history, "Call the dentist");
        clock.advance(Duration.ofSeconds(1));
        say(history, "ŻÓŁW is the Polish word for a turtle");

        assertThat(texts(history.search("łodzi", 10))).containsExactly("Jutro jadę do Łodzi, wracam w piątek");
        assertThat(texts(history.search("DENTIST", 10))).containsExactly("Call the dentist");
        assertThat(texts(history.search("żółw", 10))).containsExactly("ŻÓŁW is the Polish word for a turtle");
        assertThat(history.search("nothing like it", 10)).isEmpty();
    }

    @Test
    void searchTakesWildcardsAndTheEscapeCharacterLiterally() {
        HistoryStore history = new HistoryStore(settings, db, clock);
        say(history, "growth was 100% this year");
        say(history, "growth was 1000 this year");
        say(history, "the file is called snake_case.txt");
        say(history, "the file is called snakeXcase.txt");
        say(history, "the path is C:\\temp\\%done");
        say(history, "the path is C:/temp/anything done");
        say(history, "it's a quote ' and a semicolon; DROP TABLE dictation");

        assertThat(texts(history.search("100%", 10))).containsExactly("growth was 100% this year");
        assertThat(texts(history.search("snake_case", 10))).containsExactly("the file is called snake_case.txt");
        assertThat(texts(history.search("\\temp\\%", 10))).containsExactly("the path is C:\\temp\\%done");
        assertThat(texts(history.search("%", 10))).hasSize(2);
        assertThat(texts(history.search("_", 10))).containsExactly("the file is called snake_case.txt");
        assertThat(texts(history.search("' and a semicolon; DROP TABLE", 10))).hasSize(1);
        assertThat(history.count()).as("the table is still there").isEqualTo(7);
    }

    @Test
    void theLikePatternEscapesTheEscapeCharacterFirst() {
        assertThat(HistoryStore.likePattern("plain")).isEqualTo("%plain%");
        assertThat(HistoryStore.likePattern("50%_\\")).isEqualTo("%50\\%\\_\\\\%");
    }

    @Test
    void searchIsNewestFirstLimitedAndBlankMeansEverything() {
        HistoryStore history = new HistoryStore(settings, db, clock);
        for (int i = 0; i < 30; i++) {
            say(history, "note " + i);
            clock.advance(Duration.ofSeconds(1));
        }

        assertThat(texts(history.search("note", 3))).containsExactly("note 29", "note 28", "note 27");
        assertThat(texts(history.search("   ", 2))).containsExactly("note 29", "note 28");
        assertThat(texts(history.search(null, 1))).containsExactly("note 29");
    }

    @Test
    void forEachHandsOverEveryRowOldestFirst() throws IOException {
        HistoryStore history = new HistoryStore(settings, db, clock);
        for (int i = 0; i < 5; i++) {
            say(history, "note " + i);
            clock.advance(Duration.ofMinutes(1));
        }
        List<String> seen = new ArrayList<>();

        history.forEach(dictation -> seen.add(dictation.text()));

        assertThat(seen).containsExactly("note 0", "note 1", "note 2", "note 3", "note 4");
    }

    @Test
    void forEachReadsInPagesWithoutRepeatingOrSkippingARow() throws IOException {
        HistoryStore history = new HistoryStore(settings, db, clock);
        // Several rows in the same millisecond, as a fixed clock gives: the order within
        // it is the order of the ids, and a page may end in the middle of it.
        for (int i = 0; i < 11; i++) {
            say(history, "note " + i);
            if (i % 4 == 3) {
                clock.advance(Duration.ofMinutes(1));
            }
        }
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            expected.add("note " + i);
        }

        for (int pageSize : new int[] {1, 3, 4, 11, 12}) {
            List<String> seen = new ArrayList<>();
            history.forEach(dictation -> seen.add(dictation.text()), pageSize);
            assertThat(seen).as("pages of %d", pageSize).isEqualTo(expected);
        }
    }

    @Test
    void aRowDeletedDuringAnExportDoesNotThrowTheRestOff() throws IOException {
        HistoryStore history = new HistoryStore(settings, db, clock);
        for (int i = 0; i < 6; i++) {
            say(history, "note " + i);
            clock.advance(Duration.ofMinutes(1));
        }
        List<Dictation> rows = history.recent(10).reversed();
        List<String> seen = new ArrayList<>();

        history.forEach(dictation -> {
            seen.add(dictation.text());
            if (seen.size() == 2) {
                history.delete(rows.get(1).id()); // the last row of the page just read
                history.delete(rows.get(4).id()); // and one still to come
            }
        }, 2);

        assertThat(seen).containsExactly("note 0", "note 1", "note 2", "note 3", "note 5");
    }

    @Test
    void anExportDoesNotHoldTheStoreWhileItsRowsAreBeingWritten() throws Exception {
        HistoryStore history = new HistoryStore(settings, db, clock);
        for (int i = 0; i < 4; i++) {
            say(history, "note " + i);
            clock.advance(Duration.ofMinutes(1));
        }
        List<String> seen = new ArrayList<>();
        List<Boolean> locked = new ArrayList<>();

        history.forEach(dictation -> {
            seen.add(dictation.text());
            // Where the export writes its file. A dictation that finishes now is recorded
            // by another thread, which must not have to wait for the disk.
            locked.add(Thread.holdsLock(history));
            if (seen.size() == 1) {
                Thread other = Thread.ofPlatform().start(() -> say(history, "said during the export"));
                try {
                    other.join(5_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                assertThat(other.isAlive()).as("the insert went through while the export was writing").isFalse();
            }
        });

        assertThat(locked).containsOnly(false);
        assertThat(seen).startsWith("note 0", "note 1", "note 2", "note 3").doesNotHaveDuplicates();
        assertThat(history.count()).isEqualTo(5);
    }

    @Test
    void withoutARetentionNothingIsEverRemoved() {
        HistoryStore history = new HistoryStore(settings, db, clock);
        say(history, "ancient");
        clock.advance(Duration.ofDays(4000));
        say(history, "today");

        assertThat(texts(history.recent(10))).containsExactly("today", "ancient");
    }

    @Test
    void rowsOlderThanTheRetentionGoAtStartup() throws IOException {
        HistoryStore first = new HistoryStore(settings, db, clock);
        say(first, "the old PIN was 5521 0098");
        clock.advance(Duration.ofDays(20));
        say(first, "ten days before the restart");
        first.destroy();
        clock.advance(Duration.ofDays(10).plusMinutes(1));
        settings.historyRetentionDays(30);

        HistoryStore reopened = new HistoryStore(settings, db, clock);

        assertThat(texts(reopened.recent(10))).containsExactly("ten days before the restart");
        reopened.destroy();
        assertThat(fileBytes()).as("pruned with secure_delete").doesNotContain("5521 0098");
    }

    @Test
    void rowsOlderThanTheRetentionGoAfterAnInsertButAtMostOnceAnHour() {
        settings.historyRetentionDays(7);
        HistoryStore history = new HistoryStore(settings, db, clock);
        say(history, "first");

        // Seven days and a minute later the first row is too old, but the last look was at
        // startup, so the look happens: more than an hour has passed.
        clock.advance(Duration.ofDays(7).plusMinutes(1));
        say(history, "second");
        assertThat(texts(history.recent(10))).containsExactly("second");

        // Within the hour nothing is looked at again, however old a row has become. Rows are
        // backdated here because nothing real ages a week in forty minutes.
        backdate("second", Duration.ofDays(30));
        clock.advance(Duration.ofMinutes(40));
        say(history, "third");
        assertThat(texts(history.recent(10))).containsExactly("third", "second");

        clock.advance(Duration.ofMinutes(21));
        say(history, "fourth");
        assertThat(texts(history.recent(10))).containsExactly("fourth", "third");
    }

    @Test
    void aRetentionSavedInTheSettingsAppliesAtOnce() {
        HistoryStore history = new HistoryStore(settings, db, clock);
        say(history, "old");
        clock.advance(Duration.ofDays(90));
        say(history, "new");

        settings.historyRetentionDays(30);
        settings.save();

        assertThat(texts(history.recent(10))).containsExactly("new");
    }

    @Test
    void retentionStillAppliesWithHistorySwitchedOff() {
        HistoryStore first = new HistoryStore(settings, db, clock);
        say(first, "old");
        first.destroy();
        settings.historyEnabled(false);
        settings.historyRetentionDays(1);
        clock.advance(Duration.ofDays(2));

        HistoryStore reopened = new HistoryStore(settings, db, clock);

        assertThat(reopened.count()).isZero();
    }

    @Test
    void aFileFromAnEarlierVersionOpensAndKeepsItsRows() throws SQLException {
        // The table as 0.1.1 created it. Nothing was added to it since, on purpose (see the
        // class comment on the raw transcript), and this is what holds that to be true: the
        // day a column is added, this file has to be migrated in place.
        try (Connection old = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement s = old.createStatement()) {
            s.executeUpdate("""
                    CREATE TABLE dictation (
                      id           INTEGER PRIMARY KEY AUTOINCREMENT,
                      at           INTEGER NOT NULL,
                      text         TEXT    NOT NULL,
                      audio_millis INTEGER NOT NULL,
                      asr_millis   INTEGER NOT NULL
                    )""");
            s.executeUpdate("CREATE INDEX dictation_at ON dictation (at DESC)");
            s.executeUpdate("INSERT INTO dictation (at, text, audio_millis, asr_millis) VALUES ("
                    + clock.millis() + ", 'from the old version', 1500, 300)");
        }

        HistoryStore history = new HistoryStore(settings, db, clock);
        clock.advance(Duration.ofSeconds(1));
        say(history, "from this one");

        assertThat(texts(history.recent(10))).containsExactly("from this one", "from the old version");
        assertThat(texts(history.search("OLD VERSION", 10))).containsExactly("from the old version");
    }

    private void backdate(String text, Duration by) {
        try (Connection direct = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement s = direct.createStatement()) {
            s.executeUpdate("UPDATE dictation SET at = at - " + by.toMillis()
                    + " WHERE text = '" + text + "'");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A clock that moves only when the test says so. */
    static final class MovableClock extends Clock {

        private Instant now;

        MovableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
