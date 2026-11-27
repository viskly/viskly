// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.text;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Takes "um", "uh", "yyy" and the like out of a transcript, with the comma or the space
 * each one would leave behind.
 *
 * <p>Deliberately narrow. Only sounds that are never words are removed: "like", "well",
 * "no" and "znaczy" are fillers some of the time and plain words the rest, and telling
 * the two apart takes understanding the sentence, which nothing offline and deterministic
 * can do. A filler left in costs the user one glance; a real word taken out changes what
 * they said.
 */
final class FillerWords {

    // A filler has to stand alone. Letters, digits and marks on either side make it part
    // of a word; a hyphen or an apostrophe makes it part of "uh-huh" or "mm-hmm", which
    // are answers, not hesitation.
    private static final String NOT_AFTER_WORD = "(?<![\\p{L}\\p{M}\\p{N}_'’\\-])";
    private static final String NOT_BEFORE_WORD = "(?![\\p{L}\\p{M}\\p{N}_'’\\-])";

    /**
     * Drawn-out sounds no language spells a word with: yyy, eee, eeem, mmm, hmm. "mm" and
     * "ee" stay out on purpose, the first is millimetres.
     */
    private static final String DRAWN_OUT = "y{2,}m*|e{3,}m*|m{3,}|h+m{2,}";

    /** um, umm, uhm, uh, uhh, er, erm, hm. "err" is a verb and stays. */
    private static final String SHORT = "u+h*m+|u+h+|er+m+|er|h+m";

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Pattern DRAWN_OUT_ONLY =
            Pattern.compile(NOT_AFTER_WORD + "(?:" + DRAWN_OUT + ")" + NOT_BEFORE_WORD, FLAGS);
    private static final Pattern ALL =
            Pattern.compile(NOT_AFTER_WORD + "(?:" + DRAWN_OUT + "|" + SHORT + ")" + NOT_BEFORE_WORD, FLAGS);

    /** What stands before or after a filler, which decides how much goes with it. */
    private enum Edge { START, END, WORD, OPENING, COMMA, ELLIPSIS, STOP }

    private FillerWords() {
    }

    /**
     * @param language the language of the dictation; may be "auto" or null
     * @return the text without fillers; the very same text when it had none
     */
    static String remove(String text, String language) {
        Pattern fillers = shortOnesAreSafeIn(language) ? ALL : DRAWN_OUT_ONLY;
        String s = text;
        Matcher m = fillers.matcher(s);
        int from = 0;
        while (from <= s.length() && m.find(from)) {
            if (isAcronym(m.group())) {
                from = m.end();
                continue;
            }
            // One at a time, each on the result of the last: "Um, uh, I think" loses the
            // first, and the second is then a filler at the start of a sentence like any
            // other, capital letter included.
            StringBuilder out = new StringBuilder(s);
            from = cut(out, m.start(), m.end());
            s = out.toString();
            m = fillers.matcher(s);
        }
        return s;
    }

    /**
     * "um" is a preposition in German and an article in Portuguese, "er" is German for
     * "he". The short fillers are therefore removed only for the two languages this list
     * was written for, and for "auto", which is what someone mixing the two would choose.
     * Any other language gets the drawn-out sounds alone.
     */
    private static boolean shortOnesAreSafeIn(String language) {
        if (language == null || language.isBlank()) {
            return true;
        }
        String l = language.strip().toLowerCase(Locale.ROOT);
        return l.equals("auto") || l.startsWith("pl") || l.startsWith("en");
    }

    /** "the ER", "UM w Poznaniu": written in capitals it is a name, and the model meant it. */
    private static boolean isAcronym(String word) {
        return word.equals(word.toUpperCase(Locale.ROOT));
    }

    /**
     * Removes the filler at [start, end) and whatever punctuation it would orphan, closes
     * the gap, and hands the sentence its capital letter back if the filler was carrying it.
     *
     * @return where the text continues after the cut
     */
    private static int cut(StringBuilder s, int start, int end) {
        int left = start;
        while (left > 0 && isGap(s.charAt(left - 1))) {
            left--;
        }
        Edge before = before(s, left);
        Edge after = after(s, end);
        int punctuation = punctuationLength(s, end, after);
        boolean startsSentence = before == Edge.START || before == Edge.STOP;
        boolean carriedTheCapital = startsSentence && Character.isUpperCase(s.charAt(start));

        int cutFrom = start;
        int cutTo = end;
        switch (after) {
            case COMMA, ELLIPSIS -> {
                if (before == Edge.WORD) {
                    // "Well um, I think": the comma belongs to "Well" now.
                    cutFrom = left;
                } else {
                    // ", um," would leave two commas; "Um, I" a comma opening the sentence.
                    cutTo = end + punctuation;
                }
            }
            case STOP -> {
                switch (before) {
                    case COMMA -> cutFrom = left - 1;          // "So, uh." -> "So."
                    case WORD -> cutFrom = left;               // "so um." -> "so."
                    case OPENING -> { }
                    // The filler was a sentence of its own, or trailed off after an
                    // ellipsis: its full stop has nothing left to end.
                    default -> cutTo = end + punctuation;
                }
            }
            case END -> {
                if (before == Edge.COMMA) {
                    cutFrom = left - 1;                        // "I think so, um" -> "I think so"
                }
            }
            default -> { }
        }
        s.delete(cutFrom, cutTo);

        // Close the gap: the spaces on both sides of the cut become one, or none where the
        // text now starts, ends, or continues with punctuation that hugs the word before it.
        int a = cutFrom;
        while (a > 0 && isGap(s.charAt(a - 1))) {
            a--;
        }
        int b = cutFrom;
        while (b < s.length() && isGap(s.charAt(b))) {
            b++;
        }
        boolean hadGap = b > a;
        s.delete(a, b);
        int at = a;
        if (hadGap && a > 0 && a < s.length()
                && s.charAt(a - 1) != '\n' && s.charAt(a) != '\n' && !hugsTheWordBefore(s.charAt(a))) {
            s.insert(a, ' ');
            at = a + 1;
        }

        // Only when the filler had the capital: a transcript the model wrote in lower case
        // throughout stays in lower case.
        if (carriedTheCapital && at < s.length() && Character.isLowerCase(s.charAt(at))) {
            s.setCharAt(at, Character.toUpperCase(s.charAt(at)));
        }
        return at;
    }

    private static Edge before(CharSequence s, int left) {
        if (left == 0) {
            return Edge.START;
        }
        char c = s.charAt(left - 1);
        if (c == '\n') {
            return Edge.START;
        }
        if (c == ',') {
            return Edge.COMMA;
        }
        if (c == '…' || (c == '.' && left >= 2 && s.charAt(left - 2) == '.')) {
            return Edge.ELLIPSIS;
        }
        if (c == '.' || c == '!' || c == '?') {
            return Edge.STOP;
        }
        if (Character.isLetterOrDigit(c) || ")]}\"”'’%".indexOf(c) >= 0) {
            return Edge.WORD;
        }
        // An opening bracket or quote, a colon, a dash: nothing a comma could attach to.
        return Edge.OPENING;
    }

    private static Edge after(CharSequence s, int end) {
        if (end < s.length()) {
            char c = s.charAt(end);
            if (c == ',') {
                return Edge.COMMA;
            }
            if (c == '…' || (c == '.' && end + 1 < s.length() && s.charAt(end + 1) == '.')) {
                return Edge.ELLIPSIS;
            }
            if (c == '.' || c == '!' || c == '?') {
                return Edge.STOP;
            }
        }
        int next = end;
        while (next < s.length() && isGap(s.charAt(next))) {
            next++;
        }
        return next == s.length() || s.charAt(next) == '\n' ? Edge.END : Edge.WORD;
    }

    private static int punctuationLength(CharSequence s, int end, Edge after) {
        if (after == Edge.COMMA) {
            return 1;
        }
        if (after != Edge.ELLIPSIS && after != Edge.STOP) {
            return 0;
        }
        int to = end;
        while (to < s.length() && ".!?…".indexOf(s.charAt(to)) >= 0) {
            to++;
        }
        return to - end;
    }

    private static boolean isGap(char c) {
        return c == ' ' || c == '\t' || c == ' ';
    }

    private static boolean hugsTheWordBefore(char c) {
        return ",.!?…;:)]}".indexOf(c) >= 0;
    }
}
