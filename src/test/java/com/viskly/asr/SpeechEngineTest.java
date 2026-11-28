// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import static org.assertj.core.api.Assertions.assertThat;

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

    private final class Fake implements TranscriptionEngine {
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

        assertThat(engine.isReady()).isFalse();
        assertThat(engine.activeModel()).isEmpty();
        assertThat(engine.lastFailure()).isEmpty();
        assertThat(engine.transcribe(AUDIO, REQUEST)).isEmpty();
        assertThat(events).isEmpty();
    }

    @Test
    void startingLoadsWhatTheSettingsNameWithoutRewritingThem() throws IOException {
        model("a", 100);

        engine.afterPropertiesSet();

        assertThat(engine.isReady()).isTrue();
        assertThat(engine.activeModel().orElseThrow().location()).isEqualTo(models.resolve("ggml-a.bin"));
        assertThat(engine.transcribe(AUDIO, REQUEST)).isEqualTo("heard by ggml-a.bin");
        assertThat(settings.file()).as("nothing was saved").doesNotExist();
    }

    @Test
    void aModelThatWillNotLoadAtStartupLeavesAReasonAndARunningApplication() throws IOException {
        model("a", 100);
        broken.add("ggml-a.bin");

        engine.afterPropertiesSet();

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
    void aLoaderThatBlowsUpDoesNotTakeTheCallerWithIt() throws IOException {
        InstalledModel a = model("a", 100);
        SpeechEngine fragile = new SpeechEngine(store, model -> {
            throw new UnsatisfiedLinkError("no sherpa-onnx-jni in java.library.path");
        });

        assertThat(fragile.switchTo(a)).isFalse();
        fragile.afterPropertiesSet();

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
        CompletableFuture<String> heard = CompletableFuture.supplyAsync(() -> slow.transcribe(AUDIO, REQUEST));
        Thread.sleep(100);
        assertThat(heard).as("held back until the switch is over").isNotDone();

        finish.countDown();

        assertThat(switched.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(heard.get(5, TimeUnit.SECONDS)).isEqualTo("heard by b");
        assertThat(slow.isSwitching()).isFalse();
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
