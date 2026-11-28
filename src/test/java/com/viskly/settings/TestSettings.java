// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.settings;

import java.nio.file.Path;

import com.viskly.config.VisklyProperties;

/**
 * Settings for tests in other packages, kept in a folder of the test's own. The
 * constructor that takes a file is package-private, and the public one reads the real
 * {@code ~/.viskly}.
 */
public final class TestSettings {

    private TestSettings() {
    }

    /** The shipped defaults, with the model where the test wants it. */
    public static VisklyProperties props(Path modelPath) {
        return new VisklyProperties(
                modelPath, "pl", 0,
                new VisklyProperties.Hotkey("RIGHT_COMMAND"),
                new VisklyProperties.Audio(16_000, 60, 300),
                new VisklyProperties.Inject(true, 40, 200),
                new VisklyProperties.Ui(40),
                new VisklyProperties.Asr(true, 96, false));
    }

    /** Reads and writes {@code config.properties} in {@code dir}. */
    public static Settings in(Path dir, Path modelPath) {
        return new Settings(props(modelPath), dir.resolve("config.properties"));
    }
}
