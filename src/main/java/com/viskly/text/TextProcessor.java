// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only
package com.viskly.text;

/**
 * What happens to a transcript between the model and the frontmost window.
 *
 * <p>A port called by the session, not one more listener on the transcript event: the
 * listeners (paste, history, log) all have to see the same final text, and listeners have
 * no order to rely on.
 */
public interface TextProcessor {

    /**
     * @param raw      the text exactly as the model returned it, trimmed
     * @param language the language the dictation was requested in; may be "auto"
     * @return the text to deliver; empty to deliver nothing
     */
    String process(String raw, String language);

    /**
     * Words worth telling the model about before it listens, as one line; empty for none.
     */
    default String hint() {
        return "";
    }
}
