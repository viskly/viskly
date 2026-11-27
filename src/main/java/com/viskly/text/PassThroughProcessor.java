// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only
package com.viskly.text;

import org.springframework.stereotype.Component;

/** Placeholder until the pipeline exists: the transcript goes through untouched. */
@Component
public class PassThroughProcessor implements TextProcessor {

    @Override
    public String process(String raw, String language) {
        return raw;
    }
}
