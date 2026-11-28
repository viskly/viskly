// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import java.util.concurrent.Executor;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.viskly.asr.SpeechEngine;
import com.viskly.asr.TranscriptionEngine;
import com.viskly.asr.TranscriptionFailed;
import com.viskly.audio.Recorder;
import com.viskly.audio.SpeechPadding;
import com.viskly.config.VisklyProperties;
import com.viskly.hotkey.HotkeyListener;
import com.viskly.session.SessionEvents.DictationDiscarded.Reason;
import com.viskly.settings.Settings;
import com.viskly.text.TextProcessor;

/**
 * The state machine for one dictation: IDLE -&gt; RECORDING -&gt; TRANSCRIBING -&gt;
 * DELIVERING -&gt; IDLE.
 *
 * <p>The only place that knows the whole sequence. Every step is a port, so this class
 * knows neither which operating system it runs on nor which model recognises the speech.
 *
 * <p>What a press or a release of the shortcut means while RECORDING is {@link TapGesture}'s
 * decision: an ordinary hold, or the double tap that leaves the recording running with no
 * key held. This class only carries the decisions out.
 *
 * <p>However a dictation ends, two things happen: the hotkey is told the recording is
 * over, which gives Escape back to the frontmost application, and one terminal event is
 * published, a {@link SessionEvents.TranscriptReady} or a
 * {@link SessionEvents.DictationDiscarded}. An {@link Error} on the way is no exception to
 * that; see {@link #transcribe}.
 *
 * <p>Presses, the tap timer, the microphone reporting that it stopped by itself and the
 * end of a transcription arrive on four different threads. One lock orders them. It is
 * never held while the model runs or while a transcript is being delivered, so a press in
 * that time is answered at once, with {@link SessionEvents.DictationBusy}.
 *
 * <p>Escape ends a dictation from the first sample until the moment its text is handed
 * to the listeners. While recording it drops the audio. While the model runs it cannot
 * stop the model, a native call with no way in, so it abandons the result instead: see
 * {@link #cancel()}.
 */
@Component
public class DictationSession {

    private static final Logger log = LoggerFactory.getLogger(DictationSession.class);

    private enum State {
        IDLE,
        RECORDING,
        /** The model has the audio. Escape still applies. */
        TRANSCRIBING,
        /**
         * The listeners have the outcome: the text is being pasted. Too late for Escape,
         * and too early for the next recording.
         */
        DELIVERING
    }

    /** Runs a task after a delay, on some other thread. A seam so tests own the time. */
    @FunctionalInterface
    interface Later {
        void after(long millis, Runnable task);
    }

    private final HotkeyListener hotkey;
    private final Recorder microphone;
    private final Transcriber engine;
    private final TextProcessor text;
    private final Settings settings;
    private final VisklyProperties props;
    private final ApplicationEventPublisher events;
    private final Executor transcriptions;
    private final Later later;
    private final TapGesture gesture;

    private final Object lock = new Object();
    private State state = State.IDLE;
    /** Counts recordings, so a late report about an earlier one is recognised as stale. */
    private long recording;
    /**
     * The recording whose result is awaited or being delivered, 0 for none. A model call
     * that comes back to find another number here was abandoned with Escape.
     */
    private long awaited;

    // Marked because of the second constructor, which tests use: with two and no marker,
    // Spring looks for a no-argument one and fails the whole startup without it.
    @Autowired
    public DictationSession(HotkeyListener hotkey,
                            Recorder microphone,
                            SpeechEngine engine,
                            TextProcessor text,
                            VisklyProperties props,
                            Settings settings,
                            ApplicationEventPublisher events) {
        this(hotkey, microphone, new Transcriber() {
            @Override
            public boolean isReady() {
                return engine.isReady();
            }

            @Override
            public Unready whyNotReady() {
                // In this order: a load in progress outranks the failure of an earlier
                // one, which the engine keeps until a load succeeds.
                if (engine.isSwitching()) {
                    return Unready.LOADING;
                }
                return engine.lastFailure()
                        .map(failure -> Unready.failed(failure.reason()))
                        .orElse(Unready.MISSING);
            }

            @Override
            public String transcribe(float[] samples, TranscriptionEngine.Request request) {
                return engine.transcribe(samples, request);
            }
        }, text, props, settings, events,
                task -> Thread.ofVirtual().name("viskly-asr").start(task),
                DictationSession::sleepThenRun,
                () -> System.nanoTime() / 1_000_000);
    }

    DictationSession(HotkeyListener hotkey,
                     Recorder microphone,
                     Transcriber engine,
                     TextProcessor text,
                     VisklyProperties props,
                     Settings settings,
                     ApplicationEventPublisher events,
                     Executor transcriptions,
                     Later later,
                     LongSupplier clock) {
        this.hotkey = hotkey;
        this.microphone = microphone;
        this.engine = engine;
        this.text = text;
        this.props = props;
        this.settings = settings;
        this.events = events;
        this.transcriptions = transcriptions;
        this.later = later;
        this.gesture = new TapGesture(clock);
    }

    private static void sleepThenRun(long millis, Runnable task) {
        Thread.ofVirtual().name("viskly-tap").start(() -> {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            task.run();
        });
    }

    /**
     * We only subscribe once the whole context is up and the microphone is open. The model
     * may still be loading; a press before it is ready is answered with a caption. The first key press has to behave like the hundredth.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        // A saved shortcut takes effect immediately; asking the user to restart for a
        // one-word setting would be the kind of friction this whole tool exists to remove.
        settings.onChange(s -> hotkey.setKey(s.hotkey()));
        hotkey.setKey(settings.hotkey());
        hotkey.listen(new HotkeyListener.Callbacks() {
            @Override
            public void onPress() {
                press();
            }

            @Override
            public void onRelease() {
                release();
            }

            @Override
            public void onCancel() {
                cancel();
            }
        });
    }

    private void press() {
        synchronized (lock) {
            if (state == State.TRANSCRIBING || state == State.DELIVERING) {
                // One dictation at a time, on purpose. But say so: the user is about to
                // speak into a microphone that is not recording.
                events.publishEvent(new SessionEvents.DictationBusy());
                return;
            }
            if (state == State.IDLE && !engine.isReady()) {
                // Recording audio we cannot transcribe would only produce a silent failure.
                // Which event says what the user can do about it: download a model, wait
                // a few seconds, or choose another one.
                Transcriber.Unready why = engine.whyNotReady();
                events.publishEvent(switch (why.kind()) {
                    case MISSING -> new SessionEvents.ModelMissing();
                    case LOADING -> new SessionEvents.ModelLoading();
                    case FAILED -> new SessionEvents.ModelFailed(why.reason());
                });
                return;
            }
            carryOut(gesture.press());
        }
    }

    private void release() {
        synchronized (lock) {
            if (state != State.RECORDING) {
                return; // the release of a press that was refused, or cancelled with Escape
            }
            carryOut(gesture.release(settings.handsFreeEnabled()));
        }
    }

    /** The window for a second tap has closed. Also reached by timers that are out of date. */
    private void tapExpired() {
        synchronized (lock) {
            if (state != State.RECORDING) {
                return;
            }
            TapGesture.Action action = gesture.expire();
            if (action == TapGesture.Action.NONE && gesture.awaitingSecondTap()) {
                // Early by the clock the gesture goes by. Left alone, this would be a
                // recording that no key and no timer will ever end.
                later.after(gesture.millisUntilExpiry() + 1, this::tapExpired);
                return;
            }
            carryOut(action);
        }
    }

    /** Under the lock. */
    private void carryOut(TapGesture.Action action) {
        switch (action) {
            case START -> start();
            case AWAIT_SECOND_TAP ->
                // Nothing is published. Until the window closes this is either the start
                // of a hands-free recording or a tap to forget, and calling it "too short"
                // now would flash an error at someone in the middle of a double tap.
                later.after(gesture.millisUntilExpiry(), this::tapExpired);
            // Published when the second tap comes up, not when it goes down: until then it
            // may still turn out to be a hold, and the pill keeps showing a recording,
            // which is true either way.
            case LATCH -> events.publishEvent(new SessionEvents.RecordingLatched());
            case FINISH -> finish();
            case DISCARD -> discardTap();
            case RESTART -> {
                discardTap();
                start();
            }
            case NONE -> { }
        }
    }

    /** Under the lock, in IDLE. */
    private void start() {
        long id = ++recording;
        if (!microphone.startRecording(reason -> cutShort(id, reason))) {
            gesture.reset();
            events.publishEvent(new SessionEvents.MicrophoneUnavailable());
            return;
        }
        state = State.RECORDING;
        // From here until the text is on its way to the listeners, Escape cancels the
        // dictation, key held or not.
        hotkey.recordingInProgress(true);
        events.publishEvent(new SessionEvents.RecordingStarted());
    }

    /** Under the lock, in RECORDING: a lone tap, never followed by a second one. */
    private void discardTap() {
        float[] samples = microphone.stopRecording();
        hotkey.recordingInProgress(false);
        state = State.IDLE;
        events.publishEvent(new SessionEvents.DictationDiscarded(
                Reason.TOO_SHORT, "too short: " + millis(samples) + " ms"));
    }

    /** Under the lock, in RECORDING: the audio is complete, transcribe it. */
    private void finish() {
        float[] samples = microphone.stopRecording();
        gesture.reset();
        int audioMillis = millis(samples);
        events.publishEvent(new SessionEvents.RecordingStopped(audioMillis, samples.length));

        if (audioMillis < props.audio().minSpeechMillis()) {
            // On a short or empty recording Whisper will happily invent a line of
            // film subtitles. We do not call the model, so it never gets the chance.
            hotkey.recordingInProgress(false);
            state = State.IDLE;
            events.publishEvent(new SessionEvents.DictationDiscarded(
                    Reason.TOO_SHORT, "too short: " + audioMillis + " ms"));
            return;
        }
        // Escape stays watched: the hotkey is not told the recording is over until the
        // result is claimed in transcribe(), or abandoned in cancel(). With a five minute
        // hands-free recording the model can take tens of seconds, and until this there
        // was no way to say "never mind" once the key was up.
        state = State.TRANSCRIBING;
        long id = recording;
        awaited = id;
        transcriptions.execute(() -> transcribe(id, samples, audioMillis));
    }

    /** In a long: five minutes of samples times 1000 does not fit an int. */
    private int millis(float[] samples) {
        return (int) (samples.length * 1000L / props.audio().sampleRate());
    }

    /**
     * The microphone stopped by itself, at the length limit or because the device went
     * away. Until now nothing said so: the indicator kept claiming to listen and everything
     * spoken after that moment was lost without a word.
     *
     * <p>What was recorded is still worth transcribing. With the key held, that happens
     * when it comes up, as it always did. In a hands-free recording nobody is holding
     * anything, so it happens now.
     */
    private void cutShort(long id, Recorder.CutShort reason) {
        synchronized (lock) {
            if (state != State.RECORDING || id != recording) {
                return; // about a recording that has ended since
            }
            boolean keyHeld = gesture.held();
            events.publishEvent(new SessionEvents.RecordingCutShort(reason, keyHeld));
            if (keyHeld) {
                // The indicator now says "release the key", so the release has to end it,
                // also when this press was short enough to be a tap.
                gesture.recordingStopped();
            } else {
                finish();
            }
        }
    }

    /**
     * Escape. A way to back out of a mistake before anything lands in the frontmost
     * window.
     *
     * <p>While recording, the audio is dropped without calling the model.
     *
     * <p>While transcribing, the model cannot be interrupted: it is one native call, and
     * neither runtime offers a way to stop it that is safe to use from another thread.
     * So the call is left to finish and its result is thrown away when it arrives; the
     * session does not wait for that. It is idle again at once, which is what the user
     * asked for, and a dictation started meanwhile simply queues behind the abandoned
     * call inside the engine, which runs one at a time.
     *
     * <p>While delivering, nothing: the text is already on its way to the frontmost
     * window, and announcing "cancelled" over a paste that then happens would be a lie.
     */
    private void cancel() {
        synchronized (lock) {
            if (state == State.RECORDING) {
                microphone.stopRecording();
                hotkey.recordingInProgress(false);
                gesture.reset();
                state = State.IDLE;
                events.publishEvent(new SessionEvents.DictationDiscarded(
                        Reason.CANCELLED, "cancelled with Escape"));
            } else if (state == State.TRANSCRIBING) {
                awaited = 0;
                hotkey.recordingInProgress(false);
                state = State.IDLE;
                events.publishEvent(new SessionEvents.DictationDiscarded(
                        Reason.CANCELLED, "cancelled with Escape while transcribing"));
            }
        }
    }

    /** Stops at the first sample that is not zero, which for a working microphone is the first. */
    private static boolean silent(float[] samples) {
        for (float sample : samples) {
            if (sample != 0f) {
                return false;
            }
        }
        return true;
    }

    /**
     * Never under the lock: this is the slow part, and presses during it must be answered.
     *
     * <p>An {@link Error} is cleaned up after like any other failure and then thrown on.
     * An OutOfMemoryError in the model call, or a NoClassDefFoundError out of a listener,
     * used to skip everything but the {@code finally}: the session went back to idle while
     * the pill stayed on "transcribing" and Escape stayed taken from every application
     * until it was next pressed. Thrown on, not swallowed: this thread has nothing more to
     * do, and an Error is not this class's to declare harmless.
     */
    private void transcribe(long id, float[] samples, int audioMillis) {
        try {
            Object outcome;
            try {
                outcome = outcome(samples, audioMillis);
            } catch (TranscriptionFailed e) {
                // The engine has logged what happened, with the stack trace where there is one.
                log.error("Transcription failed: {}", e.getMessage());
                outcome = new SessionEvents.DictationDiscarded(Reason.ERROR, "error: " + e.getMessage());
            } catch (RuntimeException e) {
                log.error("Transcription failed", e);
                outcome = new SessionEvents.DictationDiscarded(Reason.ERROR, "error: " + e.getMessage());
            }
            synchronized (lock) {
                if (awaited != id) {
                    // Escape arrived while the model was running. The user has been told
                    // and may be recording again already; this result belongs to nobody.
                    log.debug("Dropped the result of a cancelled dictation");
                    return;
                }
                // Claimed. From here Escape belongs to the frontmost application again.
                state = State.DELIVERING;
                hotkey.recordingInProgress(false);
            }
            try {
                events.publishEvent(outcome);
            } catch (RuntimeException e) {
                // A listener threw while delivering. The pill and the icon must still
                // be told that this dictation is over.
                log.error("Delivering the transcript failed", e);
                events.publishEvent(new SessionEvents.DictationDiscarded(
                        Reason.ERROR, "error: " + e.getMessage()));
            }
        } catch (Error e) {
            log.error("A dictation ended with an Error", e);
            endAfter(id, e);
            throw e;
        } finally {
            // Only now, after the listeners have delivered the text: set earlier, a new
            // recording could start while the previous transcript is still being pasted.
            // And only if this is still the dictation in hand: after Escape the session
            // has moved on, perhaps into a new recording that this must not end.
            synchronized (lock) {
                if (awaited == id) {
                    awaited = 0;
                    state = State.IDLE;
                }
            }
        }
    }

    /**
     * The end of a dictation that an {@link Error} cut off, wherever it struck: Escape is
     * handed back and the listeners are told it is over. Nothing when the user had already
     * cancelled it, since they were told then.
     */
    private void endAfter(long id, Error error) {
        synchronized (lock) {
            if (awaited != id) {
                return;
            }
            state = State.DELIVERING;
            hotkey.recordingInProgress(false);
        }
        try {
            events.publishEvent(new SessionEvents.DictationDiscarded(Reason.ERROR, "error: " + error));
        } catch (RuntimeException | Error again) {
            // The same listener, most likely, failing the same way. Those before it in
            // line have been told; there is nobody left to try.
            log.error("Could not announce the end of the dictation", again);
        }
    }

    /** What the dictation came to: a {@link SessionEvents.TranscriptReady} or the reason there is none. */
    private Object outcome(float[] samples, int audioMillis) {
        long started = System.nanoTime();
        String language = settings.language();
        // whisper.cpp returns nothing at all for less than a second of audio, so a
        // short "yes" is given trailing silence first. See SpeechPadding.
        float[] audio = SpeechPadding.pad(samples, props.audio().sampleRate());
        String raw = engine.transcribe(audio,
                new TranscriptionEngine.Request(language, text.hint()));
        int asrMillis = (int) ((System.nanoTime() - started) / 1_000_000);
        if (raw.isBlank()) {
            // The model ran and wrote nothing. A model that could not run does not come
            // back here at all: the engine throws TranscriptionFailed for that.
            // Told apart only here, after the fact, so that a recording of nothing
            // but zeros is still given to the model exactly as it always was.
            return silent(samples)
                    ? new SessionEvents.DictationDiscarded(Reason.SILENT_MICROPHONE,
                            "the microphone delivered only zeros (" + audioMillis + " ms of audio)")
                    : new SessionEvents.DictationDiscarded(Reason.NOTHING_HEARD,
                            "the model returned no text (" + audioMillis + " ms of audio)");
        }
        String processed = text.process(raw, language);
        if (processed.isBlank()) {
            return new SessionEvents.DictationDiscarded(Reason.NOTHING_LEFT, "nothing left after clean-up");
        }
        return new SessionEvents.TranscriptReady(processed, raw, asrMillis, audioMillis);
    }
}
