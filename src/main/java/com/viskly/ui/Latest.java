// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.swing.SwingUtilities;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Something the window shows that has to be read from the disk: read off the event thread,
 * shown on it, and asked for far more often than it is worth reading.
 *
 * <p>A download reports several times a second, the engine reports from its own threads,
 * and each report used to end in the event thread listing the models folder and taking the
 * size of every file in it. Here a request returns at once. One thread reads; requests that
 * arrive while it does are answered together by one more reading, made after the last of
 * them, so what is shown is never older than the latest request. The readings come from
 * one thread and so in order, and of several that are waiting for the event thread only
 * the newest is shown.
 *
 * @param <T> what is read; immutable, since it crosses threads
 */
final class Latest<T> {

    private static final Logger log = LoggerFactory.getLogger(Latest.class);

    private static final int IDLE = 0;
    private static final int READING = 1;
    /** Reading, and asked again since that reading began. */
    private static final int STALE = 2;

    private final String thread;
    private final Supplier<T> read;
    private final Consumer<T> show;
    private final AtomicInteger state = new AtomicInteger(IDLE);
    /** Read and not shown yet. A newer reading takes the place of the one before it. */
    private final AtomicReference<T> waiting = new AtomicReference<>();

    /**
     * @param thread the name of the thread that reads, for the log and a thread dump
     * @param read   called off the event thread, by one thread at a time; never null
     * @param show   called on the event thread
     */
    Latest(String thread, Supplier<T> read, Consumer<T> show) {
        this.thread = thread;
        this.read = read;
        this.show = show;
    }

    /** From any thread. Returns at once; the answer is shown when it has been read. */
    void ask() {
        if (state.getAndUpdate(now -> now == IDLE ? READING : STALE) == IDLE) {
            Thread.ofVirtual().name(thread).start(this::work);
        }
    }

    private void work() {
        do {
            // Whatever was asked before this line is answered by the reading below.
            state.set(READING);
            try {
                T value = read.get();
                if (waiting.getAndSet(value) == null) {
                    SwingUtilities.invokeLater(() -> show.accept(waiting.getAndSet(null)));
                }
            } catch (RuntimeException e) {
                // What is on screen stays; the next request reads again.
                log.warn("{} could not read what it shows", thread, e);
            }
        } while (!state.compareAndSet(READING, IDLE));
    }
}
