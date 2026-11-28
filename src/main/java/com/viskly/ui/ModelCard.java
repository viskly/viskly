// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.HierarchyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import javax.swing.JPanel;

import com.viskly.ui.theme.Draw;
import com.viskly.ui.theme.FlatButton;
import com.viskly.ui.theme.Ink;
import com.viskly.ui.theme.ThinProgress;

/**
 * One model in the Models section: what it is, the state it is in, and what can be done
 * with it in that state.
 *
 * <p>It draws a {@link ModelRows.Row} and decides nothing. The card is kept for as long as
 * its model is listed and handed a new row whenever something changed, which during a
 * download is several times a second: rebuilding the cards each time would take the hover
 * off the button under the pointer and restart the sweep of every progress bar.
 *
 * <p>The text wraps and the card grows with it, like {@link PermissionCard}: at the
 * narrowest window the line about a model takes two rows, and a reason for a failure can
 * be a sentence of any length.
 */
final class ModelCard extends JPanel {

    private static final long serialVersionUID = 1L;

    private static final int LEFT = 24;
    private static final int RIGHT = 20;
    private static final int TITLE_Y = 24;
    private static final int FIRST_LINE_Y = 47;
    private static final int LINE = 18;
    private static final int FACT_LINE = 16;
    private static final int STATUS_LINE = 17;
    private static final int BUTTON_TOP = 38;
    private static final int BUTTON_H = 36;
    private static final int BAR_H = 6;
    private static final int BOTTOM = 16;
    private static final String SEPARATOR = "  ·  ";

    private final transient BiConsumer<ModelRows.Row, ModelRows.Action> onAction;
    private final ThinProgress progress = new ThinProgress();
    private final transient List<FlatButton> buttons = new ArrayList<>();
    private transient ModelRows.Row row;

    /** @param onAction called on the event thread with the row as it was when pressed */
    ModelCard(ModelRows.Row row, BiConsumer<ModelRows.Row, ModelRows.Action> onAction) {
        this.onAction = onAction;
        setOpaque(false);
        setLayout(null);
        setAlignmentX(LEFT_ALIGNMENT);
        add(progress);
        // The number of lines depends on the width, known only after layout; see Hint.
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                revalidate();
            }
        });
        // A sweeping bar is a timer at thirty frames a second. Behind a closed window or
        // another section it would keep the application awake for nobody.
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                bar();
            }
        });
        show(row);
    }

    ModelRows.Row row() {
        return row;
    }

    void show(ModelRows.Row next) {
        if (next.equals(row)) {
            return;
        }
        boolean sameButtons = row != null && row.actions().equals(next.actions())
                && row.primary() == next.primary() && row.blocked().equals(next.blocked())
                && row.name().equals(next.name());
        row = next;
        if (!sameButtons) {
            buttons();
        }
        bar();
        revalidate();
        repaint();
    }

    private void buttons() {
        buttons.forEach(this::remove);
        buttons.clear();
        for (int i = 0; i < row.actions().size(); i++) {
            ModelRows.Action action = row.actions().get(i);
            boolean removes = action == ModelRows.Action.DELETE || action == ModelRows.Action.DISCARD;
            FlatButton button = new FlatButton(action.label(),
                    removes ? FlatButton.Kind.DANGER
                            : i == 0 && row.primary() ? FlatButton.Kind.PRIMARY : FlatButton.Kind.GHOST,
                    e -> onAction.accept(row, action));
            // Six cards each have a button called "Use"; a screen reader needs the model.
            button.getAccessibleContext().setAccessibleName(action.label() + " " + row.name());
            // Delete as well as the main action: on a card that has one, what blocks the
            // main action is a load, and no file goes while a model is being loaded.
            if ((i == 0 || action == ModelRows.Action.DELETE) && !row.blocked().isEmpty()) {
                button.setEnabled(false);
                button.setToolTipText(row.blocked());
            }
            buttons.add(button);
            add(button);
        }
    }

    private void bar() {
        boolean wanted = row.progress() != ModelRows.NO_BAR;
        progress.setVisible(wanted);
        if (!wanted || !isShowing()) {
            progress.idle();
        } else if (row.progress() == ModelRows.SWEEP) {
            progress.indeterminate();
        }
        if (wanted && row.progress() >= 0f) {
            progress.value(row.progress());
        }
    }

    // ---------- geometry ----------

    private int buttonsWidth() {
        int width = 0;
        for (FlatButton button : buttons) {
            width += button.getPreferredSize().width + (width > 0 ? 14 : 0);
        }
        return width;
    }

    private int textWidth(int width) {
        int room = width - LEFT - RIGHT - (buttons.isEmpty() ? 0 : buttonsWidth() + 16);
        return Math.max(120, room);
    }

    private List<String> goodFor(int width) {
        return Draw.wrap(getFontMetrics(Ink.body(12)), row.goodFor(), textWidth(width));
    }

    /**
     * Broken between facts, never inside one: "574 MB" on one line and "download" on the
     * next reads as two things.
     */
    private List<String> facts(int width) {
        FontMetrics fm = getFontMetrics(Ink.body(11));
        int room = textWidth(width);
        List<String> lines = new ArrayList<>();
        String line = "";
        for (String fact : row.facts()) {
            String candidate = line.isEmpty() ? fact : line + SEPARATOR + fact;
            if (fm.stringWidth(candidate) > room && !line.isEmpty()) {
                lines.add(line);
                line = fact;
            } else {
                line = candidate;
            }
        }
        if (!line.isEmpty()) {
            lines.add(line);
        }
        return lines;
    }

    private List<String> status(int width) {
        return row.status().isEmpty() ? List.of()
                : Draw.wrap(getFontMetrics(Ink.body(12)), row.status(), width - LEFT - RIGHT);
    }

    /** Where the part every card has ends: the text, or the buttons beside it if lower. */
    private int top(int width) {
        int text = FIRST_LINE_Y + (goodFor(width).size() - 1) * LINE + 15
                + (facts(width).size() - 1) * FACT_LINE + 9;
        return Math.max(text, buttons.isEmpty() ? 0 : BUTTON_TOP + BUTTON_H);
    }

    private boolean hasBar() {
        return row.progress() != ModelRows.NO_BAR;
    }

    private int barY(int width) {
        return top(width) + 10;
    }

    private int statusY(int width) {
        return hasBar() ? barY(width) + BAR_H + 15 : top(width) + 12;
    }

    private int heightFor(int width) {
        int lines = status(width).size();
        int end = lines > 0 ? statusY(width) + (lines - 1) * STATUS_LINE + 7
                : hasBar() ? barY(width) + BAR_H : top(width);
        return end + BOTTOM;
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

    /** Not squeezable: in a column too tall for the window it is the column that scrolls. */
    @Override
    public Dimension getMinimumSize() {
        return new Dimension(0, getPreferredSize().height);
    }

    @Override
    public void doLayout() {
        int w = getWidth();
        // The main action sits at the right edge, where the eye lands; Delete to its left.
        int x = w - RIGHT;
        for (FlatButton button : buttons) {
            Dimension size = button.getPreferredSize();
            x -= size.width;
            button.setBounds(x, BUTTON_TOP + (BUTTON_H - size.height) / 2, size.width, size.height);
            x -= 14;
        }
        progress.setBounds(LEFT, barY(w), Math.max(40, w - LEFT - RIGHT), BAR_H);
    }

    // ---------- painting ----------

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
        int w = getWidth();
        int h = getHeight();
        Color colour = colour(row.tone());
        boolean active = row.state() == ModelRows.State.ACTIVE;

        // The model in use is the one card with a lit surface and a coloured edge, so it
        // is found without reading a single badge.
        Draw.fillRound(g2, active ? Ink.SELECTED : Ink.RAISE, 0, 0, w, h, 14);
        Draw.strokeRound(g2, active ? mix(Ink.OK, Ink.SELECTED, 0.45f) : Ink.LINE, 0, 0, w, h, 14);
        if (row.tone() != ModelRows.Tone.QUIET) {
            Draw.fillRound(g2, colour, 1, 16, 3, h - 32f, 3);
        }

        int badgeWidth = g2.getFontMetrics(Ink.mono(10)).stringWidth(row.badge());
        int badgeX = w - RIGHT - badgeWidth;
        g2.setColor(colour);
        g2.fillOval(badgeX - 14, TITLE_Y - 4, 7, 7);
        Draw.text(g2, row.badge(), Ink.mono(10), colour, badgeX, TITLE_Y);

        Draw.text(g2, Draw.fit(g2, row.name(), Ink.bodyBold(14), badgeX - 14 - 16 - LEFT),
                Ink.bodyBold(14), Ink.IVORY, LEFT, TITLE_Y);

        int y = FIRST_LINE_Y;
        for (String line : goodFor(w)) {
            Draw.text(g2, line, Ink.body(12), Ink.MUTED, LEFT, y);
            y += LINE;
        }
        y += 15 - LINE;
        for (String line : facts(w)) {
            Draw.text(g2, Draw.fit(g2, line, Ink.body(11), textWidth(w)), Ink.body(11), Ink.FAINT, LEFT, y);
            y += FACT_LINE;
        }

        // A reason somebody has to act on is a step brighter than a running count.
        boolean matters = row.tone() == ModelRows.Tone.BAD
                || row.state() == ModelRows.State.INTERRUPTED
                || row.state() == ModelRows.State.RECONNECTING;
        y = statusY(w);
        for (String line : status(w)) {
            Draw.text(g2, line, Ink.body(12), matters ? Ink.MUTED : Ink.DIM, LEFT, y);
            y += STATUS_LINE;
        }
        g2.dispose();
    }

    static Color colour(ModelRows.Tone tone) {
        return switch (tone) {
            case OK -> Ink.OK;
            case BUSY -> Ink.AMBER;
            case BAD -> Ink.ACCENT;
            case QUIET -> Ink.FAINT;
        };
    }

    private static Color mix(Color a, Color b, float share) {
        return new Color(
                Math.round(a.getRed() * share + b.getRed() * (1 - share)),
                Math.round(a.getGreen() * share + b.getGreen() * (1 - share)),
                Math.round(a.getBlue() * share + b.getBlue() * (1 - share)));
    }
}
