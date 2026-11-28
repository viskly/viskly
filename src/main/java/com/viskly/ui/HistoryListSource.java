// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import org.springframework.stereotype.Component;

import com.viskly.history.HistoryStore;

/**
 * Hands the history store to {@link HistoryList}.
 *
 * <p>A bridge, and a temporary one. The settings window creates its list with
 * {@code new HistoryList()}, and the list's search, export and delete need the store. Until
 * the window passes it to the constructor, this is how it gets there. The window is built
 * the first time it is shown, long after every bean exists, so the order is not in doubt.
 */
@Component
public class HistoryListSource {

    public HistoryListSource(HistoryStore history) {
        HistoryList.source(history);
    }
}
