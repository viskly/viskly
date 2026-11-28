// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.List;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;

import com.viskly.ui.theme.Draw;
import com.viskly.ui.theme.Hint;
import com.viskly.ui.theme.Icons;
import com.viskly.ui.theme.Ink;

/**
 * The entries of the dictionary or the snippets, one card each, with a cross to remove it.
 *
 * <p>The same shape as {@link HistoryList} and for the same reason: what is read here is a
 * word or a phrase, not a table to sort. The difference is the click. A dictation is
 * copied by clicking anywhere on it, because that is all anyone does with one; an entry is
 * removed, which must not happen to whatever the pointer happened to be over, so it has a
 * target of its own.
 */
final class EntryList extends JPanel {

    private static final long serialVersionUID = 1L;

    /**
     * @param title  the word, or what is said
     * @param detail what it becomes; null for an entry that is only a word
     * @param inline true to draw both on one line with an arrow between them, false to put
     *               the detail underneath
     * @param remove run when the cross is pressed
     */
    record Line(String title, String detail, boolean inline, Runnable remove) {
    }

    private final String emptyTitle;
    private final String emptyText;

    EntryList(String emptyTitle, String emptyText) {
        this.emptyTitle = emptyTitle;
        this.emptyText = emptyText;
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setAlignmentX(LEFT_ALIGNMENT);
    }

    void show(List<Line> lines) {
        removeAll();
        for (Line line : lines) {
            add(new Item(line));
            add(Box.createVerticalStrut(8));
        }
        if (lines.isEmpty()) {
            empty();
        }
        revalidate();
        repaint();
    }

    /** An empty list with no explanation reads as a list that failed to load. */
    private void empty() {
        JLabel title = new JLabel(emptyTitle);
        title.setFont(Ink.body(13));
        title.setForeground(Ink.MUTED);
        title.setAlignmentX(LEFT_ALIGNMENT);
        add(Box.createVerticalStrut(12));
        add(title);
        add(Box.createVerticalStrut(6));
        add(new Hint(emptyText));
    }

    private static final class Item extends JComponent {

        private static final long serialVersionUID = 1L;

        private static final int H = 52;
        private static final int LEFT = 18;
        /** The cross and the air around it. */
        private static final int RIGHT = 46;

        private final transient Line line;
        private final Cross cross;

        Item(Line line) {
            this.line = line;
            this.cross = new Cross(line.remove());
            setAlignmentX(LEFT_ALIGNMENT);
            add(cross);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(400, H);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, H);
        }

        @Override
        public void doLayout() {
            cross.setBounds(getWidth() - 10 - Cross.SIZE, (H - Cross.SIZE) / 2,
                    Cross.SIZE, Cross.SIZE);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
            int w = getWidth();
            Draw.fillRound(g2, Ink.RAISE, 0, 0, w, H, 12);
            Draw.strokeRound(g2, Ink.LINE, 0, 0, w, H, 12);

            int room = Math.max(40, w - LEFT - RIGHT);
            if (line.detail() == null) {
                Draw.text(g2, Draw.fit(g2, line.title(), Ink.body(13), room), Ink.body(13),
                        Ink.IVORY, LEFT, H / 2);
            } else if (line.inline()) {
                inline(g2, room);
            } else {
                Draw.text(g2, Draw.fit(g2, line.title(), Ink.body(13), room), Ink.body(13),
                        Ink.IVORY, LEFT, H / 2 - 9);
                Draw.text(g2, Draw.fit(g2, line.detail(), Ink.body(11), room), Ink.body(11),
                        Ink.FAINT, LEFT, H / 2 + 9);
            }
            g2.dispose();
        }

        /**
         * "what is heard, an arrow, what is written". The left side gets at most two fifths
         * of the line: of the two it is the one that may be cut, since the right side is
         * what ends up in the text.
         */
        private void inline(Graphics2D g2, int room) {
            String arrow = "→";
            int arrowWidth = g2.getFontMetrics(Ink.body(13)).stringWidth(arrow) + 20;
            String heard = Draw.fit(g2, line.title(), Ink.body(13), (room - arrowWidth) * 2 / 5);
            int heardWidth = g2.getFontMetrics(Ink.body(13)).stringWidth(heard);
            Draw.text(g2, heard, Ink.body(13), Ink.MUTED, LEFT, H / 2);
            Draw.text(g2, arrow, Ink.body(13), Ink.FAINT, LEFT + heardWidth + 10, H / 2);
            int x = LEFT + heardWidth + arrowWidth;
            Draw.text(g2, Draw.fit(g2, line.detail(), Ink.body(13), room - heardWidth - arrowWidth),
                    Ink.body(13), Ink.IVORY, x, H / 2);
        }
    }

    /** Faint until the pointer is on it, so a list of thirty is not thirty red marks. */
    private static final class Cross extends JButton {

        private static final long serialVersionUID = 1L;

        static final int SIZE = 28;

        Cross(Runnable action) {
            setFocusPainted(false);
            setBorderPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            // Not in the tab order: with no focus ring drawn, a focused cross would be an
            // invisible thing that Space deletes an entry with.
            setFocusable(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            getAccessibleContext().setAccessibleName("Remove");
            addActionListener(e -> action.run());
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
            boolean over = getModel().isRollover();
            if (over) {
                Draw.fillRound(g2, Ink.HOVER, 0, 0, SIZE, SIZE, 8);
            }
            float inset = (SIZE - Icons.SIZE) / 2f;
            Icons.cross(g2, inset, inset, over ? Ink.ACCENT : Ink.FAINT);
            g2.dispose();
        }
    }
}
