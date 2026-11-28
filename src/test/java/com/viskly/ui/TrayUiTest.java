// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.audio.Recorder;
import com.viskly.health.HealthSnapshot;
import com.viskly.health.HealthSnapshot.Fix;
import com.viskly.health.HealthSnapshot.Kind;
import com.viskly.health.HealthSnapshot.Level;
import com.viskly.health.HealthSnapshot.Problem;
import com.viskly.hotkey.ModifierKey;
import com.viskly.session.SessionEvents;
import com.viskly.session.SessionEvents.TextNotPasted.Cause;
import com.viskly.settings.Settings;
import com.viskly.settings.TestSettings;

/**
 * The wording of the notices, how often they are shown, what the menu's first line says,
 * and how quitting ends. The menu bar item itself needs a menu bar.
 */
class TrayUiTest {

    @TempDir
    Path home;

    static {
        // Before anything touches AWT: on macOS a test JVM that initialises it otherwise
        // puts an icon in the Dock for as long as the tests run.
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void theLimitIsGivenInMinutesWhenItIsWholeMinutes() {
        assertThat(TrayUi.duration(300)).isEqualTo("5 minutes");
        assertThat(TrayUi.duration(60)).isEqualTo("1 minute");
        assertThat(TrayUi.duration(90)).isEqualTo("90 seconds");
        assertThat(TrayUi.duration(45)).isEqualTo("45 seconds");
        assertThat(TrayUi.duration(1)).isEqualTo("1 second");
    }

    @Test
    void reachingTheLimitNamesItAndSaysWhatHappensNext() {
        assertThat(TrayUi.cutShortNotice(Recorder.CutShort.LIMIT, true, 300)).containsExactly(
                "Recording stopped at 5 minutes",
                "That is the longest a single dictation can be. "
                        + "Release the key to transcribe what was recorded.");
        assertThat(TrayUi.cutShortNotice(Recorder.CutShort.LIMIT, false, 300)[1])
                .endsWith("What was recorded is being transcribed.");
    }

    @Test
    void aLostMicrophoneIsNotBlamedOnTheLimit() {
        String[] notice = TrayUi.cutShortNotice(Recorder.CutShort.DEVICE_LOST, false, 300);

        assertThat(notice[0]).isEqualTo("The microphone stopped");
        assertThat(notice[1]).doesNotContain("minutes")
                .endsWith("What was recorded is being transcribed.");
    }

    @Test
    void aPasteWithoutAccessibilitySaysWhyAndWhatToDo() {
        assertThat(TrayUi.notPastedNotice(Cause.NO_ACCESSIBILITY)).containsExactly(
                "Viskly could not paste",
                "Viskly cannot paste without Accessibility. The text is on the clipboard: "
                        + "press Cmd+V. Open Settings > Permissions to allow it.");
    }

    @Test
    void aPasteThatFailedWithTheConsentDoesNotSendTheUserToPermissions() {
        assertThat(TrayUi.notPastedNotice(Cause.NOT_DELIVERED)[1])
                .isEqualTo("The text is on the clipboard: press Cmd+V.")
                .doesNotContain("Accessibility");
    }

    @Test
    void aClipboardThatCouldNotBeWrittenIsNotAnnouncedAsTextInTheClipboard() {
        String[] notice = TrayUi.notPastedNotice(Cause.CLIPBOARD_FAILED);
        assertThat(notice[0]).isEqualTo("Viskly could not deliver the text");
        assertThat(notice[1]).doesNotContain("Cmd+V").contains("Paste last dictation");
    }

    @Test
    void aModelThatDidNotLoadIsReportedWithTheEnginesReason() {
        assertThat(TrayUi.modelFailedNotice("The file is not a whisper.cpp model")).containsExactly(
                "Viskly could not load its model",
                "The file is not a whisper.cpp model. Choose another in Settings > Models.");
        assertThat(TrayUi.modelFailedNotice("Already a sentence.")[1])
                .isEqualTo("Already a sentence. Choose another in Settings > Models.");
        assertThat(TrayUi.modelFailedNotice(" ")[1]).isEqualTo("Choose another in Settings > Models.");
        assertThat(TrayUi.modelFailedNotice(null)[1]).isEqualTo("Choose another in Settings > Models.");
    }

    // ---------- health ----------

    private static final Problem NO_MODEL = new Problem(Kind.MODEL_MISSING, Level.BROKEN,
            "No speech model. Download one in Models", Fix.MODELS);
    private static final Problem NO_PASTE = new Problem(Kind.NO_ACCESSIBILITY, Level.DEGRADED,
            "Cannot paste without Accessibility", Fix.PERMISSIONS);
    private static final Problem OTHER_MICROPHONE = new Problem(Kind.MICROPHONE_FALLBACK,
            Level.DEGRADED, "Chosen microphone not found, using the default", Fix.GENERAL);
    private static final Problem LOADING = new Problem(Kind.MODEL_LOADING, Level.DEGRADED,
            "Loading the speech model", Fix.NONE);

    @Test
    void theIconIsGreyOnlyWhenNothingIsMissing() {
        HealthSnapshot fine = new HealthSnapshot(Level.OK, List.of(), "Parakeet TDT v3 \u00b7 auto");
        HealthSnapshot degraded = new HealthSnapshot(Level.DEGRADED, List.of(NO_PASTE), "");
        HealthSnapshot broken = new HealthSnapshot(Level.BROKEN, List.of(NO_MODEL, NO_PASTE), "");

        assertThat(TrayUi.idleColor(HealthSnapshot.UNKNOWN)).isEqualTo(TrayUi.IDLE);
        assertThat(TrayUi.idleColor(fine)).isEqualTo(TrayUi.IDLE);
        assertThat(TrayUi.idleColor(degraded)).isEqualTo(TrayUi.AMBER);
        assertThat(TrayUi.idleColor(broken)).isEqualTo(TrayUi.AMBER);
        assertThat(TrayUi.AMBER).as("recording keeps a colour of its own").isNotEqualTo(TrayUi.ACTIVE);
    }

    @Test
    void theTooltipNamesTheFirstProblem() {
        assertThat(TrayUi.idleTooltip(HealthSnapshot.UNKNOWN)).isEqualTo("Viskly");
        assertThat(TrayUi.idleTooltip(new HealthSnapshot(Level.OK, List.of(), "Parakeet TDT v3 \u00b7 auto")))
                .isEqualTo("Viskly");
        assertThat(TrayUi.idleTooltip(new HealthSnapshot(Level.BROKEN, List.of(NO_MODEL, NO_PASTE), "")))
                .isEqualTo("Viskly: No speech model. Download one in Models");
    }

    @Test
    void theMenuListsEveryProblemAndEachOpensTheSectionThatFixesIt() {
        List<TrayUi.Line> lines = TrayUi.lines(new HealthSnapshot(Level.BROKEN,
                List.of(NO_MODEL, NO_PASTE, OTHER_MICROPHONE, LOADING), "ignored while something is wrong"));

        assertThat(lines).containsExactly(
                new TrayUi.Line("No speech model. Download one in Models", SettingsWindow.MODEL),
                new TrayUi.Line("Cannot paste without Accessibility", SettingsWindow.PERMISSIONS),
                new TrayUi.Line("Chosen microphone not found, using the default", SettingsWindow.GENERAL),
                new TrayUi.Line("Loading the speech model", -1));
    }

    @Test
    void aHealthyMenuSaysOnlyWhatIsInUseAndThatLineOpensNothing() {
        assertThat(TrayUi.lines(new HealthSnapshot(Level.OK, List.of(), "Parakeet TDT v3 \u00b7 auto")))
                .containsExactly(new TrayUi.Line("Parakeet TDT v3 \u00b7 auto", -1));
        assertThat(TrayUi.lines(HealthSnapshot.UNKNOWN)).as("before the first check, nothing").isEmpty();
    }

    @Test
    void noNoticeCarriesAnEmDash() {
        for (Cause cause : Cause.values()) {
            assertThat(String.join(" ", TrayUi.notPastedNotice(cause))).doesNotContain("\u2014");
        }
        for (Recorder.CutShort reason : Recorder.CutShort.values()) {
            for (boolean held : new boolean[] {true, false}) {
                assertThat(String.join(" ", TrayUi.cutShortNotice(reason, held, 300)))
                        .doesNotContain("\u2014");
            }
        }
    }

    // ---------- quitting ----------

    private static final long PATIENCE_MILLIS = 150;

    @Test
    void aCloseThatDoesNotReturnEndsTheProcessAnywayAndWithoutTheOrdinaryExit() throws Exception {
        // The engine's destroy waiting for a transcription that takes a minute, or for a
        // native call that never comes back: the icon has gone and the process has not.
        CountDownLatch stuck = new CountDownLatch(1);
        CountDownLatch gaveUp = new CountDownLatch(1);
        List<String> calls = new CopyOnWriteArrayList<>();
        long began = System.nanoTime();

        TrayUi.quit(() -> {
            calls.add("close");
            try {
                stuck.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, () -> calls.add("exit"), () -> {
            calls.add("halt");
            gaveUp.countDown();
        }, PATIENCE_MILLIS);

        assertThat(gaveUp.await(10, TimeUnit.SECONDS)).as("the watchdog ended it").isTrue();
        assertThat((System.nanoTime() - began) / 1_000_000).as("after the patience, not before")
                .isGreaterThanOrEqualTo(PATIENCE_MILLIS);
        assertThat(calls).as("the ordinary exit runs the shutdown hooks, which can wait in turn")
                .containsExactly("close", "halt");
        stuck.countDown();
    }

    @Test
    void aCloseThatReturnsExitsTheOrdinaryWayAndTheWatchdogStaysQuiet() throws Exception {
        CountDownLatch exited = new CountDownLatch(1);
        List<String> calls = new CopyOnWriteArrayList<>();

        TrayUi.quit(() -> calls.add("close"), () -> {
            calls.add("exit");
            exited.countDown();
        }, () -> calls.add("halt"), PATIENCE_MILLIS);

        assertThat(exited.await(10, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(PATIENCE_MILLIS * 3);
        assertThat(calls).containsExactly("close", "exit");
    }

    @Test
    void anExitThatHangsIsEndedToo() throws Exception {
        // System.exit waiting in a shutdown hook is the same invisible process.
        CountDownLatch stuck = new CountDownLatch(1);
        CountDownLatch gaveUp = new CountDownLatch(1);
        List<String> calls = new CopyOnWriteArrayList<>();

        TrayUi.quit(() -> calls.add("close"), () -> {
            calls.add("exit");
            try {
                stuck.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, () -> {
            calls.add("halt");
            gaveUp.countDown();
        }, PATIENCE_MILLIS);

        assertThat(gaveUp.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(calls).containsExactly("close", "exit", "halt");
        stuck.countDown();
    }

    @Test
    void aCloseThatThrowsStillExits() throws Exception {
        CountDownLatch exited = new CountDownLatch(1);

        TrayUi.quit(() -> {
            throw new IllegalStateException("a bean would not be destroyed");
        }, exited::countDown, () -> { }, 10_000);

        assertThat(exited.await(10, TimeUnit.SECONDS))
                .as("half closed and staying is the one outcome with no way out").isTrue();
    }

    // ---------- how often, and what the menu says ----------

    /** A menu bar item with no menu bar: the notices are caught and the clock is the test's. */
    private final class Rig implements AutoCloseable {
        final FakeModels models;
        final WatchedWindow window;
        final Settings settings;
        final AtomicLong nanos = new AtomicLong(1_000_000_000_000L);
        final List<String> notices = new ArrayList<>();
        final TrayUi tray;

        Rig() throws Exception {
            models = new FakeModels(home, List.of(FakeModels.whisper("turbo", "Turbo", 3_000_000, 750)));
            window = new WatchedWindow(models);
            settings = models.settings;
            tray = new TrayUi(null, settings, TestSettings.props(home.resolve("none.bin")), window,
                    null, null, nanos::get, (title, text) -> notices.add(title));
        }

        void later(long seconds) {
            nanos.addAndGet(seconds * 1_000_000_000L);
        }

        @Override
        public void close() {
            models.close();
        }
    }

    @Test
    void aPressRepeatedAtOnceIsToldOnceInTenSecondsAndEachKindKeepsItsOwnTime() throws Exception {
        try (Rig rig = new Rig()) {
            for (int press = 0; press < 5; press++) {
                rig.tray.onModelMissing(new SessionEvents.ModelMissing());
                rig.tray.onModelLoading(new SessionEvents.ModelLoading());
                rig.tray.onModelFailed(new SessionEvents.ModelFailed("It broke."));
                rig.tray.onMicrophoneUnavailable(new SessionEvents.MicrophoneUnavailable());
                rig.tray.onNotPasted(new SessionEvents.TextNotPasted(Cause.NO_ACCESSIBILITY));
                rig.later(1);
            }
            assertThat(rig.notices).as("five presses in five seconds, one notice of each kind")
                    .containsExactly("Viskly needs a model", "Viskly is still loading its model",
                            "Viskly could not load its model", "Viskly has no microphone",
                            "Viskly could not paste");

            rig.tray.onNotPasted(new SessionEvents.TextNotPasted(Cause.CLIPBOARD_FAILED));
            assertThat(rig.notices).as("a text that exists nowhere is other news than a paste by hand")
                    .hasSize(6).endsWith("Viskly could not deliver the text");

            rig.later(10);
            rig.tray.onModelMissing(new SessionEvents.ModelMissing());
            rig.tray.onNotPasted(new SessionEvents.TextNotPasted(Cause.NO_ACCESSIBILITY));
            assertThat(rig.notices).as("ten seconds on, it is said again").hasSize(8);
        }
    }

    @Test
    void aModelThatWillNotLoadBringsTheWindowForwardForTheFirstPressOnly() throws Exception {
        try (Rig rig = new Rig()) {
            for (int press = 0; press < 3; press++) {
                rig.tray.onModelFailed(new SessionEvents.ModelFailed("It broke."));
                rig.later(11);
            }

            assertThat(rig.notices).as("said each time, ten seconds apart").hasSize(3);
            assertThat(rig.window.opened()).as("and the window, with the focus, taken once")
                    .containsExactly(SettingsWindow.MODEL);
        }
    }

    @Test
    void theNoticesDoNotPromiseAWindowThatMayNotOpen() {
        assertThat(String.join(" ", TrayUi.modelFailedNotice("It broke."))).doesNotContain("Opening");
    }

    @Test
    void savingTheSettingsDuringAHandsFreeRecordingDoesNotPutTheHoldHintBack() throws Exception {
        try (Rig rig = new Rig()) {
            String right = ModifierKey.RIGHT_COMMAND.shortLabel();
            assertThat(rig.tray.hintText()).isEqualTo("Hold " + right + " and speak");

            rig.tray.onLatched(new SessionEvents.RecordingLatched());
            assertThat(rig.tray.hintText()).isEqualTo("Recording hands-free. Press " + right + " to finish");

            // What the settings listener asks for when anything is saved: the line as it
            // should read now. It used to be the hold hint, whatever was going on.
            rig.settings.hotkey("FN");
            rig.settings.save();
            assertThat(rig.tray.hintText()).as("still how this recording ends, in the key as it is now")
                    .isEqualTo("Recording hands-free. Press " + ModifierKey.FN.shortLabel() + " to finish");

            rig.tray.onRecordingStopped(new SessionEvents.RecordingStopped(1200, 19_200));
            assertThat(rig.tray.hintText()).isEqualTo("Hold " + ModifierKey.FN.shortLabel() + " and speak");
        }
    }
}
