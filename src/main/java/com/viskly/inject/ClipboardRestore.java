// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.inject;

import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Puts the user's previous clipboard back after a paste, but only while the transcript is
 * still the thing on the clipboard.
 *
 * <p>Restoring blindly went wrong two ways. When the user copied something new in the
 * meantime, the restore threw it away. And when the target application was busy (an
 * Electron app mid-render, typically) the synthetic Cmd+V sat in its event queue past the
 * restore, so it pasted the old clipboard instead of the transcript. A longer delay is the
 * only cure for the second one we can offer from outside the target application; the
 * check here cures the first and keeps the second from also costing the user a fresh copy.
 *
 * <p>Kept free of AppKit and AWT so the decision can be tested without a Mac.
 */
final class ClipboardRestore {

    private static final Logger log = LoggerFactory.getLogger(ClipboardRestore.class);

    /** What the injector needs from the clipboard; implemented over NSPasteboard and AWT. */
    interface Board {
        /** The pasteboard change count, or -1 when it cannot be read. */
        long changeCount();

        /** The current text, or null when there is none or it cannot be read. */
        String text();

        boolean write(String text);
    }

    /**
     * The clipboard as we left it right after putting the transcript there.
     *
     * @param changeCount the change count read after our write, -1 if unknown
     */
    record Mark(String transcript, long changeCount) {
    }

    private final Board board;
    private final IntSupplier delayMillis;
    private final IntConsumer sleeper;

    ClipboardRestore(Board board, IntSupplier delayMillis, IntConsumer sleeper) {
        this.board = board;
        this.delayMillis = delayMillis;
        this.sleeper = sleeper;
    }

    /** Remembers the clipboard right after the transcript went in. */
    Mark mark(String transcript) {
        return new Mark(transcript, board.changeCount());
    }

    /** Restores {@code previous} after the configured delay, on a virtual thread. */
    void later(Mark mark, String previous) {
        if (previous == null) {
            return;
        }
        Thread.ofVirtual().name("viskly-clipboard-restore").start(() -> {
            sleeper.accept(delayMillis.getAsInt());
            restoreIfStillOurs(mark, previous);
        });
    }

    /** @return true when {@code previous} was written back */
    boolean restoreIfStillOurs(Mark mark, String previous) {
        if (previous == null) {
            return false;
        }
        if (!stillOurs(mark, board.changeCount(), board::text)) {
            log.debug("The clipboard changed after the paste; leaving it as it is");
            return false;
        }
        return board.write(previous);
    }

    /**
     * The change count decides when both readings are known: it also catches the user
     * copying the very same text again. Without it (AppKit unreachable) the text itself is
     * compared, which is the best that is left.
     */
    static boolean stillOurs(Mark mark, long currentChangeCount, Supplier<String> currentText) {
        if (mark.changeCount() >= 0 && currentChangeCount >= 0) {
            return mark.changeCount() == currentChangeCount;
        }
        return mark.transcript().equals(currentText.get());
    }
}
