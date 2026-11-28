// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.asr.TranscriptionEngine.Request;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelSpec;
import com.viskly.model.ModelStore;
import com.viskly.settings.Settings;
import com.viskly.settings.TestSettings;

/** Switching, with engines that are only names: no model and no native library. */
class SpeechEngineTest {

    private static final Request REQUEST = new Request("pl", "");
    private static final float[] AUDIO = new float[16_000];

    @TempDir
    Path home;

    private Path models;
    private Settings settings;
    private ModelStore store;
    /** What happened, in order: "load a", "close a". */
    private final List<String> events = new ArrayList<>();
    /** Models the loader refuses, by name. */
    private final List<String> broken = new ArrayList<>();

    private SpeechEngine engine;

    @BeforeEach
    void start() {
        models = home.resolve("models");
        settings = TestSettings.in(home, models.resolve("ggml-a.bin"));
        store = new ModelStore(models, settings, List.of());
        engine = new SpeechEngine(store, this::load);
    }

    private synchronized TranscriptionEngine load(InstalledModel model) throws ModelLoadException {
        events.add("load " + model.name());
        if (broken.contains(model.name())) {
            throw new ModelLoadException(model.name() + " is damaged.");
        }
        return new Fake(model.name());
    }

    private class Fake implements TranscriptionEngine {
        private final String name;
        private boolean closed;

        Fake(String name) {
            this.name = name;
        }

        @Override
        public String transcribe(float[] samples, Request request) {
            return closed ? "" : "heard by " + name;
        }

        @Override
        public boolean isReady() {
            return !closed;
        }

        @Override
        public void close() {
            closed = true;
            synchronized (SpeechEngineTest.this) {
                events.add("close " + name);
            }
        }
    }

    /** A ggml file on disk, so the store can find it again; small unless told otherwise. */
    private InstalledModel model(String name, int ramMegabytes) throws IOException {
        Files.createDirectories(models);
        Path file = models.resolve("ggml-" + name + ".bin");
        Files.writeString(file, name);
        return new InstalledModel("", name, ModelSpec.Family.WHISPER, file, Files.size(file), ramMegabytes);
    }

    @Test
    void startingWithNoModelIsQuietAndNotReady() {
        engine.afterPropertiesSet();

        assertThat(engine.isStarting()).as("nothing to wait for").isFalse();
        assertThat(engine.isReady()).isFalse();
        assertThat(engine.activeModel()).isEmpty();
        assertThat(engine.lastFailure()).isEmpty();
        assertThatThrownBy(() -> engine.transcribe(AUDIO, REQUEST)).as("no model is not the same as silence")
                .isInstanceOf(TranscriptionFailed.class).hasMessage("no speech model is loaded");
        assertThat(events).isEmpty();
    }

    @Test
    void aDictationRecordedDuringASwitchThatLeavesNoModelFailsWithTheReasonInsteadOfHearingNothing()
            throws IOException {
        // Two large models: the working one is freed first. The new one will not load and
        // neither will the old one again. The key recorded all the while, in good faith.
        InstalledModel a = model("a", 1100);
        InstalledModel b = model("b", 1300);
        engine.switchTo(a);
        broken.add("a");
        broken.add("b");

        assertThat(engine.switchTo(b)).isFalse();

        assertThat(engine.isReady()).isFalse();
        assertThatThrownBy(() -> engine.transcribe(AUDIO, REQUEST))
                .isInstanceOf(TranscriptionFailed.class)
                .hasMessage("no speech model is loaded: b is damaged.");
    }

    @Test
    void whateverAnEngineThrowsComesOutAsAFailedTranscriptionAndNeverAsAnError() throws IOException {
        InstalledModel a = model("a", 100);
        Throwable[] thrown = {new UnsatisfiedLinkError("whisper_full")};
        SpeechEngine fragile = new SpeechEngine(store, model -> new Fake(model.name()) {
            @Override
            public String transcribe(float[] samples, Request request) {
                if (thrown[0] instanceof Error error) {
                    throw error;
                }
                throw (RuntimeException) thrown[0];
            }
        });
        fragile.switchTo(a);

        assertThatThrownBy(() -> fragile.transcribe(AUDIO, REQUEST))
                .isInstanceOf(TranscriptionFailed.class).hasCause(thrown[0]);

        thrown[0] = new TranscriptionFailed("whisper_full returned -6");
        assertThatThrownBy(() -> fragile.transcribe(AUDIO, REQUEST)).as("the engine's own reason, not wrapped")
                .isSameAs(thrown[0]);

        // And the lock was given back each time: a switch still goes through.
        assertThat(fragile.switchTo(model("b", 100))).isTrue();
    }

    @Test
    void theStoreIsToldWhatIsBeingLoadedSoItCannotBeDeletedMeanwhile() throws IOException {
        InstalledModel a = model("a", 100);
        List<Boolean> deletable = new ArrayList<>();
        SpeechEngine watching = new SpeechEngine(store, model -> {
            deletable.add(store.delete(model));
            return new Fake(model.name());
        });

        assertThat(watching.switchTo(a)).isTrue();

        assertThat(deletable).containsExactly(false);
        assertThat(a.location()).exists();
        watching.destroy();
        assertThat(store.delete(a)).as("once nothing holds it").isTrue();
    }

    @Test
    void startingLoadsWhatTheSettingsNameWithoutRewritingThem() throws Exception {
        model("a", 100);

        engine.afterPropertiesSet();
        engine.awaitStartup();

        assertThat(engine.isReady()).isTrue();
        assertThat(engine.activeModel().orElseThrow().location()).isEqualTo(models.resolve("ggml-a.bin"));
        assertThat(engine.transcribe(AUDIO, REQUEST)).isEqualTo("heard by ggml-a.bin");
        assertThat(settings.file()).as("nothing was saved").doesNotExist();
    }

    @Test
    void aModelThatWillNotLoadAtStartupLeavesAReasonAndARunningApplication() throws Exception {
        model("a", 100);
        broken.add("ggml-a.bin");

        engine.afterPropertiesSet();
        engine.awaitStartup();

        assertThat(engine.isStarting()).isFalse();
        assertThat(engine.isReady()).isFalse();
        assertThat(engine.lastFailure().orElseThrow().reason()).isEqualTo("ggml-a.bin is damaged.");
        assertThat(engine.lastFailure().orElseThrow().model().location()).isEqualTo(models.resolve("ggml-a.bin"));
    }

    @Test
    void switchingMakesTheNewModelTheOneInUseAndSavesTheChoice() throws IOException {
        InstalledModel a = model("a", 100);
        InstalledModel b = model("b", 100);
        engine.switchTo(a);

        assertThat(engine.switchTo(b)).isTrue();

        assertThat(engine.activeModel()).contains(b);
        assertThat(engine.transcribe(AUDIO, REQUEST)).isEqualTo("heard by b");
        assertThat(settings.modelPath()).isEqualTo(b.location());
        assertThat(store.isActive(b)).isTrue();
        assertThat(store.isActive(a)).isFalse();
        // Small models: the new one is loaded before the old one is let go.
        assertThat(events).containsExactly("load a", "load b", "close a");
    }

    @Test
    void aFailedSwitchKeepsThePreviousModelTheSettingsAndTheReason() throws IOException {
        InstalledModel a = model("a", 100);
        InstalledModel b = model("b", 100);
        engine.switchTo(a);
        broken.add("b");

        assertThat(engine.switchTo(b)).isFalse();

        assertThat(engine.isReady()).isTrue();
        assertThat(engine.activeModel()).contains(a);
        assertThat(engine.transcribe(AUDIO, REQUEST)).isEqualTo("heard by a");
        assertThat(settings.modelPath()).isEqualTo(a.location());
        assertThat(engine.lastFailure().orElseThrow().model()).isEqualTo(b);
        assertThat(engine.lastFailure().orElseThrow().reason()).isEqualTo("b is damaged.");
        assertThat(events).as("the working model was never closed").containsExactly("load a", "load b");
        assertThat(store.delete(b)).as("the one that failed is not in use").isTrue();
    }

    @Test
    void largeModelsAreNeverInMemoryTogether() throws IOException {
        InstalledModel a = model("a", 1100);
        InstalledModel b = model("b", 1300);
        engine.switchTo(a);

        assertThat(engine.switchTo(b)).isTrue();

        assertThat(events).containsExactly("load a", "close a", "load b");
    }

    @Test
    void aFailedSwitchBetweenLargeModelsLoadsThePreviousOneAgain() throws IOException {
        InstalledModel a = model("a", 1100);
        InstalledModel b = model("b", 1300);
        engine.switchTo(a);
        broken.add("b");

        assertThat(engine.switchTo(b)).isFalse();

        assertThat(events).containsExactly("load a", "close a", "load b", "load a");
        assertThat(engine.activeModel()).contains(a);
        assertThat(engine.transcribe(AUDIO, REQUEST)).isEqualTo("heard by a");
        assertThat(settings.modelPath()).isEqualTo(a.location());
        assertThat(store.isActive(a)).isTrue();
        assertThat(engine.lastFailure().orElseThrow().model()).isEqualTo(b);
    }

    @Test
    void theReasonIsForgottenOnceALoadSucceeds() throws IOException {
        InstalledModel a = model("a", 100);
        InstalledModel b = model("b", 100);
        broken.add("b");
        engine.switchTo(b);
        assertThat(engine.lastFailure()).isPresent();

        engine.switchTo(a);

        assertThat(engine.lastFailure()).isEmpty();
    }

    @Test
    void switchingToTheModelInUseDoesNothing() throws IOException {
        InstalledModel a = model("a", 100);
        engine.switchTo(a);

        assertThat(engine.switchTo(a)).isTrue();

        assertThat(events).containsExactly("load a");
    }

    @Test
    void reloadPicksUpAFileThatAppearedAndLeavesALoadedModelAlone() throws IOException {
        assertThat(engine.reload()).isFalse();

        model("a", 100);
        assertThat(engine.reload()).isTrue();
        assertThat(engine.reload()).isTrue();

        assertThat(events).containsExactly("load ggml-a.bin");
    }

    @Test
    void anIdThatIsNotInstalledIsRefusedWithoutTouchingAnything() throws IOException {
        engine.switchTo(model("a", 100));

        assertThat(engine.switchTo("parakeet-tdt-0.6b-v3-int8")).isFalse();

        assertThat(engine.transcribe(AUDIO, REQUEST)).isEqualTo("heard by a");
    }

    @Test
    void aLoaderThatBlowsUpDoesNotTakeTheCallerWithIt() throws Exception {
        InstalledModel a = model("a", 100);
        SpeechEngine fragile = new SpeechEngine(store, model -> {
            throw new UnsatisfiedLinkError("no sherpa-onnx-jni in java.library.path");
        });

        assertThat(fragile.switchTo(a)).isFalse();
        fragile.afterPropertiesSet();
        fragile.awaitStartup();

        assertThat(fragile.isStarting()).isFalse();
        assertThat(fragile.isReady()).isFalse();
        assertThat(fragile.lastFailure().orElseThrow().reason()).contains("could not start");
    }

    @Test
    void aDictationReleasedDuringASwitchWaitsAndIsDoneByTheNewModel() throws Exception {
        InstalledModel a = model("a", 100);
        InstalledModel b = model("b", 100);
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        SpeechEngine slow = new SpeechEngine(store, model -> {
            if (model.name().equals("b")) {
                loading.countDown();
                try {
                    finish.await();
                } catch (InterruptedException e) {
                    throw new ModelLoadException("interrupted");
                }
            }
            return new Fake(model.name());
        });
        slow.switchTo(a);

        CompletableFuture<Boolean> switched = CompletableFuture.supplyAsync(() -> slow.switchTo(b));
        assertThat(loading.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(slow.isSwitching()).isTrue();
        assertThat(slow.isReady()).as("the key still records").isTrue();
        CountDownLatch asking = new CountDownLatch(1);
        CompletableFuture<String> heard = CompletableFuture.supplyAsync(() -> {
            asking.countDown();
            return slow.transcribe(AUDIO, REQUEST);
        });
        // Not done proves nothing about a task that has not begun: first it is seen to
        // be running, then given the time to get through if nothing held it back.
        assertThat(asking.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(100);
        assertThat(heard).as("held back until the switch is over").isNotDone();

        finish.countDown();

        assertThat(switched.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(heard.get(5, TimeUnit.SECONDS)).isEqualTo("heard by b");
        assertThat(slow.isSwitching()).isFalse();
    }

    // ---------- the load at startup, which nothing waits for ----------

    /** An engine whose loader stops inside the load until the test lets it go on. */
    private final class Held {
        final CountDownLatch loading = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);
        final SpeechEngine engine = new SpeechEngine(store, model -> {
            loading.countDown();
            try {
                finish.await();
            } catch (InterruptedException e) {
                throw new ModelLoadException("interrupted");
            }
            return load(model);
        });
    }

    @Test
    void startupDoesNotWaitForTheModelAndRefusesDictationUntilItIsThere() throws Exception {
        model("a", 100);
        Held held = new Held();
        List<String> seen = new ArrayList<>();
        held.engine.onChange(() -> {
            synchronized (seen) {
                seen.add(held.engine.isStarting() ? "starting" : held.engine.isReady() ? "ready" : "off");
            }
        });

        held.engine.afterPropertiesSet(); // returns while the loader is still held

        assertThat(held.loading.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(held.engine.isStarting()).isTrue();
        assertThat(held.engine.isSwitching()).as("the window shows it is busy").isTrue();
        assertThat(held.engine.isReady()).as("a press now is refused, not recorded").isFalse();
        assertThat(held.engine.activeModel()).isEmpty();

        held.finish.countDown();
        held.engine.awaitStartup();

        assertThat(held.engine.isStarting()).isFalse();
        assertThat(held.engine.isSwitching()).isFalse();
        assertThat(held.engine.isReady()).isTrue();
        assertThat(held.engine.transcribe(AUDIO, REQUEST)).isEqualTo("heard by ggml-a.bin");
        synchronized (seen) {
            assertThat(seen).as("whoever shows the state is told when it is over").last().isEqualTo("ready");
        }
    }

    @Test
    void aSwitchAskedForDuringTheStartupLoadStillRecordsOnceThatLoadIsOver() throws Exception {
        model("a", 100);
        InstalledModel b = model("b", 100);
        Held held = new Held();
        held.engine.afterPropertiesSet();
        assertThat(held.loading.await(5, TimeUnit.SECONDS)).isTrue();

        CountDownLatch asking = new CountDownLatch(1);
        CompletableFuture<Boolean> switched = CompletableFuture.supplyAsync(() -> {
            asking.countDown();
            return held.engine.switchTo(b);
        });
        // Seen to have begun, then given a moment in which it would finish if the startup
        // load did not hold it back.
        assertThat(asking.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(50);
        assertThat(switched).as("waiting for the startup load").isNotDone();
        assertThat(held.engine.isReady()).as("still the startup load").isFalse();
        held.finish.countDown();

        assertThat(switched.get(5, TimeUnit.SECONDS)).isTrue();
        held.engine.awaitStartup();
        assertThat(held.engine.activeModel()).contains(b);
        assertThat(held.engine.isReady()).isTrue();
    }

    @Test
    void quittingDuringTheStartupLoadWaitsForItAndFreesWhatItLoaded() throws Exception {
        model("a", 100);
        Held held = new Held();
        held.engine.afterPropertiesSet();
        assertThat(held.loading.await(5, TimeUnit.SECONDS)).isTrue();

        CountDownLatch quitting = new CountDownLatch(1);
        CompletableFuture<Void> quit = CompletableFuture.runAsync(() -> {
            quitting.countDown();
            held.engine.destroy();
        });
        assertThat(quitting.await(5, TimeUnit.SECONDS)).as("the quit is under way").isTrue();
        Thread.sleep(100);
        assertThat(quit).as("the model is not freed under the call that is loading it").isNotDone();

        held.finish.countDown();
        quit.get(5, TimeUnit.SECONDS);
        held.engine.awaitStartup();

        assertThat(events).containsExactly("load ggml-a.bin", "close ggml-a.bin");
        assertThat(held.engine.isReady()).isFalse();
        assertThat(held.engine.isStarting()).isFalse();
    }

    @Test
    void nothingIsLoadedOnceTheEngineHasBeenShutDown() throws Exception {
        InstalledModel a = model("a", 100);
        engine.destroy();

        // The startup thread reaching the lock after the application began to quit.
        engine.afterPropertiesSet();
        engine.awaitStartup();
        assertThat(engine.switchTo(a)).isFalse();

        assertThat(events).as("no native load in a process that is going away").isEmpty();
        assertThat(engine.isReady()).isFalse();
    }

    @Test
    void shuttingDownClosesTheModel() throws IOException {
        engine.switchTo(model("a", 100));

        engine.destroy();

        assertThat(events).containsExactly("load a", "close a");
        assertThat(engine.isReady()).isFalse();
        assertThat(store.isActive(model("a", 100))).isFalse();
    }
}
