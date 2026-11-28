// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.text;

import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Short spoken phrases that stand for a longer text: say "my address" and the address is
 * typed. Kept in {@code ~/.viskly/snippets.tsv}.
 *
 * <p>A trigger counts only when it is everything that was said. Expanding it in the middle
 * of running speech would make ordinary sentences unpredictable: with a snippet called
 * "my address", nobody could dictate "send it to my address" any more, and the user would
 * have to remember every trigger while talking about something else. Holding the key,
 * saying the trigger and letting go is a gesture that cannot happen by accident.
 */
@Component
public class Snippets {

    private static final Logger log = LoggerFactory.getLogger(Snippets.class);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    /** A trigger and the text it stands for, with real line breaks and tabs in the text. */
    public record Snippet(String trigger, String text) {

        public Snippet {
            trigger = trigger == null ? "" : trigger.strip();
            text = text == null ? "" : text;
        }

        String line() {
            return trigger + "\t" + escape(text);
        }
    }

    private final TsvFile store;
    private final Clock clock;
    private List<Snippet> snippets = List.of();
    private Map<String, Snippet> byTrigger = Map.of();

    // Marked because of the second constructor, which tests use: with two and no marker,
    // Spring cannot be relied on to pick this one.
    @Autowired
    public Snippets() {
        this(Path.of(System.getProperty("user.home"), ".viskly", "snippets.tsv"), Clock.systemDefaultZone());
    }

    /** The clock is a parameter so that a test can say what today is. */
    Snippets(Path file, Clock clock) {
        this.store = new TsvFile(file,
                "# Viskly snippets. Edited by the settings window; safe to edit by hand.",
                "# One per line: what you say, a tab, and the text typed in its place.",
                "# In the text, \\n is a line break, \\t a tab and \\\\ a backslash;",
                "# {{date}} and {{time}} become the current date and time.",
                "# Lines starting with # are ignored.");
        this.clock = clock;
        refresh();
    }

    /** In the order of the file, which is the order they were added in. */
    public synchronized List<Snippet> all() {
        refresh();
        return snippets;
    }

    /** Adds a snippet, replacing any with the same trigger: only one could ever fire. */
    public synchronized void add(String trigger, String text) {
        Snippet snippet = new Snippet(trigger == null ? "" : trigger.replaceAll("[\\t\\r\\n]+", " "), text);
        String key = normalise(snippet.trigger());
        if (key.isEmpty() || snippet.text().isBlank()) {
            log.warn("Not adding a snippet without a trigger or without a text");
            return;
        }
        if (snippet.trigger().startsWith("#")) {
            // It would be written, and then read back as a comment and silently lost.
            log.warn("Not adding a snippet whose trigger starts with #, the file's comment mark");
            return;
        }
        refresh();
        List<String> next = new ArrayList<>();
        for (String line : store.lines()) {
            Snippet existing = parse(line);
            if (existing == null || !normalise(existing.trigger()).equals(key)) {
                next.add(line);
            }
        }
        next.add(snippet.line());
        save(next);
    }

    public synchronized void remove(Snippet snippet) {
        refresh();
        List<String> next = new ArrayList<>();
        for (String line : store.lines()) {
            if (!snippet.equals(parse(line))) {
                next.add(line);
            }
        }
        if (next.size() != store.lines().size()) {
            save(next);
        }
    }

    public Path file() {
        return store.path();
    }

    /**
     * The snippet's text if the transcript is one of the triggers and nothing else; empty
     * otherwise. Case, the space around it and the full stop the model likes to add do not
     * count: nobody says them.
     */
    public synchronized Optional<String> expand(String transcript) {
        refresh();
        if (transcript == null || byTrigger.isEmpty()) {
            return Optional.empty();
        }
        Snippet snippet = byTrigger.get(normalise(transcript));
        return snippet == null ? Optional.empty() : Optional.of(fill(snippet.text()));
    }

    /**
     * No {{clipboard}}: it would mean reading the pasteboard here, in a class that is
     * otherwise pure text, on a thread that is about to overwrite that same pasteboard to
     * paste. Anything unknown in braces is left as written.
     */
    private String fill(String text) {
        if (!text.contains("{{")) {
            return text;
        }
        return text
                .replace("{{date}}", LocalDate.now(clock).toString())
                .replace("{{time}}", LocalTime.now(clock).format(TIME));
    }

    private void save(List<String> lines) {
        if (store.write(lines)) {
            load();
        }
    }

    private void refresh() {
        if (store.refresh()) {
            load();
        }
    }

    private void load() {
        List<Snippet> read = new ArrayList<>();
        Map<String, Snippet> index = new HashMap<>();
        List<String> lines = store.lines();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.stripLeading().startsWith("#")) {
                continue;
            }
            Snippet snippet = parse(line);
            if (snippet == null) {
                // The line number and not the line: a snippet is often an address or a
                // signature, and the log gets attached to bug reports.
                log.warn("Skipping line {} of {}: expected a trigger, a tab and a text", i + 1, store.path());
            } else {
                read.add(snippet);
                index.put(normalise(snippet.trigger()), snippet); // a later line wins
            }
        }
        snippets = List.copyOf(read);
        byTrigger = Map.copyOf(index);
    }

    /** Null for a comment, a blank line, or a line without both a trigger and a text. */
    private static Snippet parse(String line) {
        if (line.isBlank() || line.stripLeading().startsWith("#")) {
            return null;
        }
        // Only the first tab separates: a text pasted in by hand may well contain more.
        int tab = line.indexOf('\t');
        if (tab < 0) {
            return null;
        }
        Snippet snippet = new Snippet(line.substring(0, tab), unescape(line.substring(tab + 1)));
        return normalise(snippet.trigger()).isEmpty() || snippet.text().isBlank() ? null : snippet;
    }

    /**
     * What is compared: lower case, single spaces, no punctuation at the end.
     *
     * <p>The end is found by walking back from it. As a regular expression anchored with
     * {@code $} it was tried again from every character of every run of dots and spaces
     * that was not at the end, which is quadratic: a model stuck on one token writes
     * exactly such a run, and 80,000 characters of it held the dictation for two minutes.
     */
    static String normalise(String spoken) {
        int end = spoken.length();
        while (end > 0 && trailing(spoken.charAt(end - 1))) {
            end--;
        }
        return spoken.substring(0, end).strip()
                .replaceAll("\\s+", " ")
                .toLowerCase(Locale.ROOT);
    }

    /** White space, and the marks a model ends a sentence with whether or not one was spoken. */
    private static boolean trailing(char c) {
        return Character.isWhitespace(c)
                || c == '.' || c == ',' || c == '!' || c == '?' || c == '…';
    }

    static String escape(String text) {
        return text.replace("\\", "\\\\")
                .replace("\r\n", "\\n")
                .replace("\n", "\\n")
                .replace("\r", "\\n")
                .replace("\t", "\\t");
    }

    /** A backslash before anything but n, t or another backslash is just a backslash. */
    static String unescape(String text) {
        if (text.indexOf('\\') < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            char next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
            if (c == '\\' && (next == 'n' || next == 't' || next == '\\')) {
                out.append(next == 'n' ? '\n' : next == 't' ? '\t' : '\\');
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
