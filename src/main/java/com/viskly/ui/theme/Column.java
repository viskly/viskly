// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui.theme;

import java.awt.Dimension;
import java.awt.Rectangle;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JViewport;
import javax.swing.Scrollable;

/**
 * A stack of rows meant to sit inside {@link Scroll}: as wide as the viewport, as tall as
 * its content.
 *
 * <p>A plain panel in a scroll pane is given its preferred width, and several components
 * here derive their preferred width from the width they last had ({@link Hint} wraps to
 * it). Together that is a ratchet: the column grows with the window and never shrinks
 * again, so after the window is dragged narrower the right edge of every card is cut off.
 * Following the viewport's width breaks the loop.
 */
public class Column extends JPanel implements Scrollable {

    private static final long serialVersionUID = 1L;

    public Column() {
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        // Keeps the cards clear of the scroll bar, which otherwise touches their border.
        setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 8));
    }

    public Column row(java.awt.Component child, int spaceBefore) {
        if (spaceBefore > 0) {
            add(Box.createVerticalStrut(spaceBefore));
        }
        if (child instanceof JComponent aligned) {
            aligned.setAlignmentX(LEFT_ALIGNMENT);
        }
        add(child);
        return this;
    }

    /**
     * Deliberately short. A scroll pane that asks for the full height of its content asks
     * for more than the window has, and BoxLayout then takes the shortfall out of every
     * row in the pane in proportion, the heading and the footer included. Asking for
     * little and growing into what is left keeps everything else at its own size.
     */
    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return new Dimension(getPreferredSize().width, 80);
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
        return 18;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
        return Math.max(18, visible.height - 36);
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    /** Fills a viewport taller than the content, so glue at the end has something to push. */
    @Override
    public boolean getScrollableTracksViewportHeight() {
        return getParent() instanceof JViewport viewport
                && viewport.getHeight() > getPreferredSize().height;
    }
}
