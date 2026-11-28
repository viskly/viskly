// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import com.viskly.inject.TextInjector;
import com.viskly.session.SessionEvents.TextNotPasted;
import com.viskly.session.SessionEvents.TextNotPasted.Cause;
import com.viskly.session.SessionEvents.TranscriptReady;

class LastDictationTest {

    private final FakeInjector injector = new FakeInjector();
    private final List<Object> published = new ArrayList<>();
    private final ApplicationEventPublisher events = published::add;
    /** Holds the work until the test runs it, to show the caller's thread does none of it. */
    private final List<Runnable> queued = new ArrayList<>();
    private final LastDictation last = new LastDictation(injector, events, queued::add, 0);

    private void runQueued() {
        List<Runnable> now = new ArrayList<>(queued);
        queued.clear();
        now.forEach(Runnable::run);
    }

    @Test
    void thereIsNothingToPasteBeforeTheFirstDictation() {
        assertThat(last.available()).isFalse();

        last.paste();
        last.copy();
        runQueued();

        assertThat(injector.calls).isEmpty();
        assertThat(published).isEmpty();
    }

    @Test
    void itRemembersTheDeliveredTextNotTheRawOne() {
        last.onTranscript(new TranscriptReady("Hello, world.", "hello world", 300, 1500));

        last.paste();
        runQueued();

        assertThat(last.available()).isTrue();
        assertThat(injector.calls).containsExactly("insert:Hello, world.");
        assertThat(published).isEmpty();
    }

    @Test
    void onlyTheLatestIsKept() {
        last.onTranscript(new TranscriptReady("first", 300, 1500));
        last.onTranscript(new TranscriptReady("second", 300, 1500));

        last.copy();
        runQueued();

        assertThat(injector.calls).containsExactly("copy:second");
    }

    @Test
    void theInjectorRunsOnTheBackgroundExecutorNotOnTheCaller() {
        last.onTranscript(new TranscriptReady("text", 300, 1500));

        last.paste();
        last.copy();

        assertThat(injector.calls).as("the menu's thread has done nothing yet").isEmpty();
        assertThat(queued).hasSize(2);
        runQueued();
        assertThat(injector.calls).containsExactly("insert:text", "copy:text");
    }

    @Test
    void aPasteQueuedBeforeANewDictationStillPastesWhatWasChosen() {
        last.onTranscript(new TranscriptReady("the one in the menu", 300, 1500));
        last.paste();
        last.onTranscript(new TranscriptReady("a newer one", 300, 1500));

        runQueued();

        assertThat(injector.calls).containsExactly("insert:the one in the menu");
    }

    @Test
    void aPasteThatOnlyReachedTheClipboardIsReportedAsInjectionSinkReportsIt() {
        last.onTranscript(new TranscriptReady("text", 300, 1500));
        injector.insertResult = TextInjector.Result.CLIPBOARD_ONLY;

        last.paste();
        runQueued();

        assertThat(published).containsExactly(new TextNotPasted(Cause.NOT_DELIVERED));

        injector.canPaste = false;
        last.paste();
        runQueued();

        assertThat(published).as("the same result, for the reason that can be fixed")
                .last().isEqualTo(new TextNotPasted(Cause.NO_ACCESSIBILITY));
    }

    @Test
    void aFailedPasteAndAFailedCopyAreReported() {
        last.onTranscript(new TranscriptReady("text", 300, 1500));
        injector.insertResult = TextInjector.Result.FAILED;
        injector.copyResult = TextInjector.Result.FAILED;

        last.paste();
        last.copy();
        runQueued();

        assertThat(published).containsExactly(
                new TextNotPasted(Cause.CLIPBOARD_FAILED),
                new TextNotPasted(Cause.CLIPBOARD_FAILED));
    }

    @Test
    void aCopyThatWorkedIsNotAProblemToReport() {
        last.onTranscript(new TranscriptReady("text", 300, 1500));

        last.copy();
        runQueued();

        assertThat(injector.calls).containsExactly("copy:text");
        assertThat(published).isEmpty();
    }

    @Test
    void listenersHearWhenThereIsSomethingAndWhenItIsForgotten() {
        List<Boolean> seen = new ArrayList<>();
        last.onChange(() -> seen.add(last.available()));

        last.onTranscript(new TranscriptReady("text", 300, 1500));
        last.destroy();

        assertThat(seen).containsExactly(true, false);
        last.paste();
        runQueued();
        assertThat(injector.calls).as("forgotten on quit").isEmpty();
    }

    @Test
    void springBuildsItDespiteTheSecondConstructor() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(TextInjector.class, () -> injector);
            context.register(LastDictation.class);
            context.refresh();

            context.publishEvent(new TranscriptReady("through the context", 300, 1500));

            assertThat(context.getBean(LastDictation.class).available()).isTrue();
        }
    }

    /** Records what it was asked to do and answers what the test tells it to. */
    private static final class FakeInjector implements TextInjector {

        final List<String> calls = new ArrayList<>();
        Result insertResult = Result.PASTED;
        Result copyResult = Result.CLIPBOARD_ONLY;
        boolean canPaste = true;

        @Override
        public boolean canPaste() {
            return canPaste;
        }

        @Override
        public Result insert(String text) {
            calls.add("insert:" + text);
            return insertResult;
        }

        @Override
        public Result copy(String text) {
            calls.add("copy:" + text);
            return copyResult;
        }
    }
}
