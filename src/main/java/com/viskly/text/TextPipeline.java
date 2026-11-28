// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.text;

import java.util.Optional;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.viskly.settings.Settings;

/**
 * Everything done to a transcript on its way out, in a fixed order: snippets, fillers,
 * dictionary.
 *
 * <p>Snippets come first and on the untouched text, and a match ends the pipeline: the
 * snippet is the user's own wording, and neither step after it has any business changing
 * an address or a signature. Fillers go before the dictionary so that a rule for a phrase
 * still matches when the speaker hesitated in the middle of it.
 *
 * <p>All of it is string matching on this machine. No network, no model: the same
 * recording gives the same text every time.
 */
@Component
public class TextPipeline implements TextProcessor {

    private static final Logger log = LoggerFactory.getLogger(TextPipeline.class);

    private final BooleanSupplier removeFillers;
    private final Dictionary dictionary;
    private final Snippets snippets;

    // Marked because of the second constructor, which tests use: with two and no marker,
    // Spring looks for a no-argument one and fails the whole startup without it.
    @Autowired
    public TextPipeline(Settings settings, Dictionary dictionary, Snippets snippets) {
        // Asked each time, not read once: the switch in the settings window applies to
        // the next dictation.
        this(settings::removeFillers, dictionary, snippets);
    }

    TextPipeline(BooleanSupplier removeFillers, Dictionary dictionary, Snippets snippets) {
        this.removeFillers = removeFillers;
        this.dictionary = dictionary;
        this.snippets = snippets;
    }

    @Override
    public String process(String raw, String language) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        try {
            Optional<String> snippet = snippets.expand(raw);
            if (snippet.isPresent()) {
                return snippet.get();
            }
            String text = removeFillers.getAsBoolean() ? FillerWords.remove(raw, language) : raw;
            return dictionary.apply(text);
        } catch (RuntimeException e) {
            // The session discards a dictation whose processing throws. What was said
            // matters more than how it is tidied, so a fault here costs the tidying only.
            log.error("Text clean-up failed, delivering the transcript as the model returned it", e);
            return raw;
        }
    }

    @Override
    public String hint() {
        try {
            return dictionary.hint();
        } catch (RuntimeException e) {
            log.error("Could not build the vocabulary hint, dictating without one", e);
            return "";
        }
    }
}
