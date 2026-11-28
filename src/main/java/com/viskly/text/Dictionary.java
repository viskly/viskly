// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.text;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The user's own vocabulary: names and terms the model does not know how to spell, kept in
 * {@code ~/.viskly/dictionary.tsv}.
 *
 * <p>It works twice. Before the model listens, {@link #hint()} tells it which words to
 * expect, which is what makes it hear "Viskly" at all. After it has answered,
 * {@link #apply} corrects what it still got wrong. Neither needs anything but string
 * matching, so the same recording always comes out the same.
 *
 * <p>Every entry is in the hint. Not every entry is used for the correction: a plain term
 * that could just as well be an ordinary word is left out of it, see
 * {@link Entry#correctsCase()}.
 *
 * <p>The file is plain text so that it can be edited, diffed and carried to another Mac
 * without this application.
 */
@Component
public class Dictionary {

    private static final Logger log = LoggerFactory.getLogger(Dictionary.class);

    /**
     * One line of the file. A plain term has an empty {@code heard}: "this is how it is
     * spelled". With both sides it is a rule: "the model writes this, I mean that".
     */
    public record Entry(String heard, String written) {

        public Entry {
            heard = heard == null ? "" : heard.strip();
            written = written == null ? "" : written.strip();
        }

        public boolean isTerm() {
            return heard.isEmpty();
        }

        /** A plain term shorter than this is too likely to be an ordinary word as well. */
        static final int UNMISTAKABLE_LETTERS = 5;

        /**
         * Whether {@link Dictionary#apply} may rewrite the transcript's spelling of this
         * entry to the stored one.
         *
         * <p>A rule always: it says in so many words what to replace with what. A plain
         * term only says how a word is spelled, and matching it in any case rewrote every
         * word that happens to be spelled the same: with the acronym "IT" in the
         * dictionary every "it" became "IT", and the same for "US", for the Polish "TO",
         * "ON" and "PO", for a product called "Word". So a plain term corrects the casing
         * only when it cannot reasonably be an ordinary word:
         * <ul>
         *   <li>it is more than one word ("New York"), or</li>
         *   <li>it has a capital somewhere other than at the start next to a small letter
         *       ("PostgreSQL", "iPhone", "iOS"): nobody writes an ordinary word that
         *       way, or</li>
         *   <li>it has at least {@link #UNMISTAKABLE_LETTERS} letters ("Viskly",
         *       "Kraków", "kubectl"). Short words are where the collisions are; this is
         *       a line drawn by the examples, not a law.</li>
         * </ul>
         * Anything else, "IT" or "Word", still reaches the model through the hint, which
         * is where an acronym is decided anyway. Whoever wants it forced writes a rule:
         * {@code it<TAB>IT}.
         */
        boolean correctsCase() {
            if (!isTerm()) {
                return true;
            }
            if (written.chars().anyMatch(Character::isWhitespace)) {
                return true;
            }
            int letters = 0;
            boolean lower = false;
            boolean innerUpper = false;
            for (int i = 0; i < written.length(); ) {
                int c = written.codePointAt(i);
                if (Character.isLetter(c)) {
                    letters++;
                    lower |= Character.isLowerCase(c);
                    innerUpper |= i > 0 && Character.isUpperCase(c);
                }
                i += Character.charCount(c);
            }
            return (lower && innerUpper) || letters >= UNMISTAKABLE_LETTERS;
        }

        /** What is looked for in the transcript. */
        String key() {
            return isTerm() ? written : heard;
        }

        String line() {
            return isTerm() ? written : heard + "\t" + written;
        }
    }

    /**
     * whisper.cpp gives the prompt at most 224 tokens, half of its text context, and
     * silently drops what does not fit. Polish runs at two to three characters per token,
     * so about 600 characters is what reliably arrives. A longer hint would also cost
     * time on every single dictation, since the prompt is decoded each time.
     */
    static final int HINT_LIMIT = 600;

    // Letters with their combining marks, digits and the underscore make a word. Spelled
    // out because the regex default of a word character is ASCII: with it, "ala" would be
    // found inside "skała" right after the "ł".
    private static final String NOT_AFTER_WORD = "(?<![\\p{L}\\p{M}\\p{N}_])";
    private static final String NOT_BEFORE_WORD = "(?![\\p{L}\\p{M}\\p{N}_])";

    private final TsvFile store;
    private List<Entry> entries = List.of();
    /** Every key as one alternative, group n + 1 belonging to {@code replacements[n]}. */
    private Pattern pattern;
    private List<String> replacements = List.of();

    // Marked because of the second constructor, which tests use: with two and no marker,
    // Spring cannot be relied on to pick this one.
    @Autowired
    public Dictionary() {
        this(Path.of(System.getProperty("user.home"), ".viskly", "dictionary.tsv"));
    }

    Dictionary(Path file) {
        this.store = new TsvFile(file,
                "# Viskly dictionary. Edited by the settings window; safe to edit by hand.",
                "# One entry per line, newest at the bottom. Either a word or a name as it should",
                "# be spelled, or what the model writes, a tab, and what you want in its place.",
                "# Lines starting with # are ignored.");
        refresh();
    }

    /** In the order of the file, which is the order they were added in. */
    public synchronized List<Entry> entries() {
        refresh();
        return entries;
    }

    /**
     * Adds an entry, replacing any that looks for the same words: two rules for one
     * phrase could not both apply, and the newer one is the one the user means.
     *
     * @param heard what the model writes; empty or null for a plain term
     */
    public synchronized void add(String heard, String written) {
        Entry entry = new Entry(oneLine(heard), oneLine(written));
        if (entry.heard().equals(entry.written())) {
            entry = new Entry("", entry.written());
        }
        if (entry.written().isEmpty()) {
            log.warn("Not adding a dictionary entry with nothing to write");
            return;
        }
        if (entry.line().startsWith("#")) {
            // It would be written, and then read back as a comment and silently lost.
            log.warn("Not adding a dictionary entry that starts with #, the file's comment mark");
            return;
        }
        refresh();
        String key = entry.key();
        List<String> next = new ArrayList<>();
        for (String line : store.lines()) {
            Entry existing = parse(line);
            if (existing == null || !existing.key().equalsIgnoreCase(key)) {
                next.add(line);
            }
        }
        next.add(entry.line());
        save(next);
    }

    public synchronized void remove(Entry entry) {
        refresh();
        List<String> next = new ArrayList<>();
        for (String line : store.lines()) {
            if (!entry.equals(parse(line))) {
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
     * The spellings the model should expect, as one line with the newest last.
     *
     * <p>The line is capped at {@link #HINT_LIMIT} and something has to give: the word
     * added this morning is the one being dictated today, so the newest entries are the
     * ones chosen. They go at the end because whisper.cpp keeps the tail of a prompt that
     * is still too long for it, so if the estimate behind the cap is ever off, what falls
     * out is the oldest of them.
     */
    public synchronized String hint() {
        refresh();
        Set<String> words = new LinkedHashSet<>();
        for (Entry entry : entries.reversed()) {
            words.add(entry.written());
        }
        List<String> chosen = new ArrayList<>();
        int length = 0;
        for (String word : words) {
            if (word.length() > HINT_LIMIT) {
                continue; // could never fit, and must not keep everything older out
            }
            int needed = (chosen.isEmpty() ? 0 : 2) + word.length();
            if (length + needed > HINT_LIMIT) {
                break;
            }
            chosen.add(word);
            length += needed;
        }
        return String.join(", ", chosen.reversed());
    }

    /**
     * Rewrites every whole-word occurrence of an entry, whatever its case, to the stored
     * spelling. Plain terms that could be ordinary words take no part; see
     * {@link Entry#correctsCase()}.
     *
     * <p>One pass over the text with all entries in a single pattern, never one pass per
     * entry: what a rule has written is behind the cursor and cannot be matched again, by
     * itself or by another rule. With "java" to "JavaScript" and "script" to "skrypt" in
     * the same file, a pass per entry would produce "Javaskrypt".
     */
    public synchronized String apply(String text) {
        refresh();
        if (pattern == null) {
            return text;
        }
        Matcher m = pattern.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length() + 16);
        int copied = 0;
        do {
            out.append(text, copied, m.start());
            String replacement = m.group();
            for (int i = 0; i < replacements.size(); i++) {
                if (m.start(i + 1) >= 0) {
                    replacement = replacements.get(i);
                    break;
                }
            }
            out.append(replacement);
            copied = m.end();
        } while (m.find());
        return out.append(text, copied, text.length()).toString();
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
        List<Entry> read = new ArrayList<>();
        List<String> lines = store.lines();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            Entry entry = parse(line);
            if (entry == null) {
                // The line number and not the line: the log is something people attach to
                // bug reports, and the dictionary is full of their clients' names.
                log.warn("Skipping line {} of {}: expected a term, or two fields separated by one tab",
                        i + 1, store.path());
            } else {
                read.add(entry);
            }
        }
        entries = List.copyOf(read);
        compile();
    }

    /** Null for a comment, a blank line, or a line that is neither a term nor a rule. */
    private static Entry parse(String raw) {
        String line = raw.strip();
        if (line.isEmpty() || line.startsWith("#")) {
            return null;
        }
        String[] fields = line.split("\t", -1);
        if (fields.length == 1) {
            return new Entry("", fields[0]);
        }
        if (fields.length == 2 && !fields[0].isBlank() && !fields[1].isBlank()) {
            return new Entry(fields[0], fields[1]);
        }
        return null;
    }

    private void compile() {
        List<Entry> entries = this.entries.stream().filter(Entry::correctsCase).toList();
        if (entries.isEmpty()) {
            pattern = null;
            replacements = List.of();
            return;
        }
        // Longest first, so that "whisper flow" is tried before "whisper" where both
        // start at the same word. Among equals the newer wins, which also settles two
        // hand-written lines for the same phrase.
        List<Entry> ordered = IntStream.range(0, entries.size()).boxed()
                .sorted(Comparator.<Integer>comparingInt(i -> entries.get(i).key().length()).reversed()
                        .thenComparing(Comparator.reverseOrder()))
                .map(entries::get)
                .toList();
        StringBuilder regex = new StringBuilder(NOT_AFTER_WORD).append("(?:");
        List<String> written = new ArrayList<>();
        for (Entry entry : ordered) {
            if (!written.isEmpty()) {
                regex.append('|');
            }
            regex.append('(').append(phrase(entry.key())).append(')');
            written.add(entry.written());
        }
        regex.append(')').append(NOT_BEFORE_WORD);
        pattern = Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        replacements = List.copyOf(written);
    }

    /** The words of a key, literally, with any run of whitespace allowed between them. */
    private static String phrase(String key) {
        StringBuilder regex = new StringBuilder();
        for (String word : key.split("\\s+")) {
            if (!regex.isEmpty()) {
                regex.append("\\s+");
            }
            regex.append(Pattern.quote(word));
        }
        return regex.toString();
    }

    /** A tab or a line break inside a field would turn one entry into something else. */
    private static String oneLine(String field) {
        return field == null ? "" : field.replaceAll("[\\t\\r\\n]+", " ").strip();
    }
}
