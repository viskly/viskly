// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.history;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sqlite.Function;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.viskly.session.SessionEvents;
import com.viskly.settings.Settings;

/**
 * Keeps finished dictations in a SQLite file next to the model.
 *
 * <p>Plain JDBC rather than a persistence framework: there is one table, a handful of
 * queries and no relationships, and the alternative would pull a mapping layer and its startup cost
 * into an application whose whole point is being ready before the user finishes pressing
 * a key.
 *
 * <p>Writes happen on the transcription thread, after the listener that pastes: the text is
 * already in the user's window by the time this runs, so a slow disk delays nothing they
 * can see.
 *
 * <p>Only the delivered text is kept. {@code TranscriptReady.raw()}, what the model said
 * before the dictionary and the clean-up, is deliberately not: it would be a second copy of
 * everything the user dictated, nothing in the interface reads it, and this file is already
 * the most sensitive thing the application owns.
 *
 * <p>Every method that touches the connection is synchronized. The transcription thread
 * inserts, the settings window reads on the event thread, and searches and exports run on
 * threads of their own; one connection serves them all, one at a time.
 */
@Component
public class HistoryStore implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(HistoryStore.class);

    /** Pruning scans the table, and nothing gets a day older in less than this. */
    private static final Duration PRUNE_EVERY = Duration.ofHours(1);

    /** LIKE's escape character; see {@link #likePattern}. */
    private static final char ESCAPE = '\\';

    private static final String COLUMNS = "id, at, text, audio_millis, asr_millis";

    /** Rows read under the lock at a time by {@link #forEach}: a few hundred kilobytes of text. */
    private static final int EXPORT_PAGE = 500;

    /** Told about every row of {@link #forEach}; may fail, since it usually writes a file. */
    @FunctionalInterface
    public interface RowSink {
        void accept(Dictation dictation) throws IOException;
    }

    private final Settings settings;
    private final Path file;
    private final Clock clock;
    private Connection connection;
    /** False when the folding function could not be registered; LIKE then folds ASCII only. */
    private boolean folds;
    private Instant prunedAt;
    private int prunedForDays = -1;

    // Marked because of the second constructor, which tests use: with two and no marker,
    // Spring looks for a no-argument one and fails the whole startup without it.
    @Autowired
    public HistoryStore(Settings settings) {
        this(settings, Path.of(System.getProperty("user.home"), ".viskly", "history.db"));
    }

    HistoryStore(Settings settings, Path file) {
        this(settings, file, Clock.systemUTC());
    }

    /** The clock is a seam: retention is about days, and a test cannot wait for one. */
    HistoryStore(Settings settings, Path file, Clock clock) {
        this.settings = settings;
        this.file = file;
        this.clock = clock;
        open();
        pruneIfDue();
        // A retention shortened in the settings applies when it is saved, not an hour or
        // a restart later: someone who has just chosen "30 days" expects it to be true.
        settings.onChange(changed -> pruneIfDue());
    }

    private void open() {
        try {
            Files.createDirectories(file.getParent());
            connection = DriverManager.getConnection("jdbc:sqlite:" + file);
            try (Statement s = connection.createStatement()) {
                // SQLite only marks deleted rows as free space, so "Delete everything" left
                // every dictation readable in the file's bytes. With this, freed pages are
                // overwritten with zeros; clear() also vacuums the file.
                s.execute("PRAGMA secure_delete = ON");
                s.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS dictation (
                          id           INTEGER PRIMARY KEY AUTOINCREMENT,
                          at           INTEGER NOT NULL,
                          text         TEXT    NOT NULL,
                          audio_millis INTEGER NOT NULL,
                          asr_millis   INTEGER NOT NULL
                        )""");
                s.executeUpdate("CREATE INDEX IF NOT EXISTS dictation_at ON dictation (at DESC)");
            }
            registerFold();
            log.info("History at {}", file);
        } catch (Exception e) {
            log.error("Could not open the history database — dictations will not be kept", e);
            connection = null;
        }
    }

    /**
     * SQLite's LIKE and lower() fold the 26 ASCII letters and nothing else, so a search for
     * "łódź" would not find "Łódź", in an application whose default language is Polish.
     * This gives SQL the JVM's folding instead; the search applies it to both sides.
     */
    private void registerFold() {
        try {
            Function.create(connection, "viskly_fold", new Function() {
                @Override
                protected void xFunc() throws SQLException {
                    String value = value_text(0);
                    result(value == null ? null : fold(value));
                }
            }, 1, Function.FLAG_DETERMINISTIC);
            folds = true;
        } catch (SQLException | RuntimeException e) {
            log.warn("Could not register the case folding, search will ignore case for "
                    + "unaccented letters only", e);
        }
    }

    private static String fold(String text) {
        return text.toLowerCase(Locale.ROOT);
    }

    @EventListener
    public synchronized void onTranscript(SessionEvents.TranscriptReady event) {
        if (connection == null || !settings.historyEnabled()) {
            return;
        }
        try (PreparedStatement s = connection.prepareStatement(
                "INSERT INTO dictation (at, text, audio_millis, asr_millis) VALUES (?, ?, ?, ?)")) {
            s.setLong(1, clock.millis());
            s.setString(2, event.text());
            s.setInt(3, event.audioMillis());
            s.setInt(4, event.asrMillis());
            s.executeUpdate();
        } catch (SQLException e) {
            log.warn("Could not record the dictation", e);
        }
        pruneIfDue();
    }

    public synchronized List<Dictation> recent(int limit) {
        List<Dictation> out = new ArrayList<>();
        if (connection == null) {
            return out;
        }
        try (PreparedStatement s = connection.prepareStatement(
                "SELECT " + COLUMNS + " FROM dictation ORDER BY at DESC, id DESC LIMIT ?")) {
            s.setInt(1, limit);
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    out.add(row(rs));
                }
            }
        } catch (SQLException e) {
            log.warn("Could not read the history", e);
        }
        return out;
    }

    /**
     * The newest dictations containing {@code query}, ignoring case. A blank query is no
     * filter at all, which is what an emptied search field means.
     *
     * <p>The limit is not optional: this is typed into, so it runs on every pause between
     * keystrokes, and "e" matches nearly every row there is.
     */
    public synchronized List<Dictation> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return recent(limit);
        }
        List<Dictation> out = new ArrayList<>();
        if (connection == null) {
            return out;
        }
        String column = folds ? "viskly_fold(text)" : "text";
        try (PreparedStatement s = connection.prepareStatement(
                "SELECT " + COLUMNS + " FROM dictation WHERE " + column
                        + " LIKE ? ESCAPE '" + ESCAPE + "' ORDER BY at DESC, id DESC LIMIT ?")) {
            s.setString(1, likePattern(fold(query.strip())));
            s.setInt(2, limit);
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    out.add(row(rs));
                }
            }
        } catch (SQLException e) {
            log.warn("Could not search the history", e);
        }
        return out;
    }

    /**
     * What the user typed, as a LIKE pattern that matches it literally anywhere in the text.
     * Unescaped, "100%" would match every row containing "100" and "_" any single
     * character; the escape character itself has to be escaped first, or a typed backslash
     * would swallow the wildcard that follows it.
     */
    static String likePattern(String query) {
        StringBuilder pattern = new StringBuilder(query.length() + 8).append('%');
        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            if (c == ESCAPE || c == '%' || c == '_') {
                pattern.append(ESCAPE);
            }
            pattern.append(c);
        }
        return pattern.append('%').toString();
    }

    /** How many dictations are kept, which is more than any list of them shows. */
    public synchronized int count() {
        if (connection == null) {
            return 0;
        }
        try (Statement s = connection.createStatement();
                ResultSet rs = s.executeQuery("SELECT count(*) FROM dictation")) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            log.warn("Could not count the history", e);
            return 0;
        }
    }

    /**
     * Every dictation, oldest first, a page at a time: an export of years of dictation
     * should not have to fit in memory first.
     *
     * <p>The store is locked only while a page is read, never while the sink has a row. It
     * used to be locked from the first row to the last, file writes included, and a
     * dictation that finished during an export to a slow disk waited for it on the
     * transcription thread, with the list in the window waiting behind that. Each page
     * starts after the last row of the one before, so rows are neither repeated nor
     * skipped whatever is inserted or deleted in between; a dictation recorded during the
     * export is in it if its turn had not passed yet.
     *
     * @throws IOException from the sink, or when the history cannot be read
     */
    public void forEach(RowSink sink) throws IOException {
        forEach(sink, EXPORT_PAGE);
    }

    void forEach(RowSink sink, int pageSize) throws IOException {
        long at = Long.MIN_VALUE;
        long id = Long.MIN_VALUE;
        while (true) {
            List<Dictation> page = pageAfter(at, id, pageSize);
            for (Dictation dictation : page) {
                sink.accept(dictation);
            }
            if (page.size() < pageSize) {
                return;
            }
            at = page.getLast().at().toEpochMilli();
            id = page.getLast().id();
        }
    }

    /** The rows that follow (at, id) in the order of an export. */
    private synchronized List<Dictation> pageAfter(long at, long id, int limit) throws IOException {
        if (connection == null) {
            throw new IOException("The history database is not open");
        }
        List<Dictation> page = new ArrayList<>(limit);
        try (PreparedStatement s = connection.prepareStatement(
                "SELECT " + COLUMNS + " FROM dictation WHERE at > ? OR (at = ? AND id > ?)"
                        + " ORDER BY at ASC, id ASC LIMIT ?")) {
            s.setLong(1, at);
            s.setLong(2, at);
            s.setLong(3, id);
            s.setInt(4, limit);
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    page.add(row(rs));
                }
            }
        } catch (SQLException e) {
            throw new IOException("Could not read the history", e);
        }
        return page;
    }

    private static Dictation row(ResultSet rs) throws SQLException {
        return new Dictation(
                rs.getLong("id"),
                Instant.ofEpochMilli(rs.getLong("at")),
                rs.getString("text"),
                rs.getInt("audio_millis"),
                rs.getInt("asr_millis"));
    }

    /**
     * Removes one dictation. With secure_delete on, the freed bytes are overwritten with
     * zeros, the same as when everything goes.
     *
     * @return whether there was such a dictation
     */
    public synchronized boolean delete(long id) {
        if (connection == null) {
            return false;
        }
        try (PreparedStatement s = connection.prepareStatement("DELETE FROM dictation WHERE id = ?")) {
            s.setLong(1, id);
            return s.executeUpdate() > 0;
        } catch (SQLException e) {
            log.warn("Could not delete the dictation", e);
            return false;
        }
    }

    /**
     * Removes what is older than the retention in the settings, at startup, when the
     * setting is saved, and after an insert if an hour has passed since the last look.
     * Zero days keeps everything.
     *
     * <p>It runs with history switched off as well: turning the setting off stops new rows,
     * and the old ones should still age out as the user was told they would.
     */
    private synchronized void pruneIfDue() {
        int days = settings.historyRetentionDays();
        Instant now = clock.instant();
        boolean due = prunedAt == null || days != prunedForDays
                || !now.isBefore(prunedAt.plus(PRUNE_EVERY));
        if (!due) {
            return;
        }
        prunedAt = now;
        prunedForDays = days;
        if (days > 0) {
            int gone = pruneOlderThan(now.minus(Duration.ofDays(days)));
            if (gone > 0) {
                log.info("History: {} dictations older than {} days removed", gone, days);
            }
        }
    }

    /** @return how many dictations were removed; they are zeroed in the file, see {@link #delete} */
    public synchronized int pruneOlderThan(Instant cutoff) {
        if (connection == null) {
            return 0;
        }
        try (PreparedStatement s = connection.prepareStatement("DELETE FROM dictation WHERE at < ?")) {
            s.setLong(1, cutoff.toEpochMilli());
            return s.executeUpdate();
        } catch (SQLException e) {
            log.warn("Could not prune the history", e);
            return 0;
        }
    }

    /** Deleting has to be possible: this file holds everything the user has ever dictated. */
    public synchronized void clear() {
        if (connection == null) {
            return;
        }
        try (Statement s = connection.createStatement()) {
            s.executeUpdate("DELETE FROM dictation");
            // Rebuilds the file without the freed pages, and drops rows deleted before
            // secure_delete was switched on, in files created by earlier versions.
            s.execute("VACUUM");
            log.info("History cleared");
        } catch (SQLException e) {
            log.warn("Could not clear the history", e);
        }
    }

    public Path file() {
        return file;
    }

    @Override
    public synchronized void destroy() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                log.debug("Error closing the history database", e);
            }
        }
    }
}
