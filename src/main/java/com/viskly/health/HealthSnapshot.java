// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.health;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Whether Viskly can do its job right now, and if not, what is in the way.
 *
 * <p>Immutable and compared by value: {@link Health} publishes a new one only when it
 * differs from the last, so a listener can redraw on every one it gets.
 *
 * @param level    the worst of the problems; {@link Level#OK} when there are none
 * @param problems worst first, and within a level in the order worth fixing them
 * @param status   what is in use, for a quiet line when all is well: the model's name and
 *                 the language. Empty when no model is loaded.
 */
public record HealthSnapshot(Level level, List<Problem> problems, String status) {

    /** Before the first check. Says nothing is wrong, because nothing is known to be. */
    public static final HealthSnapshot UNKNOWN = new HealthSnapshot(Level.OK, List.of(), "");

    public enum Level {
        OK,
        /** Dictation works, but not the way the user set it up. */
        DEGRADED,
        /** Pressing the shortcut will not produce text. */
        BROKEN
    }

    /** The section of the settings window where a problem is put right. */
    public enum Fix {
        /** Nothing the settings can do: wait, or restart. */
        NONE,
        MODELS,
        GENERAL,
        PERMISSIONS
    }

    /**
     * Everything that can be wrong. The order is the order problems of one level are
     * listed in, the first being the one the menu bar tooltip names.
     */
    public enum Kind {
        SHORTCUT_INACTIVE,
        MODEL_MISSING,
        MODEL_FAILED,
        MICROPHONE_CLOSED,
        MICROPHONE_DENIED,
        MICROPHONE_RESTRICTED,
        MICROPHONE_SILENT,
        /**
         * First among the lesser ones: it is the one every rebuild of an ad-hoc build
         * brings back, and one switch ends it.
         */
        NO_ACCESSIBILITY,
        MICROPHONE_NOT_ASKED,
        MICROPHONE_FALLBACK,
        MODEL_LOADING
    }

    /**
     * @param message one line, short enough for a menu item, no full stop at the end
     * @param fix     where the user goes to put it right
     */
    public record Problem(Kind kind, Level level, String message, Fix fix) {
    }

    public HealthSnapshot {
        problems = List.copyOf(problems);
    }

    /** Sorts the problems and takes the level from the worst of them. */
    static HealthSnapshot of(List<Problem> found, String status) {
        List<Problem> sorted = found.stream()
                .sorted(Comparator.comparing(Problem::level).reversed().thenComparing(Problem::kind))
                .toList();
        Level worst = sorted.isEmpty() ? Level.OK : sorted.getFirst().level();
        return new HealthSnapshot(worst, sorted, status);
    }

    public boolean has(Kind kind) {
        return problems.stream().anyMatch(problem -> problem.kind() == kind);
    }

    /** The one to name where there is room for one only. */
    public Optional<Problem> first() {
        return problems.stream().findFirst();
    }
}
