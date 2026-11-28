// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.config.VisklyProperties;
import com.viskly.inject.TextInjector;
import com.viskly.session.SessionEvents.TextNotPasted;
import com.viskly.session.SessionEvents.TextNotPasted.Cause;
import com.viskly.session.SessionEvents.TranscriptReady;
import com.viskly.settings.Settings;

/** What the user is told when a transcript does not reach the frontmost window, and why. */
class InjectionSinkTest {

    @TempDir
    Path home;

    private final FakeInjector injector = new FakeInjector();
    private final List<Object> published = new ArrayList<>();
    private Settings settings;
    private InjectionSink sink;

    @BeforeEach
    void build() {
        // Settings reads ~/.viskly/config.properties; pointed at an empty directory it
        // takes the defaults, rather than whatever the developer's own copy says.
        String realHome = System.getProperty("user.home");
        try {
            System.setProperty("user.home", home.toString());
            settings = new Settings(new VisklyProperties(
                    Path.of("model.bin"), "pl", 0,
                    new VisklyProperties.Hotkey("RIGHT_COMMAND"),
                    new VisklyProperties.Audio(16_000, 300, 300),
                    new VisklyProperties.Inject(true, 40, 200),
                    new VisklyProperties.Ui(40),
                    new VisklyProperties.Asr(true, 96, false)));
        } finally {
            System.setProperty("user.home", realHome);
        }
        sink = new InjectionSink(injector, settings, published::add);
    }

    @Test
    void aPasteThatWorkedIsNotReported() {
        sink.onTranscript(new TranscriptReady("text", 300, 1500));

        assertThat(injector.calls).containsExactly("insert:text");
        assertThat(published).isEmpty();
        assertThat(injector.asked).as("the consent is not read when nothing went wrong").isZero();
    }

    @Test
    void withoutAccessibilityTheNoticeNamesAccessibility() {
        injector.insertResult = TextInjector.Result.CLIPBOARD_ONLY;
        injector.canPaste = false;

        sink.onTranscript(new TranscriptReady("text", 300, 1500));

        assertThat(published).containsExactly(new TextNotPasted(Cause.NO_ACCESSIBILITY));
    }

    @Test
    void aPasteThatFailedWithTheConsentIsNotBlamedOnTheConsent() {
        injector.insertResult = TextInjector.Result.CLIPBOARD_ONLY;

        sink.onTranscript(new TranscriptReady("text", 300, 1500));

        assertThat(published).containsExactly(new TextNotPasted(Cause.NOT_DELIVERED));
    }

    @Test
    void aClipboardThatCouldNotBeWrittenIsItsOwnCause() {
        injector.insertResult = TextInjector.Result.FAILED;

        sink.onTranscript(new TranscriptReady("text", 300, 1500));

        assertThat(published).containsExactly(new TextNotPasted(Cause.CLIPBOARD_FAILED));
    }

    @Test
    void withPastingSwitchedOffTheTextIsCopiedAndThatIsNotAProblem() {
        settings.injectEnabled(false);
        injector.canPaste = false;

        sink.onTranscript(new TranscriptReady("text", 300, 1500));

        assertThat(injector.calls).containsExactly("copy:text");
        assertThat(published).as("the clipboard is where it was asked to go").isEmpty();

        injector.copyResult = TextInjector.Result.FAILED;
        sink.onTranscript(new TranscriptReady("text", 300, 1500));
        assertThat(published).containsExactly(new TextNotPasted(Cause.CLIPBOARD_FAILED));
    }

    private static final class FakeInjector implements TextInjector {

        final List<String> calls = new ArrayList<>();
        Result insertResult = Result.PASTED;
        Result copyResult = Result.CLIPBOARD_ONLY;
        boolean canPaste = true;
        int asked;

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

        @Override
        public boolean canPaste() {
            asked++;
            return canPaste;
        }
    }
}
