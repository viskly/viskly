// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.history;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Writes the whole history to a file the user chose: the way out for someone who wants
 * their dictations somewhere other than a SQLite file, or wants them before deleting them.
 *
 * <p>Two formats, picked by the name the user gave the file. Markdown is for reading, JSON
 * Lines for feeding to something else. The JSON is written by hand: it is five fields, and
 * the alternative was the application's first JSON library.
 *
 * <p>Rows go from the database to the file one at a time, and the file is written beside
 * its destination and moved over it at the end, so neither a long history nor a full disk
 * leaves half an export under the name the user asked for.
 */
public final class HistoryExport {

    public enum Format {
        MARKDOWN(".md"),
        JSON_LINES(".jsonl");

        private final String extension;

        Format(String extension) {
            this.extension = extension;
        }

        public String extension() {
            return extension;
        }
    }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private HistoryExport() {
    }

    /** JSON Lines when the name ends in .jsonl; anything else is Markdown. */
    public static Format formatOf(Path target) {
        String name = target.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(Format.JSON_LINES.extension()) ? Format.JSON_LINES : Format.MARKDOWN;
    }

    /**
     * The path that will actually be written: a name with neither extension gets .md, so
     * the file opens in something that can show it.
     */
    public static Path withExtension(Path target) {
        String name = target.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(Format.MARKDOWN.extension()) || name.endsWith(Format.JSON_LINES.extension())) {
            return target;
        }
        return target.resolveSibling(target.getFileName() + Format.MARKDOWN.extension());
    }

    /**
     * @param zone the time zone the Markdown days and times are written in; the JSON carries
     *             instants and ignores it
     * @return how many dictations were written
     * @throws IOException with nothing left at {@code target} that was not there before
     */
    public static int write(HistoryStore history, Path target, ZoneId zone) throws IOException {
        Format format = formatOf(target);
        Path part = target.resolveSibling(target.getFileName() + ".part");
        int[] written = {0};
        try {
            create(part);
            try (BufferedWriter out = Files.newBufferedWriter(part, StandardCharsets.UTF_8)) {
                if (format == Format.MARKDOWN) {
                    out.write("# Viskly dictations\n");
                }
                LocalDate[] day = {null};
                history.forEach(dictation -> {
                    if (format == Format.JSON_LINES) {
                        jsonLine(out, dictation);
                    } else {
                        day[0] = markdownEntry(out, dictation, zone, day[0]);
                    }
                    written[0]++;
                });
            }
            try {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                // Some network volumes. A plain move still never shows a half-written file
                // under the final name for longer than the rename takes.
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(part);
        }
        return written[0];
    }

    /**
     * Owner-only from the first byte. The export is everything the user ever dictated, and
     * it is about to sit in Documents or on the Desktop, outside the private ~/.viskly.
     */
    private static void create(Path part) throws IOException {
        Files.deleteIfExists(part);
        try {
            Files.createFile(part,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException e) {
            Files.createFile(part); // a file system with no POSIX modes
        }
    }

    /** @return the day this entry falls on, so the next one knows whether to start a new heading */
    private static LocalDate markdownEntry(Writer out, Dictation dictation, ZoneId zone,
                                           LocalDate previous) throws IOException {
        ZonedDateTime at = dictation.at().atZone(zone);
        LocalDate day = at.toLocalDate();
        if (!day.equals(previous)) {
            out.write("\n## " + DAY.format(day) + "\n");
        }
        out.write("\n**" + TIME.format(at) + "** ");
        out.write(markdownText(dictation.text()));
        out.write('\n');
        return day;
    }

    /**
     * A dictation can run over several lines, and a line of it can begin with the
     * characters Markdown reads as structure. Only "#" is defused: left alone, a dictated
     * line could pass for one of this file's own day headings. Everything else is the
     * user's text and stays as they said it.
     */
    static String markdownText(String text) {
        String[] lines = text.strip().split("\\R", -1);
        StringBuilder out = new StringBuilder(text.length() + 8);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                out.append('\n');
                if (lines[i].stripLeading().startsWith("#")) {
                    out.append('\\');
                }
            }
            out.append(lines[i]);
        }
        return out.toString();
    }

    private static void jsonLine(Writer out, Dictation dictation) throws IOException {
        out.write("{\"id\":" + dictation.id()
                + ",\"at\":" + jsonString(dictation.at().toString())
                + ",\"text\":" + jsonString(dictation.text())
                + ",\"audioMillis\":" + dictation.audioMillis()
                + ",\"asrMillis\":" + dictation.asrMillis() + "}\n");
    }

    /**
     * A JSON string literal, quotes included.
     *
     * <p>Beyond what the grammar demands (the quote, the backslash and everything below
     * U+0020), two more things are escaped. The line and paragraph separators are legal
     * inside a JSON string, but plenty of readers that split a file into lines split on
     * them, and one record per line is this format's only rule. A surrogate without its
     * partner cannot be encoded as UTF-8 at all: the encoder would write a question mark
     * and the export would differ from the history without saying so.
     *
     * <p>A proper surrogate pair, any character outside the Basic Multilingual Plane, goes
     * through as it is, and UTF-8 encodes it as one four-byte character.
     */
    static String jsonString(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (Character.isHighSurrogate(c) && i + 1 < value.length()
                            && Character.isLowSurrogate(value.charAt(i + 1))) {
                        out.append(c).append(value.charAt(++i));
                    } else if (c < 0x20 || c == 0x2028 || c == 0x2029 || Character.isSurrogate(c)) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
