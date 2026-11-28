// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.e2e;

import static com.viskly.e2e.DictationRig.seconds;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.asr.ModelLoadException;
import com.viskly.asr.TranscriptionEngine;
import com.viskly.asr.TranscriptionEngine.Request;
import com.viskly.asr.TranscriptionFailed;
import com.viskly.audio.Recorder;
import com.viskly.audio.SpeechPadding;
import com.viskly.history.Dictation;
import com.viskly.model.InstalledModel;
import com.viskly.session.SessionEvents.DictationBusy;
import com.viskly.session.SessionEvents.DictationDiscarded;
import com.viskly.session.SessionEvents.DictationDiscarded.Reason;
import com.viskly.session.SessionEvents.MicrophoneUnavailable;
import com.viskly.session.SessionEvents.ModelMissing;
import com.viskly.session.SessionEvents.RecordingCutShort;
import com.viskly.session.SessionEvents.RecordingLatched;
import com.viskly.session.SessionEvents.RecordingStarted;
import com.viskly.session.SessionEvents.RecordingStopped;
import com.viskly.session.SessionEvents.TextNotPasted;
import com.viskly.session.SessionEvents.TranscriptReady;
import com.viskly.settings.TestSettings;

/**
 * A dictation from the key going down to the text arriving, through the beans the
 * application runs, as Spring wires them. See {@link DictationRig} for what is real and
 * what stands in; here the model is a stand-in too, so this needs no model file and runs
 * with every build.
 *
 * <p>Each scenario looks at the three places a dictation leaves a trace: what the injector
 * was asked to paste or copy, what the history holds, and which events were published.
 * Where a dictation is thrown away the tests ask only that a {@link DictationDiscarded}
 * was published and, where it matters, of which kind: never for the wording of the
 * detail, which is the session's to change.
 */
class WiredDictationTest {

    @TempDir
    Path home;

    private Path modelFolder;
    private final Map<String, ScriptedEngine> engines = new HashMap<>();
    private final List<String> loaded = new CopyOnWriteArrayList<>();
    private ScriptedEngine a;
    private DictationRig rig;

    @BeforeEach
    void start() throws IOException {
        modelFolder = home.resolve("models");
        a = model("voice-a.bin");
        rig = rig();
        // Off for most of what follows, and only for speed: with hands-free on, a release
        // within 300 ms of the press is a tap by the session's own clock, so a dictation
        // has to hold the key for that long in real time. The first scenario and the
        // hands-free ones run with it on, as shipped.
        rig.settings.handsFreeEnabled(false);
    }

    @AfterEach
    void stop() {
        if (rig != null) {
            rig.close();
        }
    }

    private DictationRig rig() {
        return new DictationRig(home, TestSettings.props(modelFolder.resolve("voice-a.bin")), this::load)
                .awaitModel();
    }

    /** A file the store finds, and the engine the loader answers with for it. */
    private ScriptedEngine model(String file) throws IOException {
        Files.createDirectories(modelFolder);
        Files.writeString(modelFolder.resolve(file), "not a model: the loader is a stand-in");
        ScriptedEngine engine = new ScriptedEngine();
        engines.put(file, engine);
        return engine;
    }

    private TranscriptionEngine load(InstalledModel model) throws ModelLoadException {
        loaded.add(model.name());
        ScriptedEngine engine = engines.get(model.name());
        if (engine == null) {
            throw new ModelLoadException(model.name() + " is damaged.");
        }
        return engine;
    }

    private InstalledModel installed(String file) {
        return rig.models.installed().stream()
                .filter(model -> model.name().equals(file)).findFirst().orElseThrow();
    }

    // ---------- 1. hold, speak, release ----------

    @Test
    void holdingSpeakingAndReleasingPastesTheTextAndKeepsIt() {
        rig.settings.handsFreeEnabled(true); // as shipped
        a.says("Send it tomorrow.");

        rig.dictate(seconds(2));

        assertThat(rig.injector.inserted).containsExactly("Send it tomorrow.");
        assertThat(rig.injector.copied).isEmpty();
        assertThat(rig.history.recent(10)).singleElement().satisfies(row -> {
            assertThat(row.text()).isEqualTo("Send it tomorrow.");
            assertThat(row.audioMillis()).isEqualTo(2_000);
        });
        assertThat(rig.events.kinds())
                .containsExactly(RecordingStarted.class, RecordingStopped.class, TranscriptReady.class);
        assertThat(rig.events.of(RecordingStopped.class)).containsExactly(new RecordingStopped(2_000, 32_000));
        assertThat(rig.events.of(TranscriptReady.class).getFirst().audioMillis()).isEqualTo(2_000);
        assertThat(a.heard).as("two seconds need no padding").containsExactly(32_000);
        assertThat(rig.hotkey.recordingSignals).as("Escape is watched for the recording only")
                .containsExactly(true, false);
        assertThat(rig.microphone.starts).isEqualTo(1);
        assertThat(rig.last.available()).isTrue();
    }

    @Test
    void theShortcutInTheSettingsIsTheOneListenedForAndFollowsAChange() {
        assertThat(rig.hotkey.isActive()).as("the session subscribed once the application was up").isTrue();
        assertThat(rig.hotkey.keys).containsExactly("RIGHT_COMMAND");

        rig.settings.hotkey("LEFT_OPTION");
        rig.settings.save();

        assertThat(rig.hotkey.keys).containsExactly("RIGHT_COMMAND", "LEFT_OPTION");
    }

    // ---------- 2. dictionary ----------

    @Test
    void dictionaryRulesAndSpellingsReachTheTextAndTheTermsReachTheEngine() {
        rig.dictionary.add("", "Kubernetes");          // a spelling: fixes the case
        rig.dictionary.add("wisk li", "Viskly");       // a rule: the model writes this, I mean that
        a.says("I deploy wisk li to kubernetes.");

        rig.dictate(seconds(3));

        assertThat(rig.injector.inserted).containsExactly("I deploy Viskly to Kubernetes.");
        assertThat(rig.history.recent(10)).extracting(Dictation::text)
                .containsExactly("I deploy Viskly to Kubernetes.");
        TranscriptReady ready = rig.events.of(TranscriptReady.class).getFirst();
        assertThat(ready.raw()).as("what the model wrote is kept beside it")
                .isEqualTo("I deploy wisk li to kubernetes.");
        assertThat(a.requests).singleElement()
                .satisfies(request -> assertThat(request.hint()).contains("Kubernetes", "Viskly"));
    }

    // ---------- 3. snippets ----------

    @Test
    void aSnippetTriggerSpokenAloneIsReplacedByItsText() {
        rig.snippets.add("my address", "1 Example Street\n00-001 Warsaw");
        rig.dictionary.add("", "WARSAW"); // must not reach into the snippet
        a.says("My address.");

        rig.dictate(seconds(1.5));

        assertThat(rig.injector.inserted).containsExactly("1 Example Street\n00-001 Warsaw");
        assertThat(rig.history.recent(10)).extracting(Dictation::text)
                .containsExactly("1 Example Street\n00-001 Warsaw");

        a.says("Send it to my address.");
        rig.dictate(seconds(2));

        assertThat(rig.injector.inserted).as("only as the whole utterance")
                .last().isEqualTo("Send it to my address.");
    }

    // ---------- 4. fillers ----------

    @Test
    void fillersGoOnlyWhenTheSettingSaysSo() {
        rig.settings.language("en");
        a.says("Um, I think, uh, we should go.");

        rig.dictate(seconds(3));
        rig.settings.removeFillers(true);
        rig.dictate(seconds(3));

        assertThat(rig.injector.inserted)
                .containsExactly("Um, I think, uh, we should go.", "I think, we should go.");
        assertThat(rig.history.recent(10)).extracting(Dictation::text)
                .containsExactlyInAnyOrder("Um, I think, uh, we should go.", "I think, we should go.");
    }

    // ---------- 5. pasting switched off ----------

    @Test
    void withPastingOffTheTextGoesToTheClipboardAndIsNotPasted() {
        rig.settings.injectEnabled(false);
        a.says("Only the clipboard.");

        rig.dictate(seconds(2));

        assertThat(rig.injector.copied).containsExactly("Only the clipboard.");
        assertThat(rig.injector.inserted).isEmpty();
        assertThat(rig.history.count()).isEqualTo(1);
        assertThat(rig.events.of(TextNotPasted.class)).isEmpty();
    }

    @Test
    void aPasteThatOnlyReachedTheClipboardIsReported() {
        rig.injector.insertResult = com.viskly.inject.TextInjector.Result.CLIPBOARD_ONLY;
        a.says("No consent to paste.");

        rig.dictate(seconds(2));

        assertThat(rig.injector.inserted).containsExactly("No consent to paste.");
        assertThat(rig.events.of(TextNotPasted.class)).hasSize(1);
        assertThat(rig.history.count()).as("it was still said").isEqualTo(1);
    }

    // ---------- 6. history switched off ----------

    @Test
    void withTheHistoryOffNothingIsStoredAndTheLastDictationCanStillBePastedAgain() {
        rig.settings.historyEnabled(false);
        a.says("Not for the disk.");

        rig.dictate(seconds(2));

        assertThat(rig.injector.inserted).containsExactly("Not for the disk.");
        assertThat(rig.history.count()).isZero();
        assertThat(rig.history.recent(10)).isEmpty();

        rig.last.paste();
        DictationRig.await("the second paste", () -> rig.injector.inserted.size() == 2);
        rig.last.copy();
        DictationRig.await("the copy", () -> rig.injector.copied.size() == 1);

        assertThat(rig.injector.inserted).containsExactly("Not for the disk.", "Not for the disk.");
        assertThat(rig.injector.copied).containsExactly("Not for the disk.");
        assertThat(rig.history.count()).isZero();
    }

    // ---------- 7. Escape ----------

    @Test
    void escapeDuringTheRecordingPastesNothingAndStoresNothing() {
        rig.microphone.willReturn(seconds(2));
        rig.hotkey.press();
        assertThat(rig.microphone.recording).isTrue();

        rig.hotkey.cancel();
        rig.hotkey.release(); // the key is still coming up

        assertThat(rig.microphone.recording).isFalse();
        assertThat(rig.events.kinds()).containsExactly(RecordingStarted.class, DictationDiscarded.class);
        assertThat(a.heard).as("the model was never called").isEmpty();
        assertThat(rig.injector.inserted).isEmpty();
        assertThat(rig.injector.copied).isEmpty();
        assertThat(rig.history.count()).isZero();
        assertThat(rig.last.available()).isFalse();
        assertThat(rig.hotkey.recordingSignals).containsExactly(true, false);

        a.says("After the escape.");
        rig.dictate(seconds(2));
        assertThat(rig.injector.inserted).as("and the next one works").containsExactly("After the escape.");
    }

    // ---------- 8. too short, and short enough to pad ----------

    @Test
    void aRecordingTooShortToBeSpeechIsThrownAwayUnheard() {
        rig.dictate(seconds(0.1));

        assertThat(rig.events.kinds())
                .containsExactly(RecordingStarted.class, RecordingStopped.class, DictationDiscarded.class);
        assertThat(a.heard).isEmpty();
        assertThat(rig.injector.inserted).isEmpty();
        assertThat(rig.history.count()).isZero();
    }

    @Test
    void aLoneTapWithHandsFreeOnIsForgottenOnceTheSecondTapDidNotCome() {
        rig.settings.handsFreeEnabled(true);
        rig.microphone.willReturn(seconds(0.1));
        int outcomes = rig.events.outcomes();

        // Slow or fast, this ends the same way: a tap is forgotten when the window for a
        // second one closes, and a hold this short is below the speech threshold.
        rig.hotkey.press();
        rig.hotkey.release();
        rig.awaitOutcome(outcomes);

        assertThat(rig.events.of(DictationDiscarded.class)).hasSize(1);
        assertThat(rig.events.of(TranscriptReady.class)).isEmpty();
        assertThat(a.heard).isEmpty();
        assertThat(rig.injector.inserted).isEmpty();
        assertThat(rig.microphone.recording).isFalse();
    }

    @Test
    void halfASecondOfSpeechIsPaddedBeforeTheModelSeesIt() {
        a.says("Tak.");

        rig.dictate(seconds(0.5));

        assertThat(SpeechPadding.minimumSamples(DictationRig.RATE)).isEqualTo(17_600);
        assertThat(a.heard).as("8000 samples recorded, 1.1 s handed to the model").containsExactly(17_600);
        assertThat(rig.events.of(RecordingStopped.class)).containsExactly(new RecordingStopped(500, 8_000));
        assertThat(rig.events.of(TranscriptReady.class).getFirst().audioMillis())
                .as("the length that was spoken, not the padded one").isEqualTo(500);
        assertThat(rig.injector.inserted).containsExactly("Tak.");
        assertThat(rig.history.recent(10)).singleElement()
                .satisfies(row -> assertThat(row.audioMillis()).isEqualTo(500));
    }

    // ---------- 9. hands-free ----------

    @Test
    void aDoubleTapRecordsWithNoKeyHeldUntilTheNextPressEndsIt() {
        // The session measures the taps with its own clock. A stall of a third of a second
        // between two lines of this test, on a machine that is busy, turns the double tap
        // into something else; then it is tried again from scratch. Nothing is asserted
        // about an attempt that was too slow to be the gesture.
        for (int attempt = 1; ; attempt++) {
            rig.settings.handsFreeEnabled(true);
            rig.microphone.willReturn(seconds(4));
            a.says("Hands free.");

            long began = System.nanoTime();
            rig.hotkey.press();
            rig.hotkey.release();
            rig.hotkey.press();
            rig.hotkey.release(); // the second tap is a tap only once it has come up in time
            long tookMillis = (System.nanoTime() - began) / 1_000_000;
            if (tookMillis < 250) {
                break; // under the 300 ms of a tap and the 400 ms between two: it latched
            }
            assertThat(attempt).as("the machine is too slow for a double tap").isLessThan(6);
            rig.close();
            a.heard.clear();
            rig = rig();
        }

        assertThat(rig.events.kinds()).containsExactly(RecordingStarted.class, RecordingLatched.class);
        assertThat(rig.microphone.recording).as("with no key held").isTrue();
        assertThat(rig.hotkey.recordingSignals).as("Escape still watched").containsExactly(true);
        DictationRig.sleep(450); // past the window in which a lone tap would be forgotten
        assertThat(rig.microphone.recording).isTrue();
        assertThat(rig.injector.inserted).isEmpty();

        int outcomes = rig.events.outcomes();
        rig.hotkey.press(); // ends it on the way down
        rig.awaitOutcome(outcomes);
        rig.hotkey.release();

        assertThat(rig.events.kinds()).containsExactly(RecordingStarted.class, RecordingLatched.class,
                RecordingStopped.class, TranscriptReady.class);
        assertThat(rig.injector.inserted).containsExactly("Hands free.");
        assertThat(rig.history.count()).isEqualTo(1);
        assertThat(rig.microphone.starts).as("the last release started nothing").isEqualTo(1);
    }

    @Test
    void aTapThenAHeldPressIsAnOrdinaryDictationThatEndsWhenTheKeyComesUp() {
        // The same retry as above, for the same reason: the tap and the second press have
        // to fit the session's own clock.
        for (int attempt = 1; ; attempt++) {
            rig.settings.handsFreeEnabled(true);
            rig.microphone.willReturn(seconds(3));
            a.says("Held after a tap.");

            long began = System.nanoTime();
            rig.hotkey.press();
            rig.hotkey.release();
            rig.hotkey.press();
            long tookMillis = (System.nanoTime() - began) / 1_000_000;
            if (tookMillis < 250) {
                break;
            }
            assertThat(attempt).as("the machine is too slow for a double tap").isLessThan(6);
            rig.close();
            a.heard.clear();
            rig = rig();
        }
        DictationRig.sleep(450); // held, well past the 300 ms of a tap, while speaking
        assertThat(rig.microphone.recording).isTrue();
        assertThat(rig.events.kinds()).as("not hands-free: a hand is on the key")
                .containsExactly(RecordingStarted.class);

        int outcomes = rig.events.outcomes();
        rig.hotkey.release();
        rig.awaitOutcome(outcomes);

        assertThat(rig.microphone.recording).as("letting go ended it").isFalse();
        assertThat(rig.events.kinds())
                .containsExactly(RecordingStarted.class, RecordingStopped.class, TranscriptReady.class);
        assertThat(rig.injector.inserted).containsExactly("Held after a tap.");
        assertThat(rig.microphone.starts).isEqualTo(1);
        assertThat(rig.hotkey.recordingSignals).containsExactly(true, false);
    }

    // ---------- 10. cut short at the limit ----------

    @Test
    void aRecordingCutShortAtTheLimitIsStillTranscribedWhenTheKeyComesUp() {
        a.says("Everything up to the limit.");
        rig.microphone.willReturn(seconds(60));
        int outcomes = rig.events.outcomes();
        rig.hotkey.press();

        rig.microphone.cutShort(Recorder.CutShort.LIMIT);

        assertThat(rig.events.of(RecordingCutShort.class))
                .containsExactly(new RecordingCutShort(Recorder.CutShort.LIMIT, true));
        assertThat(rig.events.of(RecordingStopped.class)).as("the key is still down").isEmpty();
        assertThat(a.heard).isEmpty();

        rig.hotkey.release();
        rig.awaitOutcome(outcomes);

        assertThat(rig.events.kinds()).containsExactly(RecordingStarted.class, RecordingCutShort.class,
                RecordingStopped.class, TranscriptReady.class);
        assertThat(a.heard).containsExactly(60 * DictationRig.RATE);
        assertThat(rig.injector.inserted).containsExactly("Everything up to the limit.");
        assertThat(rig.history.recent(10)).singleElement()
                .satisfies(row -> assertThat(row.audioMillis()).isEqualTo(60_000));
    }

    // ---------- 11. a press while transcribing ----------

    @Test
    void aPressWhileTranscribingIsAnsweredAsBusyAndOnlyOneTextIsPasted() throws InterruptedException {
        a.says("The first one.");
        a.gate = new CountDownLatch(1);
        int outcomes = rig.events.outcomes();
        rig.hold(seconds(2));
        assertThat(a.entered.await(30, TimeUnit.SECONDS)).as("the model is working").isTrue();

        rig.hotkey.press();
        rig.hotkey.release();

        assertThat(rig.events.of(DictationBusy.class)).hasSize(1);
        assertThat(rig.microphone.starts).as("nothing was recorded for the second press").isEqualTo(1);
        assertThat(rig.injector.inserted).isEmpty();

        a.gate.countDown();
        rig.awaitOutcome(outcomes);

        assertThat(rig.injector.inserted).containsExactly("The first one.");
        assertThat(rig.history.count()).isEqualTo(1);
        assertThat(rig.events.of(TranscriptReady.class)).hasSize(1);

        a.gate = null;
        a.says("The next one.");
        rig.dictate(seconds(2));
        assertThat(rig.injector.inserted).containsExactly("The first one.", "The next one.");
    }

    // ---------- 12. the engine fails ----------

    @Test
    void anEngineThatThrowsCostsOneDictationAndNotTheNext() {
        a.failure = new IllegalStateException("the native side gave up");

        rig.dictate(seconds(2));

        assertThat(rig.events.kinds())
                .containsExactly(RecordingStarted.class, RecordingStopped.class, DictationDiscarded.class);
        assertThat(rig.injector.inserted).isEmpty();
        assertThat(rig.injector.copied).isEmpty();
        assertThat(rig.history.count()).isZero();

        a.failure = null;
        a.says("Working again.");
        rig.dictate(seconds(2));

        assertThat(rig.injector.inserted).as("back to idle, and the next one is taken")
                .containsExactly("Working again.");
        assertThat(rig.events.of(DictationBusy.class)).isEmpty();
        assertThat(rig.history.count()).isEqualTo(1);
    }

    @Test
    void aModelThatHeardNothingPastesNothing() {
        a.says("  ");

        rig.dictate(voiced(2));

        assertThat(rig.events.of(DictationDiscarded.class)).singleElement()
                .satisfies(discarded -> assertThat(discarded.reason()).isEqualTo(Reason.NOTHING_HEARD));
        assertThat(rig.injector.inserted).isEmpty();
        assertThat(rig.history.count()).isZero();
    }

    @Test
    void aModelThatCouldNotRunIsReportedAsAFailureAndNotAsSilence() {
        // What whisper.cpp does with the Mac out of memory: back within milliseconds, with
        // a code. The room being silent or not has nothing to do with it.
        a.failure = new TranscriptionFailed("whisper_full returned -6");

        rig.dictate(voiced(2));
        rig.dictate(seconds(2)); // and once with a microphone that gave only zeros

        assertThat(rig.events.of(DictationDiscarded.class)).hasSize(2).allSatisfy(discarded -> {
            assertThat(discarded.reason()).as("neither \"nothing heard\" nor the microphone's fault")
                    .isEqualTo(Reason.ERROR);
            assertThat(discarded.detail()).contains("whisper_full returned -6");
        });
        assertThat(rig.injector.inserted).isEmpty();
        assertThat(rig.history.count()).isZero();
        assertThat(rig.hotkey.recordingSignals).as("Escape handed back each time")
                .containsExactly(true, false, true, false);

        a.failure = null;
        a.says("Memory is back.");
        rig.dictate(seconds(2));
        assertThat(rig.injector.inserted).containsExactly("Memory is back.");
    }

    @Test
    void anErrorThrownWhileDeliveringStillEndsTheDictationAndTheNextOneWorks() {
        // An Error out of a listener, as a class that will not load gives: the paste
        // never happens, and everything that shows a dictation in progress is told.
        rig.injector.insertError = new NoClassDefFoundError("com/viskly/Gone");
        a.says("Never pasted.");

        rig.dictate(seconds(2));

        assertThat(rig.events.kinds()).last().isEqualTo(DictationDiscarded.class);
        assertThat(rig.injector.inserted).isEmpty();
        assertThat(rig.events.of(DictationDiscarded.class)).singleElement()
                .satisfies(discarded -> assertThat(discarded.reason()).isEqualTo(Reason.ERROR));
        assertThat(rig.hotkey.recordingSignals).containsExactly(true, false);

        rig.injector.insertError = null;
        a.says("Pasted again.");
        rig.dictate(seconds(2));
        assertThat(rig.injector.inserted).last().isEqualTo("Pasted again.");
        assertThat(rig.events.of(DictationBusy.class)).isEmpty();
    }

    // ---------- 13. switching models ----------

    @Test
    void afterASwitchTheNextDictationIsServedByTheNewModelAndAFailedSwitchChangesNothing()
            throws IOException {
        ScriptedEngine b = model("voice-b.bin");
        Files.writeString(modelFolder.resolve("damaged.bin"), "the loader refuses this one");
        a.says("Heard by a.");
        b.says("Heard by b.");

        rig.dictate(seconds(2));
        assertThat(rig.speech.switchTo(installed("voice-b.bin"))).isTrue();
        rig.dictate(seconds(2));

        assertThat(rig.injector.inserted).containsExactly("Heard by a.", "Heard by b.");
        assertThat(rig.speech.activeModel().orElseThrow().name()).isEqualTo("voice-b.bin");
        assertThat(a.closed).as("the old model was freed").isTrue();
        assertThat(rig.settings.modelPath()).as("and the choice was saved")
                .isEqualTo(modelFolder.resolve("voice-b.bin"));

        assertThat(rig.speech.switchTo(installed("damaged.bin"))).isFalse();
        rig.dictate(seconds(2));

        assertThat(rig.injector.inserted).containsExactly("Heard by a.", "Heard by b.", "Heard by b.");
        assertThat(rig.speech.activeModel().orElseThrow().name()).isEqualTo("voice-b.bin");
        assertThat(rig.speech.lastFailure().orElseThrow().model().name()).isEqualTo("damaged.bin");
        assertThat(b.closed).isFalse();
        assertThat(rig.settings.modelPath()).isEqualTo(modelFolder.resolve("voice-b.bin"));
        assertThat(loaded).containsExactly("voice-a.bin", "voice-b.bin", "damaged.bin");
        assertThat(rig.history.count()).isEqualTo(3);
    }

    @Test
    void withNoModelOnDiskAPressSaysSoAndRecordsNothing() throws IOException {
        rig.close();
        Files.delete(modelFolder.resolve("voice-a.bin"));
        rig = rig();

        rig.hotkey.press();
        rig.hotkey.release();

        assertThat(rig.speech.isReady()).isFalse();
        assertThat(rig.events.kinds()).containsExactly(ModelMissing.class);
        assertThat(rig.microphone.starts).isZero();
        assertThat(loaded).as("the first rig loaded it, the second had nothing to load")
                .containsExactly("voice-a.bin");
    }

    @Test
    void withNoMicrophoneAPressSaysSoAndTheNextOneWorks() {
        rig.microphone.available = false;

        rig.hotkey.press();
        rig.hotkey.release();

        assertThat(rig.events.kinds()).containsExactly(MicrophoneUnavailable.class);
        assertThat(rig.hotkey.recordingSignals).isEmpty();

        rig.microphone.available = true;
        a.says("The microphone is back.");
        rig.dictate(seconds(2));
        assertThat(rig.injector.inserted).containsExactly("The microphone is back.");
    }

    // ---------- 14. language ----------

    @Test
    void theLanguageInTheSettingsIsTheOneTheEngineIsAskedFor() {
        rig.dictate(seconds(2));
        rig.settings.language("auto");
        rig.dictate(seconds(2));
        rig.settings.language("en");
        rig.dictate(seconds(2));

        assertThat(a.requests).extracting(Request::language).containsExactly("pl", "auto", "en");
        assertThat(a.requests.get(1).autoDetect()).isTrue();
        assertThat(a.requests.get(2).autoDetect()).isFalse();
    }

    @Test
    void closingTheApplicationFreesTheModelAndTheShortcut() {
        rig.close();
        rig = null;

        assertThat(a.closed).isTrue();
        assertThat(System.getProperty("user.home")).as("put back").isNotEqualTo(home.toString());
    }

    /** A recording with a signal in it; {@code seconds} is digital silence, which is judged differently. */
    private static float[] voiced(double length) {
        float[] samples = seconds(length);
        java.util.Arrays.fill(samples, 0.1f);
        return samples;
    }

    /** A model that says what the test tells it to and remembers what it was given. */
    private static final class ScriptedEngine implements TranscriptionEngine {

        final List<Integer> heard = new CopyOnWriteArrayList<>();
        final List<Request> requests = new CopyOnWriteArrayList<>();
        final CountDownLatch entered = new CountDownLatch(1);
        private volatile String reply = "hello";
        volatile RuntimeException failure;
        /** When set, a transcription waits here, the way a real one takes its time. */
        volatile CountDownLatch gate;
        volatile boolean closed;

        void says(String text) {
            reply = text;
        }

        @Override
        public String transcribe(float[] samples, Request request) {
            heard.add(samples.length);
            requests.add(request);
            entered.countDown();
            CountDownLatch waitFor = gate;
            if (waitFor != null) {
                try {
                    waitFor.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failure != null) {
                throw failure;
            }
            return reply;
        }

        @Override
        public boolean isReady() {
            return !closed;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
