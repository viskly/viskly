// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;

import com.viskly.asr.TranscriptionEngine;
import com.viskly.audio.Recorder;
import com.viskly.audio.SpeechPadding;
import com.viskly.config.VisklyProperties;
import com.viskly.hotkey.HotkeyListener;
import com.viskly.session.SessionEvents.DictationBusy;
import com.viskly.session.SessionEvents.DictationDiscarded;
import com.viskly.session.SessionEvents.DictationDiscarded.Reason;
import com.viskly.session.SessionEvents.ModelFailed;
import com.viskly.session.SessionEvents.ModelLoading;
import com.viskly.session.SessionEvents.MicrophoneUnavailable;
import com.viskly.session.SessionEvents.ModelMissing;
import com.viskly.session.SessionEvents.RecordingCutShort;
import com.viskly.session.SessionEvents.RecordingLatched;
import com.viskly.session.SessionEvents.RecordingStarted;
import com.viskly.session.SessionEvents.RecordingStopped;
import com.viskly.session.SessionEvents.TranscriptReady;
import com.viskly.settings.Settings;
import com.viskly.text.TextProcessor;

/**
 * The state machine with every port replaced: no microphone, no AppKit, no model, and a
 * clock that moves only when the test says so.
 */
class DictationSessionTest {

    private static final int RATE = 16_000;

    private static final VisklyProperties PROPS = new VisklyProperties(
            Path.of("model.bin"), "pl", 0,
            new VisklyProperties.Hotkey("RIGHT_COMMAND"),
            new VisklyProperties.Audio(RATE, 300, 300),
            new VisklyProperties.Inject(true, 40, 200),
            new VisklyProperties.Ui(40),
            new VisklyProperties.Asr(true, 96, false));

    @TempDir
    Path home;

    private final AtomicLong now = new AtomicLong(50_000);
    private final FakeHotkey hotkey = new FakeHotkey();
    private final FakeRecorder microphone = new FakeRecorder();
    private final FakeEngine engine = new FakeEngine();
    private final List<Object> events = new ArrayList<>();
    private final Deque<Runnable> transcriptions = new ArrayDeque<>();
    private final Deque<Runnable> timers = new ArrayDeque<>();
    private Consumer<Object> onEvent = event -> { };
    private TextProcessor clean = (raw, language) -> raw;

    private Settings settings;
    private DictationSession session;

    @BeforeEach
    void build() {
        // Settings reads ~/.viskly/config.properties; pointed at an empty directory it
        // takes the defaults, rather than whatever the developer's own copy says.
        String realHome = System.getProperty("user.home");
        try {
            System.setProperty("user.home", home.toString());
            settings = new Settings(PROPS);
        } finally {
            System.setProperty("user.home", realHome);
        }
        ApplicationEventPublisher publisher = event -> {
            events.add(event);
            onEvent.accept(event);
        };
        session = new DictationSession(hotkey, microphone, engine,
                (raw, language) -> clean.process(raw, language), PROPS,
                settings, publisher, transcriptions::add, (millis, task) -> timers.add(task), now::get);
        session.onReady();
    }

    // ---------- hold to talk ----------

    @Test
    void holdingTheShortcutRecordsAndReleasingItTranscribes() {
        microphone.willReturn(seconds(2));

        hotkey.press();
        assertThat(events).containsExactly(new RecordingStarted());
        assertThat(microphone.recording).isTrue();

        after(2_000);
        hotkey.release();
        assertThat(microphone.recording).isFalse();
        assertThat(events).containsExactly(new RecordingStarted(), new RecordingStopped(2_000, 2 * RATE));
        assertThat(engine.calls).as("not on the hotkey thread").isZero();

        runTranscription();
        assertThat(lastEvent(TranscriptReady.class).text()).isEqualTo("hello");
        assertThat(lastEvent(TranscriptReady.class).audioMillis()).isEqualTo(2_000);
        assertThat(engine.requests).singleElement()
                .isEqualTo(new TranscriptionEngine.Request(settings.language(), ""));
        assertThat(hotkey.recordingSignals).as("Escape is watched until the text is handed over")
                .containsExactly(true, false);
    }

    @Test
    void escapeThrowsTheRecordingAwayWithoutCallingTheModel() {
        hotkey.press();
        after(1_500);
        hotkey.cancel();

        assertThat(microphone.recording).isFalse();
        assertThat(events).containsExactly(new RecordingStarted(),
                new DictationDiscarded(Reason.CANCELLED, "cancelled with Escape"));
        assertThat(hotkey.recordingSignals).containsExactly(true, false);

        hotkey.release(); // the key is still coming up
        assertThat(events).hasSize(2);
        assertThat(transcriptions).isEmpty();
        assertThat(engine.calls).isZero();
    }

    @Test
    void aRecordingBelowTheSpeechThresholdIsDiscarded() {
        settings.handsFreeEnabled(false);
        microphone.willReturn(millis(120));

        hotkey.press();
        after(120);
        hotkey.release();

        assertThat(events).containsExactly(new RecordingStarted(), new RecordingStopped(120, 120 * 16),
                new DictationDiscarded(Reason.TOO_SHORT, "too short: 120 ms"));
        assertThat(transcriptions).isEmpty();

        hotkey.press();
        assertThat(lastEvent(RecordingStarted.class)).as("and the next press records").isNotNull();
        assertThat(microphone.starts).isEqualTo(2);
    }

    @Test
    void aShortDictationReachesTheModelPaddedWithSilence() {
        float[] spoken = millis(600);
        microphone.willReturn(spoken);

        dictateFor(600);

        float[] heard = engine.samples.getLast();
        assertThat(heard.length).isEqualTo(SpeechPadding.minimumSamples(RATE)).isGreaterThan(16_200);
        assertThat(Arrays.copyOf(heard, spoken.length)).containsExactly(spoken);
        assertThat(Arrays.copyOfRange(heard, spoken.length, heard.length)).containsOnly(0f);
        assertThat(lastEvent(TranscriptReady.class).audioMillis())
                .as("the length the user spoke for, not the padded one").isEqualTo(600);
        assertThat(lastEvent(RecordingStopped.class)).isEqualTo(new RecordingStopped(600, spoken.length));
    }

    @Test
    void aDictationThatIsLongEnoughIsNotCopied() {
        float[] spoken = seconds(3);
        microphone.willReturn(spoken);

        dictateFor(3_000);

        assertThat(engine.samples.getLast()).isSameAs(spoken);
    }

    @Test
    void fiveMinutesOfAudioIsMeasuredWithoutOverflowing() {
        microphone.willReturn(new float[300 * RATE]);

        dictateFor(300_000);

        assertThat(lastEvent(RecordingStopped.class).millis()).isEqualTo(300_000);
        assertThat(lastEvent(TranscriptReady.class).audioMillis()).isEqualTo(300_000);
    }

    // ---------- things that go wrong ----------

    @Test
    void withoutAModelNothingIsRecorded() {
        engine.ready = false;

        hotkey.press();
        hotkey.release();

        assertThat(events).containsExactly(new ModelMissing());
        assertThat(microphone.starts).isZero();
        assertThat(hotkey.recordingSignals).as("Escape is left to the frontmost application").isEmpty();
    }

    @Test
    void aModelThatIsStillLoadingIsNotReportedAsMissing() {
        engine.ready = false;
        engine.unready = Transcriber.Unready.LOADING;

        hotkey.press();
        hotkey.release();

        assertThat(events).containsExactly(new ModelLoading());
        assertThat(microphone.starts).isZero();
    }

    @Test
    void aModelThatDidNotLoadIsReportedWithTheReason() {
        engine.ready = false;
        engine.unready = Transcriber.Unready.failed("The file is not a whisper.cpp model.");

        hotkey.press();
        hotkey.release();

        assertThat(events).containsExactly(new ModelFailed("The file is not a whisper.cpp model."));
        assertThat(microphone.starts).isZero();
    }

    @Test
    void aRecordingOfNothingButZerosIsBlamedOnTheMicrophoneNotOnTheSpeaker() {
        engine.result = "";
        microphone.willReturn(new float[2 * RATE]);

        dictateFor(2_000);

        assertThat(engine.calls).as("the model is still asked, as before").isEqualTo(1);
        assertThat(lastEvent(DictationDiscarded.class)).isEqualTo(new DictationDiscarded(
                Reason.SILENT_MICROPHONE, "the microphone delivered only zeros (2000 ms of audio)"));
    }

    @Test
    void textTheCleanUpRemovedEntirelyIsNotCalledSilence() {
        clean = (raw, language) -> " ";

        dictateFor(2_000);

        assertThat(lastEvent(DictationDiscarded.class)).isEqualTo(new DictationDiscarded(
                Reason.NOTHING_LEFT, "nothing left after clean-up"));
    }

    @Test
    void withoutAnOpenMicrophoneThePressIsRefusedOutLoud() {
        microphone.available = false;

        hotkey.press();
        hotkey.release();

        assertThat(events).containsExactly(new MicrophoneUnavailable());
        assertThat(hotkey.recordingSignals).isEmpty();

        microphone.available = true;
        hotkey.press();
        assertThat(lastEvent(RecordingStarted.class)).as("once there is one, it records").isNotNull();
    }

    @Test
    void aModelThatReturnsNothingIsReportedWithTheLengthOfTheAudio() {
        engine.result = "  ";
        microphone.willReturn(millis(740));

        dictateFor(740);

        assertThat(lastEvent(DictationDiscarded.class)).isEqualTo(new DictationDiscarded(
                Reason.NOTHING_HEARD, "the model returned no text (740 ms of audio)"));
        assertThat(events).noneMatch(TranscriptReady.class::isInstance);
    }

    @Test
    void aFailingModelDoesNotLeaveTheSessionStuck() {
        engine.failure = new IllegalStateException("out of memory");
        dictateFor(2_000);
        assertThat(lastEvent(DictationDiscarded.class))
                .isEqualTo(new DictationDiscarded(Reason.ERROR, "error: out of memory"));

        engine.failure = null;
        dictateFor(2_000);
        assertThat(lastEvent(TranscriptReady.class).text()).isEqualTo("hello");
    }

    @Test
    void anErrorInTheModelStillEndsTheDictationForEveryoneWatching() {
        // An OutOfMemoryError is not a RuntimeException. It used to leave the pill on
        // "transcribing" and Escape taken from every other application.
        engine.error = new OutOfMemoryError("Java heap space");
        hotkey.press();
        after(2_000);
        hotkey.release();

        assertThatThrownBy(this::runTranscription).as("still an Error for the thread it happened on")
                .isSameAs(engine.error);

        assertThat(lastEvent(DictationDiscarded.class).reason()).isEqualTo(Reason.ERROR);
        assertThat(events.getLast()).as("a terminal event, and the last one").isInstanceOf(DictationDiscarded.class);
        assertThat(hotkey.recordingSignals).as("Escape goes back to the frontmost application")
                .containsExactly(true, false);

        engine.error = null;
        dictateFor(2_000);
        assertThat(lastEvent(TranscriptReady.class).text()).as("and the session is not stuck").isEqualTo("hello");
    }

    @Test
    void anErrorInAListenerStillEndsTheDictationForEveryoneWatching() {
        NoClassDefFoundError broken = new NoClassDefFoundError("com/viskly/Gone");
        onEvent = event -> {
            if (event instanceof TranscriptReady) {
                throw broken;
            }
        };
        hotkey.press();
        after(2_000);
        hotkey.release();

        assertThatThrownBy(this::runTranscription).isSameAs(broken);

        assertThat(events.getLast()).isInstanceOf(DictationDiscarded.class);
        assertThat(lastEvent(DictationDiscarded.class).reason()).isEqualTo(Reason.ERROR);
        assertThat(hotkey.recordingSignals).containsExactly(true, false);

        onEvent = event -> { };
        dictateFor(2_000);
        assertThat(events).filteredOn(TranscriptReady.class::isInstance).hasSize(2);
    }

    @Test
    void anErrorInACallThatWasAbandonedWithEscapeSaysNothingMore() {
        hotkey.press();
        after(2_000);
        hotkey.release();
        hotkey.cancel();
        engine.error = new OutOfMemoryError("Java heap space");

        assertThatThrownBy(this::runTranscription).isSameAs(engine.error);

        assertThat(events).filteredOn(DictationDiscarded.class::isInstance).singleElement()
                .isEqualTo(new DictationDiscarded(Reason.CANCELLED, "cancelled with Escape while transcribing"));
    }

    // ---------- Escape while the model runs ----------

    @Test
    void escapeWhileTranscribingThrowsTheResultAwayWhenItArrives() {
        hotkey.press();
        after(2_000);
        hotkey.release();

        hotkey.cancel();

        assertThat(events).as("said at once, not when the model is done").containsExactly(
                new RecordingStarted(), new RecordingStopped(2_000, 2 * RATE),
                new DictationDiscarded(Reason.CANCELLED, "cancelled with Escape while transcribing"));
        assertThat(hotkey.recordingSignals).as("Escape goes back to the frontmost application")
                .containsExactly(true, false);

        runTranscription();

        assertThat(engine.calls).as("the model call itself cannot be stopped").isEqualTo(1);
        assertThat(events).as("and its text goes nowhere").hasSize(3);
        assertThat(events).noneMatch(TranscriptReady.class::isInstance);
    }

    @Test
    void afterEscapeTheNextDictationDoesNotWaitForTheAbandonedOne() {
        hotkey.press();
        after(2_000);
        hotkey.release();
        hotkey.cancel();
        engine.result = "the abandoned one";

        hotkey.press();

        assertThat(events).noneMatch(DictationBusy.class::isInstance);
        assertThat(microphone.starts).isEqualTo(2);

        transcriptions.poll().run(); // the abandoned call comes back in the middle of it
        assertThat(microphone.recording).as("and must not end the new recording").isTrue();
        assertThat(events).noneMatch(TranscriptReady.class::isInstance);

        engine.result = "the new one";
        after(2_000);
        hotkey.release();
        runTranscription();

        assertThat(events).filteredOn(TranscriptReady.class::isInstance).singleElement()
                .extracting(event -> ((TranscriptReady) event).text()).isEqualTo("the new one");
        assertThat(hotkey.recordingSignals).containsExactly(true, false, true, false);
    }

    @Test
    void anAbandonedCallThatFailsSaysNothingMore() {
        hotkey.press();
        after(2_000);
        hotkey.release();
        hotkey.cancel();
        engine.failure = new IllegalStateException("out of memory");

        runTranscription();

        assertThat(events).filteredOn(DictationDiscarded.class::isInstance).singleElement()
                .isEqualTo(new DictationDiscarded(Reason.CANCELLED, "cancelled with Escape while transcribing"));

        engine.failure = null;
        dictateFor(2_000);
        assertThat(lastEvent(TranscriptReady.class).text()).as("and the session is not stuck").isEqualTo("hello");
    }

    @Test
    void escapeOnceTheTextIsBeingDeliveredIsTooLate() {
        // Listeners run inside publishEvent: the paste is happening at this point.
        onEvent = event -> {
            if (event instanceof TranscriptReady) {
                hotkey.cancel();
            }
        };

        dictateFor(2_000);

        assertThat(events).as("no claim of a cancellation over a paste that happened")
                .noneMatch(DictationDiscarded.class::isInstance);
        assertThat(hotkey.recordingSignals).containsExactly(true, false);

        hotkey.press();
        assertThat(microphone.starts).isEqualTo(2);
    }

    @Test
    void escapeWithNothingInProgressDoesNothing() {
        hotkey.cancel();
        dictateFor(2_000);
        events.clear();

        hotkey.cancel();

        assertThat(events).isEmpty();
        assertThat(hotkey.recordingSignals).containsExactly(true, false);
    }

    // ---------- a press while the previous dictation is still in flight ----------

    @Test
    void aPressDuringTranscriptionIsAnsweredAndRecordsNothing() {
        hotkey.press();
        after(2_000);
        hotkey.release();
        events.clear();

        hotkey.press();
        hotkey.release();

        assertThat(events).containsExactly(new DictationBusy());
        assertThat(microphone.starts).as("no second recording, and none queued").isEqualTo(1);
        assertThat(hotkey.recordingSignals).as("Escape is still watched").containsExactly(true);

        runTranscription();
        assertThat(hotkey.recordingSignals).containsExactly(true, false);
        assertThat(events).filteredOn(TranscriptReady.class::isInstance).hasSize(1);
        assertThat(transcriptions).isEmpty();

        hotkey.press();
        assertThat(lastEvent(RecordingStarted.class)).isNotNull();
        assertThat(microphone.starts).isEqualTo(2);
    }

    @Test
    void aPressWhileTheTranscriptIsBeingDeliveredIsAlsoBusy() {
        // Listeners run inside publishEvent: the paste is still happening at this point.
        onEvent = event -> {
            if (event instanceof TranscriptReady) {
                hotkey.press();
                hotkey.release();
            }
        };

        dictateFor(2_000);

        assertThat(events).filteredOn(DictationBusy.class::isInstance).hasSize(1);
        assertThat(microphone.starts).isEqualTo(1);
    }

    @Test
    void aRepeatedPressWhileRecordingSaysNothing() {
        hotkey.press();
        hotkey.press();

        assertThat(events).containsExactly(new RecordingStarted());
        assertThat(microphone.starts).isEqualTo(1);
    }

    // ---------- the length limit ----------

    @Test
    void reachingTheLimitWithTheKeyHeldIsAnnouncedAndTranscribedOnRelease() {
        microphone.willReturn(seconds(300));
        hotkey.press();
        after(300_000);

        microphone.cutShort(Recorder.CutShort.LIMIT);

        assertThat(events).containsExactly(new RecordingStarted(),
                new RecordingCutShort(Recorder.CutShort.LIMIT, true));
        assertThat(transcriptions).as("the key is still down").isEmpty();

        after(4_000);
        hotkey.release();
        runTranscription();

        assertThat(lastEvent(RecordingStopped.class).millis()).isEqualTo(300_000);
        assertThat(lastEvent(TranscriptReady.class).text()).isEqualTo("hello");
    }

    @Test
    void reachingTheLimitHandsFreeTranscribesAtOnce() {
        latch();
        microphone.willReturn(seconds(300));
        events.clear();
        after(300_000);

        microphone.cutShort(Recorder.CutShort.LIMIT);

        assertThat(events).containsExactly(new RecordingCutShort(Recorder.CutShort.LIMIT, false),
                new RecordingStopped(300_000, 300 * RATE));
        assertThat(microphone.recording).isFalse();

        runTranscription();
        assertThat(hotkey.recordingSignals).last().isEqualTo(false);
        assertThat(lastEvent(TranscriptReady.class).audioMillis()).isEqualTo(300_000);

        // The press that would have ended it starts the next dictation instead.
        hotkey.press();
        assertThat(microphone.starts).isEqualTo(2);
    }

    @Test
    void aLostDeviceEndsAHandsFreeRecordingWithWhatWasHeard() {
        latch();
        microphone.willReturn(seconds(8));
        events.clear();

        microphone.cutShort(Recorder.CutShort.DEVICE_LOST);
        runTranscription();

        assertThat(events.getFirst()).isEqualTo(new RecordingCutShort(Recorder.CutShort.DEVICE_LOST, false));
        assertThat(lastEvent(TranscriptReady.class).audioMillis()).isEqualTo(8_000);
    }

    @Test
    void aReportAboutAnEarlierRecordingIsIgnored() {
        hotkey.press();
        Consumer<Recorder.CutShort> first = microphone.onCutShort;
        after(2_000);
        hotkey.release();
        runTranscription();
        hotkey.press();
        events.clear();

        first.accept(Recorder.CutShort.LIMIT);

        assertThat(events).isEmpty();
        assertThat(microphone.recording).isTrue();
    }

    // ---------- hands-free ----------

    @Test
    void aDoubleTapKeepsRecordingWithNoKeyHeld() {
        hotkey.press();
        after(100);
        hotkey.release();
        assertThat(events).as("no 'too short' flashed between the two taps")
                .containsExactly(new RecordingStarted());
        assertThat(microphone.recording).as("nothing said between the taps is lost").isTrue();

        after(150);
        hotkey.press();
        assertThat(events).as("not announced while the second press may still become a hold")
                .containsExactly(new RecordingStarted());
        after(90);
        hotkey.release();
        assertThat(events).containsExactly(new RecordingStarted(), new RecordingLatched());
        after(400);
        runTimers();

        assertThat(events).containsExactly(new RecordingStarted(), new RecordingLatched());
        assertThat(microphone.recording).isTrue();
        assertThat(microphone.starts).isEqualTo(1);
        assertThat(hotkey.recordingSignals).as("Escape stays armed with the key up").containsExactly(true);
    }

    @Test
    void aTapThenAPressThatIsHeldIsAnOrdinaryDictationThatEndsOnTheRelease() {
        // Press 100 ms, release, press again inside the window and hold it while speaking.
        // That used to latch: the release was ignored, the microphone stayed open with no
        // key held, and whatever was said next was pasted when something finally ended it.
        microphone.willReturn(seconds(4));
        hotkey.press();
        after(100);
        hotkey.release();
        after(150);
        hotkey.press();
        after(4_000);
        runTimers(); // the one set for a lone tap, long overdue
        assertThat(events).containsExactly(new RecordingStarted());
        assertThat(microphone.recording).isTrue();

        hotkey.release();

        assertThat(microphone.recording).as("letting go ends it").isFalse();
        assertThat(events).noneMatch(RecordingLatched.class::isInstance);
        runTranscription();
        assertThat(events).hasSize(3).startsWith(new RecordingStarted(), new RecordingStopped(4_000, 4 * RATE));
        assertThat(lastEvent(TranscriptReady.class).text()).isEqualTo("hello");
        assertThat(microphone.starts).as("one recording, from the first tap on").isEqualTo(1);
        assertThat(hotkey.recordingSignals).containsExactly(true, false);

        hotkey.press();
        assertThat(microphone.starts).as("and the next press starts the next dictation").isEqualTo(2);
    }

    @Test
    void escapeDuringAHeldSecondPressCancelsAndItsReleaseMeansNothing() {
        hotkey.press();
        after(100);
        hotkey.release();
        after(150);
        hotkey.press();
        after(2_000);

        hotkey.cancel();
        hotkey.release(); // the key is still coming up
        runTimers();

        assertThat(microphone.recording).isFalse();
        assertThat(events).containsExactly(new RecordingStarted(),
                new DictationDiscarded(Reason.CANCELLED, "cancelled with Escape"));
        assertThat(transcriptions).isEmpty();
        assertThat(hotkey.recordingSignals).containsExactly(true, false);

        hotkey.press();
        assertThat(microphone.starts).isEqualTo(2);
    }

    @Test
    void aDeviceLostDuringTheSecondTapEndsTheDictationOnItsReleaseInsteadOfLatchingIt() {
        microphone.willReturn(millis(900));
        hotkey.press();
        after(100);
        hotkey.release();
        after(150);
        hotkey.press();
        after(50);

        microphone.cutShort(Recorder.CutShort.DEVICE_LOST);
        after(50);
        hotkey.release();

        assertThat(events).noneMatch(RecordingLatched.class::isInstance);
        assertThat(events).contains(new RecordingCutShort(Recorder.CutShort.DEVICE_LOST, true));
        runTranscription();
        assertThat(lastEvent(TranscriptReady.class).audioMillis()).isEqualTo(900);
    }

    @Test
    void theNextPressEndsAHandsFreeRecordingAndTranscribesIt() {
        latch();
        microphone.willReturn(seconds(20));
        after(20_000);

        hotkey.press();
        assertThat(microphone.recording).as("ends on the way down").isFalse();
        assertThat(lastEvent(RecordingStopped.class).millis()).isEqualTo(20_000);
        assertThat(hotkey.recordingSignals).as("armed while the model runs").containsExactly(true);

        after(80);
        hotkey.release();
        runTranscription();
        assertThat(hotkey.recordingSignals).containsExactly(true, false);

        assertThat(lastEvent(TranscriptReady.class).text()).isEqualTo("hello");
        assertThat(events).noneMatch(DictationBusy.class::isInstance);
        assertThat(events).noneMatch(DictationDiscarded.class::isInstance);
    }

    @Test
    void escapeCancelsAHandsFreeRecording() {
        latch();
        after(12_000);

        hotkey.cancel();

        assertThat(microphone.recording).isFalse();
        assertThat(lastEvent(DictationDiscarded.class).reason()).isEqualTo(Reason.CANCELLED);
        assertThat(hotkey.recordingSignals).containsExactly(true, false);
        assertThat(transcriptions).isEmpty();

        hotkey.press();
        assertThat(microphone.starts).as("and the shortcut starts a new one").isEqualTo(2);
    }

    @Test
    void escapeBetweenTheTwoTapsCancelsToo() {
        hotkey.press();
        after(100);
        hotkey.release();
        hotkey.cancel();
        after(400);
        runTimers();

        assertThat(events).containsExactly(new RecordingStarted(),
                new DictationDiscarded(Reason.CANCELLED, "cancelled with Escape"));
    }

    @Test
    void aLoneTapIsDiscardedOnlyWhenTheWindowForTheSecondOneCloses() {
        microphone.willReturn(millis(400));
        hotkey.press();
        after(100);
        hotkey.release();
        assertThat(timers).hasSize(1);
        assertThat(events).containsExactly(new RecordingStarted());

        after(300);
        runTimers();

        assertThat(microphone.recording).isFalse();
        assertThat(events).containsExactly(new RecordingStarted(),
                new DictationDiscarded(Reason.TOO_SHORT, "too short: 400 ms"));
        assertThat(hotkey.recordingSignals).containsExactly(true, false);
        assertThat(engine.calls).isZero();
    }

    @Test
    void aTimerThatFiresEarlyDoesNotLeaveARecordingNobodyCanEnd() {
        hotkey.press();
        after(100);
        hotkey.release();

        after(250); // 350 ms after the press: 50 ms early
        runTimers();
        assertThat(microphone.recording).isTrue();
        assertThat(timers).as("asked to be called again").hasSize(1);

        after(60);
        runTimers();
        assertThat(microphone.recording).isFalse();
        assertThat(lastEvent(DictationDiscarded.class)).isNotNull();
    }

    @Test
    void aSlowSecondTapIsAnOrdinaryHold() {
        hotkey.press();
        after(100);
        hotkey.release();
        after(300);
        runTimers();
        events.clear();

        after(200);
        hotkey.press();
        after(2_000);
        hotkey.release();
        runTranscription();

        assertThat(events).noneMatch(RecordingLatched.class::isInstance);
        assertThat(events.getFirst()).isEqualTo(new RecordingStarted());
        assertThat(lastEvent(TranscriptReady.class).text()).isEqualTo("hello");
        assertThat(microphone.recording).isFalse();
    }

    @Test
    void aSlowSecondTapIsAnOrdinaryHoldEvenWhenItBeatsTheTimer() {
        hotkey.press();
        after(100);
        hotkey.release();
        after(400); // 500 ms after the first press, and the timer has not run yet

        hotkey.press();

        assertThat(events).filteredOn(DictationDiscarded.class::isInstance).hasSize(1);
        assertThat(events).noneMatch(RecordingLatched.class::isInstance);
        assertThat(microphone.starts).isEqualTo(2);
        assertThat(microphone.recording).isTrue();

        runTimers(); // the late one
        assertThat(microphone.recording).isTrue();

        after(2_000);
        hotkey.release();
        runTranscription();
        assertThat(lastEvent(TranscriptReady.class).text()).isEqualTo("hello");
    }

    @Test
    void withHandsFreeSwitchedOffTwoTapsAreTwoDiscardedTaps() {
        settings.handsFreeEnabled(false);
        microphone.willReturn(millis(100));

        hotkey.press();
        after(100);
        hotkey.release();
        after(150);
        hotkey.press();
        after(100);
        hotkey.release();

        assertThat(events).noneMatch(RecordingLatched.class::isInstance);
        assertThat(events).filteredOn(DictationDiscarded.class::isInstance).hasSize(2);
        assertThat(timers).isEmpty();
        assertThat(microphone.recording).isFalse();
    }

    // ---------- helpers ----------

    private void latch() {
        hotkey.press();
        after(100);
        hotkey.release();
        after(150);
        hotkey.press();
        after(80);
        hotkey.release();
        assertThat(lastEvent(RecordingLatched.class)).isNotNull();
    }

    private void dictateFor(long millis) {
        hotkey.press();
        after(millis);
        hotkey.release();
        runTranscription();
    }

    private void after(long millis) {
        now.addAndGet(millis);
    }

    private void runTranscription() {
        assertThat(transcriptions).as("a transcription is waiting").hasSize(1);
        transcriptions.poll().run();
    }

    /** Runs the timers that are waiting now; one that reschedules itself waits for the next call. */
    private void runTimers() {
        List<Runnable> due = new ArrayList<>(timers);
        timers.clear();
        due.forEach(Runnable::run);
    }

    private <T> T lastEvent(Class<T> type) {
        return events.reversed().stream().filter(type::isInstance).map(type::cast).findFirst()
                .orElseThrow(() -> new AssertionError("no " + type.getSimpleName() + " in " + events));
    }

    private static float[] seconds(int seconds) {
        return millis(seconds * 1000);
    }

    private static float[] millis(int millis) {
        float[] samples = new float[RATE / 1000 * millis];
        Arrays.fill(samples, 0.25f);
        return samples;
    }

    private static final class FakeHotkey implements HotkeyListener {

        private Callbacks callbacks;
        private final List<Boolean> recordingSignals = new ArrayList<>();

        @Override
        public void listen(Callbacks callbacks) {
            this.callbacks = callbacks;
        }

        @Override
        public void setKey(String name) {
        }

        @Override
        public boolean isActive() {
            return true;
        }

        @Override
        public void recordingInProgress(boolean recording) {
            // What an adapter would act on: changes, not repeats.
            if (recordingSignals.isEmpty() || recordingSignals.getLast() != recording) {
                recordingSignals.add(recording);
            }
        }

        @Override
        public void close() {
        }

        void press() {
            callbacks.onPress();
        }

        void release() {
            callbacks.onRelease();
        }

        void cancel() {
            callbacks.onCancel();
        }
    }

    private static final class FakeRecorder implements Recorder {

        private boolean available = true;
        private boolean recording;
        private int starts;
        private float[] next = seconds(2);
        private Consumer<CutShort> onCutShort;

        void willReturn(float[] samples) {
            next = samples;
        }

        void cutShort(CutShort reason) {
            onCutShort.accept(reason);
        }

        @Override
        public boolean startRecording(Consumer<CutShort> onCutShort) {
            if (!available) {
                return false;
            }
            assertThat(recording).as("started while already recording").isFalse();
            this.onCutShort = onCutShort;
            recording = true;
            starts++;
            return true;
        }

        @Override
        public float[] stopRecording() {
            assertThat(recording).as("stopped while not recording").isTrue();
            recording = false;
            return next;
        }
    }

    private static final class FakeEngine implements Transcriber {

        private boolean ready = true;
        private Unready unready = Unready.MISSING;
        private String result = "hello";
        private RuntimeException failure;
        private Error error;
        private int calls;
        private final List<float[]> samples = new ArrayList<>();
        private final List<TranscriptionEngine.Request> requests = new ArrayList<>();

        @Override
        public boolean isReady() {
            return ready;
        }

        @Override
        public Unready whyNotReady() {
            return unready;
        }

        @Override
        public String transcribe(float[] samples, TranscriptionEngine.Request request) {
            calls++;
            this.samples.add(samples);
            requests.add(request);
            if (error != null) {
                throw error;
            }
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }
}
