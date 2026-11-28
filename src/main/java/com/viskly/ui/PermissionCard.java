// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.List;

import javax.swing.JComponent;
import javax.swing.JPanel;

import com.viskly.ui.theme.Draw;
import com.viskly.ui.theme.FlatButton;
import com.viskly.ui.theme.Ink;

/**
 * One of the macOS consents: what it is for, whether it is in force, and a way to
 * go and grant it.
 *
 * <p>The button only appears when opening System Settings would help. macOS gives no way
 * to revoke a consent from inside an application, so a button next to a granted permission
 * would either do nothing or send the user somewhere to find that out; and a consent that
 * has never been asked for is not on the list in System Settings yet.
 *
 * <p>The text wraps and the card grows with it. One line was enough while the only states
 * were "granted" and "missing"; a state that needs the user to do something specific needs
 * a sentence to say what.
 */
public class PermissionCard extends JPanel {

    private static final long serialVersionUID = 1L;

    private static final int H = 74;
    private static final int LINE = 16;

    private final String name;
    private final transient FlatButton open;

    private String what;
    private String badge = "CHECKING";
    private Color colour = Ink.FAINT;

    public PermissionCard(String name, String what, Runnable openSettings) {
        this.name = name;
        this.what = what;
        this.open = new FlatButton("Open Settings", FlatButton.Kind.GHOST,
                e -> openSettings.run());
        // Hidden until the first answer: a button offered before anything is known to be
        // wrong flashes on every open of a pane where all is well.
        open.setVisible(false);
        setOpaque(false);
        setLayout(null);
        add(open);
        setAlignmentX(LEFT_ALIGNMENT);
        // The number of lines depends on the width, known only after layout; see Hint.
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                revalidate();
            }
        });
    }

    /** The two-state case: in force, or not and fixable in System Settings. */
    public void granted(boolean value) {
        state(value ? Ink.OK : Ink.ACCENT, value ? "GRANTED" : "MISSING", what, !value);
    }

    /**
     * @param colour   of the strip, the dot and the badge
     * @param badge    the state in a word or two, in capitals
     * @param what     the explanation, which may differ from state to state
     * @param settings whether to offer the button that opens System Settings
     */
    public void state(Color colour, String badge, String what, boolean settings) {
        this.colour = colour;
        this.badge = badge;
        this.what = what;
        open.setVisible(settings);
        revalidate();
        repaint();
    }

    /** Room on the right for the badge and, when shown, the button. */
    private int rightEdge(int width) {
        return open.isVisible() ? width - 42 - open.getPreferredSize().width : width - 24;
    }

    private int textWidth(int width) {
        int badgeWidth = getFontMetrics(Ink.mono(10)).stringWidth(badge);
        return Math.max(120, rightEdge(width) - badgeWidth - 14 - 20 - 24);
    }

    private List<String> lines(int width) {
        return Draw.wrap(getFontMetrics(Ink.body(11)), what, textWidth(width));
    }

    private int heightFor(int width) {
        return Math.max(H, H + (lines(width).size() - 1) * LINE);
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

    @Override
    public void doLayout() {
        Dimension size = open.getPreferredSize();
        open.setBounds(getWidth() - size.width - 18, (getHeight() - size.height) / 2,
                size.width, size.height);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
        int w = getWidth();
        int h = getHeight();

        Draw.fillRound(g2, Ink.RAISE, 0, 0, w, h, 14);
        Draw.strokeRound(g2, Ink.LINE, 0, 0, w, h, 14);
        Draw.fillRound(g2, colour, 1, 16, 3, h - 32f, 3);

        Draw.text(g2, name, Ink.body(13), Ink.IVORY, 24, H / 2 - 9);
        int y = H / 2 + 10;
        for (String line : lines(w)) {
            Draw.text(g2, line, Ink.body(11), Ink.FAINT, 24, y);
            y += LINE;
        }

        int badgeWidth = g2.getFontMetrics(Ink.mono(10)).stringWidth(badge);
        int right = rightEdge(w);
        g2.setColor(colour);
        g2.fillOval(right - badgeWidth - 14, h / 2 - 4, 7, 7);
        Draw.text(g2, badge, Ink.mono(10), colour, right - badgeWidth, h / 2);

        g2.dispose();
    }

    /** A left-aligned strut so a stack of these keeps its width in a BoxLayout. */
    public static JComponent gap(int height) {
        JPanel spacer = new JPanel();
        spacer.setOpaque(false);
        spacer.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
        spacer.setPreferredSize(new Dimension(1, height));
        spacer.setAlignmentX(LEFT_ALIGNMENT);
        return spacer;
    }
}
