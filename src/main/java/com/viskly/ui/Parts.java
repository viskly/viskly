// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.viskly.ui.theme.Hint;
import com.viskly.ui.theme.Ink;
import com.viskly.ui.theme.Pane;

/**
 * The small pieces every section of the settings window is assembled from: a row of
 * buttons, a line of fine print, a label over a field, and the two ways out to Finder.
 *
 * <p>They lived in {@code SettingsWindow} while it held every section. With the sections in
 * classes of their own, each would otherwise carry its own copy, and the copies are where
 * one footer ends up four pixels taller than the next.
 */
final class Parts {

    private static final Logger log = LoggerFactory.getLogger(Parts.class);

    private Parts() {
    }

    static JPanel buttons(JComponent... children) {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
        panel.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        for (int i = 0; i < children.length; i++) {
            if (i > 0) {
                panel.add(Box.createHorizontalStrut(12));
            }
            panel.add(children[i]);
        }
        Pane.cap(panel, 40);
        // Below a pane's scrolling part, which gives way first when the window is short;
        // without a minimum the footer is squeezed too and the buttons lose their bottom.
        panel.setMinimumSize(new java.awt.Dimension(0, 40));
        return panel;
    }

    /** A single line beside a button. Anything longer belongs in a {@link Hint}. */
    static JLabel note(String text) {
        JLabel label = new JLabel(text);
        label.setFont(Ink.body(12));
        label.setForeground(Ink.FAINT);
        label.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        return label;
    }

    /** A field with its name above it, for forms where a row per field would be too much. */
    static JPanel labelled(String label, JComponent field) {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        panel.setAlignmentY(JComponent.TOP_ALIGNMENT);
        JLabel name = new JLabel(label);
        name.setFont(Ink.body(11));
        name.setForeground(Ink.DIM);
        name.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        field.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        panel.add(name);
        panel.add(Box.createVerticalStrut(6));
        panel.add(field);
        return panel;
    }

    static void open(URI uri) {
        try {
            Desktop.getDesktop().browse(uri);
        } catch (IOException | UnsupportedOperationException e) {
            try {
                new ProcessBuilder("open", uri.toString()).start();
            } catch (IOException fallback) {
                log.warn("Could not open {}", uri, fallback);
            }
        }
    }

    /**
     * Shows a file in Finder, selected. Before the first entry is saved the file does not
     * exist, and then its folder is the most there is to show.
     */
    static void reveal(Path file) {
        try {
            if (Files.exists(file)) {
                new ProcessBuilder("/usr/bin/open", "-R", file.toString()).start();
            } else if (file.getParent() != null && Files.isDirectory(file.getParent())) {
                new ProcessBuilder("/usr/bin/open", file.getParent().toString()).start();
            }
        } catch (IOException e) {
            log.warn("Could not show {}", file, e);
        }
    }

    /**
     * Opens a folder in Finder. One that does not exist yet, as the models folder before
     * the first download, opens the nearest folder above it that does.
     */
    static void folder(Path folder) {
        Path existing = folder.toAbsolutePath();
        while (existing != null && !Files.isDirectory(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return;
        }
        try {
            new ProcessBuilder("/usr/bin/open", existing.toString()).start();
        } catch (IOException e) {
            log.warn("Could not open {}", existing, e);
        }
    }
}
