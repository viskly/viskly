// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.swing.SwingUtilities;

/**
 * A settings window that builds nothing and remembers which section it was asked to open,
 * for tests of when it opens. Everything before the event thread is the real thing: the
 * rules, the flags, and the refusal to open while the application is quitting.
 */
final class WatchedWindow extends SettingsWindow {

    private final List<Integer> opened = new CopyOnWriteArrayList<>();

    WatchedWindow(FakeModels models) {
        super(models.settings, models.store, models.engine,
                new ModelActivity(models.store, models.engine), null, null, null, null, null,
                null, null);
    }

    @Override
    void open(int section) {
        opened.add(section);
    }

    /** The sections asked for so far, once everything queued for the event thread has run. */
    List<Integer> opened() throws Exception {
        SwingUtilities.invokeAndWait(() -> { });
        return List.copyOf(opened);
    }
}
