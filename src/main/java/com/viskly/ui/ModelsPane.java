// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.Window;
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
 * each time a {@link View} is made; {@link ModelRows} turns the three into what is shown.
 * That is what lets a download go on with the window closed and be found, at the right
 * percentage, when it is opened again. The asking reads the disk, so it is done off the
 * event thread, by the window; the pane is handed the result.
 *
 * <p>The cards scroll and the two buttons that are about no model in particular stay put
 * underneath, as Save does in General.
 */
final class ModelsPane {

    private final ModelActivity activity;

    private final Pane pane = new Pane("Speech models", "Checking", Ink.AMBER);
    private final Hint summary = new Hint("");
    /**
     * What became of a file the user chose, when it was refused. A paragraph in the pane
     * and not a dialog: the copy and the load take a while, and the answer may arrive after
     * the window has been closed or another section opened.
     */
    private final Hint notice = Hint.notice();
    private final Column column = new Column();
    private final Map<String, ModelCard> cards = new LinkedHashMap<>();
    private final FlatButton choose;
    private final JLabel footnote = Parts.note("");

    /**
     * Everything the section shows, as it was at one moment.
     *
     * @param notice      what became of the last file chosen from disk, when it was refused
     * @param installing  a file from disk is being copied in and tried
     * @param downloading a download is running, so the others wait
     */
    record View(ModelRows.Summary summary, List<ModelRows.Row> rows, String notice,
                boolean installing, boolean downloading) {

        /** Off the event thread when the disk was read there; this itself reads none. */
        static View of(ModelRows.Disk disk, SpeechEngine engine, ModelActivity activity) {
            return new View(ModelRows.summary(disk, engine, activity),
                    List.copyOf(ModelRows.rows(disk, engine, activity)), activity.notice(),
                    activity.installing(), activity.transfer().isPresent());
        }
    }

    ModelsPane(ModelStore store, ModelActivity activity) {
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

    /** Brings everything in line with what was read. Event thread. */
    void show(View now) {
        pane.heading(now.summary().heading(), ModelCard.colour(now.summary().tone()));
        // Neither lays the pane out again unless its text changed, and during a download
        // this runs every second.
        summary.text(now.summary().line());
        notice.text(now.notice());

        List<ModelRows.Row> rows = now.rows();
        List<String> keys = rows.stream().map(ModelRows.Row::key).toList();
        if (!keys.equals(new ArrayList<>(cards.keySet()))) {
            arrange(rows);
        }
        rows.forEach(row -> cards.get(row.key()).show(row));

        choose.setEnabled(!now.installing());
        choose.setText(now.installing() ? "Adding the file" : "Choose a file");
        // The reason the other Download buttons are grey, where the eye goes to look for it.
        footnote.setText(now.downloading() ? "One download at a time." : "");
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
            // Between the question and the answer it may have become the model in use, or
            // a load or a download of it may have begun.
            Ask.tell(owner(), "It was not deleted",
                    "A model cannot be removed while it is in use or being downloaded, and "
                            + "none can while one is being loaded. Try again when that has "
                            + "finished, or switch to another model first.");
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
}
