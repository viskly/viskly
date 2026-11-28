// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.viskly.audio.MicrophoneConsent;
import com.viskly.audio.MicrophoneStatus;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelSpec;

/** What goes to the clipboard for a bug report, and above all what does not. */
class DiagnosticsTest {

    private static final String HOME = "/Users/annakowalska";

    private static final InstalledModel TURBO = new InstalledModel("large-v3-turbo-q5_0",
            "Whisper large-v3-turbo", ModelSpec.Family.WHISPER,
            Path.of(HOME, ".viskly/models/ggml-large-v3-turbo-q5_0.bin"), 574_041_195L, 750);

    private static final MicrophoneStatus WORKING =
            new MicrophoneStatus(true, "", false, MicrophoneConsent.AUTHORIZED, false);

    private static Diagnostics.Facts facts(Optional<InstalledModel> model, Optional<String> failure,
                                           MicrophoneStatus microphone) {
        return new Diagnostics.Facts("0.3.0-SNAPSHOT", "Mac OS X", "15.6.1", "aarch64", "25.0.1",
                HOME, model, failure, "pl", "RIGHT_COMMAND", true, microphone, false, true, true);
    }

    @Test
    void aWorkingInstallReadsAsOneFactPerLine() {
        assertThat(Diagnostics.text(facts(Optional.of(TURBO), Optional.empty(), WORKING))).isEqualTo("""
                Viskly: 0.3.0
                System: Mac OS X 15.6.1, aarch64
                Java: 25.0.1
                Model: large-v3-turbo-q5_0, whisper.cpp
                Language: pl
                Shortcut: RIGHT_COMMAND, active
                Microphone: line open, system default, fallback no, consent AUTHORIZED, \
                last recording silent no, usable yes
                Paste: enabled yes, possible yes
                """);
    }

    @Test
    void theHomeDirectoryAndTheAccountNameNeverAppear() {
        InstalledModel own = new InstalledModel("", "ggml-medium.bin", ModelSpec.Family.WHISPER,
                Path.of(HOME, "Documents/Models for work/ggml-medium.bin"), 1_500_000_000L, 2100);
        String text = Diagnostics.text(facts(Optional.of(own),
                Optional.of("There is no model file at " + HOME + "/.viskly/models/ggml-gone.bin."),
                WORKING));

        assertThat(text).doesNotContain(HOME).doesNotContain("annakowalska")
                .doesNotContain("Models for work");
        assertThat(text).contains("Model: own file ggml-medium.bin, whisper.cpp\n");
        assertThat(text).as("a path in a failure keeps its shape, without the home directory")
                .contains("Last load failure: There is no model file at ~/.viskly/models/ggml-gone.bin.\n");
    }

    @Test
    void anInputIsDescribedAndNeverNamed() {
        MicrophoneStatus airpods = new MicrophoneStatus(true, "Anna's AirPods Pro", true,
                MicrophoneConsent.DENIED, true);
        Diagnostics.Facts facts = new Diagnostics.Facts(null, "Mac OS X", "15.6.1", "x86_64",
                "25.0.1", HOME, Optional.empty(), Optional.empty(), "auto", "FN", false, airpods,
                true, false, false);

        String text = Diagnostics.text(facts);

        assertThat(text).doesNotContain("Anna").doesNotContain("AirPods");
        assertThat(text).contains("Viskly: development build\n")
                .contains("Model: none loaded\n")
                .contains("Shortcut: FN, not installed\n")
                .contains("Microphone: line open, a chosen input, fallback yes, consent DENIED, "
                        + "last recording silent yes, usable no\n")
                .contains("Paste: enabled no, possible no\n");
    }

    @Test
    void aChosenInputThatCouldNotBeOpenedIsToldApartFromNoneChosen() {
        MicrophoneStatus fallback = new MicrophoneStatus(true, "", true, MicrophoneConsent.AUTHORIZED, false);
        Diagnostics.Facts facts = new Diagnostics.Facts("0.3.0", "Mac OS X", "15.6.1", "aarch64",
                "25.0.1", HOME, Optional.of(TURBO), Optional.empty(), "pl", "RIGHT_COMMAND", true,
                fallback, true, true, true);

        assertThat(Diagnostics.text(facts))
                .contains("system default (one is chosen in the settings), fallback yes");
    }

    @Test
    void aMicrophoneThatCouldNotBeAskedDoesNotStopTheReport() {
        String text = Diagnostics.text(facts(Optional.of(TURBO), Optional.empty(), null));

        assertThat(text).contains("Microphone: status could not be read\n").contains("Paste: ");
    }

    @Test
    void itCarriesOnlyTheLinesListedHere() {
        String text = Diagnostics.text(facts(Optional.of(TURBO), Optional.of("It broke."), WORKING));

        assertThat(text.lines().map(line -> line.substring(0, line.indexOf(':'))))
                .as("no line for history, dictionary, snippets or anything dictated")
                .containsExactly("Viskly", "System", "Java", "Model", "Last load failure",
                        "Language", "Shortcut", "Microphone", "Paste");
    }
}
