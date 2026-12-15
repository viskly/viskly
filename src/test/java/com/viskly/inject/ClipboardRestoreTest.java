// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.inject;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class ClipboardRestoreTest {

    /** A clipboard whose change count moves on every write, as NSPasteboard's does. */
    private static final class FakeBoard implements ClipboardRestore.Board {
        long changeCount;
        boolean changeCountKnown = true;
        String text;
        final List<String> writes = new ArrayList<>();

        void copy(String value) {
            text = value;
            changeCount++;
        }

        @Override
        public long changeCount() {
            return changeCountKnown ? changeCount : -1;
        }

        @Override
        public String text() {
            return text;
        }

        @Override
        public boolean write(String value) {
            writes.add(value);
            copy(value);
            return true;
        }
    }

    private final FakeBoard board = new FakeBoard();
    private final ClipboardRestore restore = new ClipboardRestore(board, () -> 0, millis -> { });

    @Test
    void restoresWhenTheTranscriptIsStillThere() {
        board.copy("transcript");
        ClipboardRestore.Mark mark = restore.mark("transcript");

        assertThat(restore.restoreIfStillOurs(mark, "previous")).isTrue();
        assertThat(board.text).isEqualTo("previous");
    }

    @Test
    void leavesAFreshCopyAlone() {
        board.copy("transcript");
        ClipboardRestore.Mark mark = restore.mark("transcript");
        board.copy("copied by the user");

        assertThat(restore.restoreIfStillOurs(mark, "previous")).isFalse();
        assertThat(board.text).isEqualTo("copied by the user");
        assertThat(board.writes).isEmpty();
    }

    @Test
    void theChangeCountCatchesTheSameTextCopiedAgain() {
        board.copy("transcript");
        ClipboardRestore.Mark mark = restore.mark("transcript");
        board.copy("transcript");

        assertThat(restore.restoreIfStillOurs(mark, "previous")).isFalse();
    }

    @Test
    void withoutAChangeCountTheTextIsCompared() {
        board.changeCountKnown = false;
        board.copy("transcript");
        ClipboardRestore.Mark mark = restore.mark("transcript");

        assertThat(restore.restoreIfStillOurs(mark, "previous")).isTrue();

        board.copy("transcript");
        mark = restore.mark("transcript");
        board.copy("something else");

        assertThat(restore.restoreIfStillOurs(mark, "previous")).isFalse();
        assertThat(board.text).isEqualTo("something else");
    }

    @Test
    void nothingToRestoreWhenThereWasNoText() {
        board.copy("transcript");
        ClipboardRestore.Mark mark = restore.mark("transcript");

        assertThat(restore.restoreIfStillOurs(mark, null)).isFalse();
        assertThat(board.writes).isEmpty();
    }
}
