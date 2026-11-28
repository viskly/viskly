// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.util.List;
import java.util.TreeSet;

/**
 * How long a dictation stays in the history, as the settings window offers it.
 *
 * <p>Five answers cover what people mean ("never", "a week", "a month", "a quarter", "a
 * year"). The file takes any number of days, so a value written there by hand is added to
 * the list in its place instead of being rounded to a neighbour on the next save.
 */
final class Retention {

    /** Zero is "keep forever", as in {@code Settings.historyRetentionDays()}. */
    static final List<Integer> CHOICES = List.of(0, 7, 30, 90, 365);

    private Retention() {
    }

    static List<Integer> options(int stored) {
        TreeSet<Integer> days = new TreeSet<>(CHOICES);
        days.add(Math.max(0, stored));
        return List.copyOf(days);
    }

    static String label(int days) {
        if (days <= 0) {
            return "Keep forever";
        }
        return days == 1 ? "1 day" : days + " days";
    }
}
