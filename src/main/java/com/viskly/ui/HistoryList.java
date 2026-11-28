// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Line2D;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.viskly.history.Dictation;
import com.viskly.history.HistoryExport;
import com.viskly.history.HistoryStore;
import com.viskly.ui.theme.Ask;
import com.viskly.ui.theme.Draw;
import com.viskly.ui.theme.Field;
import com.viskly.ui.theme.FlatButton;
import com.viskly.ui.theme.Icons;
import com.viskly.ui.theme.Ink;

/**
 * The dictations, as a list of cards rather than a table.
 *
 * <p>A {@code JTable} was the obvious choice and the wrong one. Its header, grid lines and
 * selection colours all come from the system, it draws one line of plain text per row, and
 * what a user is scanning here is the sentence — not a column they are going to sort by.
 * Cards give the sentence the whole width and put the time and the word count where they
 * do not compete with it.
 *
 * <p>A click copies the card. Copying is the only thing anyone does with an entry here, so
 * selecting it first and then pressing a separate Copy button was a second step that only
 * confirmed what the user had already pointed at.
 *
 * <p>Above the cards sit a search field and the export, and each card can be removed by
 * itself. All three need the store, so the list talks to it directly, when it has one, and
 * never on the event thread: a search runs on every pause in typing and an export reads
 * every row there is.
 */
public class HistoryList extends JPanel {

    private static final long serialVersionUID = 1L;

    private static final Logger log = LoggerFactory.getLogger(HistoryList.class);

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DAY =
            DateTimeFormatter.ofPattern("d MMM").withZone(ZoneId.systemDefault());

    /** Long enough to be read, short enough not to be mistaken for a state. */
    private static final int COPIED_MILLIS = 1400;
    /** A pause in typing, not every keystroke: "the" should not be three queries. */
    private static final int SEARCH_PAUSE_MILLIS = 180;
    /** As many cards as the settings window asks for when nothing is being searched. */
    private static final int LIMIT = 200;

    /** See {@link #source}. */
    private static volatile HistoryStore shared;

    private final transient HistoryStore own;
    private final transient List<Dictation> rows = new ArrayList<>();
    private transient Consumer<Dictation> onCopy = dictation -> { };
    private int copied = -1;
    /** The card whose delete has been pressed once and waits for the second press. */
    private int armed = -1;
    private final transient Timer fade = new Timer(COPIED_MILLIS, e -> {
        copied = -1;
        repaint();
    });
    private final transient Timer pause = new Timer(SEARCH_PAUSE_MILLIS, e -> refresh());

    private Toolbar toolbar;
    /** True when there is no scroll pane to pin the toolbar to and it rides in the list. */
    private boolean inline;
    /** Numbers each lookup, so an answer that arrives after a newer question is dropped. */
    private long asked;

    /**
     * For the settings window as it is: it builds the list with no arguments and hands it
     * rows. The store then comes from {@link #source}.
     */
    public HistoryList() {
        this(null);
    }

    public HistoryList(HistoryStore store) {
        this.own = store;
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        fade.setRepeats(false);
        pause.setRepeats(false);
    }

    /**
     * The store for lists built without one. A static, which this code otherwise avoids:
     * the list is created by the settings window with {@code new HistoryList()}, and
     * search, export and delete have to reach the store from inside it. The day the window
     * passes the store to the constructor, this and {@code HistoryListSource} can go.
     */
    public static void source(HistoryStore store) {
        shared = store;
    }

    private HistoryStore store() {
        return own != null ? own : shared;
    }

    public void onCopy(Consumer<Dictation> listener) {
        this.onCopy = listener;
    }

    /**
     * The newest dictations, from whoever owns the list. While a search is showing, these
     * are not what the user asked to see, so they are taken as the news that the history
     * changed and the search is run again.
     */
    public void reload(List<Dictation> next) {
        if (store() != null && !query().isEmpty()) {
            refresh();
            return;
        }
        asked++;
        show(next, "");
        count();
    }

    /** Asks the store again for whatever the search field says. Returns at once. */
    private void refresh() {
        HistoryStore store = store();
        if (store == null) {
            return;
        }
        String query = query();
        long ticket = ++asked;
        background("viskly-history-search", () -> {
            List<Dictation> found = store.search(query, LIMIT);
            int total = store.count();
            SwingUtilities.invokeLater(() -> {
                if (ticket != asked) {
                    return; // the user has typed on since
                }
                show(found, query);
                status(found.size(), total, query);
            });
        });
    }

    /** The total is a second query, so it is fetched behind the cards rather than before them. */
    private void count() {
        HistoryStore store = store();
        if (store == null) {
            return;
        }
        long ticket = asked;
        int shown = rows.size();
        background("viskly-history-count", () -> {
            int total = store.count();
            SwingUtilities.invokeLater(() -> {
                if (ticket == asked) {
                    status(shown, total, "");
                }
            });
        });
    }

    private void status(int shown, int total, String query) {
        if (toolbar != null) {
            toolbar.status(statusLine(shown, total, query, LIMIT), Ink.FAINT);
        }
    }

    /** The one line under the search field: how much of the history the cards are. */
    static String statusLine(int shown, int total, String query, int limit) {
        if (!query.isEmpty()) {
            return shown == 0 ? "" : shown >= limit ? "The latest " + shown + " matches"
                    : shown == 1 ? "1 match" : shown + " matches";
        }
        if (total > shown) {
            // Without this the list looks complete at 200 cards, and the rest of the
            // history is something the user finds out about from the size of the file.
            return String.format("The latest %,d of %,d", shown, total);
        }
        return total == 0 ? "" : total == 1 ? "1 dictation" : String.format("%,d dictations", total);
    }

    private void show(List<Dictation> next, String query) {
        rows.clear();
        rows.addAll(next);
        copied = -1;
        armed = -1;
        removeAll();
        if (inline && toolbar != null) {
            add(toolbar);
        }
        boolean removable = store() != null;
        for (int i = 0; i < rows.size(); i++) {
            add(new Item(rows.get(i), i, removable));
            add(Box.createVerticalStrut(8));
        }
        if (rows.isEmpty()) {
            add(query.isEmpty()
                    ? new Empty("Nothing yet.", "Dictations show up here once you have made one.")
                    : new Empty("No matches.", "Nothing in the history contains that."));
        }
        revalidate();
        repaint();
    }

    private String query() {
        return toolbar == null ? "" : toolbar.search.getText().strip();
    }

    private void copy(int index) {
        onCopy.accept(rows.get(index));
        copied = index;
        armed = -1;
        fade.restart();
        repaint();
    }

    /** The first press on a card's delete. Nothing is removed yet; see {@link Item}. */
    private void arm(int index) {
        armed = index;
        copied = -1;
        repaint();
    }

    private void disarm() {
        if (armed != -1) {
            armed = -1;
            repaint();
        }
    }

    private void delete(int index) {
        HistoryStore store = store();
        Dictation dictation = rows.get(index);
        armed = -1;
        if (store == null) {
            return;
        }
        background("viskly-history-delete", () -> {
            store.delete(dictation.id());
            SwingUtilities.invokeLater(this::refresh);
        });
    }

    // ---------- export ----------

    private void export() {
        HistoryStore store = store();
        if (store == null) {
            return;
        }
        Window owner = SwingUtilities.getWindowAncestor(this);
        // FileDialog, for the reason the model chooser gives: on macOS it is the system's
        // own save panel, which also asks before replacing a file.
        FileDialog dialog = new FileDialog(owner instanceof Frame frame ? frame : null,
                "Export the history", FileDialog.SAVE);
        Path home = Path.of(System.getProperty("user.home"));
        Path documents = home.resolve("Documents");
        dialog.setDirectory((Files.isDirectory(documents) ? documents : home).toString());
        dialog.setFile("viskly-history-" + LocalDate.now() + ".md");
        dialog.setVisible(true);
        if (dialog.getFile() == null) {
            return;
        }
        Path chosen = Path.of(dialog.getDirectory(), dialog.getFile());
        Path target = HistoryExport.withExtension(chosen);
        // The panel asked about the name that was typed. If an extension was added, the
        // file about to be replaced is one the user was never asked about.
        if (!target.equals(chosen) && Files.exists(target)
                && !Ask.confirm(owner, "Replace " + target.getFileName() + "?",
                        "A file with that name is already there. The export would take its place.",
                        "Replace", true)) {
            return;
        }
        toolbar.export.setEnabled(false);
        toolbar.status("Exporting…", Ink.FAINT);
        background("viskly-history-export", () -> {
            String message;
            Color colour = Ink.FAINT;
            try {
                int written = HistoryExport.write(store, target, ZoneId.systemDefault());
                message = (written == 1 ? "1 dictation" : String.format("%,d dictations", written))
                        + " exported to " + target.getFileName();
            } catch (IOException | RuntimeException e) {
                log.warn("Could not export the history to {}", target, e);
                message = "The export failed: " + reason(e);
                colour = Ink.ACCENT;
            }
            String text = message;
            Color shade = colour;
            SwingUtilities.invokeLater(() -> {
                toolbar.export.setEnabled(true);
                toolbar.status(text, shade);
            });
        });
    }

    /** An IOException's message is often just the path; the class says what went wrong with it. */
    static String reason(Exception e) {
        return switch (e) {
            case AccessDeniedException _ -> "no permission to write there";
            case NoSuchFileException _ -> "that folder does not exist";
            default -> e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        };
    }

    private static void background(String name, Runnable task) {
        Thread.ofVirtual().name(name).start(task);
    }

    // ---------- where the toolbar goes ----------

    /**
     * The toolbar is pinned as the column header of the scroll pane the list sits in, so
     * the search field stays put while the cards scroll under it. That can only be done
     * once the list has a parent, hence here. With no scroll pane around it the toolbar is
     * simply the first thing in the list.
     */
    @Override
    public void addNotify() {
        super.addNotify();
        if (toolbar != null || store() == null) {
            return;
        }
        toolbar = new Toolbar();
        JScrollPane scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, this);
        if (scroll != null && scroll.getViewport().getView() == this) {
            scroll.setColumnHeaderView(toolbar);
            scroll.getColumnHeader().setOpaque(false);
        } else {
            inline = true;
            add(toolbar, 0);
            revalidate();
        }
        count();
    }

    /** Timers hold their listeners, and through them this list, for as long as they run. */
    @Override
    public void removeNotify() {
        fade.stop();
        pause.stop();
        super.removeNotify();
    }

    /** The search field, the export, and one line saying how much is being looked at. */
    private final class Toolbar extends JPanel {

        private static final long serialVersionUID = 1L;

        private static final int FIELD_H = 34;
        private static final int STATUS_H = 26;
        /** Between the status line and the first card. */
        private static final int BELOW = 6;

        private final Field search = new Search();
        private final FlatButton export =
                new FlatButton("Export", FlatButton.Kind.GHOST, e -> export());
        private String status = "";
        private Color statusColour = Ink.FAINT;

        Toolbar() {
            setOpaque(false);
            setLayout(null);
            setAlignmentX(LEFT_ALIGNMENT);
            add(search);
            add(export);
            export.setToolTipText("Markdown, or JSON Lines if the name ends in .jsonl");
            search.getDocument().addDocumentListener(new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                    pause.restart();
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                    pause.restart();
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                    // Attribute changes; a plain text field has none.
                }
            });
            // Escape empties the field: the way back to the whole list without selecting
            // the text first.
            search.addKeyListener(new KeyAdapter() {
                @Override
                public void keyPressed(KeyEvent e) {
                    if (e.getKeyCode() == KeyEvent.VK_ESCAPE && !search.getText().isEmpty()) {
                        search.setText("");
                        e.consume();
                    }
                }
            });
        }

        void status(String text, Color colour) {
            status = text;
            statusColour = colour;
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(400, export.getPreferredSize().height + STATUS_H + BELOW);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        @Override
        public void doLayout() {
            Dimension button = export.getPreferredSize();
            export.setBounds(getWidth() - button.width, 0, button.width, button.height);
            // The field is two points shorter than the button and centred on it.
            search.setBounds(0, (button.height - FIELD_H) / 2,
                    getWidth() - button.width - 10, FIELD_H);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
            Draw.text(g2, Draw.fit(g2, status, Ink.body(11), getWidth() - 4), Ink.body(11),
                    statusColour, 2, export.getPreferredSize().height + STATUS_H / 2);
            g2.dispose();
        }
    }

    /** The theme's field, as wide as it is given, with a word in it while it is empty. */
    private static final class Search extends Field {

        private static final long serialVersionUID = 1L;

        Search() {
            super("", 240);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (getText().isEmpty()) {
                Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
                Draw.text(g2, "Search dictations", Ink.body(13), Ink.FAINT,
                        getInsets().left, getHeight() / 2);
                g2.dispose();
            }
        }
    }

    /**
     * One dictation. Pressing it copies it; pressing the cross at its right edge, which
     * shows under the pointer, asks "Delete?" in the same place, and pressing that removes
     * it. Two presses and no dialog: one press on a small cross is too easy to do by
     * accident for something with no undo, and a dialog per card is too heavy for clearing
     * out five of them.
     *
     * <p>The keyboard does the same: Tab reaches a card, Enter or Space copies it, Delete
     * asks and Delete again removes, Escape backs out.
     */
    private final class Item extends JComponent {

        private static final long serialVersionUID = 1L;

        private static final int H = 52;
        /** The cross and the room around it, at the right edge. */
        private static final int CROSS_ZONE = 38;
        private static final String CONFIRM = "Delete?";

        private final transient Dictation dictation;
        private final int index;
        private final boolean removable;
        /** The text on one line: a dictation may hold line breaks, a card does not. */
        private final String line;
        private boolean hovered;
        private boolean overCross;

        Item(Dictation dictation, int index, boolean removable) {
            this.dictation = dictation;
            this.index = index;
            this.removable = removable;
            this.line = dictation.text().strip().replaceAll("\\s+", " ");
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setAlignmentX(LEFT_ALIGNMENT);
            setFocusable(true);
            MouseAdapter mouse = new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hovered = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hovered = false;
                    overCross = false;
                    // Leaving the card takes the question back, so a "Delete?" is never
                    // left waiting on a card the user is no longer looking at.
                    if (armed == Item.this.index) {
                        disarm();
                    }
                    repaint();
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    boolean over = inDeleteZone(e.getX());
                    if (over != overCross) {
                        overCross = over;
                        repaint();
                    }
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    if (inDeleteZone(e.getX())) {
                        deletePressed();
                    } else if (armed == Item.this.index) {
                        disarm();
                    } else {
                        copy(Item.this.index);
                    }
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            addKeyListener(new KeyAdapter() {
                @Override
                public void keyPressed(KeyEvent e) {
                    switch (e.getKeyCode()) {
                        case KeyEvent.VK_ENTER, KeyEvent.VK_SPACE -> copy(Item.this.index);
                        case KeyEvent.VK_DELETE, KeyEvent.VK_BACK_SPACE -> deletePressed();
                        case KeyEvent.VK_ESCAPE -> disarm();
                        default -> { }
                    }
                }
            });
            addFocusListener(new FocusListener() {
                @Override
                public void focusGained(FocusEvent e) {
                    scrollRectToVisible(new Rectangle(0, 0, getWidth(), H));
                    repaint();
                }

                @Override
                public void focusLost(FocusEvent e) {
                    if (armed == Item.this.index) {
                        disarm();
                    }
                    repaint();
                }
            });
        }

        private void deletePressed() {
            if (!removable) {
                return;
            }
            if (armed == index) {
                delete(index);
            } else {
                arm(index);
            }
        }

        private boolean inDeleteZone(int x) {
            if (!removable) {
                return false;
            }
            int zone = armed == index
                    ? 18 + getFontMetrics(Ink.bodyBold(12)).stringWidth(CONFIRM) + 12
                    : CROSS_ZONE;
            return x >= getWidth() - zone;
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
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
            int w = getWidth();
            boolean justCopied = index == copied;
            boolean asking = index == armed;
            boolean lit = hovered || isFocusOwner();

            Draw.fillRound(g2, justCopied ? Ink.SELECTED : Ink.RAISE, 0, 0, w, H, 12);
            Draw.strokeRound(g2, justCopied ? Ink.EDGE : Ink.LINE, 0, 0, w, H, 12);
            if (justCopied) {
                Draw.fillRound(g2, Ink.OK, 1, 14, 3, H - 28f, 3);
            } else if (lit || asking) {
                Draw.fillRound(g2, Ink.HOVER, 1, 1, w - 2f, H - 2f, 12);
                Draw.strokeRound(g2, asking ? Ink.ACCENT : isFocusOwner() ? Ink.DIM : Ink.EDGE,
                        0, 0, w, H, 12);
            }

            Draw.text(g2, TIME.format(dictation.at()), Ink.mono(11), Ink.FAINT, 18, H / 2 - 7);
            Draw.text(g2, DAY.format(dictation.at()), Ink.mono(9), Ink.FAINT, 18, H / 2 + 9);

            // The right edge holds the word count, "Copy" and the cross under the pointer,
            // "Copied" after a click and "Delete?" after a press on the cross. Its width is
            // reserved for the widest of them, so the sentence does not re-cut its ellipsis
            // every time the pointer crosses the card.
            String words = dictation.words() + " w";
            int wordsWidth = g2.getFontMetrics(Ink.mono(10)).stringWidth(words);
            int actionWidth = Icons.SIZE + 6 + g2.getFontMetrics(Ink.body(12)).stringWidth("Copied");
            int right = Math.max(wordsWidth, actionWidth) + (removable ? CROSS_ZONE - 18 : 0);
            int textWidth = w - 76 - right - 32;
            Draw.text(g2, Draw.fit(g2, line, Ink.body(13), textWidth),
                    Ink.body(13), justCopied || lit || asking ? Ink.IVORY : Ink.MUTED, 76, H / 2);

            if (asking) {
                int width = g2.getFontMetrics(Ink.bodyBold(12)).stringWidth(CONFIRM);
                Draw.text(g2, CONFIRM, Ink.bodyBold(12), Ink.ACCENT, w - 18 - width, H / 2);
            } else if (justCopied) {
                action(g2, w - 18, "Copied", Ink.OK, true);
            } else if (lit) {
                if (removable) {
                    cross(g2, w - 18 - 5, H / 2f, overCross ? Ink.ACCENT : Ink.DIM);
                }
                action(g2, w - (removable ? CROSS_ZONE : 18), "Copy", Ink.MUTED, false);
            } else {
                Draw.text(g2, words, Ink.mono(10), Ink.FAINT, w - 18 - wordsWidth, H / 2);
            }

            g2.dispose();
        }

        /** @param rightEdge where the label ends */
        private void action(Graphics2D g2, int rightEdge, String label, Color color, boolean done) {
            int labelWidth = g2.getFontMetrics(Ink.body(12)).stringWidth(label);
            int x = rightEdge - labelWidth;
            Draw.text(g2, label, Ink.body(12), color, x, H / 2);
            float iconX = x - 6f - Icons.SIZE;
            float iconY = H / 2f - Icons.SIZE / 2f;
            if (done) {
                Icons.check(g2, iconX, iconY, color);
            } else {
                Icons.copy(g2, iconX, iconY, color);
            }
        }

        /** Two strokes, centred on the point given. */
        private void cross(Graphics2D g2, float cx, float cy, Color color) {
            g2.setColor(color);
            g2.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float r = 4f;
            g2.draw(new Line2D.Float(cx - r, cy - r, cx + r, cy + r));
            g2.draw(new Line2D.Float(cx - r, cy + r, cx + r, cy - r));
        }
    }

    /** An empty box with no explanation reads as a bug, on the first run and after a search. */
    private static final class Empty extends JComponent {

        private static final long serialVersionUID = 1L;

        private final String title;
        private final String detail;

        Empty(String title, String detail) {
            this.title = title;
            this.detail = detail;
            setAlignmentX(LEFT_ALIGNMENT);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(400, 120);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, 120);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
            Draw.text(g2, title, Ink.body(13), Ink.MUTED, 0, 46);
            Draw.text(g2, detail, Ink.body(12), Ink.FAINT, 0, 68);
            g2.dispose();
        }
    }
}
