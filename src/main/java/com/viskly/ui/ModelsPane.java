// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Dimension;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Window;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import com.viskly.asr.SpeechEngine;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelStore;
import com.viskly.ui.theme.Ask;
import com.viskly.ui.theme.Column;
import com.viskly.ui.theme.Draw;
import com.viskly.ui.theme.FlatButton;
import com.viskly.ui.theme.Hint;
import com.viskly.ui.theme.Ink;
import com.viskly.ui.theme.Pane;
import com.viskly.ui.theme.Scroll;

/**
 * The Models section: every model the catalogue offers and every file the user added, one
 * card each, with what can be done to it.
 *
 * <p>The pane holds no state of its own beyond the cards. What is installed is asked of
 * the store, what is in use of the engine, and what is under way of {@link ModelActivity},
 * each time {@link #refresh} runs; {@link ModelRows} turns the three into what is shown.
 * That is what lets a download go on with the window closed and be found, at the right
 * percentage, when it is opened again.
 *
 * <p>The cards scroll and the two buttons that are about no model in particular stay put
 * underneath, as Save does in General.
 */
final class ModelsPane {

    private final ModelStore store;
    private final SpeechEngine engine;
    private final ModelActivity activity;

    private final Pane pane = new Pane("Speech models", "Checking", Ink.AMBER);
    private final Hint summary = new Hint("");
    private final Notice notice = new Notice();
    private final Column column = new Column();
    private final Map<String, ModelCard> cards = new LinkedHashMap<>();
    private final FlatButton choose;
    private final JLabel footnote = Parts.note("");
    private String line = "";

    ModelsPane(ModelStore store, SpeechEngine engine, ModelActivity activity) {
        this.store = store;
        this.engine = engine;
        this.activity = activity;

        // The line about the folder and a refused file scroll away with the cards. Pinned
        // above them they took a third of the smallest window from the list.
        pane.row(Scroll.of(column), 0);

        choose = new FlatButton("Choose a file", FlatButton.Kind.GHOST, e -> chooseFile());
        choose.setToolTipText("Add a ggml model you already have on disk.");
        FlatButton folder = new FlatButton("Show the folder", FlatButton.Kind.GHOST,
                e -> Parts.folder(store.directory()));
        JPanel footer = Parts.buttons(choose, folder);
        footer.add(Box.createHorizontalStrut(16));
        footer.add(footnote);
        pane.row(footer, 20);
    }

    JComponent view() {
        return pane;
    }

    /** Brings everything in line with the store, the engine and the activity. Event thread. */
    void refresh() {
        ModelRows.Summary now = ModelRows.summary(store, engine, activity);
        pane.heading(now.heading(), ModelCard.colour(now.tone()));
        if (!now.line().equals(line)) {
            // Not on every refresh: setting it lays the pane out again, and during a
            // download this runs every second.
            line = now.line();
            summary.text(line);
        }
        notice.text(activity.notice());

        List<ModelRows.Row> rows = ModelRows.rows(store, engine, activity);
        List<String> keys = rows.stream().map(ModelRows.Row::key).toList();
        if (!keys.equals(new ArrayList<>(cards.keySet()))) {
            arrange(rows);
        }
        rows.forEach(row -> cards.get(row.key()).show(row));

        boolean installing = activity.installing();
        choose.setEnabled(!installing);
        choose.setText(installing ? "Adding the file" : "Choose a file");
        // The reason the other Download buttons are grey, where the eye goes to look for it.
        footnote.setText(activity.transfer().isPresent() ? "One download at a time." : "");
    }

    /**
     * The same cards in a new order, or with one more or one fewer. A card whose model is
     * still listed is kept: the one that just became the model in use moves to the top
     * with its state intact rather than being built again.
     */
    private void arrange(List<ModelRows.Row> rows) {
        Map<String, ModelCard> kept = new LinkedHashMap<>();
        column.removeAll();
        column.row(summary, 0);
        column.row(notice, 0);
        column.row(Box.createVerticalStrut(16), 0);
        for (ModelRows.Row row : rows) {
            ModelCard card = cards.get(row.key());
            if (card == null) {
                card = new ModelCard(row, this::act);
            }
            column.row(card, kept.isEmpty() ? 0 : 10);
            kept.put(row.key(), card);
        }
        column.row(Box.createVerticalStrut(4), 0);
        column.row(Box.createVerticalGlue(), 0);
        cards.clear();
        cards.putAll(kept);
        column.revalidate();
        column.repaint();
    }

    private void act(ModelRows.Row row, ModelRows.Action action) {
        switch (action) {
            case DOWNLOAD, RESUME, RETRY -> activity.download(row.id());
            case CANCEL -> activity.cancel();
            case USE, RELOAD -> activity.use(row.installed());
            case DELETE -> delete(row);
            case DISCARD -> discard(row);
        }
    }

    /** Behind a question that names what is freed: a gigabyte is not removed by a slip. */
    private void delete(ModelRows.Row row) {
        InstalledModel model = row.installed();
        String freed = "This frees " + ModelRows.size(model.bytes()) + ". ";
        boolean confirmed = model.custom()
                ? Ask.confirm(owner(), "Delete this file?", freed + "Viskly cannot fetch "
                        + row.name() + " again, so keep your own copy if you may want it "
                        + "back.", "Delete", true)
                : Ask.confirm(owner(), "Delete " + row.name() + "?", freed
                        + "It can be downloaded again whenever you want it.", "Delete", true);
        if (confirmed && !activity.delete(model)) {
            // Between the question and the answer it may have become the model in use.
            Ask.tell(owner(), "It was not deleted",
                    "The model in use cannot be removed. Switch to another one first.");
        }
    }

    private void discard(ModelRows.Row row) {
        boolean confirmed = Ask.confirm(owner(), "Delete the unfinished download?",
                "This frees " + ModelRows.size(row.onDisk()) + " of " + row.name()
                        + ". Downloading it later starts from the beginning.", "Delete", true);
        if (confirmed) {
            activity.discard(row.id());
        }
    }

    /**
     * Taking a model the user already has. The last time this file failed to download it
     * was fetched by hand into ~/Downloads, and there was no way to point the application
     * at it.
     */
    private void chooseFile() {
        // FileDialog, not JFileChooser. JFileChooser is drawn by Swing: on macOS it is a
        // panel that has looked like the 2009 version of the system for fifteen years, and
        // no amount of styling reaches it. FileDialog is AWT, and on macOS AWT hands the
        // job to NSOpenPanel: the real one, with the sidebar, search and iCloud.
        FileDialog chooser = new FileDialog((Frame) owner(), "Choose a ggml model file",
                FileDialog.LOAD);
        // Where this file lands when someone fetches it by hand, which is the case this
        // button exists for.
        chooser.setDirectory(System.getProperty("user.home") + "/Downloads");
        chooser.setFilenameFilter((dir, name) -> name.endsWith(".bin"));
        chooser.setVisible(true);
        if (chooser.getFile() == null) {
            return;
        }
        // The filter is a hint the panel may ignore, so what actually decides is the check
        // in the store: a file that is not a ggml model is reported, not loaded.
        activity.install(Path.of(chooser.getDirectory(), chooser.getFile()));
    }

    private Window owner() {
        return SwingUtilities.getWindowAncestor(pane);
    }

    /**
     * What became of a file the user chose, when it was refused. A paragraph in the pane
     * and not a dialog: the copy and the load take a while, and the answer may arrive after
     * the window has been closed or another section opened.
     */
    private static final class Notice extends JComponent {

        private static final long serialVersionUID = 1L;

        private static final int LINE = 18;
        private static final int ABOVE = 10;
        private static final int INDENT = 16;

        private String text = "";

        Notice() {
            setAlignmentX(LEFT_ALIGNMENT);
            // The number of lines depends on the width, known only after layout; see Hint.
            addComponentListener(new ComponentAdapter() {
                @Override
                public void componentResized(ComponentEvent e) {
                    revalidate();
                }
            });
        }

        void text(String value) {
            if (!value.equals(text)) {
                text = value;
                revalidate();
                repaint();
            }
        }

        private List<String> lines(int width) {
            return Draw.wrap(getFontMetrics(Ink.body(12)), text, Math.max(80, width - INDENT));
        }

        @Override
        public Dimension getPreferredSize() {
            int width = getWidth() > 0 ? getWidth() : 460;
            return new Dimension(width, text.isEmpty() ? 0 : ABOVE + lines(width).size() * LINE + 2);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        @Override
        public Dimension getMinimumSize() {
            return new Dimension(0, getPreferredSize().height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (text.isEmpty()) {
                return;
            }
            Graphics2D g2 = Draw.smooth((Graphics2D) g.create());
            g2.setColor(Ink.ACCENT);
            g2.fillOval(1, ABOVE + LINE / 2 - 4, 7, 7);
            int y = ABOVE + LINE / 2;
            for (String line : lines(getWidth())) {
                Draw.text(g2, line, Ink.body(12), Ink.MUTED, INDENT, y);
                y += LINE;
            }
            g2.dispose();
        }
    }
}
