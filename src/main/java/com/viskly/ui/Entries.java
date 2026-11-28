// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

/**
 * The checks the Dictionary and Snippets panes make before handing an entry over, and the
 * small pieces of text they show.
 *
 * <p>{@code Dictionary.add} and {@code Snippets.add} refuse some input by writing a line in
 * the log and returning. That is right for them and useless in a window: the user presses
 * Add, nothing appears in the list, and nothing says why. The same rules are applied here
 * first, so that the refusal comes with its reason. They have to stay in step with the two
 * classes; the panes also look at the result afterwards, so a rule that drifts shows up as
 * "could not be saved" and not as silence.
 */
final class Entries {

    private Entries() {
    }

    /**
     * @param heard   what the model writes; may be empty
     * @param written what should be in the text
     * @return why the entry cannot be added, or null when it can
     */
    static String dictionaryProblem(String heard, String written) {
        String from = oneLine(heard);
        String to = oneLine(written);
        if (to.isEmpty()) {
            return from.isEmpty()
                    ? "Not added: type the word or the name under Write as."
                    : "Not added: Write as is empty.";
        }
        // A rule is stored with what is heard first, a plain term by itself, and whichever
        // comes first on the line must not look like a comment.
        String first = from.isEmpty() || from.equals(to) ? to : from;
        if (first.startsWith("#")) {
            return "Not added: an entry cannot start with #, the file's comment mark.";
        }
        return null;
    }

    /** @return why the snippet cannot be added, or null when it can */
    static String snippetProblem(String trigger, String text) {
        String phrase = oneLine(trigger);
        // What is left once the punctuation a model adds is gone is what gets compared, so
        // a trigger of "..." could never be said.
        if (phrase.replaceAll("[\\s.,!?…]+$", "").isEmpty()) {
            return "Not added: the trigger needs at least one word.";
        }
        if (phrase.startsWith("#")) {
            return "Not added: a trigger cannot start with #, the file's comment mark.";
        }
        if (text == null || text.isBlank()) {
            return "Not added: there is no text to type.";
        }
        return null;
    }

    /** A field as the two stores keep it: tabs and line breaks become spaces. */
    static String oneLine(String field) {
        return field == null ? "" : field.replaceAll("[\\t\\r\\n]+", " ").strip();
    }

    /** A text of several lines on one, for a list that shows a line per snippet. */
    static String preview(String text) {
        return text.strip()
                .replaceAll("[ \\t]*\\R[ \\t]*", " ↵ ")
                .replaceAll("[ \\t]+", " ");
    }

    /**
     * "1 dictation", "1,234 dictations". Grouped, because the history is the one list here
     * that gets into the thousands.
     */
    static String count(int number, String one, String many) {
        return number == 1 ? "1 " + one : String.format("%,d %s", number, many);
    }
}
