// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.viskly.inject.TextInjector;

/**
 * Remembers the last transcript that was delivered, so it can be pasted or copied again:
 * the paste landed in the wrong window, the field swallowed it, or the clipboard has been
 * overwritten since.
 *
 * <p>A third listener on the same event as {@link ConsoleSink} and {@link InjectionSink}.
 * It keeps the text in memory and nowhere else. That is the point of it being separate
 * from the history: it has to work for someone who switched the history off precisely
 * because they do not want their dictations on disk, and it forgets when the application
 * quits.
 */
@Component
public class LastDictation implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(LastDictation.class);

    /**
     * Between the click on the menu item and the paste. The menu bar menu is still fading
     * out when its action arrives, and the application that was frontmost gets its keyboard
     * focus back only once the menu is gone; a Cmd+V sent before that goes nowhere.
     */
    private static final int MENU_CLOSE_MILLIS = 150;

    private final TextInjector injector;
    private final ApplicationEventPublisher events;
    private final Executor background;
    private final int settleMillis;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private volatile String text;

    // Marked because of the second constructor, which tests use: with two and no marker,
    // Spring looks for a no-argument one and fails the whole startup without it.
    @Autowired
    public LastDictation(TextInjector injector, ApplicationEventPublisher events) {
        this(injector, events, task -> Thread.ofVirtual().name("viskly-last").start(task),
                MENU_CLOSE_MILLIS);
    }

    LastDictation(TextInjector injector, ApplicationEventPublisher events, Executor background,
                  int settleMillis) {
        this.injector = injector;
        this.events = events;
        this.background = background;
        this.settleMillis = settleMillis;
    }

    @EventListener
    public void onTranscript(SessionEvents.TranscriptReady event) {
        text = event.text();
        listeners.forEach(Runnable::run);
    }

    /** Called, on whichever thread, whenever {@link #available()} may have changed. */
    public void onChange(Runnable listener) {
        listeners.add(listener);
    }

    public boolean available() {
        return text != null;
    }

    /**
     * Inserts the last dictation into the frontmost application, exactly as a fresh one
     * would be. It pastes even with "paste automatically" switched off: that setting is
     * about what happens without being asked, and this was asked for.
     *
     * <p>Returns at once. The injector sleeps and talks to the pasteboard, and the caller
     * is a menu on the event thread.
     */
    public void paste() {
        String last = text;
        if (last == null) {
            return;
        }
        background.execute(() -> {
            sleep(settleMillis);
            report(injector.insert(last), true);
        });
    }

    /** Puts the last dictation on the clipboard and leaves the pasting to the user. */
    public void copy() {
        String last = text;
        if (last == null) {
            return;
        }
        background.execute(() -> report(injector.copy(last), false));
    }

    /** The same causes as {@link InjectionSink}: it is the same failure, seen by the same user. */
    private void report(TextInjector.Result result, boolean wantedPaste) {
        switch (result) {
            case PASTED -> log.debug("Pasted the last dictation again");
            case CLIPBOARD_ONLY -> {
                if (wantedPaste) {
                    events.publishEvent(
                            SessionEvents.TextNotPasted.clipboardOnly(injector.canPaste()));
                }
            }
            case FAILED -> events.publishEvent(new SessionEvents.TextNotPasted(
                    SessionEvents.TextNotPasted.Cause.CLIPBOARD_FAILED));
        }
    }

    private static void sleep(int millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Quitting forgets it. Nothing here was ever written anywhere to be cleaned up. */
    @Override
    public void destroy() {
        text = null;
        listeners.forEach(Runnable::run);
    }
}
