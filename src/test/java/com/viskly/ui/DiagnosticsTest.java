// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.viskly.asr.SpeechEngine;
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

    private static Diagnostics.Facts facts(Optional<InstalledModel> model,
                                           Optional<SpeechEngine.LoadFailure> failure,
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
        InstalledModel gone = new InstalledModel("small", "Whisper small", ModelSpec.Family.WHISPER,
                Path.of(HOME, ".viskly/models/ggml-gone.bin"), 487_601_967L, 600);
        String text = Diagnostics.text(facts(Optional.of(own), Optional.of(new SpeechEngine.LoadFailure(
                gone, "There is no model file at " + HOME + "/.viskly/models/ggml-gone.bin.")), WORKING));

        assertThat(text).doesNotContain(HOME).doesNotContain("annakowalska")
                .doesNotContain("Models for work").doesNotContain("/");
        assertThat(text).as("a file of the user's own: what it is, not what they called it")
                .contains("Model: own file, 1.50 GB, whisper.cpp\n")
                .doesNotContain("ggml-medium");
        assertThat(text).as("a failure is a category and a kind of file, never the engine's sentence")
                .contains("Last load failure: the file is missing: small, whisper.cpp, .bin\n")
                .doesNotContain("ggml-gone");
    }

    @Test
    void aPathOutsideTheHomeDirectoryOrInAnotherCaseDoesNotGetOutEither() {
        // What replacing the home directory by a tilde did not cover: a volume named after
        // its owner, and a home directory typed in the case the file system forgives.
        InstalledModel onDisk = new InstalledModel("", "Anna Kowalska - dictation.bin",
                ModelSpec.Family.WHISPER,
                Path.of("/Volumes/Anna's SSD/Models/Anna Kowalska - dictation.bin"), 3_100_000_000L, 4200);
        String volume = Diagnostics.text(facts(Optional.empty(), Optional.of(new SpeechEngine.LoadFailure(
                onDisk, "whisper.cpp could not load Anna Kowalska - dictation.bin from "
                        + "/Volumes/Anna's SSD/Models: the file is damaged")), WORKING));
        InstalledModel otherCase = new InstalledModel("", "ggml-mine.bin", ModelSpec.Family.WHISPER,
                Path.of("/users/AnnaKowalska/models/ggml-mine.bin"), 574_000_000L, 750);
        String cased = Diagnostics.text(facts(Optional.empty(), Optional.of(new SpeechEngine.LoadFailure(
                otherCase, "There is no model file at /users/AnnaKowalska/models/ggml-mine.bin.")), WORKING));

        assertThat(volume).doesNotContainIgnoringCase("anna").doesNotContain("Volumes")
                .doesNotContain("SSD").doesNotContain("/")
                .contains("Last load failure: the runtime could not load it: own file, whisper.cpp, .bin\n");
        assertThat(cased).doesNotContainIgnoringCase("anna").doesNotContain("/")
                .contains("Last load failure: the file is missing: own file, whisper.cpp, .bin\n");
    }

    @Test
    void aFailureIsSortedByTheFixedPartOfTheEnginesSentence() {
        InstalledModel parakeet = new InstalledModel("parakeet-tdt-0.6b-v3", "Parakeet TDT 0.6B v3",
                ModelSpec.Family.NEMO_TRANSDUCER, Path.of(HOME, ".viskly/models/parakeet-tdt-0.6b-v3"),
                670_000_000L, 1600);
        InstalledModel odd = new InstalledModel("", "model.anna-kowalska", ModelSpec.Family.WHISPER,
                Path.of("/tmp/model.anna-kowalska"), 1_000_000L, 151);

        assertThat(Diagnostics.failure(new SpeechEngine.LoadFailure(parakeet,
                "The model is incomplete: tokens.txt is missing from " + HOME + "/.viskly/models/x.")))
                .isEqualTo("a file of the model is missing: parakeet-tdt-0.6b-v3, sherpa-onnx, folder");
        assertThat(Diagnostics.failure(new SpeechEngine.LoadFailure(parakeet,
                "The sherpa-onnx runtime could not start: java.lang.UnsatisfiedLinkError: " + HOME)))
                .isEqualTo("the runtime did not start: parakeet-tdt-0.6b-v3, sherpa-onnx, folder");
        assertThat(Diagnostics.failure(new SpeechEngine.LoadFailure(TURBO,
                "Whisper large-v3-turbo is not a sherpa-onnx model.")))
                .isEqualTo("not a model for this runtime: large-v3-turbo-q5_0, whisper.cpp, .bin");
        assertThat(Diagnostics.failure(new SpeechEngine.LoadFailure(odd, "Something nobody foresaw in " + HOME)))
                .as("an extension that could be a name is not shown, and neither is a sentence not known")
                .isEqualTo("other: own file, whisper.cpp, no extension");
        assertThat(Diagnostics.failure(new SpeechEngine.LoadFailure(TURBO, null)))
                .isEqualTo("other: large-v3-turbo-q5_0, whisper.cpp, .bin");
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
        String text = Diagnostics.text(facts(Optional.of(TURBO),
                Optional.of(new SpeechEngine.LoadFailure(TURBO, "It broke.")), WORKING));

        assertThat(text.lines().map(line -> line.substring(0, line.indexOf(':'))))
                .as("no line for history, dictionary, snippets or anything dictated")
                .containsExactly("Viskly", "System", "Java", "Model", "Last load failure",
                        "Language", "Shortcut", "Microphone", "Paste");
    }
}
