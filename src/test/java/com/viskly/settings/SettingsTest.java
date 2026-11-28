// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.settings;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.config.VisklyProperties;
import com.viskly.hotkey.ModifierKey;

class SettingsTest {

    private static final VisklyProperties DEFAULTS = new VisklyProperties(
            Path.of("model.bin"), "pl", 0,
            new VisklyProperties.Hotkey("RIGHT_COMMAND"),
            new VisklyProperties.Audio(16_000, 60, 300),
            new VisklyProperties.Inject(true, 40, 200),
            new VisklyProperties.Ui(40),
            new VisklyProperties.Asr(true, 96, false));

    @TempDir
    Path dir;

    private Settings loadFrom(String content) throws IOException {
        Path file = dir.resolve("config.properties");
        Files.writeString(file, content);
        return new Settings(DEFAULTS, file);
    }

    @Test
    void anUnknownShortcutFallsBackToTheDefault() throws IOException {
        Settings settings = loadFrom("hotkey=right_command\n");

        assertThat(settings.hotkey()).isEqualTo("RIGHT_COMMAND");
        assertThat(ModifierKey.isKnown(settings.hotkey())).isTrue();
    }

    @Test
    void aMalformedEscapeDoesNotStopTheApplication() throws IOException {
        Settings settings = loadFrom("language=\\uZZZZ\nhotkey=LEFT_OPTION\n");

        assertThat(settings.language()).isEqualTo("pl");
        assertThat(settings.hotkey()).isEqualTo("RIGHT_COMMAND");
    }

    @Test
    void outOfRangeNumbersAreClamped() throws IOException {
        Settings settings = loadFrom("inject.restoreDelayMillis=-50\nui.indicatorBottomMargin=-5\n");

        assertThat(settings.restoreDelayMillis()).isZero();
        assertThat(settings.indicatorBottomMargin()).isZero();
    }

    @Test
    void aBlankLanguageFallsBackToTheDefault() throws IOException {
        assertThat(loadFrom("language=   \n").language()).isEqualTo("pl");
    }

    @Test
    void aModelChosenFromDiskIsRememberedUnderItsOwnName() throws IOException {
        Settings settings = loadFrom("");
        assertThat(settings.modelPath()).isEqualTo(Path.of("model.bin"));

        settings.modelPath(dir.resolve("ggml-large-v3-turbo-q8_0.bin"));
        settings.save();

        assertThat(new Settings(DEFAULTS, dir.resolve("config.properties")).modelPath())
                .isEqualTo(dir.resolve("ggml-large-v3-turbo-q8_0.bin"));
    }

    @Test
    void aModelPathWrittenByHandMayStartWithATilde() throws IOException {
        assertThat(loadFrom("model.path=~/models/ggml-base.bin\n").modelPath())
                .isEqualTo(Path.of(System.getProperty("user.home"), "models", "ggml-base.bin"));
        assertThat(loadFrom("model.path=  \n").modelPath()).isEqualTo(Path.of("model.bin"));
    }

    @Test
    void aModelPathThatIsNotAPathFallsBackToTheDefault() throws IOException {
        // A NUL makes Path.of throw, and that used to travel through the model store into
        // the engine's startup and take the whole application down with it.
        Settings settings = loadFrom("model.path=/Users/me/models/ggml\\u0000base.bin\nlanguage=en\n");

        assertThat(settings.modelPath()).isEqualTo(Path.of("model.bin"));
        assertThat(settings.language()).as("the rest of the file still counts").isEqualTo("en");
        assertThat(loadFrom("model.path=~/models/ggml\\u0000base.bin\n").modelPath())
                .isEqualTo(Path.of("model.bin"));
    }

    @Test
    void aLanguageThatCouldNotBeOneFallsBackToTheDefault() throws IOException {
        assertThat(loadFrom("language=p\\u0000l\n").language()).isEqualTo("pl");
        assertThat(loadFrom("language=en; rm -rf\n").language()).isEqualTo("pl");
        assertThat(loadFrom("language=auto\n").language()).isEqualTo("auto");
        assertThat(loadFrom("language=pt-BR\n").language()).isEqualTo("pt-BR");

        Settings settings = loadFrom("");
        settings.language("d\u0000e");
        assertThat(settings.language()).isEqualTo("pl");
    }

    @Test
    void controlCharactersInANameAreDroppedRatherThanPassedOn() throws IOException {
        Settings settings = loadFrom("microphone=USB\\u0000 microphone\nmodel.id=tiny\\u0000\n");

        assertThat(settings.microphone()).isEqualTo("USB microphone");
        assertThat(settings.modelId()).isEqualTo("tiny");
    }

    @Test
    void savingReplacesTheFileAndLeavesNoTemporaryBehind() throws IOException {
        Settings settings = loadFrom("hotkey=FN\n");
        settings.language("en");

        settings.save();

        assertThat(Files.readString(dir.resolve("config.properties"))).contains("language=en");
        assertThat(dir.resolve("config.properties.new")).doesNotExist();
        assertThat(new Settings(DEFAULTS, dir.resolve("config.properties")).hotkey()).isEqualTo("FN");
    }
}
