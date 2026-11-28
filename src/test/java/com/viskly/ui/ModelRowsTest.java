// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.model.InstalledModel;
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

    // ---------- a load the window did not start ----------

    private static void await(String what, java.util.function.BooleanSupplier condition)
            throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(10);
        }
    }

    @Test
    void theModelLoadingAtStartupIsShownAsLoadingAndNothingCanBeUsedOrDeleted() throws Exception {
        models.seed("turbo");
        models.seed("base");
        models.settings.modelId("turbo");
        models.loadGate = new CountDownLatch(1);

        // What Spring does to the engine at launch: the load begins on a thread of the
        // engine's own, and the activity, which the window owns, knows nothing of it.
        models.engine.afterPropertiesSet();
        assertThat(models.engine.isStarting()).isTrue();
        assertThat(activity.loading()).isEmpty();

        Row turbo = row("turbo");
        assertThat(turbo.state()).as("its file is open in the runtime: not 'installed'")
                .isEqualTo(State.LOADING);
        assertThat(turbo.actions()).as("neither Use nor Delete").isEmpty();
        Row base = row("base");
        assertThat(base.state()).isEqualTo(State.INSTALLED);
        assertThat(base.actions()).containsExactly(Action.USE, Action.DELETE);
        assertThat(base.blocked()).as("greyed, both of them, until the load is over")
                .isEqualTo("Another model is being loaded.");
        assertThat(rows()).extracting(Row::primary).containsOnly(false);
        assertThat(ModelRows.summary(models.store, models.engine, activity).heading())
                .isEqualTo("Loading");
        assertThat(ModelRows.dictation(models.store, models.engine, activity, true, "R⌘").text())
                .isEqualTo("Loading the model");

        assertThat(activity.delete(turbo.installed()))
                .as("a press that was already on its way removes nothing").isFalse();
        assertThat(activity.delete(base.installed())).isFalse();
        activity.use(base.installed());
        assertThat(activity.loading()).as("and starts no second load").isEmpty();
        assertThat(models.store.isInstalled("turbo")).isTrue();
        assertThat(models.store.isInstalled("base")).isTrue();

        models.loadGate.countDown();
        await("the startup load to end", () -> !models.engine.isStarting());
        assertThat(row("turbo").state()).isEqualTo(State.ACTIVE);
        assertThat(row("base").blocked()).isEmpty();
    }

    @Test
    void duringASwitchThatFreesTheOldModelFirstThatModelCannotBeDeleted() throws Exception {
        models.seed("turbo");
        InstalledModel small = models.seed("small");
        models.engine.switchTo("small");
        models.loadGate = new CountDownLatch(1);

        // 750 MB beside 400 MB is more than the engine holds at once, so Small is freed
        // before Turbo loads, and is what the engine goes back to if Turbo fails.
        activity.use(models.store.installed("turbo").orElseThrow());
        await("Small to be freed", () -> models.engine.activeModel().isEmpty());

        Row old = row("small");
        assertThat(old.state()).isEqualTo(State.INSTALLED);
        assertThat(old.actions()).containsExactly(Action.USE, Action.DELETE);
        assertThat(old.blocked()).isNotEmpty();
        assertThat(activity.delete(small)).isFalse();
        assertThat(models.store.isInstalled("small")).isTrue();

        models.loadGate.countDown();
        await("the switch to end", () -> activity.loading().isEmpty());
        assertThat(row("small").blocked()).isEmpty();
        assertThat(activity.delete(small)).as("and afterwards it can go").isTrue();
    }

    @Test
    void oneRefreshReadsTheStoreOnce() throws Exception {
        models.seed("turbo");
        Files.write(models.directory.resolve("ggml-small.bin.part"), new byte[1000]);
        ModelRows.Disk disk = ModelRows.Disk.read(models.store);

        // Whatever happens on disk afterwards, the cards, the heading and the sidebar are
        // worked out from the one reading: they cannot disagree with each other, and none
        // of them goes back to the folder.
        Files.delete(models.store.installed("turbo").orElseThrow().location());
        Files.delete(models.directory.resolve("ggml-small.bin.part"));

        assertThat(ModelRows.rows(disk, models.engine, activity)).extracting(Row::state)
                .containsExactly(State.INSTALLED, State.PAUSED, State.NOT_INSTALLED);
        assertThat(ModelRows.summary(disk, models.engine, activity).line())
                .startsWith("1 installed, 3 MB in ").contains("of an unfinished download");
        assertThat(ModelRows.dictation(disk, models.engine, activity, true, "R⌘").text())
                .isEqualTo("Off: no model in use");
        assertThat(rows()).as("read again, it is all gone")
                .extracting(Row::state).containsOnly(State.NOT_INSTALLED);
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
