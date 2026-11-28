// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.LineUnavailableException;

import com.viskly.config.VisklyProperties;
import com.viskly.settings.Settings;

/**
 * A real {@link MicrophoneCapture} over inputs that do not exist, for the settings window
 * preview ({@code com.viskly.ui.SettingsPreview}).
 *
 * <p>The window takes the concrete class, and the constructor that accepts fake inputs is
 * package-private, so the fake has to be built from inside this package. Nothing here opens
 * an audio device or asks macOS for anything.
 */
public final class PreviewMicrophone {

    private PreviewMicrophone() {
    }

    /**
     * @param devices        the names the picker should list
     * @param defaultPresent false for a machine with no usable input at all
     * @param consent        what the fake macOS answers, read on every status
     */
    public static MicrophoneCapture started(Settings settings, List<String> devices,
                                            boolean defaultPresent,
                                            Supplier<MicrophoneConsent> consent) {
        VisklyProperties props = new VisklyProperties(
                Path.of("model.bin"), "pl", 0,
                new VisklyProperties.Hotkey("RIGHT_COMMAND"),
                // One second: the buffer is allocated up front and nothing is recorded.
                new VisklyProperties.Audio(16_000, 1, 300),
                new VisklyProperties.Inject(true, 40, 200),
                new VisklyProperties.Ui(40),
                new VisklyProperties.Asr(true, 96, false));
        MicrophoneCapture capture = new MicrophoneCapture(props, settings::microphone,
                new Inputs(devices, defaultPresent), consent,
                task -> Thread.ofVirtual().name("preview-mic-open").start(task));
        // What the Spring constructor does, so Save in the preview moves the line too.
        settings.onChange(saved -> capture.settingsChanged());
        capture.start();
        return capture;
    }

    private record Inputs(List<String> devices, boolean defaultPresent) implements AudioInputs {

        @Override
        public List<String> names(AudioFormat format) {
            return devices;
        }

        @Override
        public InputLine open(String name, AudioFormat format, int bufferBytes)
                throws LineUnavailableException {
            if (name.isEmpty() ? !defaultPresent : !devices.contains(name)) {
                throw new LineUnavailableException("no input named '" + name + "'");
            }
            return new Silent();
        }
    }

    /** Never read from: the preview does not record. */
    private static final class Silent implements AudioInputs.InputLine {

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public void flush() {
        }

        @Override
        public int read(byte[] into, int offset, int length) {
            return 0;
        }

        @Override
        public void close() {
        }
    }
}
