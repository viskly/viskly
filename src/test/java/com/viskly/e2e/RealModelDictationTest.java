// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.viskly.asr.EngineProbes;
import com.viskly.config.VisklyProperties;
import com.viskly.model.ModelCatalog;
import com.viskly.model.ModelSpec;
import com.viskly.model.ModelStore;
import com.viskly.session.SessionEvents.TranscriptReady;

/**
 * The dictation path of {@link WiredDictationTest} with the one stand-in it still had
 * taken out: the models are real, loaded by the application's own loader, and the
 * microphone hands back recordings of speech. Not part of {@code mvn verify}: it needs
 * the model files and a few minutes.
 *
 * <pre>
 * ./scripts/make-bench-audio.sh /tmp/bench-audio
 * mvn test -Dtest=RealModelDictationTest -Dsurefire.failIfNoSpecifiedTests=false \
 *     -Dviskly.e2e.models=$HOME/.viskly/models -Dviskly.e2e.audio=/tmp/bench-audio
 * </pre>
 *
 * <p>{@code viskly.e2e.models} is a folder laid out like {@code ~/.viskly/models}. Nothing
 * in it is written: the settings, the history and the dictionary of each run live in a
 * temporary home. A model that is not in the folder is skipped, not failed. What each
 * model heard goes to {@code target/e2e-real-models.md}.
 *
 * <p><b>The thresholds.</b> The recordings are the synthetic ones of the benchmark, and
 * docs/models.md has what each model scores on them. On the eight sentences per language
 * alone, which is what is dictated here, three runs of that benchmark gave, in Polish,
 * 8 or 9 word errors in 116 for large-v3-turbo, 18 for small, 39 to 42 for base and 14 for
 * Parakeet; in English 2 to 4 in 151 for every model. The limits below are those figures
 * with half as much again, rounded up: wide enough for whisper.cpp, which does not decode
 * the same clip the same way every time, and narrow enough that a model that lost its
 * padding, its language or a piece of a long recording would not pass. They are limits for
 * a regression in the application, not a statement about the models.
 */
@EnabledIfSystemProperty(named = "viskly.e2e.models", matches = ".+")
class RealModelDictationTest {

    /** Word error rates, as fractions, that a run must stay under. */
    private record Limits(double polishSentences, double polishPassage, double english) {
    }

    private static final Map<String, Limits> LIMITS = Map.of(
            "large-v3-turbo-q5_0", new Limits(0.12, 0.08, 0.05),
            "small-q5_1", new Limits(0.24, 0.10, 0.05),
            // "Polish is not worth reading", as the table in docs/models.md puts it: one
            // word in three is wrong. The limit only says it has not got worse than that.
            "base-q5_1", new Limits(0.50, 0.20, 0.05),
            "parakeet-tdt-0.6b-v3-int8", new Limits(0.18, 0.12, 0.05),
            "moonshine-base-en", new Limits(1, 1, 0.05));

    private static final List<String> REPORT = new ArrayList<>();

    private final Path models = Path.of(System.getProperty("viskly.e2e.models"));
    private final Path audio = Path.of(System.getProperty("viskly.e2e.audio", "target/bench-audio"));

    @TempDir
    Path home;

    @AfterAll
    static void writeReport() throws IOException {
        String report = String.join("\n", REPORT) + "\n";
        System.out.println(report);
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target/e2e-real-models.md"), report);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"large-v3-turbo-q5_0", "small-q5_1", "base-q5_1",
            "parakeet-tdt-0.6b-v3-int8", "moonshine-base-en"})
    void dictatingWithTheRealModel(String id) throws IOException {
        ModelSpec spec = ModelCatalog.find(id).orElseThrow();
        boolean whisper = spec.family() == ModelSpec.Family.WHISPER;
        boolean polish = spec.family() != ModelSpec.Family.MOONSHINE;
        Limits limits = LIMITS.get(id);

        try (DictationRig rig = start(id)) {
            assumeTrue(rig.models.isInstalled(id), id + " is not in " + models);
            rig.awaitModel();
            assertThat(rig.speech.lastFailure()).as("loading %s", id).isEmpty();
            assertThat(rig.speech.activeModel().orElseThrow().id()).isEqualTo(id);
            REPORT.add("## " + id + "\n");

            // Sentences, one dictation each.
            if (polish) {
                double rate = sentences(rig, "pl");
                assertThat(rate).as("Polish word error rate of %s on the sentences", id)
                        .isLessThanOrEqualTo(limits.polishSentences());
            }
            double english = sentences(rig, "en");
            assertThat(english).as("English word error rate of %s on the sentences", id)
                    .isLessThanOrEqualTo(limits.english());
            assertThat(rig.history.count()).as("every dictation was kept").isEqualTo(polish ? 16 : 8);

            // A dictionary rule has to find its words in what a model really writes, with
            // the punctuation and the capitals a model really adds.
            rig.dictionary.add("whole team", "Platform Team");
            String ruled = dictate(rig, "en-05");
            TranscriptReady last = rig.events.of(TranscriptReady.class).getLast();
            assertThat(last.raw()).as("what %s wrote", id).containsIgnoringCase("whole team");
            assertThat(ruled).as("what was pasted").contains("Platform Team").doesNotContainIgnoringCase("whole team");
            REPORT.add("- dictionary rule on real output: \"" + last.raw() + "\" pasted as \"" + ruled + "\"");
            rig.dictionary.remove(rig.dictionary.entries().getFirst());

            // One word, shorter than whisper.cpp will decode: the session pads it and the
            // engine gives it enough encoder context to be heard right.
            if (whisper) {
                for (String clip : List.of("short-pl-01", "short-en-01")) {
                    float[] samples = EngineProbes.readWav(audio.resolve(clip + ".wav"));
                    assertThat(samples.length).as("%s needs the padding", clip).isLessThan(17_600);
                    String heard = dictate(rig, clip);
                    REPORT.add("- " + clip + " (" + samples.length * 1000 / 16_000 + " ms, padded): \""
                            + reference(clip) + "\" heard as \"" + heard + "\"");
                    // "OK" for "Okay" is a spelling, not a mishearing.
                    assertThat(EngineProbes.wordErrors(reference(clip), heard.replaceAll("(?i)\\bok\\b", "okay")))
                            .as("%s heard \"%s\" for \"%s\"", id, heard, reference(clip)).isZero();
                }
            }

            // A passage well past 30 seconds: whisper.cpp walks it in windows, the
            // sherpa-onnx models get it in pieces cut at pauses. Nothing may go missing.
            for (String language : polish ? List.of("pl", "en") : List.of("en")) {
                String clip = language + "-long";
                String heard = dictate(rig, clip);
                int said = EngineProbes.words(reference(clip));
                int got = EngineProbes.words(heard);
                double rate = EngineProbes.wordErrors(reference(clip), heard) / (double) said;
                REPORT.add(String.format(Locale.ROOT, "- %s (%.0f s): %d of %d words, word error rate %.1f%%",
                        clip, EngineProbes.readWav(audio.resolve(clip + ".wav")).length / 16000.0,
                        got, said, 100 * rate));
                REPORT.add("  - heard: " + heard);
                assertThat(got).as("words of %s that came back from %s", clip, id)
                        .isBetween((int) Math.floor(said * 0.95), (int) Math.ceil(said * 1.05));
                assertThat(rate).as("word error rate of %s on %s", id, clip)
                        .isLessThanOrEqualTo(language.equals("pl") ? limits.polishPassage() : limits.english());
            }
            REPORT.add("");
        }
    }

    @Test
    void switchingBetweenRealModelsWhileTheApplicationRuns() throws IOException {
        String turbo = "large-v3-turbo-q5_0";
        String parakeet = "parakeet-tdt-0.6b-v3-int8";
        try (DictationRig rig = start(turbo)) {
            assumeTrue(rig.models.isInstalled(turbo) && rig.models.isInstalled(parakeet),
                    "needs both " + turbo + " and " + parakeet + " in " + models);
            rig.awaitModel();
            REPORT.add("## Switching in one process: turbo, Parakeet, turbo\n");

            for (String id : List.of(turbo, parakeet, turbo)) {
                // The first is the model it started with: a switch to it changes nothing.
                assertThat(rig.speech.switchTo(id)).as("switching to %s", id).isTrue();
                assertThat(rig.speech.activeModel().orElseThrow().id()).isEqualTo(id);
                assertThat(rig.speech.isSwitching()).isFalse();
                assertThat(rig.settings.modelId()).as("the choice is remembered").isEqualTo(id);
                for (String clip : List.of("pl-05", "en-07")) {
                    String heard = dictate(rig, clip);
                    int errors = EngineProbes.wordErrors(reference(clip), heard);
                    REPORT.add("- " + id + ", " + clip + ": " + errors + " word errors: " + heard);
                    assertThat(errors).as("%s after the switch heard \"%s\"", id, heard).isLessThanOrEqualTo(2);
                }
            }
            assertThat(rig.history.count()).isEqualTo(6);
            REPORT.add("");
        }
    }

    // ------------------------------------------------------------------ helpers

    /** The application on this model: the settings name it, as if it had been chosen before. */
    private DictationRig start(String id) throws IOException {
        Files.createDirectories(home.resolve(".viskly"));
        Files.writeString(home.resolve(".viskly").resolve("config.properties"), "model.id=" + id + "\n");
        VisklyProperties shipped = new VisklyProperties(models.resolve(ModelStore.FILE), "pl", 0,
                new VisklyProperties.Hotkey("RIGHT_COMMAND"),
                new VisklyProperties.Audio(16_000, 300, 300),
                new VisklyProperties.Inject(true, 40, 200),
                new VisklyProperties.Ui(40),
                new VisklyProperties.Asr(true, 96, false));
        DictationRig rig = new DictationRig(home, shipped, null);
        rig.settings.handsFreeEnabled(false); // see WiredDictationTest: only to save the hold
        return rig;
    }

    /** Dictates the eight sentences of a language and returns their word error rate. */
    private double sentences(DictationRig rig, String language) throws IOException {
        int errors = 0;
        int words = 0;
        for (int i = 1; i <= 8; i++) {
            String clip = language + "-0" + i;
            String heard = dictate(rig, clip);
            int wrong = EngineProbes.wordErrors(reference(clip), heard);
            errors += wrong;
            words += EngineProbes.words(reference(clip));
            REPORT.add("- " + clip + ": " + wrong + " word errors: " + heard);
        }
        REPORT.add(String.format(Locale.ROOT, "- **%s sentences: %d of %d words wrong, %.1f%%**",
                language, errors, words, 100.0 * errors / words));
        return errors / (double) words;
    }

    /** One dictation of a recording in its own language; what was pasted, or nothing. */
    private String dictate(DictationRig rig, String clip) throws IOException {
        rig.settings.language(clip.replaceFirst("^(short|mid)-", "").substring(0, 2));
        int pasted = rig.injector.inserted.size();
        rig.dictate(EngineProbes.readWav(audio.resolve(clip + ".wav")));
        return rig.injector.inserted.size() > pasted ? rig.injector.inserted.getLast() : "";
    }

    private String reference(String clip) throws IOException {
        return Files.readString(audio.resolve(clip + ".txt")).strip();
    }
}
