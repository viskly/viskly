// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui.theme;

import java.awt.Dimension;
import java.awt.Graphics;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;

/**
 * A few settings that belong together: a short heading and one card holding their rows.
 *
 * <p>A dozen rows in a single column read as a form to fill in from top to bottom. Split
 * by what they are about, the one somebody came to change is found by its heading.
 */
public class Group extends JPanel {

    private static final long serialVersionUID = 1L;

    private static final int SIDE = 20;

    private final Card card = new Card(null);

    public Group(String heading) {
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setAlignmentX(LEFT_ALIGNMENT);

        JLabel title = new JLabel(heading);
        title.setFont(Ink.body(12));
        title.setForeground(Ink.DIM);
        title.setAlignmentX(LEFT_ALIGNMENT);
        // Lines the heading up with the text inside the card rather than with its border.
        title.setBorder(BorderFactory.createEmptyBorder(0, SIDE, 0, 0));
        add(title);
        add(Box.createVerticalStrut(8));

        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(BorderFactory.createEmptyBorder(4, SIDE, 4, SIDE));
        card.setAlignmentX(LEFT_ALIGNMENT);
        add(card);
    }

    /** A setting. Rows after the first are separated from the one above by a hairline. */
    public Group row(JComponent row) {
        if (card.getComponentCount() > 0) {
            card.add(new Hairline());
        }
        row.setAlignmentX(LEFT_ALIGNMENT);
        card.add(row);
        return this;
    }

    /**
     * A paragraph under the last row, for what does not fit in the one line a {@link Row}
     * has. No hairline above it: it belongs to that row.
     */
    public Group note(String text) {
        return note(new Hint(text));
    }

    /** The same, for a paragraph the caller keeps hold of in order to change it. */
    public Group note(Hint hint) {
        card.add(hint);
        card.add(Box.createVerticalStrut(12));
        return this;
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    private static final class Hairline extends JComponent {

        private static final long serialVersionUID = 1L;

        Hairline() {
            setAlignmentX(LEFT_ALIGNMENT);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(10, 1);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, 1);
        }

        @Override
        protected void paintComponent(Graphics g) {
            g.setColor(Ink.LINE);
            g.fillRect(0, 0, getWidth(), 1);
        }
    }
}
