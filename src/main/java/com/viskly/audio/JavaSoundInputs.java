// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import java.util.ArrayList;
import java.util.List;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Line;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;

/**
 * Input lines from Java Sound.
 *
 * <p>Measured on macOS 27 with JDK 25: the first walk over the mixers takes about 230 ms,
 * later ones about 3 ms. Every device appears twice, once as a "Port" mixer that offers no
 * data line and once under its own name; asking for a {@link TargetDataLine} in the capture
 * format leaves exactly the inputs.
 */
final class JavaSoundInputs implements AudioInputs {

    /**
     * The name Java Sound gives its alias for whatever the system uses. Left out of the
     * list because an empty setting already means that, and offering it twice under two
     * names would only invite the question of how they differ.
     */
    private static final String DEFAULT_ALIAS = "Default Audio Device";

    @Override
    public List<String> names(AudioFormat format) {
        Line.Info wanted = new DataLine.Info(TargetDataLine.class, format);
        List<String> names = new ArrayList<>();
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            String name = info.getName();
            if (DEFAULT_ALIAS.equals(name) || names.contains(name)) {
                continue;
            }
            try {
                if (AudioSystem.getMixer(info).isLineSupported(wanted)) {
                    names.add(name);
                }
            } catch (RuntimeException e) {
                // A mixer that cannot even be asked is not one to offer.
            }
        }
        return names;
    }

    @Override
    public InputLine open(String name, AudioFormat format, int bufferBytes) throws LineUnavailableException {
        DataLine.Info wanted = new DataLine.Info(TargetDataLine.class, format);
        TargetDataLine line;
        try {
            line = name.isEmpty() ? defaultLine(wanted, format) : namedLine(name, wanted);
            line.open(format, bufferBytes);
        } catch (IllegalArgumentException | SecurityException e) {
            // Java Sound reports "no such line" this way; to the caller it is one failure.
            LineUnavailableException unavailable = new LineUnavailableException(e.getMessage());
            unavailable.initCause(e);
            throw unavailable;
        }
        return new Opened(line);
    }

    private static TargetDataLine defaultLine(DataLine.Info wanted, AudioFormat format)
            throws LineUnavailableException {
        if (!AudioSystem.isLineSupported(wanted)) {
            throw new LineUnavailableException("no input offers " + format);
        }
        return (TargetDataLine) AudioSystem.getLine(wanted);
    }

    private static TargetDataLine namedLine(String name, DataLine.Info wanted)
            throws LineUnavailableException {
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            if (!name.equals(info.getName())) {
                continue;
            }
            Mixer mixer = AudioSystem.getMixer(info);
            if (mixer.isLineSupported(wanted)) {
                return (TargetDataLine) mixer.getLine(wanted);
            }
        }
        throw new LineUnavailableException("no input named " + name);
    }

    private record Opened(TargetDataLine line) implements InputLine {

        @Override
        public void start() {
            line.start();
        }

        @Override
        public void stop() {
            line.stop();
        }

        @Override
        public void flush() {
            line.flush();
        }

        @Override
        public int read(byte[] into, int offset, int length) {
            return line.read(into, offset, length);
        }

        @Override
        public void close() {
            line.close();
        }
    }
}
