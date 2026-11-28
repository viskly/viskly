// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.text.Dictionary;
import com.viskly.text.Snippets;

/**
 * The window's checks and the stores' own rules say the same thing.
 *
 * <p>{@link Entries} repeats rules that live in {@code Dictionary.add} and
 * {@code Snippets.add}, because those refuse without telling the caller. If one side
 * changes and the other does not, the window either refuses what would have been saved or
 * announces "added" for something that was dropped; this is where that shows.
 */
class EntriesAgreeWithTheStoresTest {

    @TempDir
    Path home;

    private String realHome;

    // The stores' public constructors look under user.home, as WiringTest also relies on.
    @BeforeEach
    void redirectHome() {
        realHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
    }

    @AfterEach
    void restoreHome() {
        System.setProperty("user.home", realHome);
    }

    @Test
    void theDictionaryAddsExactlyWhatTheWindowLetsThrough() {
        String[][] cases = {
                {"", "Viskly"}, {"wisely", "Viskly"}, {"", ""}, {"wisely", ""}, {"wisely", " \t "},
                {"", "#hashtag"}, {"#one", "number one"}, {"#same", "#same"}, {"c sharp", "C#"},
                {"hashtag", "#"}, {"two\twords", "two\nlines"}, {null, "Null heard"},
        };
        for (String[] entry : cases) {
            Dictionary dictionary = new Dictionary();
            dictionary.entries().forEach(dictionary::remove);

            dictionary.add(entry[0], entry[1]);

            assertThat(dictionary.entries().size() == 1)
                    .as("heard '%s', written '%s'", entry[0], entry[1])
                    .isEqualTo(Entries.dictionaryProblem(entry[0], entry[1]) == null);
        }
    }

    @Test
    void theSnippetsAddExactlyWhatTheWindowLetsThrough() {
        String[][] cases = {
                {"my address", "1 Main Street\nSpringfield"}, {"", "text"}, {"...", "text"},
                {" ?! ", "text"}, {"my address", ""}, {"my address", " \n\t"}, {"#sig", "text"},
                {"sig.", "Regards"}, {"two\nlines", "text"}, {null, "text"}, {"date", "{{date}}"},
        };
        for (String[] snippet : cases) {
            Snippets snippets = new Snippets();
            snippets.all().forEach(snippets::remove);

            snippets.add(snippet[0], snippet[1]);

            assertThat(snippets.all().size() == 1)
                    .as("trigger '%s', text '%s'", snippet[0], snippet[1])
                    .isEqualTo(Entries.snippetProblem(snippet[0], snippet[1]) == null);
        }
    }

    @Test
    void whatThePaneComparesAfterAddingIsWhatTheStoresKeep() {
        Dictionary dictionary = new Dictionary();
        dictionary.add(" heard\tas ", "  Written\nAs ");
        assertThat(dictionary.entries().getLast().written()).isEqualTo(Entries.oneLine("  Written\nAs "));

        Snippets snippets = new Snippets();
        snippets.add("  my\taddress ", "text");
        assertThat(snippets.all().getLast().trigger()).isEqualTo(Entries.oneLine("  my\taddress "));
    }
}
