// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.e2e;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import com.viskly.asr.SpeechEngine;
import com.viskly.audio.Recorder;
import com.viskly.config.VisklyProperties;
import com.viskly.history.HistoryStore;
import com.viskly.hotkey.HotkeyListener;
import com.viskly.inject.TextInjector;
import com.viskly.model.ModelStore;
import com.viskly.session.ConsoleSink;
import com.viskly.session.DictationSession;
import com.viskly.session.InjectionSink;
import com.viskly.session.LastDictation;
import com.viskly.session.SessionEvents;
import com.viskly.settings.Settings;
import com.viskly.text.Dictionary;
import com.viskly.text.Snippets;
import com.viskly.text.TextPipeline;

/**
 * The dictation path as the application wires it, with stand-ins at the three places it
 * touches the operating system: the shortcut, the microphone and the paste.
 *
 * <p>Everything between them is the real bean, built by Spring through the constructor
 * Spring uses in the application: the session with its own threads and its own clock, the
 * settings, the dictionary, the snippets, the pipeline, the history in SQLite, the model
 * store, the engine holder and the three listeners on the transcript.
 *
 * <p>The beans are registered one by one and nothing is scanned. A scan of
 * {@code com.viskly} would bring in {@code MicrophoneCapture}, which opens the input
 * device, {@code MacModifierMonitor}, which installs a keyboard monitor, and the tray icon,
 * the indicator and the settings window, which start AppKit. None of those can be built
 * without the resource they exist to hold, which is why they are the ones replaced.
 *
 * <p>{@code user.home} points at the folder given for as long as the rig is open, because
 * four of the beans work out their files from it when they are built, and is put back by
 * {@link #close()}.
 */
final class DictationRig implements AutoCloseable {

    static final int RATE = 16_000;
    /** Generous: the machine that runs this is often building three other things. */
    private static final Duration PATIENCE = Duration.ofSeconds(60);

    final ScriptedHotkey hotkey = new ScriptedHotkey();
    final PreparedRecorder microphone = new PreparedRecorder();
    final RecordingInjector injector = new RecordingInjector();
    final EventLog events = new EventLog();

    final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    final Settings settings;
    final SpeechEngine speech;
    final ModelStore models;
    final HistoryStore history;
    final Dictionary dictionary;
    final Snippets snippets;
    final LastDictation last;

    private final String realHome = System.getProperty("user.home");

    /**
     * @param loader what turns a model on disk into an engine; null for the application's
     *               own, which loads the real file with the real runtime
     */
    DictationRig(Path home, VisklyProperties props, SpeechEngine.Loader loader) {
        System.setProperty("user.home", home.toString());
        try {
            context.registerBean(VisklyProperties.class, () -> props);
            context.registerBean(HotkeyListener.class, () -> hotkey);
            context.registerBean(Recorder.class, () -> microphone);
            context.registerBean(TextInjector.class, () -> injector);
            context.register(Settings.class, Dictionary.class, Snippets.class, TextPipeline.class,
                    HistoryStore.class, ModelStore.class,
                    DictationSession.class, InjectionSink.class, LastDictation.class, ConsoleSink.class);
            if (loader == null) {
                context.register(SpeechEngine.class);
            } else {
                context.registerBean(SpeechEngine.class,
                        () -> new SpeechEngine(context.getBean(ModelStore.class), loader));
            }
            context.addApplicationListener(events);
            context.refresh();
            // What Spring Boot publishes once the application is up, and what the session
            // waits for before it listens to the shortcut. There is no SpringApplication
            // here to publish it.
            context.publishEvent(new ApplicationReadyEvent(
                    new SpringApplication(), new String[0], context, Duration.ZERO));

            settings = context.getBean(Settings.class);
            speech = context.getBean(SpeechEngine.class);
            models = context.getBean(ModelStore.class);
            history = context.getBean(HistoryStore.class);
            dictionary = context.getBean(Dictionary.class);
            snippets = context.getBean(Snippets.class);
            last = context.getBean(LastDictation.class);
        } catch (RuntimeException | Error e) {
            close();
            throw e;
        }
    }

    /** The model named by the settings is loaded off the startup path; wait for it. */
    DictationRig awaitModel() {
        await("the model to finish loading", () -> !speech.isStarting());
        return this;
    }

    // ------------------------------------------------------------------ dictating

    /**
     * Press, speak, release: the whole of an ordinary dictation, up to the moment every
     * listener has dealt with its outcome.
     */
    void dictate(float[] spoken) {
        int outcomes = events.outcomes();
        hold(spoken);
        awaitOutcome(outcomes);
    }

    /** Press and release, without waiting for what comes of it. */
    void hold(float[] spoken) {
        microphone.willReturn(spoken);
        hotkey.press();
        if (settings.handsFreeEnabled()) {
            // With hands-free on, a release this soon after the press would be a tap, and
            // the session goes by its own clock. A person holding the key to say something
            // holds it for longer than this.
            sleep(350);
        }
        hotkey.release();
    }

    /**
     * Waits until a dictation has ended, as a transcript or as a discard, and everything
     * that listens has finished with it.
     *
     * <p>The session publishes the outcome on the thread that transcribed, runs the
     * listeners on it, and only then goes back to idle. So that thread having ended is the
     * one moment after which nothing more will be pasted or stored, and the next press
     * will be taken. Waiting for the event alone would be too early: the listener that
     * pastes may come after the one that keeps this log.
     *
     * @param before {@link EventLog#outcomes()} as it was before the dictation began
     */
    void awaitOutcome(int before) {
        await("the dictation to end", () -> events.outcomes() > before);
        Thread publisher = events.publisherOfOutcome(before);
        if (publisher != Thread.currentThread()) {
            try {
                publisher.join(PATIENCE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            if (publisher.isAlive()) {
                throw new AssertionError("The transcription thread is still running");
            }
        }
    }

    static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Gave up waiting for " + what);
            }
            sleep(2);
        }
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    static float[] seconds(double seconds) {
        return new float[(int) (seconds * RATE)];
    }

    @Override
    public void close() {
        try {
            context.close();
        } finally {
            System.setProperty("user.home", realHome);
        }
    }

    // ------------------------------------------------------------------ the three edges

    /** The shortcut, pressed by the test. */
    static final class ScriptedHotkey implements HotkeyListener {

        final List<String> keys = new CopyOnWriteArrayList<>();
        /** What the session said about a recording being in progress, in order. */
        final List<Boolean> recordingSignals = new CopyOnWriteArrayList<>();
        private volatile Callbacks callbacks;
        volatile boolean closed;

        @Override
        public void listen(Callbacks callbacks) {
            this.callbacks = callbacks;
        }

        @Override
        public void setKey(String name) {
            keys.add(name);
        }

        @Override
        public boolean isActive() {
            return callbacks != null;
        }

        @Override
        public void recordingInProgress(boolean recording) {
            recordingSignals.add(recording);
        }

        @Override
        public void close() {
            closed = true;
        }

        void press() {
            callbacks.onPress();
        }

        void release() {
            callbacks.onRelease();
        }

        /** Escape. */
        void cancel() {
            callbacks.onCancel();
        }
    }

    /** The microphone: hands back whatever the test says was spoken. */
    static final class PreparedRecorder implements Recorder {

        private volatile float[] next = new float[0];
        private volatile Consumer<CutShort> onCutShort = reason -> { };
        volatile boolean available = true;
        volatile boolean recording;
        volatile int starts;

        void willReturn(float[] samples) {
            next = samples;
        }

        /** The device reports that it stopped by itself. */
        void cutShort(CutShort reason) {
            onCutShort.accept(reason);
        }

        @Override
        public boolean startRecording(Consumer<CutShort> onCutShort) {
            if (!available) {
                return false;
            }
            this.onCutShort = onCutShort;
            recording = true;
            starts++;
            return true;
        }

        @Override
        public float[] stopRecording() {
            recording = false;
            return next;
        }
    }

    /** The frontmost window and the clipboard: remembers what it was asked to do. */
    static final class RecordingInjector implements TextInjector {

        final List<String> inserted = new CopyOnWriteArrayList<>();
        final List<String> copied = new CopyOnWriteArrayList<>();
        volatile Result insertResult = Result.PASTED;
        /** Thrown instead of pasting: an Error out of a listener, for the session to survive. */
        volatile Error insertError;

        @Override
        public Result insert(String text) {
            Error error = insertError;
            if (error != null) {
                throw error;
            }
            inserted.add(text);
            return insertResult;
        }

        @Override
        public Result copy(String text) {
            copied.add(text);
            return Result.CLIPBOARD_ONLY;
        }
    }

    /** Every event the session and its listeners published, and on which thread. */
    static final class EventLog implements ApplicationListener<ApplicationEvent> {

        private record Entry(Object event, Thread thread) {
        }

        private final List<Entry> entries = new CopyOnWriteArrayList<>();

        @Override
        public void onApplicationEvent(ApplicationEvent event) {
            if (event instanceof PayloadApplicationEvent<?> payload) {
                entries.add(new Entry(payload.getPayload(), Thread.currentThread()));
            }
        }

        List<Object> all() {
            return entries.stream().map(Entry::event).toList();
        }

        /** The kinds of event in order: what a test can rely on without their contents. */
        List<Class<?>> kinds() {
            List<Class<?>> kinds = new ArrayList<>();
            entries.forEach(entry -> kinds.add(entry.event().getClass()));
            return kinds;
        }

        <T> List<T> of(Class<T> kind) {
            return entries.stream().map(Entry::event).filter(kind::isInstance).map(kind::cast).toList();
        }

        void clear() {
            entries.clear();
        }

        /** How many dictations have ended so far, either way. */
        int outcomes() {
            return (int) entries.stream().filter(EventLog::isOutcome).count();
        }

        Thread publisherOfOutcome(int index) {
            return entries.stream().filter(EventLog::isOutcome).skip(index).findFirst().orElseThrow().thread();
        }

        private static boolean isOutcome(Entry entry) {
            return entry.event() instanceof SessionEvents.TranscriptReady
                    || entry.event() instanceof SessionEvents.DictationDiscarded;
        }
    }
}
