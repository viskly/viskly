// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.ui.ModelRows.Action;
import com.viskly.ui.ModelRows.Row;
import com.viskly.ui.ModelRows.State;
import com.viskly.ui.ModelRows.Tone;

/**
 * What the Models section says about models that are on disk or are not, with nothing
 * under way. The states a download passes through are in {@link ModelActivityTest}.
 */
class ModelRowsTest {

    @TempDir
    Path home;

    private FakeModels models;
    private ModelActivity activity;

    @BeforeEach
    void start() throws Exception {
        models = new FakeModels(home, List.of(
                FakeModels.whisper("turbo", "Turbo", 3_000_000, 750),
                FakeModels.whisper("small", "Small", 2_000_000, 400),
                FakeModels.whisper("base", "Base", 1_000_000, 220)));
        activity = new ModelActivity(models.store, models.engine);
    }

    @AfterEach
    void stop() {
        models.close();
    }

    private List<Row> rows() {
        return ModelRows.rows(models.store, models.engine, activity);
    }

    private Row row(String key) {
        return rows().stream().filter(row -> row.key().equals(key)).findFirst().orElseThrow();
    }

    @Test
    void aFreshInstallOffersTheCatalogueInItsOrderWithOneBrightButton() {
        assertThat(rows()).extracting(Row::key).containsExactly("turbo", "small", "base");
        assertThat(rows()).allSatisfy(row -> {
            assertThat(row.state()).isEqualTo(State.NOT_INSTALLED);
            assertThat(row.actions()).containsExactly(Action.DOWNLOAD);
            assertThat(row.blocked()).isEmpty();
        });
        assertThat(rows()).extracting(Row::primary).containsExactly(true, false, false);
        assertThat(row("turbo").facts()).containsExactly(
                "99 languages", "3 MB download", "about 750 MB of memory", "MIT licence");

        assertThat(ModelRows.summary(models.store, models.engine, activity).heading())
                .isEqualTo("No model yet");
        assertThat(ModelRows.dictation(models.store, models.engine, activity, true, "R⌘"))
                .isEqualTo(new ModelRows.Dictation("Off: no model installed", Tone.BAD));
    }

    @Test
    void theModelInUseComesFirstAndCannotBeDeleted() throws Exception {
        models.seed("turbo");
        models.seed("base");
        models.engine.switchTo("base");

        assertThat(rows()).extracting(Row::key).containsExactly("base", "turbo", "small");
        assertThat(row("base").state()).isEqualTo(State.ACTIVE);
        assertThat(row("base").actions()).isEmpty();
        assertThat(row("turbo").state()).isEqualTo(State.INSTALLED);
        assertThat(row("turbo").actions()).containsExactly(Action.USE, Action.DELETE);
        assertThat(row("turbo").facts()).contains("3 MB on disk");
        assertThat(rows()).as("nothing is urgent while a model works")
                .extracting(Row::primary).containsOnly(false);

        ModelRows.Summary summary = ModelRows.summary(models.store, models.engine, activity);
        assertThat(summary.heading()).isEqualTo("Ready");
        assertThat(summary.line()).startsWith("2 installed, 4 MB in ");
        assertThat(ModelRows.dictation(models.store, models.engine, activity, true, "R⌘").text())
                .isEqualTo("Listening on R⌘");
        assertThat(ModelRows.dictation(models.store, models.engine, activity, false, "R⌘").text())
                .isEqualTo("Off: the shortcut is not installed");
    }

    @Test
    void aModelThatWouldNotLoadSaysWhyAndThatThePreviousOneStays() throws Exception {
        models.seed("turbo");
        models.seed("small");
        models.engine.switchTo("small");
        models.broken.put("Turbo", "whisper.cpp could not load ggml-turbo.bin: the file is damaged");

        assertThat(models.engine.switchTo("turbo")).isFalse();

        Row turbo = row("turbo");
        assertThat(turbo.state()).isEqualTo(State.LOAD_FAILED);
        assertThat(turbo.status()).isEqualTo("whisper.cpp could not load ggml-turbo.bin: "
                + "the file is damaged. Small is still in use.");
        assertThat(turbo.actions()).containsExactly(Action.RELOAD, Action.DELETE);
        assertThat(row("small").state()).isEqualTo(State.ACTIVE);
        assertThat(ModelRows.dictation(models.store, models.engine, activity, true, "R⌘").text())
                .isEqualTo("Listening on R⌘");
    }

    @Test
    void withNothingInUseAFailedLoadIsTheReasonDictationIsOff() throws Exception {
        models.seed("turbo");
        models.broken.put("Turbo", "The whisper.cpp runtime could not start.");

        models.engine.switchTo("turbo");

        Row turbo = row("turbo");
        assertThat(turbo.status()).endsWith("No model is in use.");
        assertThat(turbo.primary()).as("trying it again is the one thing to do").isTrue();
        assertThat(ModelRows.summary(models.store, models.engine, activity).heading())
                .isEqualTo("It did not load");
        assertThat(ModelRows.dictation(models.store, models.engine, activity, true, "R⌘"))
                .isEqualTo(new ModelRows.Dictation("Off: model did not load", Tone.BAD));
    }

    @Test
    void installedButNeverLoadedIsNotCalledMissing() throws Exception {
        models.seed("small");

        assertThat(row("small").primary()).isTrue();
        assertThat(ModelRows.summary(models.store, models.engine, activity).heading())
                .isEqualTo("None in use");
        assertThat(ModelRows.dictation(models.store, models.engine, activity, true, "R⌘").text())
                .isEqualTo("Off: no model in use");
    }

    @Test
    void aFileOfTheUsersOwnIsListedAfterTheInstalledOnesAndCanBeDeleted() throws Exception {
        models.seed("base");
        FakeModels.ggml(models.directory.resolve("ggml-medium-q8_0.bin"), 12_000_000);

        Row own = rows().get(1);
        assertThat(rows()).extracting(Row::state)
                .containsExactly(State.INSTALLED, State.INSTALLED, State.NOT_INSTALLED, State.NOT_INSTALLED);
        assertThat(own.name()).isEqualTo("medium-q8_0");
        assertThat(own.id()).isEmpty();
        assertThat(own.facts().getFirst()).isEqualTo("12 MB on disk");
        assertThat(own.facts().get(1)).endsWith("estimated");
        assertThat(own.actions()).containsExactly(Action.USE, Action.DELETE);
    }

    @Test
    void aFileOutsideTheModelsFolderHasNoDeleteButton() throws Exception {
        Path elsewhere = FakeModels.ggml(home.resolve("elsewhere/ggml-mine.bin"), 12_000_000);
        models.settings.modelPath(elsewhere);

        Row own = rows().getFirst();
        assertThat(own.name()).isEqualTo("mine");
        assertThat(own.actions()).as("the store would refuse, so it is not offered")
                .containsExactly(Action.USE);
    }

    @Test
    void sizesAreDecimalAsTheDocumentationQuotesThem() {
        assertThat(ModelRows.size(574_041_195L)).isEqualTo("574 MB");
        assertThat(ModelRows.size(1_081_140_203L)).isEqualTo("1.08 GB");
        assertThat(ModelRows.size(59_707_625L)).isEqualTo("60 MB");
        assertThat(ModelRows.size(300_000)).isEqualTo("1 MB");
        assertThat(ModelRows.size(0)).isEqualTo("0 MB");
        assertThat(ModelRows.of(241_000_000L, 574_041_195L)).isEqualTo("241 of 574 MB");
        assertThat(ModelRows.of(240_000_000L, 1_081_140_203L)).isEqualTo("0.24 of 1.08 GB");
        assertThat(ModelRows.memory(750)).isEqualTo("750 MB");
        assertThat(ModelRows.memory(1600)).isEqualTo("1.6 GB");
    }

    @Test
    void aDownloadIsNeverShownAsCompleteBeforeItIs() {
        assertThat(ModelRows.percent(573_999_999L, 574_041_195L)).isEqualTo(99);
        assertThat(ModelRows.percent(574_041_195L, 574_041_195L)).isEqualTo(99);
        assertThat(ModelRows.percent(0, 0)).isZero();
    }

    @Test
    void theStoresOwnSentencesAreKeptAndJavaExceptionsAreTranslated() {
        assertThat(ModelRows.failure("The connection stalled. Starting again resumes where it stopped."))
                .isEqualTo("The connection stalled. Starting again resumes where it stopped.");
        assertThat(ModelRows.failure("Server answered 503")).isEqualTo("Server answered 503.");
        assertThat(ModelRows.failure("ConnectException: null"))
                .isEqualTo("The download server could not be reached. Check the connection.");
        assertThat(ModelRows.failure("HttpConnectTimeoutException: HTTP connect timed out"))
                .isEqualTo("The download server did not answer in time.");
        assertThat(ModelRows.failure("HttpTimeoutException: request timed out"))
                .isEqualTo("The download server did not answer in time.");
        assertThat(ModelRows.failure("IOException: No space left on device"))
                .isEqualTo("The download stopped (IOException: No space left on device).");
        assertThat(ModelRows.failure("SSLHandshakeException: null"))
                .isEqualTo("The download stopped (SSLHandshakeException).");
        assertThat(ModelRows.failure("")).isEqualTo("The download did not finish.");
    }
}
