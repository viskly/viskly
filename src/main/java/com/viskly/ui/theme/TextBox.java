// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui.theme;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;

/**
 * A few lines of text, looking like a {@link Field} that grew taller.
 *
 * <p>The text area itself is transparent and the frame is painted here, around the scroll
 * pane, for the same reason as in {@code Field}: the native background brings a bevel and a
 * white rectangle that no property removes.
 */
public class TextBox extends JPanel {

    private static final long serialVersionUID = 1L;

    private static final int LINE = 18;

    private final JTextArea area = new JTextArea();
    private final int height;

    public TextBox(int lines) {
        super(new BorderLayout());
        this.height = lines * LINE + 18;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 6));

        area.setOpaque(false);
        area.setFont(Ink.body(13));
        area.setForeground(Ink.IVORY);
        area.setCaretColor(Ink.ACCENT);
        area.setSelectionColor(Ink.SELECTED);
        area.setSelectedTextColor(Ink.IVORY);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(BorderFactory.createEmptyBorder());
        // The frame is drawn by this panel, so it is this panel that has to be told.
        area.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                repaint();
            }

            @Override
            public void focusLost(FocusEvent e) {
                repaint();
            }
        });

        JScrollPane scroller = Scroll.of(area);
        add(scroller, BorderLayout.CENTER);
    }

    public JTextArea area() {
        return area;
    }

    public String getText() {
        return area.getText();
    }

    public void setText(String text) {
        area.setText(text);
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(160, height);
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, height);
    }

    @Override
    public Dimension getMinimumSize() {
        return new Dimension(60, height);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
        Draw.fillRound(g2, Ink.SUNK, 0, 0, getWidth(), getHeight(), 9);
        Draw.strokeRound(g2, area.hasFocus() ? Ink.ACCENT : Ink.EDGE, 0, 0,
                getWidth(), getHeight(), 9);
        g2.dispose();
    }
}
