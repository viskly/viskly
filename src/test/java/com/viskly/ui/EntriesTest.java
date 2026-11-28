// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** What the Dictionary and Snippets panes refuse, and that they say why. */
class EntriesTest {

    // ---------- dictionary ----------

    @Test
    void aPlainTermAndARuleAreBothFine() {
        assertThat(Entries.dictionaryProblem("", "Viskly")).isNull();
        assertThat(Entries.dictionaryProblem(null, "Viskly")).isNull();
        assertThat(Entries.dictionaryProblem("wisely", "Viskly")).isNull();
    }

    @Test
    void nothingToWriteIsRefusedWithTheFieldNamed() {
        assertThat(Entries.dictionaryProblem("", "")).contains("Write as");
        assertThat(Entries.dictionaryProblem("wisely", "  ")).contains("Write as");
        assertThat(Entries.dictionaryProblem("wisely", "\t\n")).contains("Write as");
        assertThat(Entries.dictionaryProblem(null, null)).contains("Write as");
    }

    @Test
    void whatWouldBeReadBackAsACommentIsRefused() {
        assertThat(Entries.dictionaryProblem("", "#hashtag")).contains("#");
        assertThat(Entries.dictionaryProblem("#one", "number one")).contains("#");
        // Stored as the plain term "#same", which starts the line.
        assertThat(Entries.dictionaryProblem("#same", "#same")).contains("#");
    }

    @Test
    void aHashThatDoesNotStartTheLineIsFine() {
        assertThat(Entries.dictionaryProblem("c sharp", "C#")).isNull();
        assertThat(Entries.dictionaryProblem("hashtag", "#")).isNull();
    }

    // ---------- snippets ----------

    @Test
    void aTriggerAndATextAreFine() {
        assertThat(Entries.snippetProblem("my address", "1 Main Street\nSpringfield")).isNull();
    }

    @Test
    void aTriggerNobodyCouldSayIsRefused() {
        assertThat(Entries.snippetProblem("", "text")).contains("trigger");
        assertThat(Entries.snippetProblem("  ", "text")).contains("trigger");
        assertThat(Entries.snippetProblem("...", "text")).contains("trigger");
        assertThat(Entries.snippetProblem(null, "text")).contains("trigger");
    }

    @Test
    void aSnippetWithoutATextIsRefused() {
        assertThat(Entries.snippetProblem("my address", "")).contains("no text");
        assertThat(Entries.snippetProblem("my address", " \n ")).contains("no text");
        assertThat(Entries.snippetProblem("my address", null)).contains("no text");
    }

    @Test
    void aTriggerThatLooksLikeACommentIsRefused() {
        assertThat(Entries.snippetProblem("#sig", "text")).contains("#");
    }

    // ---------- text ----------

    @Test
    void aFieldIsOneLine() {
        assertThat(Entries.oneLine("  a\tb\r\nc  ")).isEqualTo("a b c");
        assertThat(Entries.oneLine(null)).isEmpty();
    }

    @Test
    void aTextOfSeveralLinesIsPreviewedOnOne() {
        assertThat(Entries.preview("1 Main Street\n  Springfield\r\nUSA\n"))
                .isEqualTo("1 Main Street ↵ Springfield ↵ USA");
        assertThat(Entries.preview("a\tb")).isEqualTo("a b");
    }

    @Test
    void counts() {
        assertThat(Entries.count(1, "entry", "entries")).isEqualTo("1 entry");
        assertThat(Entries.count(3, "entry", "entries")).isEqualTo("3 entries");
    }
}
