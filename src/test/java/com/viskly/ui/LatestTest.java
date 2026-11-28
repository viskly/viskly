// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;

/** What the window reads from the disk: off the event thread, shown on it, bursts as one. */
class LatestTest {

    static {
        // Before anything touches AWT; see TrayUiTest.
        System.setProperty("java.awt.headless", "true");
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(5);
        }
    }

    @Test
    void itIsReadOffTheEventThreadAndShownOnIt() throws Exception {
        List<String> where = new CopyOnWriteArrayList<>();
        Latest<String> latest = new Latest<>("test-latest",
                () -> SwingUtilities.isEventDispatchThread() ? "read on the event thread" : "read off it",
                value -> where.add(value + ", shown "
                        + (SwingUtilities.isEventDispatchThread() ? "on it" : "off the event thread")));

        // Asked from the event thread, as a click or a repaint would.
        SwingUtilities.invokeAndWait(latest::ask);

        await("the answer", () -> !where.isEmpty());
        assertThat(where).containsExactly("read off it, shown on it");
    }

    @Test
    void aBurstOfRequestsIsAnsweredByOneMoreReadingMadeAfterTheLastOfThem() throws Exception {
        AtomicInteger state = new AtomicInteger();
        AtomicInteger readings = new AtomicInteger();
        CountDownLatch firstBegun = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Integer> shown = new CopyOnWriteArrayList<>();
        Latest<Integer> latest = new Latest<>("test-latest", () -> {
            int value = state.get();
            if (readings.incrementAndGet() == 1) {
                firstBegun.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return value;
        }, shown::add);

        latest.ask();
        assertThat(firstBegun.await(10, TimeUnit.SECONDS)).isTrue();
        // A download reporting while the folder is being read: fifty reports, each with
        // newer news than the one before.
        for (int report = 1; report <= 50; report++) {
            state.set(report);
            latest.ask();
        }
        release.countDown();

        await("the last state to be shown", () -> shown.contains(50));
        SwingUtilities.invokeAndWait(() -> { });
        assertThat(readings.get()).as("not one reading per report").isEqualTo(2);
        assertThat(shown).as("in order, and ending on what was true last").isSorted().endsWith(50);

        state.set(51);
        latest.ask();
        await("a later request to be answered too", () -> shown.contains(51));
    }

    @Test
    void aReadingThatFailsLeavesTheNextOneToTry() throws Exception {
        AtomicInteger readings = new AtomicInteger();
        List<String> shown = new CopyOnWriteArrayList<>();
        Latest<String> latest = new Latest<>("test-latest", () -> {
            if (readings.incrementAndGet() == 1) {
                throw new IllegalStateException("the folder went away");
            }
            return "read";
        }, shown::add);

        latest.ask();
        await("the failed reading", () -> readings.get() == 1);
        Thread.sleep(50);
        SwingUtilities.invokeAndWait(() -> { });
        assertThat(shown).isEmpty();

        latest.ask();
        await("the next reading", () -> shown.contains("read"));
    }
}
