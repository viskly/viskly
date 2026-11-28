// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.health;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.viskly.asr.SpeechEngine;
import com.viskly.audio.MicrophoneCapture;
import com.viskly.audio.MicrophoneStatus;
import com.viskly.health.HealthSnapshot.Fix;
import com.viskly.health.HealthSnapshot.Kind;
import com.viskly.health.HealthSnapshot.Level;
import com.viskly.health.HealthSnapshot.Problem;
import com.viskly.hotkey.HotkeyListener;
import com.viskly.inject.TextInjector;
import com.viskly.session.SessionEvents;
import com.viskly.settings.Settings;

/**
 * Answers "is it working?" before the user has to find out by dictating into nothing.
 *
 * <p>Four things have to hold for a dictation to end up as text in a window: the shortcut
 * is received, a model is loaded, the microphone hears, and the paste is allowed. Each
 * could be missing without a word. A missing Accessibility consent showed up only as
 * "paste it yourself" after the first dictation, a denied microphone as a pill with flat
 * bars, a model that failed to load as a settings window, and every rebuild of an ad-hoc
 * build takes Accessibility away again. This reads all four and says what it found.
 *
 * <p>One more listener on the session's events, like the pill and the log: the session
 * does not know it exists.
 *
 * <p><b>Threads.</b> The reads are cheap but not free; the microphone consent alone asks
 * macOS and takes a few milliseconds. They all happen on one thread of this class's own,
 * so anything may ask for a check, from any thread including the event thread and an
 * AppKit upcall: {@link #refreshSoon()} only releases a permit. Requests that arrive
 * together become one check.
 */
@Component
public class Health implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(Health.class);

    /**
     * How often to look when nothing has asked. Consents are changed in System Settings,
     * a microphone is unplugged, and none of that sends an event here. AWT offers no
     * "the menu is about to open" to check on instead: a PopupMenu has no such listener,
     * and the mouse press on the icon arrives with the menu, not before it.
     */
    static final int IDLE_SECONDS = 30;
    /** While a model is loading: that ends by itself in seconds, and nothing announces it. */
    static final int LOADING_SECONDS = 2;

    /** Everything a verdict is made from, read at one moment. */
    record Readings(Model model, MicrophoneStatus microphone, boolean canPaste,
                    boolean pasteWanted, boolean shortcutActive, String language) {
    }

    /**
     * @param name   of the model in use; empty unless {@link State#READY}
     */
    record Model(State state, String name) {

        enum State { READY, LOADING, FAILED, MISSING }

        static Model of(State state) {
            return new Model(state, "");
        }
    }

    private final Supplier<Readings> readings;
    private final ApplicationEventPublisher events;
    /** Permits are requests for a check. Never blocks the one asking. */
    private final Semaphore asked = new Semaphore(0);

    private volatile HealthSnapshot current = HealthSnapshot.UNKNOWN;
    /** Under this object's monitor. The first verdict is published even if it is "fine". */
    private boolean published;
    private volatile boolean closed;
    private volatile Thread watcher;

    // Marked because of the second constructor, which tests use: with two and no marker,
    // Spring looks for a no-argument one and fails the whole startup without it.
    @Autowired
    public Health(SpeechEngine engine, MicrophoneCapture microphone, TextInjector injector,
                  HotkeyListener hotkey, Settings settings, ApplicationEventPublisher events) {
        this(() -> new Readings(model(engine), microphone.status(), injector.canPaste(),
                settings.injectEnabled(), hotkey.isActive(), settings.language()), events);
        // A save can change the language shown, the microphone chosen, whether pasting is
        // wanted at all. Called on whichever thread saved, usually the event thread.
        settings.onChange(saved -> refreshSoon());
    }

    Health(Supplier<Readings> readings, ApplicationEventPublisher events) {
        this.readings = readings;
        this.events = events;
    }

    private static Model model(SpeechEngine engine) {
        // A model in memory wins over everything: during a switch the old one still
        // transcribes, and a failed switch leaves it in place.
        var active = engine.activeModel();
        if (active.isPresent()) {
            return new Model(Model.State.READY, active.get().name());
        }
        if (engine.isSwitching()) {
            return Model.of(Model.State.LOADING);
        }
        return Model.of(engine.lastFailure().isPresent() ? Model.State.FAILED : Model.State.MISSING);
    }

    /** What was found at the last check. Cheap; safe on any thread. */
    public HealthSnapshot current() {
        return current;
    }

    /**
     * Asks for a check and returns at once. Safe on the event thread and inside an AppKit
     * upcall: nothing is read here.
     */
    public void refreshSoon() {
        asked.release();
    }

    /**
     * Only now is there anything to judge: before the context is up the model is still
     * loading and the microphone is not open, and that is not a problem to report.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (closed || watcher != null) {
            return;
        }
        // Virtual: it sleeps nearly all its life. It ends with destroy(), and would not
        // keep the JVM alive past that in any case.
        watcher = Thread.ofVirtual().name("viskly-health").start(this::watch);
    }

    // After each dictation, however it ended: that is when a silent microphone or a
    // refused paste has just shown itself, and when the user looks at the icon.

    @EventListener
    public void onTranscript(SessionEvents.TranscriptReady event) {
        refreshSoon();
    }

    @EventListener
    public void onDiscarded(SessionEvents.DictationDiscarded event) {
        refreshSoon();
    }

    @EventListener
    public void onNotPasted(SessionEvents.TextNotPasted event) {
        refreshSoon();
    }

    @EventListener
    public void onMicrophoneUnavailable(SessionEvents.MicrophoneUnavailable event) {
        refreshSoon();
    }

    @EventListener
    public void onModelMissing(SessionEvents.ModelMissing event) {
        refreshSoon();
    }

    @EventListener
    public void onModelLoading(SessionEvents.ModelLoading event) {
        refreshSoon();
    }

    @EventListener
    public void onModelFailed(SessionEvents.ModelFailed event) {
        refreshSoon();
    }

    private void watch() {
        while (!closed) {
            refresh();
            try {
                int seconds = current.has(Kind.MODEL_LOADING) ? LOADING_SECONDS : IDLE_SECONDS;
                asked.tryAcquire(seconds, TimeUnit.SECONDS);
                // Three events from one dictation are one question.
                asked.drainPermits();
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /**
     * Reads, judges, and publishes if the verdict changed. Blocking for a few
     * milliseconds: on the watcher thread, or in a test.
     *
     * @return true when a {@link HealthChanged} was published
     */
    boolean refresh() {
        HealthSnapshot next;
        try {
            next = assess(readings.get());
        } catch (RuntimeException | LinkageError e) {
            // A native query that fails must not end the watcher: the next round may work.
            log.warn("Could not check what Viskly needs", e);
            return false;
        }
        synchronized (this) {
            if (published && next.equals(current)) {
                return false;
            }
            current = next;
            published = true;
        }
        log.info("health: {} {}", next.level(), next.problems().stream().map(Problem::kind).toList());
        try {
            events.publishEvent(new HealthChanged(next));
        } catch (RuntimeException e) {
            // A context that is closing refuses events. The watcher is about to be
            // stopped anyway and must not die noisily a moment before.
            log.debug("Nobody to tell about the health", e);
        }
        return true;
    }

    /** The whole judgement, with nothing read and nothing published. */
    static HealthSnapshot assess(Readings r) {
        List<Problem> found = new ArrayList<>();

        if (!r.shortcutActive()) {
            found.add(new Problem(Kind.SHORTCUT_INACTIVE, Level.BROKEN,
                    "The shortcut is not being received. Restart Viskly", Fix.NONE));
        }

        switch (r.model().state()) {
            case READY -> { }
            case MISSING -> found.add(new Problem(Kind.MODEL_MISSING, Level.BROKEN,
                    "No speech model. Download one in Models", Fix.MODELS));
            case FAILED -> found.add(new Problem(Kind.MODEL_FAILED, Level.BROKEN,
                    "The speech model did not load. Choose another in Models", Fix.MODELS));
            // The key already records and the dictation waits for the load, so this is
            // slower, not broken; and there is nothing to open, only to wait.
            case LOADING -> found.add(new Problem(Kind.MODEL_LOADING, Level.DEGRADED,
                    "Loading the speech model", Fix.NONE));
        }

        MicrophoneStatus microphone = r.microphone();
        if (!microphone.lineOpen()) {
            found.add(new Problem(Kind.MICROPHONE_CLOSED, Level.BROKEN,
                    "No microphone could be opened", Fix.GENERAL));
        }
        switch (microphone.consent()) {
            case AUTHORIZED -> { }
            case DENIED -> found.add(new Problem(Kind.MICROPHONE_DENIED, Level.BROKEN,
                    "Microphone access is switched off", Fix.PERMISSIONS));
            case RESTRICTED -> found.add(new Problem(Kind.MICROPHONE_RESTRICTED, Level.BROKEN,
                    "Microphone access is blocked on this Mac", Fix.PERMISSIONS));
            // Not broken: the first recording makes macOS ask, and may well be allowed.
            case NOT_DETERMINED -> found.add(new Problem(Kind.MICROPHONE_NOT_ASKED, Level.DEGRADED,
                    "macOS will ask for the microphone on first use", Fix.PERMISSIONS));
            case UNKNOWN -> {
                // No answer from macOS: the only evidence is what the line delivered.
                if (microphone.lineOpen() && microphone.lastRecordingSilent()) {
                    found.add(new Problem(Kind.MICROPHONE_SILENT, Level.BROKEN,
                            "The microphone delivers only silence", Fix.PERMISSIONS));
                }
            }
        }
        if (microphone.lineOpen() && microphone.fallback()) {
            found.add(new Problem(Kind.MICROPHONE_FALLBACK, Level.DEGRADED,
                    "Chosen microphone not found, using the default", Fix.GENERAL));
        }

        if (!r.canPaste()) {
            // Reported even with pasting switched off, when it costs something else:
            // Escape is caught by an event tap that needs the same consent.
            found.add(new Problem(Kind.NO_ACCESSIBILITY, Level.DEGRADED,
                    r.pasteWanted()
                            ? "Cannot paste without Accessibility"
                            : "Escape cannot cancel without Accessibility",
                    Fix.PERMISSIONS));
        }

        String status = r.model().state() == Model.State.READY
                ? r.model().name() + " · " + r.language()
                : "";
        return HealthSnapshot.of(found, status);
    }

    /** Ends the watcher. Nothing here outlives the context. */
    @Override
    public void destroy() {
        closed = true;
        Thread thread = watcher;
        if (thread != null) {
            thread.interrupt();
        }
    }
}
