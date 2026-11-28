// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import com.viskly.asr.TranscriptionEngine;

/**
 * The languages offered in the settings window, and how a stored code maps onto them.
 *
 * <p>The setting used to be a free-text field asking for an ISO-639-1 code, which nobody
 * knows by heart for any language but their own, and which accepted a typo without a word.
 * The list is a selection of what Whisper was trained on, not all ninety-nine: the rest
 * still work when written into {@code config.properties} by hand, and {@link #options}
 * keeps such a code visible so that saving the window does not replace it.
 */
final class Languages {

    /**
     * @param code what is stored and handed to the model
     * @param name the English name; empty for a code that is not in the list
     */
    record Language(String code, String name) {

        String label() {
            if (code.equals(TranscriptionEngine.Request.AUTO)) {
                return name;
            }
            return name.isEmpty() ? code + " (set in the file)" : name + " (" + code + ")";
        }
    }

    static final Language AUTO = new Language(TranscriptionEngine.Request.AUTO, "Auto-detect");

    private static final List<Language> KNOWN = List.of(
            new Language("ar", "Arabic"),
            new Language("bg", "Bulgarian"),
            new Language("ca", "Catalan"),
            new Language("zh", "Chinese"),
            new Language("hr", "Croatian"),
            new Language("cs", "Czech"),
            new Language("da", "Danish"),
            new Language("nl", "Dutch"),
            new Language("en", "English"),
            new Language("et", "Estonian"),
            new Language("fi", "Finnish"),
            new Language("fr", "French"),
            new Language("de", "German"),
            new Language("el", "Greek"),
            new Language("he", "Hebrew"),
            new Language("hi", "Hindi"),
            new Language("hu", "Hungarian"),
            new Language("id", "Indonesian"),
            new Language("it", "Italian"),
            new Language("ja", "Japanese"),
            new Language("ko", "Korean"),
            new Language("lv", "Latvian"),
            new Language("lt", "Lithuanian"),
            new Language("no", "Norwegian"),
            new Language("pl", "Polish"),
            new Language("pt", "Portuguese"),
            new Language("ro", "Romanian"),
            new Language("ru", "Russian"),
            new Language("sr", "Serbian"),
            new Language("sk", "Slovak"),
            new Language("sl", "Slovenian"),
            new Language("es", "Spanish"),
            new Language("sv", "Swedish"),
            new Language("th", "Thai"),
            new Language("tr", "Turkish"),
            new Language("uk", "Ukrainian"),
            new Language("vi", "Vietnamese"));

    private Languages() {
    }

    /**
     * The entry for what the settings hold. A code this list does not have comes back as
     * an entry of its own, with the code exactly as it was stored, so that selecting
     * nothing and saving writes back what was there.
     */
    static Language of(String stored) {
        String code = stored == null ? "" : stored.strip();
        String folded = code.toLowerCase(Locale.ROOT);
        if (folded.isEmpty() || folded.equals(AUTO.code())) {
            return AUTO;
        }
        for (Language language : KNOWN) {
            if (language.code().equals(folded)) {
                return language;
            }
        }
        return new Language(code, "");
    }

    /**
     * Auto-detect, then the list by name, then the stored code when it is none of them.
     * At the end rather than sorted in: it is the odd one out and should look it.
     */
    static List<Language> options(String stored) {
        List<Language> options = new ArrayList<>();
        options.add(AUTO);
        options.addAll(KNOWN.stream().sorted(Comparator.comparing(Language::name)).toList());
        Language current = of(stored);
        if (!options.contains(current)) {
            options.add(current);
        }
        return List.copyOf(options);
    }
}
