// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui.theme;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;

import javax.swing.BorderFactory;
import javax.swing.JTextField;

/**
 * A text field with the window's background instead of the system's white one.
 *
 * <p>{@code setOpaque(false)} plus painting the background here, rather than
 * {@code setBackground}: the native field paints a light bevel below whatever colour it is
 * given, and on a dark window that shows up as a pale hairline along the top edge.
 */
public class Field extends JTextField {

    private static final long serialVersionUID = 1L;

    private final int width;
    private String placeholder = "";

    /** A field that takes whatever width its row has left, for forms rather than settings. */
    public Field() {
        this("", 0);
    }

    /** @param width fixed width in pixels; zero for a field that stretches */
    public Field(String text, int width) {
        super(text);
        this.width = width;
        setOpaque(false);
        setFont(Ink.body(13));
        setForeground(Ink.IVORY);
        setCaretColor(Ink.ACCENT);
        setSelectionColor(Ink.SELECTED);
        setSelectedTextColor(Ink.IVORY);
        setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
    }

    /** Shown while the field is empty: an example of what goes in it. */
    public Field placeholder(String text) {
        this.placeholder = text;
        repaint();
        return this;
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(width > 0 ? width : 160, 34);
    }

    @Override
    public Dimension getMaximumSize() {
        return width > 0 ? getPreferredSize() : new Dimension(Integer.MAX_VALUE, 34);
    }

    @Override
    public Dimension getMinimumSize() {
        return width > 0 ? getPreferredSize() : new Dimension(60, 34);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
        Draw.fillRound(g2, Ink.SUNK, 0, 0, getWidth(), getHeight(), 9);
        Draw.strokeRound(g2, hasFocus() ? Ink.ACCENT : Ink.EDGE, 0, 0, getWidth(), getHeight(), 9);
        if (getText().isEmpty() && !placeholder.isEmpty()) {
            Draw.text(g2, Draw.fit(g2, placeholder, getFont(), getWidth() - 28), getFont(),
                    Ink.FAINT, 14, getHeight() / 2);
        }
        g2.dispose();
        super.paintComponent(g);
    }
}
