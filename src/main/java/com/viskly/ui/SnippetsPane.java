// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

import com.viskly.text.Snippets;
import com.viskly.ui.theme.Ask;
import com.viskly.ui.theme.Card;
import com.viskly.ui.theme.Column;
import com.viskly.ui.theme.Field;
import com.viskly.ui.theme.FlatButton;
import com.viskly.ui.theme.Hint;
import com.viskly.ui.theme.Ink;
import com.viskly.ui.theme.Pane;
import com.viskly.ui.theme.Scroll;
import com.viskly.ui.theme.TextBox;

/**
 * The Snippets section: a phrase to say, and the text typed in its place.
 *
 * <p>Built like {@link DictionaryPane}, with one difference that follows from what is
 * stored. A dictionary entry is a word and is typed again in two seconds, so its cross
 * removes it at once. A snippet is an address or a signature somebody composed, so removing
 * one asks first.
 */
final class SnippetsPane {

    private static final String READY = "Command-Return in the text adds it.";

    private final Snippets snippets;

    private final Pane pane = new Pane("Say a phrase, get a text", "Snippets", Ink.AMBER);
    private final Field triggerField = new Field().placeholder("my address");
    private final TextBox textBox = new TextBox(3);
    private final JLabel message = Parts.note(READY);
    private final JLabel count = Parts.note(" ");
    private final EntryList list = new EntryList("No snippets yet.",
            "For example: say \"my address\" and get your street, postcode and city typed "
                    + "out, line breaks included.");

    SnippetsPane(Snippets snippets) {
        this.snippets = snippets;

        Column column = new Column();
        column.row(new Hint("A snippet fires only when its trigger is the whole dictation: "
                + "hold the shortcut, say it, let go. Said in the middle of a sentence it "
                + "stays as it is. Kept in ~/.viskly/snippets.tsv, on this machine only."), 0);
        column.row(form(), 16);
        column.row(new Hint("In the text, {{date}} and {{time}} become the current date and "
                + "time."), 10);
        column.row(count, 20);
        column.row(list, 10);
        column.row(Box.createVerticalGlue(), 0);
        pane.row(Scroll.of(column), 0);

        FlatButton reveal = new FlatButton("Show the file", FlatButton.Kind.GHOST,
                e -> Parts.reveal(snippets.file()));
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
        card.setBorder(BorderFactory.createEmptyBorder(16, 20, 14, 20));

        // Return in the trigger moves on to the text. It cannot add: the text is still
        // empty at that point, and Return inside the text has to stay a line break.
        triggerField.addActionListener(e -> textBox.area().requestFocusInWindow());
        KeyStroke commandReturn = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER,
                Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx());
        textBox.area().getInputMap().put(commandReturn, "add");
        textBox.area().getActionMap().put("add", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                add();
            }
        });

        FlatButton add = new FlatButton("Add", FlatButton.Kind.PRIMARY, e -> add());
        JPanel last = new JPanel();
        last.setOpaque(false);
        last.setLayout(new BoxLayout(last, BoxLayout.X_AXIS));
        last.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        // Free to shrink: a long refusal is cut with an ellipsis before it pushes the
        // button out of the card.
        message.setMinimumSize(new java.awt.Dimension(0, 18));
        last.add(message);
        last.add(Box.createHorizontalGlue());
        last.add(Box.createHorizontalStrut(12));
        last.add(add);

        card.add(Parts.labelled("When you say", triggerField));
        card.add(Box.createVerticalStrut(12));
        card.add(Parts.labelled("Type this", textBox));
        card.add(Box.createVerticalStrut(12));
        card.add(last);
        return card;
    }

    private void add() {
        String trigger = triggerField.getText();
        String text = textBox.getText();
        String problem = Entries.snippetProblem(trigger, text);
        if (problem != null) {
            say(problem, true);
            return;
        }
        String wanted = Entries.oneLine(trigger);
        int before = snippets.all().size();
        snippets.add(trigger, text);
        List<Snippets.Snippet> after = snippets.all();
        // A failed write is reported in the log only. The newest snippet is always the
        // last line, so if it is not there, nothing was saved.
        if (after.isEmpty() || !after.getLast().trigger().equals(wanted)) {
            say("Could not save it. The reason is in ~/.viskly/viskly.log.", true);
            reload();
            return;
        }
        triggerField.setText("");
        textBox.setText("");
        triggerField.requestFocusInWindow();
        say(after.size() > before
                ? "Added \"" + wanted + "\"."
                : "Added \"" + wanted + "\". It replaces the earlier snippet with that trigger.",
                false);
        reload();
    }

    private void remove(Snippets.Snippet snippet) {
        boolean confirmed = Ask.confirm(SwingUtilities.getWindowAncestor(pane),
                "Remove this snippet?",
                "\"" + snippet.trigger() + "\" and its text go, and there is no undo.",
                "Remove", true);
        if (confirmed) {
            snippets.remove(snippet);
            say("Removed \"" + snippet.trigger() + "\".", false);
            reload();
        }
    }

    private void reload() {
        List<Snippets.Snippet> all = snippets.all();
        List<EntryList.Line> lines = new ArrayList<>();
        for (Snippets.Snippet snippet : all.reversed()) {
            lines.add(new EntryList.Line(snippet.trigger(), Entries.preview(snippet.text()),
                    false, () -> remove(snippet)));
        }
        list.show(lines);
        // Hidden rather than blank when there is nothing to count: a blank line is still
        // a line, and it pushed the empty state down the pane.
        count.setVisible(!lines.isEmpty());
        count.setText(all.isEmpty() ? " "
                : Entries.count(all.size(), "snippet", "snippets") + ", newest first");
    }

    private void say(String text, boolean problem) {
        message.setText(text);
        message.setForeground(problem ? Ink.ACCENT : Ink.FAINT);
    }
}
