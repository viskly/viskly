// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui.theme;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.List;

import javax.swing.JComponent;

/**
 * A paragraph of explanatory text that wraps to the width it is given.
 *
 * <p>A {@code JLabel} with HTML looked like the cheap way to do this and is not: its
 * preferred height depends on the width it will be laid out at, and BoxLayout asks for
 * the height first. The label reports the height of a single line, gets that much space,
 * and the rest of the sentence is simply not drawn — which is what happened here, in the
 * one paragraph explaining why permissions need a restart.
 *
 * <p>Measuring the wrap here means the height is right at any window size, including
 * after the user drags the window narrower.
 */
public class Hint extends JComponent {

    private static final long serialVersionUID = 1L;

    private static final int LINE = 18;
    /** Of a notice: the room above it, and how far its text stands in from its dot. */
    private static final int ABOVE = 10;
    private static final int INDENT = 16;

    /** A notice: something that went wrong, as opposed to something that is explained. */
    private final boolean notice;
    private String text;

    public Hint(String text) {
        this(text, false);
    }

    /**
     * A paragraph for something that went wrong and may go away again: marked with a dot
     * in the accent colour, a step brighter than an explanation, and taking no room at all
     * while it has nothing to say. It wraps and measures as any other paragraph here,
     * which is why it is one of these and not a component of its own.
     */
    public static Hint notice() {
        return new Hint("", true);
    }

    private Hint(String text, boolean notice) {
        this.notice = notice;
        this.text = text;
        setAlignmentX(LEFT_ALIGNMENT);
        // The number of lines depends on the width, and the width is only known once the
        // component has been laid out. Without this the height reported before layout is
        // kept afterwards, and a paragraph that turned out to need a third line is drawn
        // with two lines' worth of room — which is exactly how the confirmation dialog
        // lost the end of its sentence.
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                revalidate();
            }
        });
    }

    /** Replaces the paragraph, for one that reports something that changes. */
    public void text(String value) {
        // Setting it lays the pane out again, and a paragraph that reports is set every
        // time what it reports on is looked at, changed or not.
        if (value.equals(text)) {
            return;
        }
        this.text = value;
        revalidate();
        repaint();
    }

    /** The height this text needs at a given width, for callers that size it themselves. */
    public int heightFor(int width) {
        if (notice) {
            return text.isEmpty() ? 0 : ABOVE + wrap(width).size() * LINE + 2;
        }
        return wrap(width).size() * LINE + 4;
    }

    @Override
    public Dimension getPreferredSize() {
        int width = getWidth() > 0 ? getWidth() : 460;
        return new Dimension(width, heightFor(width));
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    /** A notice is not squeezable: half a sentence about what went wrong is worse than none. */
    @Override
    public Dimension getMinimumSize() {
        return notice ? new Dimension(0, getPreferredSize().height) : super.getMinimumSize();
    }

    @Override
    protected void paintComponent(Graphics g) {
        if (notice && text.isEmpty()) {
            return;
        }
        Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
        int y = notice ? ABOVE + LINE / 2 : LINE - 4;
        if (notice) {
            g2.setColor(Ink.ACCENT);
            g2.fillOval(1, y - 4, 7, 7);
        }
        for (String line : wrap(getWidth())) {
            Draw.text(g2, line, Ink.body(12), notice ? Ink.MUTED : Ink.FAINT,
                    notice ? INDENT : 0, y);
            y += LINE;
        }
        g2.dispose();
    }

    private List<String> wrap(int width) {
        return Draw.wrap(getFontMetrics(Ink.body(12)), text,
                notice ? Math.max(80, width - INDENT) : width);
    }
}
