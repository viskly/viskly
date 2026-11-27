// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TextPipelineTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-03-07T20:05:30Z"), ZoneId.of("Europe/Warsaw"));

    @TempDir
    Path dir;

    private final AtomicBoolean removeFillers = new AtomicBoolean(true);
    private TextPipeline pipeline;

    @BeforeEach
    void setUp() throws IOException {
        Files.writeString(dir.resolve("dictionary.tsv"), "Viskly\nwhisper flow\tWispr Flow\num\tUniwersytet Medyczny\n");
        Files.writeString(dir.resolve("snippets.tsv"), "um, viskly sign off\tUm, viskly\\n{{date}}\nwhisper flow\tsnippet\n");
        pipeline = new TextPipeline(removeFillers::get,
                new Dictionary(dir.resolve("dictionary.tsv")),
                new Snippets(dir.resolve("snippets.tsv"), CLOCK));
    }

    @Test
    void fillersGoFirstAndTheDictionaryWorksOnWhatIsLeft() {
        // "whisper, um, flow" is a rule's phrase only once the hesitation is out of it, and
        // the "um" rule finds nothing: the filler step ran before the dictionary could.
        assertThat(pipeline.process("Um, viskly is like whisper um flow, no?", "en"))
                .isEqualTo("Viskly is like Wispr Flow, no?");
    }

    @Test
    void fillersStayWhenTheSettingIsOffAndTheSettingIsReadEachTime() {
        removeFillers.set(false);
        assertThat(pipeline.process("Uh, viskly works.", "en")).isEqualTo("Uh, Viskly works.");

        removeFillers.set(true);
        assertThat(pipeline.process("Uh, viskly works.", "en")).isEqualTo("Viskly works.");
    }

    @Test
    void aSnippetIsDeliveredAsWrittenUntouchedByTheOtherSteps() {
        assertThat(pipeline.process("Um, Viskly sign off.", "en")).isEqualTo("Um, viskly\n2026-03-07");
        assertThat(pipeline.process("Whisper flow!", "en")).isEqualTo("snippet");
    }

    @Test
    void aTriggerInsideASentenceGoesThroughTheOtherSteps() {
        assertThat(pipeline.process("Open whisper flow.", "en")).isEqualTo("Open Wispr Flow.");
    }

    @Test
    void aCleanTranscriptComesBackUntouched() {
        String text = "Zażółć gęślą jaźń, no like well.";

        assertThat(pipeline.process(text, "pl")).isSameAs(text);
    }

    @Test
    void nothingButFillersIsNothingToDeliver() {
        assertThat(pipeline.process("Yyy, eee.", "pl")).isEmpty();
        assertThat(pipeline.process("   ", "pl")).isEmpty();
        assertThat(pipeline.process(null, "pl")).isEmpty();
    }

    @Test
    void theHintComesFromTheDictionary() {
        assertThat(pipeline.hint()).isEqualTo("Uniwersytet Medyczny, Wispr Flow, Viskly");
    }
}
