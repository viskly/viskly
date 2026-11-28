// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;

import com.viskly.text.Dictionary;
import com.viskly.ui.theme.Card;
import com.viskly.ui.theme.Column;
import com.viskly.ui.theme.Field;
import com.viskly.ui.theme.FlatButton;
import com.viskly.ui.theme.Hint;
import com.viskly.ui.theme.Ink;
import com.viskly.ui.theme.Pane;
import com.viskly.ui.theme.Scroll;

/**
 * The Dictionary section: the user's own words, added and removed one at a time.
 *
 * <p>Until this existed the dictionary was a file to find and edit, which is fine for
 * whoever wrote it and invisible to everybody else. The file stays the source of truth and
 * is read again every time the section is shown, so an edit made in a text editor while
 * the window is open is not written over by the next Add.
 */
final class DictionaryPane {

    private final Dictionary dictionary;

    private final Pane pane = new Pane("Your own words", "Dictionary", Ink.AMBER);
    private final Field heardField = new Field().placeholder("what the model writes");
    private final Field writtenField = new Field().placeholder("what you mean");
    private static final String READY = "Return adds it. Leave Heard as empty for a plain name or term.";

    private final JLabel message = Parts.note(READY);
    private final JLabel count = Parts.note(" ");
    private final EntryList list = new EntryList("No entries yet.",
            "Add a name or a term the model keeps getting wrong, for example Viskly. "
                    + "Fill in Heard as only when it writes one particular thing in its place.");

    DictionaryPane(Dictionary dictionary) {
        this.dictionary = dictionary;

        Column column = new Column();
        column.row(new Hint("Teaches the model your names and jargon, and fixes what it keeps "
                + "getting wrong. Short words and acronyms are only suggested to the model; "
                + "a Heard as rule forces the replacement. Kept in ~/.viskly/dictionary.tsv, "
                + "on this machine only."), 0);
        column.row(form(), 16);
        column.row(count, 22);
        column.row(list, 10);
        column.row(Box.createVerticalGlue(), 0);
        pane.row(Scroll.of(column), 0);

        FlatButton reveal = new FlatButton("Show the file", FlatButton.Kind.GHOST,
                e -> Parts.reveal(dictionary.file()));
        JPanel footer = Parts.buttons(reveal);
        footer.add(Box.createHorizontalStrut(16));
        footer.add(Parts.note("Applies from the next dictation."));
        pane.row(footer, 20);
    }

    JComponent view() {
        return pane;
    }

    /** Called when the section comes into view. */
    void shown() {
        reload();
    }

    private JComponent form() {
        Card card = new Card(null).snug();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(BorderFactory.createEmptyBorder(16, 20, 12, 20));

        FlatButton add = new FlatButton("Add", FlatButton.Kind.PRIMARY, e -> add());
        // Enter in either field is the same as the button: the entry is two words long,
        // and reaching for the pointer after typing them is most of the work.
        heardField.addActionListener(e -> add());
        writtenField.addActionListener(e -> add());

        JPanel fields = new JPanel();
        fields.setOpaque(false);
        fields.setLayout(new BoxLayout(fields, BoxLayout.X_AXIS));
        fields.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        fields.add(Parts.labelled("Heard as (optional)", heardField));
        fields.add(Box.createHorizontalStrut(12));
        fields.add(Parts.labelled("Write as", writtenField));
        fields.add(Box.createHorizontalStrut(12));
        // An empty label over the button, so it sits level with the fields and not with
        // the names above them.
        fields.add(Parts.labelled(" ", add));

        card.add(fields);
        card.add(Box.createVerticalStrut(10));
        card.add(message);
        return card;
    }

    private void add() {
        String heard = heardField.getText();
        String written = writtenField.getText();
        String problem = Entries.dictionaryProblem(heard, written);
        if (problem != null) {
            say(problem, true);
            return;
        }
        String wanted = Entries.oneLine(written);
        int before = dictionary.entries().size();
        dictionary.add(heard, written);
        List<Dictionary.Entry> after = dictionary.entries();
        // The dictionary reports a failed write in the log only. The newest entry is
        // always the last line, so if it is not there, nothing was saved.
        if (after.isEmpty() || !after.getLast().written().equals(wanted)) {
            say("Could not save it. The reason is in ~/.viskly/viskly.log.", true);
            reload();
            return;
        }
        heardField.setText("");
        writtenField.setText("");
        writtenField.requestFocusInWindow();
        say(after.size() > before
                ? "Added " + wanted + "."
                : "Added " + wanted + ". It replaces the earlier entry for the same words.", false);
        reload();
    }

    private void remove(Dictionary.Entry entry) {
        dictionary.remove(entry);
        say("Removed " + entry.written() + ".", false);
        reload();
    }

    private void reload() {
        List<Dictionary.Entry> entries = dictionary.entries();
        List<EntryList.Line> lines = new ArrayList<>();
        // Newest first: the word added a moment ago is the one being looked for.
        for (Dictionary.Entry entry : entries.reversed()) {
            lines.add(entry.isTerm()
                    ? new EntryList.Line(entry.written(), null, false, () -> remove(entry))
                    : new EntryList.Line(entry.heard(), entry.written(), true, () -> remove(entry)));
        }
        list.show(lines);
        // Hidden rather than blank when there is nothing to count: a blank line is still
        // a line, and it pushed the empty state down the pane.
        count.setVisible(!lines.isEmpty());
        count.setText(entries.isEmpty() ? " "
                : Entries.count(entries.size(), "entry", "entries") + ", newest first");
    }

    private void say(String text, boolean problem) {
        message.setText(text);
        message.setForeground(problem ? Ink.ACCENT : Ink.FAINT);
    }
}
