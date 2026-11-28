// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import com.viskly.asr.SpeechEngine;
import com.viskly.session.SessionEvents;

/**
 * When the settings window opens by itself, and when it must not: no screen is involved,
 * only the rules. It opens for how the load at startup ended, and for a press that found
 * no model; it does not open because the application is quitting.
 */
class SettingsWindowTest {

    static {
        // Before anything touches AWT; see TrayUiTest.
        System.setProperty("java.awt.headless", "true");
    }

    @TempDir
    Path home;

    private FakeModels models;
    private WatchedWindow window;

    @BeforeEach
    void start() throws Exception {
        models = new FakeModels(home, List.of(
                FakeModels.whisper("turbo", "Turbo", 3_000_000, 750),
                FakeModels.whisper("small", "Small", 2_000_000, 400)));
        window = new WatchedWindow(models);
    }

    @AfterEach
    void stop() {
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

    /** Puts a model on disk and names it in the settings, as an install that has one. */
    private void configure(String id) throws Exception {
        models.seed(id);
        models.settings.modelId(id);
    }

    // ---------- quitting ----------

    @Test
    void quittingDoesNotAskForTheWindow() throws Exception {
        models.engine.switchTo(models.seed("turbo"));
        window.onReady();
        assertThat(window.opened()).as("a model is in use: nothing to open for").isEmpty();

        // What closing the context does, in its order: the event first, then the beans,
        // and the engine frees its model and tells whoever listens.
        window.onClosing();
        models.engine.destroy();

        assertThat(models.engine.isReady()).isFalse();
        assertThat(window.opened())
                .as("Quit, Cmd+Q and logout used to queue the settings window on Models")
                .isEmpty();
    }

    @Test
    void theContextSaysItIsClosingBeforeTheEngineFreesItsModel() throws Exception {
        configure("turbo");
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            // Handed over ready-made, so Spring knows of no dependency between the two and
            // their order of destruction is not what saves the day here: the event is.
            context.registerBean("speechEngine", SpeechEngine.class, () -> models.engine);
            context.registerBean("settingsWindow", SettingsWindow.class, () -> window);
            context.refresh();
            await("the startup load to end", () -> !models.engine.isStarting());
            assertThat(models.engine.activeModel()).isPresent();
            window.onReady();
            List<String> seen = new CopyOnWriteArrayList<>();
            models.engine.onChange(() -> seen.add("freed"));

            context.close();

            assertThat(seen).as("Spring did destroy the engine, and it did report").contains("freed");
            assertThat(models.engine.activeModel()).isEmpty();
            assertThat(window.opened()).isEmpty();
        }
    }

    @Test
    void aWindowAskedForWhileQuittingIsNotOpened() throws Exception {
        window.onReady();
        assertThat(window.opened()).containsExactly(SettingsWindow.MODEL);

        window.destroy();
        window.show();
        window.show(SettingsWindow.GENERAL);
        window.onModelMissing(new SessionEvents.ModelMissing());
        window.forwardForFailedModel();

        assertThat(window.opened()).as("nothing more after the bean was destroyed").hasSize(1);
    }

    @Test
    void quittingWhileTheStartupLoadIsFailingOpensNothing() throws Exception {
        configure("turbo");
        models.broken.put("Turbo", "whisper.cpp could not load ggml-turbo.bin.");
        models.loadGate = new CountDownLatch(1);
        models.engine.afterPropertiesSet();
        window.onReady();

        window.onClosing();
        models.loadGate.countDown();
        await("the startup load to end", () -> !models.engine.isStarting());

        assertThat(models.engine.lastFailure()).isPresent();
        assertThat(window.opened()).isEmpty();
    }

    // ---------- how the load at startup ended ----------

    @Test
    void aFirstRunOpensOnModelsAndOnlyOnce() throws Exception {
        window.onReady();
        assertThat(window.opened()).containsExactly(SettingsWindow.MODEL);

        // The download that follows, and switching afterwards, are not first runs.
        models.engine.switchTo(models.seed("turbo"));
        models.engine.switchTo(models.seed("small"));

        assertThat(window.opened()).containsExactly(SettingsWindow.MODEL);
    }

    @Test
    void aConfiguredModelThatWillNotLoadOpensItWhenTheLoadHasEndedAndNotBefore() throws Exception {
        configure("turbo");
        models.broken.put("Turbo", "whisper.cpp could not load ggml-turbo.bin.");
        models.loadGate = new CountDownLatch(1);
        models.engine.afterPropertiesSet();

        window.onReady();
        assertThat(window.opened()).as("still loading: 'not ready' is the normal case").isEmpty();

        models.loadGate.countDown();
        await("the startup load to end", () -> !models.engine.isStarting());
        assertThat(window.opened()).containsExactly(SettingsWindow.MODEL);
    }

    @Test
    void aStartupLoadThatSucceedsOpensNothing() throws Exception {
        configure("turbo");
        models.loadGate = new CountDownLatch(1);
        models.engine.afterPropertiesSet();
        window.onReady();

        models.loadGate.countDown();
        await("the startup load to end", () -> !models.engine.isStarting());

        assertThat(models.engine.activeModel()).isPresent();
        assertThat(window.opened()).isEmpty();
    }

    @Test
    void aModelFreedOrASwitchThatFailedWhileRunningIsNotAFirstRun() throws Exception {
        models.seed("turbo");
        models.engine.switchTo(models.seed("small"));
        window.onReady();

        // Turbo beside Small is too much memory, so Small is freed first, Turbo fails,
        // and Small will not come back either: no model in memory, in the middle of a day.
        models.broken.put("Turbo", "whisper.cpp could not load ggml-turbo.bin.");
        models.broken.put("Small", "whisper.cpp could not load ggml-small.bin.");
        assertThat(models.engine.switchTo("turbo")).isFalse();

        assertThat(models.engine.activeModel()).isEmpty();
        assertThat(window.opened())
                .as("the card says why, to the user who pressed Use; nothing comes forward")
                .isEmpty();
    }

    // ---------- a press that ran into something ----------

    @Test
    void aPressWithoutAModelBringsTheWindowForwardOnceUntilTheModelChanges() throws Exception {
        models.engine.switchTo(models.seed("turbo"));
        window.onReady();

        for (int press = 0; press < 4; press++) {
            window.onModelMissing(new SessionEvents.ModelMissing());
            window.forwardForFailedModel();
        }
        assertThat(window.opened()).as("once for each of the two, not once per press")
                .containsExactly(SettingsWindow.MODEL, SettingsWindow.MODEL);

        models.engine.switchTo(models.seed("small"));
        window.onModelMissing(new SessionEvents.ModelMissing());
        window.onModelMissing(new SessionEvents.ModelMissing());

        assertThat(window.opened()).as("something about the model changed: once more").hasSize(3);
    }

    // ---------- a build that fails ----------

    @Test
    void aBuildThatFailsIsUndoneAndTriedAgainTheNextTime() throws Exception {
        // No display here, so the build fails at its very first step, which is enough to
        // show what happens to a failed build: nothing is thrown at the event thread, no
        // half of a window is kept, and the next request starts the build afresh.
        SettingsWindow real = new SettingsWindow(models.settings, models.store, models.engine,
                new ModelActivity(models.store, models.engine), null, null, null, null, null,
                null, null);
        List<Throwable> thrown = new CopyOnWriteArrayList<>();
        boolean[] built = new boolean[2];

        for (int attempt = 0; attempt < 2; attempt++) {
            int index = attempt;
            SwingUtilities.invokeAndWait(() -> {
                try {
                    real.open(SettingsWindow.MODEL);
                } catch (RuntimeException | Error e) {
                    thrown.add(e);
                }
                built[index] = real.built();
            });
        }

        assertThat(thrown).isEmpty();
        assertThat(built).containsExactly(false, false);
    }
}
