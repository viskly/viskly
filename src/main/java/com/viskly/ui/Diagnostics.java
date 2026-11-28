// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.util.Locale;
import java.util.Optional;

import com.viskly.asr.SpeechEngine;
import com.viskly.audio.MicrophoneStatus;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelSpec;

/**
 * The few lines somebody is asked for when they report that dictation does not work:
 * which Viskly on which Mac, which model, and the state of the three things that fail in
 * silence (the microphone, the shortcut, the paste).
 *
 * <p>It goes to the clipboard and from there into a public issue, so what matters most is
 * what it leaves out. Nothing that was ever dictated, nothing from the dictionary or the
 * snippets, no account name, and no path and no file name at all. Replacing the home
 * directory by a tilde, which is what this did at first, covers one spelling of one
 * folder: a model on "/Volumes/Anna's SSD" went out whole, and so did a home directory
 * typed in another case. So the reason a model would not load is reported as what kind of
 * failure it was and what kind of file, never in the engine's own words, which quote the
 * path; and a model of the user's own is "own file" and its size, because its name is
 * something they chose. The microphone is described, not named, for the same reason: an
 * input called after its owner ("Anna's AirPods") is exactly the kind of thing a person
 * does not expect to have pasted into a bug tracker.
 *
 * <p>The assembly is separate from the gathering so that it can be tested without a
 * microphone, an engine or a screen.
 */
final class Diagnostics {

    private Diagnostics() {
    }

    /**
     * Everything the text is made from.
     *
     * @param version     the Viskly version, or null for a build run from Maven
     * @param home        the home directory, to be kept out of the text
     * @param model       the model in use, if one is
     * @param loadFailure the model that would not load last and the engine's reason, if
     *                    that is the state of things; the text carries a summary of it
     * @param shortcut    the name of the modifier, as the settings store it
     */
    record Facts(String version, String osName, String osVersion, String architecture,
                 String javaVersion, String home, Optional<InstalledModel> model,
                 Optional<SpeechEngine.LoadFailure> loadFailure, String language, String shortcut,
                 boolean shortcutActive, MicrophoneStatus microphone, boolean chosenMicrophone,
                 boolean pasteEnabled, boolean canPaste) {
    }

    /** What the system and the engine say right now. The rest is handed in by the window. */
    static Facts gather(SpeechEngine engine, String language, String shortcut,
                        boolean shortcutActive, MicrophoneStatus microphone,
                        boolean chosenMicrophone, boolean pasteEnabled, boolean canPaste) {
        return new Facts(Diagnostics.class.getPackage().getImplementationVersion(),
                System.getProperty("os.name"), System.getProperty("os.version"),
                System.getProperty("os.arch"), System.getProperty("java.version"),
                System.getProperty("user.home"), engine.activeModel(),
                engine.lastFailure(),
                language, shortcut, shortcutActive, microphone, chosenMicrophone,
                pasteEnabled, canPaste);
    }

    static String text(Facts facts) {
        StringBuilder text = new StringBuilder();
        line(text, "Viskly", facts.version() == null ? "development build"
                : facts.version().replaceFirst("-SNAPSHOT$", ""));
        line(text, "System", facts.osName() + " " + facts.osVersion() + ", " + facts.architecture());
        line(text, "Java", facts.javaVersion());
        line(text, "Model", facts.model().map(Diagnostics::model).orElse("none loaded"));
        facts.loadFailure().ifPresent(failure -> line(text, "Last load failure", failure(failure)));
        line(text, "Language", facts.language());
        line(text, "Shortcut", facts.shortcut() + ", " + (facts.shortcutActive() ? "active" : "not installed"));

        MicrophoneStatus microphone = facts.microphone();
        line(text, "Microphone", microphone == null ? "status could not be read"
                : "line " + (microphone.lineOpen() ? "open" : "closed")
                + ", " + (microphone.device().isEmpty() ? "system default" : "a chosen input")
                + (facts.chosenMicrophone() && microphone.device().isEmpty() ? " (one is chosen in the settings)" : "")
                + ", fallback " + yes(microphone.fallback())
                + ", consent " + microphone.consent()
                + ", last recording silent " + yes(microphone.lastRecordingSilent())
                + ", usable " + yes(microphone.usable()));
        line(text, "Paste", "enabled " + yes(facts.pasteEnabled()) + ", possible " + yes(facts.canPaste()));

        // No line above takes a path. Should one ever get in, it does not leave with the
        // home directory, and so the account name, spelt out.
        String all = text.toString();
        if (facts.home() != null && !facts.home().isBlank()) {
            all = all.replace(facts.home(), "~");
        }
        return all;
    }

    /**
     * The catalogue id and runtime, which is what tells one report from another. A file of
     * the user's own has no id, and neither its name nor where it lies is anybody's
     * business; its size is the one thing about it that helps with a report.
     */
    private static String model(InstalledModel model) {
        return (model.custom() ? "own file, " + ModelRows.size(model.bytes()) : model.id())
                + ", " + runtime(model);
    }

    private static String runtime(InstalledModel model) {
        return switch (model.runtime()) {
            case WHISPER_CPP -> "whisper.cpp";
            case SHERPA_ONNX -> "sherpa-onnx";
        };
    }

    /**
     * A failed load as a category, the model and a kind of file. The engine's sentence is
     * written for the settings window, on the user's own screen, and names the file with
     * its whole path; none of it is passed on, only which of the things that go wrong it
     * was. It is told by the fixed part of the engines' sentences, since a category is all
     * they give; one that fits none of them is "other", which is still a line to go by.
     */
    static String failure(SpeechEngine.LoadFailure failure) {
        InstalledModel model = failure.model();
        String reason = failure.reason() == null ? "" : failure.reason().toLowerCase(Locale.ROOT);
        String category;
        if (reason.startsWith("there is no model file")) {
            category = "the file is missing";
        } else if (reason.startsWith("the model is incomplete")) {
            category = "a file of the model is missing";
        } else if (reason.contains("runtime could not start")) {
            category = "the runtime did not start";
        } else if (reason.contains(" could not load ")) {
            category = "the runtime could not load it";
        } else if (reason.contains(" is not a ")) {
            category = "not a model for this runtime";
        } else {
            category = "other";
        }
        return category + ": " + (model.custom() ? "own file" : model.id()) + ", "
                + runtime(model) + ", " + kind(model);
    }

    /**
     * ".bin", "folder", or "no extension". An extension is shown only when it is short and
     * plain: "ggml-medium.anna-kowalska" has one that is not.
     */
    private static String kind(InstalledModel model) {
        if (model.runtime() == ModelSpec.Runtime.SHERPA_ONNX) {
            return "folder";
        }
        String name = String.valueOf(model.location().getFileName());
        String extension = name.substring(name.lastIndexOf('.') + 1);
        return name.contains(".") && extension.matches("[A-Za-z0-9]{1,5}")
                ? "." + extension.toLowerCase(Locale.ROOT) : "no extension";
    }

    private static String yes(boolean value) {
        return value ? "yes" : "no";
    }

    private static void line(StringBuilder text, String name, String value) {
        text.append(name).append(": ").append(value).append('\n');
    }
}
