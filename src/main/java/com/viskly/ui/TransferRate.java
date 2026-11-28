// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.util.Locale;

/**
 * How fast a download is going, steadied enough to be read.
 *
 * <p>The speed between two looks at the byte count jumps around by a factor of two on an
 * ordinary connection, and a remaining time worked out from it flips between "2 min" and
 * "5 min" every second. What is shown is therefore an average that leans on its own past:
 * each new second moves it by a third of the difference. It follows a real change within
 * a few seconds and ignores a single slow one.
 *
 * <p>Not thread-safe; whoever feeds it holds a lock.
 */
final class TransferRate {

    /** Looks closer together than this are too noisy to be a measurement. */
    private static final long SAMPLE_NANOS = 900_000_000L;
    private static final double WEIGHT = 0.3;

    private long sampleAt = -1;
    private long sampleBytes;
    private double rate;

    /** Forgets everything: a resumed transfer is a new connection with a speed of its own. */
    void restart() {
        sampleAt = -1;
        rate = 0;
    }

    void sample(long nowNanos, long received) {
        if (sampleAt < 0 || received < sampleBytes) {
            sampleAt = nowNanos;
            sampleBytes = received;
            return;
        }
        long elapsed = nowNanos - sampleAt;
        if (elapsed < SAMPLE_NANOS) {
            return;
        }
        double current = (received - sampleBytes) * 1e9 / elapsed;
        rate = rate == 0 ? current : rate + WEIGHT * (current - rate);
        sampleAt = nowNanos;
        sampleBytes = received;
    }

    /** 0 until there have been two looks a second apart. */
    long bytesPerSecond() {
        return Math.round(rate);
    }

    /** "3.2 MB/s", or "480 kB/s" below a megabyte. Empty when nothing is known yet. */
    static String speed(long bytesPerSecond) {
        if (bytesPerSecond <= 0) {
            return "";
        }
        if (bytesPerSecond >= 1_000_000) {
            return String.format(Locale.ROOT, "%.1f MB/s", bytesPerSecond / 1e6);
        }
        return Math.max(1, Math.round(bytesPerSecond / 1e3)) + " kB/s";
    }

    /**
     * In the units a person plans by, and never to the second: a figure that precise would
     * change on every repaint and be wrong each time.
     */
    static String remaining(long bytesPerSecond, long remainingBytes) {
        if (bytesPerSecond <= 0 || remainingBytes <= 0) {
            return "";
        }
        long seconds = remainingBytes / bytesPerSecond;
        if (seconds < 60) {
            return "less than a minute left";
        }
        long minutes = (seconds + 59) / 60;
        if (minutes < 60) {
            return "about " + minutes + " min left";
        }
        long hours = minutes / 60;
        long rest = minutes % 60;
        return "about " + hours + " h" + (rest == 0 ? "" : " " + rest + " min") + " left";
    }
}
