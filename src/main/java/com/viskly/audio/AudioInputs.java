// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import java.util.List;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.LineUnavailableException;

/**
 * Where input lines come from. {@link JavaSoundInputs} is the real one; the seam exists so
 * that choosing, losing and reopening a device can be tested without one.
 */
interface AudioInputs {

    /** Names of the inputs that can deliver {@code format}, not counting the system default. */
    List<String> names(AudioFormat format);

    /**
     * @param name an entry of {@link #names}, or empty for the system default
     * @throws LineUnavailableException when there is no such input or it will not open
     */
    InputLine open(String name, AudioFormat format, int bufferBytes) throws LineUnavailableException;

    /** The five things a recording does with a line. */
    interface InputLine {

        void start();

        void stop();

        void flush();

        /** Blocks until data arrives. Zero or less means the line has stopped or gone. */
        int read(byte[] into, int offset, int length);

        void close();
    }
}
