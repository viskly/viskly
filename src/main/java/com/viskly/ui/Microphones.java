// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import com.viskly.audio.MicrophoneStatus;

/**
 * What the settings window says about the microphone: the entries of the device picker,
 * and the wording for each state the consent and the input line can be in.
 *
 * <p>Kept apart from the window so that every sentence can be checked without a screen.
 * The states matter because they are fixed in different places: a denied consent in System
 * Settings, a missing device at the back of the computer, and a consent nobody has been
 * asked for yet by simply dictating once.
 */
final class Microphones {

    /** The empty name, which {@code Settings.microphone()} uses for "whatever macOS uses". */
    static final String SYSTEM_DEFAULT = "";

    enum Level {
        /** Dictation will hear the user. */
        OK,
        /** Not working yet, and nothing is wrong: macOS has not asked. */
        WAITING,
        /** Dictation will hear nothing until something is changed. */
        MISSING
    }

    /**
     * @param badge    one or two words, shown in capitals beside the card's name
     * @param text     what is going on and what to do about it
     * @param settings whether opening the Microphone pane of System Settings would help
     */
    record Advice(Level level, String badge, String text, boolean settings) {
    }

    private Microphones() {
    }

    /**
     * The entries of the picker: the system default, what is plugged in, and then every
     * name in {@code keep} that is not. A device that was chosen and is on a desk somewhere
     * else today has to stay in the list, or saving any other setting would forget it.
     */
    static List<String> options(Collection<String> present, String... keep) {
        List<String> options = new ArrayList<>();
        options.add(SYSTEM_DEFAULT);
        for (String name : present) {
            add(options, name);
        }
        for (String name : keep) {
            add(options, name);
        }
        return List.copyOf(options);
    }

    private static void add(List<String> options, String name) {
        String clean = name == null ? "" : name.strip();
        if (!clean.isEmpty() && !options.contains(clean)) {
            options.add(clean);
        }
    }

    /** @param present the devices plugged in, or null while they have not been listed yet */
    static String label(String name, Collection<String> present) {
        if (name == null || name.isBlank()) {
            return "System default";
        }
        return present != null && !present.contains(name) ? name + " (not connected)" : name;
    }

    /** One line for the General pane: what is actually being listened on right now. */
    static String inUse(MicrophoneStatus status) {
        if (!status.lineOpen()) {
            return "No input could be opened.";
        }
        if (status.fallback()) {
            return "The chosen microphone is not connected. Using the system default until it is back.";
        }
        return status.device().isEmpty()
                ? "In use: the system default."
                : "In use: " + status.device() + ".";
    }

    /** The Permissions card. The consent decides wherever macOS gives a clear answer. */
    static Advice advice(MicrophoneStatus status) {
        return switch (status.consent()) {
            case DENIED -> new Advice(Level.MISSING, "DENIED",
                    "macOS is refusing the microphone, so every recording is silence. "
                            + "Switch Viskly on under Microphone in System Settings.", true);
            case RESTRICTED -> new Advice(Level.MISSING, "RESTRICTED",
                    "Blocked by a profile or by parental controls on this Mac. It cannot be "
                            + "changed from here: ask whoever manages the computer.", false);
            case NOT_DETERMINED -> new Advice(Level.WAITING, "NOT ASKED",
                    "macOS has not asked yet. Hold the shortcut once and choose Allow when "
                            + "the prompt appears.", false);
            case AUTHORIZED -> authorized(status);
            case UNKNOWN -> unknown(status);
        };
    }

    private static Advice authorized(MicrophoneStatus status) {
        if (!status.lineOpen()) {
            return new Advice(Level.MISSING, "NO INPUT",
                    "Allowed, but no input device could be opened. Connect a microphone, or "
                            + "pick another one under General.", false);
        }
        if (status.lastRecordingSilent()) {
            return new Advice(Level.WAITING, "SILENT",
                    "Allowed, but the last recording was pure silence. Check the input level "
                            + "in System Settings, or pick another microphone under General.",
                    false);
        }
        if (status.fallback()) {
            return new Advice(Level.OK, "GRANTED",
                    "Allowed. The chosen microphone is not connected, so the system default "
                            + "is used.", false);
        }
        return new Advice(Level.OK, "GRANTED", "Recording. Allowed, and an input is open.", false);
    }

    /** No answer from macOS: all that is left is the line and what last came out of it. */
    private static Advice unknown(MicrophoneStatus status) {
        if (!status.lineOpen()) {
            return new Advice(Level.MISSING, "NO INPUT",
                    "No input device could be opened. Connect a microphone, or pick another "
                            + "one under General.", false);
        }
        if (status.lastRecordingSilent()) {
            return new Advice(Level.MISSING, "SILENT",
                    "The last recording was pure silence, which is what macOS delivers when "
                            + "the microphone is not allowed. Check Viskly under Microphone in "
                            + "System Settings.", true);
        }
        return new Advice(Level.OK, "OPEN",
                "An input is open. macOS did not say whether recording is allowed: if "
                        + "dictations come out empty, look here again.", false);
    }
}
