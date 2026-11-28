// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.model.InstalledModel;
import com.viskly.ui.ModelRows.Action;
import com.viskly.ui.ModelRows.Row;
import com.viskly.ui.ModelRows.State;

/**
 * Downloading, loading and removing as the Models section drives them, against a server
 * on this machine that misbehaves on request. No screen is involved: what the cards would
 * say is read from {@link ModelRows}.
 */
class ModelActivityTest {

    private static final long SIZE = 3_000_000;

    @TempDir
    Path home;

    private FakeModels models;
    private ModelActivity activity;
    private final AtomicInteger news = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        models = new FakeModels(home, List.of(
                FakeModels.whisper("turbo", "Turbo", SIZE, 750),
                FakeModels.whisper("small", "Small", SIZE, 400)));
        activity = quick(20, 20, 20);
    }

    /** Retries after these many milliseconds, and looks at the disk every 50. */
    private ModelActivity quick(long... retryDelays) {
        ModelActivity quick = new ModelActivity(models.store, models.engine, retryDelays, 50,
                System::nanoTime);
        quick.onChange(news::incrementAndGet);
        return quick;
    }

    @AfterEach
    void stop() {
        activity.cancel();
        models.close();
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(10);
        }
    }

    private void awaitIdle() throws InterruptedException {
        await("the download to end", () -> activity.transfer().isEmpty() && activity.loading().isEmpty());
    }

    private Row row(String key) {
        return ModelRows.rows(models.store, models.engine, activity).stream()
                .filter(row -> row.key().equals(key)).findFirst().orElseThrow();
    }

    private long requestsFor(String id) {
        return models.requests.stream().filter(request -> request.startsWith("/" + id + "/")).count();
    }

    // ---------- when it goes well ----------

    @Test
    void onAFreshInstallAFinishedDownloadIsPutToUse() throws Exception {
        activity.download("turbo");
        awaitIdle();

        assertThat(models.engine.activeModel()).map(InstalledModel::id).contains("turbo");
        assertThat(row("turbo").state()).isEqualTo(State.ACTIVE);
        assertThat(models.settings.modelId()).isEqualTo("turbo");
        assertThat(news.get()).as("the window was told").isPositive();
    }

    @Test
    void withAModelInUseAFinishedDownloadOnlyBecomesInstalled() throws Exception {
        models.seed("small");
        models.engine.switchTo("small");

        activity.download("turbo");
        awaitIdle();

        assertThat(models.engine.activeModel()).map(InstalledModel::id)
                .as("nothing is switched behind the user's back").contains("small");
        assertThat(row("turbo").state()).isEqualTo(State.INSTALLED);
        assertThat(row("turbo").actions()).containsExactly(Action.USE, Action.DELETE);
    }

    @Test
    void aFinishedDownloadThatWillNotLoadSaysSoOnItsCard() throws Exception {
        models.broken.put("Turbo", "whisper.cpp could not load ggml-turbo.bin.");

        activity.download("turbo");
        awaitIdle();

        assertThat(models.engine.activeModel()).isEmpty();
        assertThat(row("turbo").state()).isEqualTo(State.LOAD_FAILED);
        assertThat(row("turbo").status())
                .isEqualTo("whisper.cpp could not load ggml-turbo.bin. No model is in use.");
    }

    @Test
    void whileOneDownloadRunsTheOthersWaitAndTheCardCountsBytes() throws Exception {
        models.line("turbo").fast = 1_000_000;
        models.line("turbo").trickle = 400_000;

        activity.download("turbo");
        await("bytes to arrive", () -> row("turbo").state() == State.DOWNLOADING
                && activity.transfer().orElseThrow().received() >= 1_000_000);

        Row turbo = row("turbo");
        assertThat(turbo.badge()).startsWith("DOWNLOADING ");
        assertThat(turbo.progress()).isBetween(0.3f, 1f);
        assertThat(turbo.status()).contains(" of 3 MB");
        assertThat(turbo.actions()).containsExactly(Action.CANCEL);
        assertThat(row("small").blocked()).as("one transfer at a time").isNotEmpty();
        assertThat(row("small").actions()).containsExactly(Action.DOWNLOAD);
        assertThat(ModelRows.dictation(models.store, models.engine, activity, true, "R⌘").text())
                .isEqualTo("Off: still downloading");

        activity.download("small");
        assertThat(activity.transfer().orElseThrow().id()).isEqualTo("turbo");
        assertThat(requestsFor("small")).isZero();
    }

    // ---------- when the network does not hold ----------

    @Test
    void aDroppedConnectionIsResumedWithoutAnyoneAsking() throws Exception {
        models.line("turbo").cutAfter = 1_000_000; // every response dies after a megabyte

        activity.download("turbo");
        awaitIdle();

        assertThat(row("turbo").state()).isEqualTo(State.ACTIVE);
        assertThat(models.requests).containsExactly("/turbo/ggml-turbo.bin",
                "/turbo/ggml-turbo.bin bytes=1000000-", "/turbo/ggml-turbo.bin bytes=2000000-");
        assertThat(activity.problem("turbo")).isEmpty();
    }

    @Test
    void whileItWaitsToTryAgainTheCardSaysWhyAndWhatIsKept() throws Exception {
        activity = quick(60_000);
        models.line("turbo").cutAfter = 1_000_000;
        models.line("small").cutAfter = 0;

        activity.download("turbo");
        await("the wait", () -> row("turbo").state() == State.RECONNECTING);

        Row turbo = row("turbo");
        assertThat(turbo.status()).startsWith("The file is incomplete. Trying again in ")
                .endsWith(" s. 1 of 3 MB are kept.");
        assertThat(turbo.progress()).isBetween(0.33f, 0.34f);
        assertThat(turbo.actions()).containsExactly(Action.CANCEL);
        assertThat(row("small").blocked()).isNotEmpty();

        activity.cancel();
        awaitIdle();
        assertThat(row("turbo").state()).as("cancel ends the waiting too").isEqualTo(State.PAUSED);
        assertThat(activity.problem("turbo")).isEmpty();
    }

    @Test
    void aLineThatBringsNothingAnyMoreIsGivenUpAsInterruptedNotFailed() throws Exception {
        models.line("turbo").cutAfter = 1_000_000;
        activity.download("turbo");
        await("the first megabyte", () -> requestsFor("turbo") >= 2);
        models.line("turbo").cutAfter = 0; // from here on every connection dies at once
        awaitIdle();

        Row turbo = row("turbo");
        assertThat(turbo.state()).isEqualTo(State.INTERRUPTED);
        assertThat(turbo.badge()).isEqualTo("INTERRUPTED");
        assertThat(turbo.status()).startsWith("The file is incomplete. ")
                .endsWith(" of 3 MB are on disk, and Resume continues from there.");
        assertThat(turbo.actions()).containsExactly(Action.RESUME, Action.DISCARD);
        assertThat(turbo.progress()).isGreaterThan(0.3f);
        assertThat(requestsFor("turbo")).as("spaced attempts, then no more").isLessThanOrEqualTo(8);

        models.line("turbo").cutAfter = -1;
        activity.download("turbo");
        awaitIdle();
        assertThat(row("turbo").state()).as("Resume finishes it").isEqualTo(State.ACTIVE);
        assertThat(models.requests.getLast()).contains("bytes=");
    }

    @Test
    void aServerThatRefusesIsReportedAtOnceWithItsAnswer() throws Exception {
        models.line("turbo").status = 503;

        activity.download("turbo");
        awaitIdle();

        Row turbo = row("turbo");
        assertThat(turbo.state()).isEqualTo(State.FAILED);
        assertThat(turbo.status()).isEqualTo("Server answered 503.");
        assertThat(turbo.actions()).containsExactly(Action.RETRY);
        assertThat(requestsFor("turbo")).as("nothing on disk to resume, so no retry").isEqualTo(1);
    }

    @Test
    void aDamagedFileIsNotFetchedAgainUnasked() throws Exception {
        models.line("turbo").damaged = true;

        activity.download("turbo");
        awaitIdle();

        Row turbo = row("turbo");
        assertThat(turbo.state()).isEqualTo(State.FAILED);
        assertThat(turbo.status())
                .isEqualTo("The downloaded file was damaged and has been removed. Try again.");
        assertThat(requestsFor("turbo")).isEqualTo(1);
        assertThat(models.store.diskUse("turbo")).isZero();
    }

    // ---------- cancelling, and what is left ----------

    @Test
    void cancelKeepsWhatArrivedAndResumeContinuesFromIt() throws Exception {
        models.line("turbo").fast = 1_000_000;
        models.line("turbo").trickle = 200_000;
        activity.download("turbo");
        await("bytes to arrive", () -> activity.transfer()
                .filter(t -> t.received() >= 1_000_000).isPresent());

        activity.cancel();
        awaitIdle();

        Row turbo = row("turbo");
        assertThat(turbo.state()).isEqualTo(State.PAUSED);
        assertThat(turbo.badge()).startsWith("PAUSED ");
        assertThat(turbo.status()).endsWith("are on disk. Resume continues where it stopped.");
        assertThat(turbo.actions()).containsExactly(Action.RESUME, Action.DISCARD);
        assertThat(turbo.onDisk()).isGreaterThanOrEqualTo(1_000_000);
        assertThat(activity.problem("turbo")).as("a cancel is not a failure").isEmpty();

        models.line("turbo").fast = Long.MAX_VALUE;
        activity.download("turbo");
        awaitIdle();
        assertThat(row("turbo").state()).isEqualTo(State.ACTIVE);
        assertThat(models.requests.getLast()).startsWith("/turbo/ggml-turbo.bin bytes=");
    }

    @Test
    void anUnfinishedDownloadCanBeDiscarded() throws Exception {
        activity = quick();
        models.line("turbo").cutAfter = 1_000_000;
        activity.download("turbo");
        awaitIdle();
        assertThat(row("turbo").state()).isEqualTo(State.INTERRUPTED);

        assertThat(activity.discard("turbo")).isTrue();

        assertThat(models.store.diskUse("turbo")).isZero();
        assertThat(row("turbo").state()).isEqualTo(State.NOT_INSTALLED);
    }

    @Test
    void aServerThatNeverResumesIsGivenUpAfterFetchingTheModelThreeTimesOver() throws Exception {
        // A proxy that answers "the rest from byte N" with the whole file, on a line that
        // drops a little later each time. Every attempt starts at zero and gets further
        // than the one before, which used to count as progress, for ever.
        FakeModels.Line line = models.line("turbo");
        line.ignoresRange = true;
        line.cutAfter = 1_200_000;
        line.cutGrowth = 20_000;
        activity = quick(5, 5, 5);

        activity.download("turbo");
        awaitIdle();

        long fetched = 0;
        long cut = 1_200_000;
        int attempts = 0;
        while (fetched <= ModelActivity.MOST_TIMES_OVER * SIZE) {
            fetched += cut;
            cut += 20_000;
            attempts++;
        }
        assertThat(requestsFor("turbo")).as("it stopped, and where the bound says")
                .isEqualTo(attempts);
        assertThat(models.requests).as("it did ask for the rest each time")
                .filteredOn(request -> request.contains("bytes=")).hasSize(attempts - 1);
        Row turbo = row("turbo");
        assertThat(turbo.state()).isEqualTo(State.INTERRUPTED);
        assertThat(turbo.status()).startsWith(ModelActivity.IN_CIRCLES)
                .as("no promise that Resume continues: this server does not")
                .endsWith(" are on disk. Resume tries once more.")
                .doesNotContain("continues from there");
        assertThat(turbo.actions()).containsExactly(Action.RESUME, Action.DISCARD);
        assertThat(models.engine.activeModel()).isEmpty();
    }

    @Test
    void aLineThatOnlyDropsIsNotMistakenForOneThatGoesInCircles() throws Exception {
        // With resuming, each byte is fetched once however often the line drops, so the
        // bound on bytes fetched is never reached: thirty attempts, one download.
        FakeModels.Line line = models.line("turbo");
        line.cutAfter = 100_000;
        activity = quick(1, 1, 1);

        activity.download("turbo");
        awaitIdle();

        assertThat(requestsFor("turbo")).isEqualTo(30);
        assertThat(row("turbo").state()).isEqualTo(State.ACTIVE);
    }

    // ---------- using and removing ----------

    @Test
    void useLoadsOffTheCallersThreadAndShowsLoadingMeanwhile() throws Exception {
        models.seed("turbo");
        models.seed("small");
        models.engine.switchTo("small");
        models.loadMillis = 300;

        activity.use(models.store.installed("turbo").orElseThrow());

        assertThat(row("turbo").state()).isEqualTo(State.LOADING);
        assertThat(row("turbo").actions()).isEmpty();
        assertThat(row("small").blocked()).as("no second load beside the first")
                .isEqualTo("Another model is being loaded.");
        awaitIdle();
        assertThat(row("turbo").state()).isEqualTo(State.ACTIVE);
        assertThat(row("small").actions()).containsExactly(Action.USE, Action.DELETE);
        assertThat(row("small").blocked()).isEmpty();
    }

    @Test
    void theModelInUseIsNotDeletedAndAnotherOneIs() throws Exception {
        InstalledModel turbo = models.seed("turbo");
        InstalledModel small = models.seed("small");
        models.engine.switchTo(turbo);

        assertThat(activity.delete(turbo)).isFalse();
        assertThat(activity.delete(small)).isTrue();

        assertThat(row("turbo").state()).isEqualTo(State.ACTIVE);
        assertThat(row("small").state()).isEqualTo(State.NOT_INSTALLED);
    }

    // ---------- a file of the user's own ----------

    @Test
    void aChosenFileIsCopiedInAndUsed() throws Exception {
        models.seed("small");
        models.engine.switchTo("small");
        Path source = FakeModels.ggml(home.resolve("downloads/ggml-medium.bin"), 11_000_000);

        activity.install(source);
        await("the copy to load", () -> !activity.installing());

        assertThat(models.engine.activeModel()).map(InstalledModel::name).contains("ggml-medium.bin");
        assertThat(models.directory.resolve("ggml-medium.bin")).exists();
        assertThat(source).as("copied, not moved").exists();
        assertThat(activity.notice()).isEmpty();
    }

    @Test
    void aChosenFileThatWillNotLoadIsRemovedAgainAndThePreviousModelStays() throws Exception {
        models.seed("small");
        models.engine.switchTo("small");
        models.broken.put("ggml-medium.bin", "whisper.cpp could not load ggml-medium.bin.");
        Path source = FakeModels.ggml(home.resolve("downloads/ggml-medium.bin"), 11_000_000);

        activity.install(source);
        await("the attempt to end", () -> !activity.installing());

        assertThat(models.directory.resolve("ggml-medium.bin")).doesNotExist();
        assertThat(models.engine.activeModel()).map(InstalledModel::id).contains("small");
        assertThat(activity.notice()).isEqualTo("ggml-medium.bin was not added. whisper.cpp could "
                + "not load ggml-medium.bin. The copy has been removed. Small is still in use.");
    }

    @Test
    void aFileThatWasInTheFolderAlreadyIsNotDeletedForFailingToLoad() throws Exception {
        // Picked from inside the models folder, the "copy" the store hands back is the
        // file that was there all along: the user's own, and nothing this install made.
        models.seed("small");
        models.engine.switchTo("small");
        Path own = FakeModels.ggml(models.directory.resolve("ggml-medium.bin"), 11_000_000);
        models.broken.put("ggml-medium.bin", "whisper.cpp could not load ggml-medium.bin.");

        activity.install(own);
        await("the attempt to end", () -> !activity.installing());

        assertThat(own).as("it would not load, and it is still theirs").exists();
        assertThat(models.engine.activeModel()).map(InstalledModel::id).contains("small");
        assertThat(activity.notice()).isEqualTo("ggml-medium.bin was in the models folder already "
                + "and would not load. whisper.cpp could not load ggml-medium.bin. "
                + "Small is still in use.");
    }

    @Test
    void aDownloadThatLeftNothingBehindIsFailedWithTryAgainWhateverTheStoreSaid() throws Exception {
        // The store's newer refusals ("The server sent more than the file holds", "The
        // server sent something else than the model") keep no partial file, like this one:
        // what decides between Resume and Try again is what is on disk, not the sentence.
        models.line("turbo").status = 503;
        activity = quick();

        activity.download("turbo");
        awaitIdle();

        Row turbo = row("turbo");
        assertThat(models.store.diskUse("turbo")).isZero();
        assertThat(turbo.state()).isEqualTo(State.FAILED);
        assertThat(turbo.actions()).containsExactly(Action.RETRY);
        assertThat(ModelRows.failure("The server sent something else than the model. If this "
                + "network asks you to sign in first, do that and try again."))
                .as("a sentence of the store's own is shown as it stands")
                .isEqualTo("The server sent something else than the model. If this network asks "
                        + "you to sign in first, do that and try again.");
    }

    @Test
    void aFileThatIsNoModelIsRefusedWithTheStoresReason() throws Exception {
        Path source = home.resolve("notes.bin");
        Files.writeString(source, "not a model");

        activity.install(source);
        await("the answer", () -> !activity.installing());

        assertThat(activity.notice())
                .isEqualTo("That file is not a whisper.cpp model, or it is incomplete.");
        assertThat(models.directory.resolve("notes.bin")).doesNotExist();
    }
}
