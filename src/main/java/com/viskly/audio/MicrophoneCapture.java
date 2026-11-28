// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import com.viskly.audio.AudioInputs.InputLine;
import com.viskly.config.VisklyProperties;
import com.viskly.settings.Settings;

/**
 * The microphone. The line is opened once at startup, not per dictation: opening a
 * {@link TargetDataLine} can take tens of milliseconds, and that is exactly the gap
 * between the key going down and the user's first syllable.
 *
 * <p>Which line is a setting: a device by name, or empty for whatever the system uses.
 * A named device that is not there is replaced by the system default, with a line in the
 * log, because an application that silently hears nothing is worse than one that listens
 * on the wrong microphone. The line is opened again when the setting changes, and when a
 * device is found to have left or come back. All of that happens between dictations and
 * off the hotkey thread; a recording in progress keeps the line it started with.
 *
 * <p>The name of a device is in the log at DEBUG only. "Jan's AirPods" is a person's name,
 * and the log is what people attach to bug reports: INFO and above say "the chosen input"
 * or "the system default".
 */
@Component
public class MicrophoneCapture implements SmartLifecycle, DisposableBean, AudioLevel, Recorder {

    private static final Logger log = LoggerFactory.getLogger(MicrophoneCapture.class);

    private final VisklyProperties props;
    private final AudioFormat format;
    private final PcmBuffer buffer;
    private final Supplier<String> wanted;
    private final AudioInputs inputs;
    private final Supplier<MicrophoneConsent> consent;
    private final Executor background;

    /** Guards the line and the hand-over between recordings. Never held across a read. */
    private final Object lock = new Object();

    private volatile InputLine line;
    private volatile String device = "";
    private volatile String requested = "";
    private volatile boolean fallback;
    /**
     * A device that died while Java Sound still listed it. It is not opened again until it
     * has been seen to leave the list: the list is cached inside the JDK and can name a
     * device that is gone, and reopening that after every dictation would cost the start of
     * each one.
     */
    private volatile String lost = "";
    /**
     * A chosen device that is listed and would not open, and the list it was refused
     * under. It is not tried again until that list changes or another device is chosen.
     * Without this every dictation ended with the working line closed, the refusal
     * repeated, the default opened again and a warning in the log.
     */
    private volatile String refused = "";
    private volatile List<String> refusedAmong = List.of();
    private volatile boolean lineDied;
    private volatile boolean lastRecordingSilent;

    private volatile boolean running;
    private volatile Thread reader;
    private volatile float level;
    private volatile Consumer<CutShort> onCutShort = reason -> { };

    // Marked because of the second constructor, which tests use: with two and no marker,
    // Spring looks for a no-argument one and fails the whole startup without it.
    @Autowired
    public MicrophoneCapture(VisklyProperties props, Settings settings) {
        this(props, settings::microphone, new JavaSoundInputs(), consentReader(),
                task -> Thread.ofVirtual().name("viskly-mic-open").start(task));
        // A different microphone takes effect on the next dictation, not the next launch.
        settings.onChange(saved -> settingsChanged());
    }

    /** After every save, whatever was changed; the line is reopened only if it has to be. */
    void settingsChanged() {
        background.execute(() -> reconsider(false));
    }

    MicrophoneCapture(VisklyProperties props, Supplier<String> wanted, AudioInputs inputs,
                      Supplier<MicrophoneConsent> consent, Executor background) {
        this.props = props;
        this.wanted = wanted;
        this.inputs = inputs;
        this.consent = consent;
        this.background = background;
        int rate = props.audio().sampleRate();
        // whisper.cpp wants 16 kHz mono float; we take 16-bit PCM from the line and normalise
        this.format = new AudioFormat(rate, 16, 1, true, false);
        this.buffer = new PcmBuffer(rate, props.audio().maxSeconds());
    }

    private static Supplier<MicrophoneConsent> consentReader() {
        if (System.getProperty("os.name", "").toLowerCase().contains("mac")) {
            return new MacMicrophoneConsent();
        }
        return () -> MicrophoneConsent.UNKNOWN;
    }

    @Override
    public void start() {
        running = true;
        synchronized (lock) {
            open();
        }
    }

    // ---------- what the settings window reads ----------

    /**
     * The inputs that can be chosen, by the name {@code Settings.microphone()} stores. The
     * system default is not in the list; an empty setting stands for it. The first call in
     * a process walks every audio device and has been measured at about 230 ms, so not from
     * the event dispatch thread.
     */
    public List<String> devices() {
        try {
            return List.copyOf(inputs.names(format));
        } catch (RuntimeException e) {
            log.warn("Could not list the input devices", e);
            return List.of();
        }
    }

    /** The input in use by name; empty for the system default, or when nothing is open. */
    public String activeDevice() {
        return device;
    }

    /** False when no input could be opened. Every dictation is then refused. */
    public boolean isOpen() {
        return line != null;
    }

    /**
     * Everything the Permissions pane needs in one read. Asks macOS for the consent, which
     * takes a few milliseconds: call it when the pane is shown, not while painting.
     */
    public MicrophoneStatus status() {
        return new MicrophoneStatus(line != null, device, fallback, consent.get(), lastRecordingSilent);
    }

    // ---------- opening and reopening ----------

    /** Under the lock. Leaves {@code line} null when not even the default opens. */
    private void open() {
        String name = clean(wanted.get());
        if (!name.equals(requested)) {
            // A new choice is a fresh start, also for a device that failed earlier.
            lost = "";
            refused = "";
        }
        requested = name;
        int bufferBytes = format.getFrameSize() * props.audio().sampleRate() / 10; // ~100 ms

        InputLine opened = null;
        boolean missed = false;
        if (!name.isEmpty() && !name.equals(lost) && !name.equals(refused)) {
            try {
                opened = inputs.open(name, format, bufferBytes);
            } catch (LineUnavailableException | RuntimeException e) {
                // The exception's message can carry the device name; it goes with it.
                log.warn("The chosen microphone is not available, using the system default");
                log.debug("The microphone \"{}\" is not available ({})", name, e.getMessage());
                missed = true;
                refused = name;
                refusedAmong = present();
            }
        } else if (!name.isEmpty()) {
            missed = true;
        }
        String openedName = opened == null ? "" : name;
        if (opened == null) {
            try {
                opened = inputs.open("", format, bufferBytes);
            } catch (LineUnavailableException | RuntimeException e) {
                log.error("Could not open the microphone. On macOS check Settings > Privacy > "
                        + "Microphone for your terminal or for the app itself.", e);
            }
        }
        // Only an open line is kept. A line that failed to open used to stay in the
        // field, and every dictation then read from it in a loop that never blocked.
        line = opened;
        device = openedName;
        fallback = missed && opened != null;
        lineDied = false;
        if (opened != null) {
            log.info("Microphone ready: {}, {} Hz, mono, 16 bit",
                    openedName.isEmpty() ? "the system default" : "the chosen input", props.audio().sampleRate());
            log.debug("The input is \"{}\"", openedName);
        }
    }

    /** The devices listed right now; empty when they cannot be listed. */
    private List<String> present() {
        try {
            return List.copyOf(inputs.names(format));
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** Under the lock. */
    private void closeLine() {
        InputLine closing = line;
        line = null;
        if (closing != null) {
            try {
                closing.stop();
                closing.close();
            } catch (RuntimeException e) {
                log.debug("Could not close the input line", e);
            }
        }
    }

    /**
     * Decides whether the open line is still the right one, and replaces it when it is not.
     * Runs after every recording and after every saved setting, on a thread of its own:
     * listing the devices is the only way to notice one being unplugged, and it is not
     * something to do between a key press and the first syllable.
     */
    private void reconsider(boolean force) {
        try {
            String want = clean(wanted.get());
            boolean reopen = force || line == null || !want.equals(requested);
            if (!reopen) {
                List<String> present = inputs.names(format);
                String using = device;
                if (!lost.isEmpty() && !present.contains(lost)) {
                    lost = "";
                }
                if (!refused.isEmpty() && !present.equals(refusedAmong)) {
                    // Something was plugged in or out since the refusal: worth one more try.
                    refused = "";
                }
                boolean gone = !using.isEmpty() && !present.contains(using);
                boolean back = !want.isEmpty() && !want.equals(using) && !want.equals(lost)
                        && !want.equals(refused) && present.contains(want);
                reopen = gone || back;
            }
            if (!reopen) {
                return;
            }
            synchronized (lock) {
                if (!running || reader != null) {
                    // A recording keeps its line; stopRecording() comes back here.
                    return;
                }
                closeLine();
                open();
            }
        } catch (RuntimeException e) {
            log.warn("Could not check the input device", e);
        }
    }

    private static String clean(String name) {
        return name == null ? "" : name.strip();
    }

    // ---------- recording ----------

    /**
     * Starts collecting samples into the buffer. Called from the hotkey thread. The lock
     * is contended only while a line is being reopened, which a saved setting or a lost
     * device causes; waiting those few tens of milliseconds beats dropping the dictation.
     */
    @Override
    public boolean startRecording(Consumer<CutShort> onCutShort) {
        synchronized (lock) {
            if (reader != null) {
                return true;
            }
            InputLine recording = line;
            if (recording == null) {
                // Perhaps a microphone has been plugged in since; the next press finds out.
                background.execute(() -> reconsider(false));
                return false;
            }
            buffer.reset();
            level = 0f;
            this.onCutShort = onCutShort;
            try {
                recording.flush();
                recording.start();
            } catch (RuntimeException e) {
                // The reader finds out the same thing from read() and deals with it there.
                log.warn("The input line did not start", e);
            }
            // Stored before the thread starts. The loop below runs only while this field
            // names its own thread; started first and stored second, the new thread could
            // reach that check ahead of the store, see null and end without one read. The
            // key was then held over an empty recording, about once in two hundred.
            Thread thread = Thread.ofVirtual().name("viskly-mic").unstarted(() -> readLoop(recording));
            reader = thread;
            thread.start();
            return true;
        }
    }

    /** Ends the recording and hands back the collected samples. */
    @Override
    public float[] stopRecording() {
        Thread ending;
        synchronized (lock) {
            ending = reader;
            reader = null;
            InputLine stopping = line;
            if (stopping != null) {
                try {
                    stopping.stop();
                } catch (RuntimeException e) {
                    log.debug("Could not stop the input line", e);
                }
            }
            level = 0f;
        }
        if (ending == null) {
            // Nothing was recording. The buffer still holds the previous dictation, and
            // that must not be handed out a second time.
            return new float[0];
        }
        // Outside the lock: a reader that is busy reopening a lost line needs it to finish.
        if (ending != Thread.currentThread()) {
            try {
                ending.join(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        float[] samples = buffer.toArray();
        if (samples.length >= props.audio().sampleRate() / 4) {
            // A quarter of a second of exact zeros is not a quiet room.
            lastRecordingSilent = buffer.isDigitalSilence();
            if (lastRecordingSilent) {
                log.warn("The microphone delivered only silence. On macOS that is what a "
                        + "missing Microphone consent looks like.");
            }
        }
        boolean died = lineDied;
        background.execute(() -> reconsider(died));
        return samples;
    }

    private void readLoop(InputLine from) {
        Thread me = Thread.currentThread();
        InputLine source = from;
        boolean recovered = false;
        byte[] chunk = new byte[format.getFrameSize() * props.audio().sampleRate() / 50]; // 20 ms
        while (reader == me) {
            int read = read(source, chunk);
            if (read <= 0) {
                // On an open, started line read() blocks until it has data. Zero means the
                // line has stopped or gone; spinning here would burn a core until the key
                // is released.
                if (reader != me) {
                    return; // stopRecording() stopped the line: the ordinary end
                }
                if (!recovered && buffer.size() == 0) {
                    // Dead before the first sample: the device left between dictations.
                    // Opening another one here costs the first syllable instead of the
                    // whole sentence.
                    recovered = true;
                    source = replacement(me);
                    if (source != null) {
                        continue;
                    }
                }
                endEarly(me, CutShort.DEVICE_LOST);
                return;
            }
            level = loudness(chunk, read);
            if (!buffer.append(chunk, read)) {
                endEarly(me, CutShort.LIMIT);
                return;
            }
        }
    }

    private int read(InputLine source, byte[] chunk) {
        try {
            return source.read(chunk, 0, chunk.length);
        } catch (RuntimeException e) {
            log.warn("Reading the microphone failed", e);
            return -1;
        }
    }

    /** On the reader thread. A started line to carry on with, or null when there is none. */
    private InputLine replacement(Thread me) {
        synchronized (lock) {
            if (reader != me) {
                return null;
            }
            log.warn("The microphone ({}) delivered nothing, opening another input",
                    device.isEmpty() ? "the system default" : "the chosen input");
            log.debug("The input that delivered nothing is \"{}\"", device);
            if (!device.isEmpty()) {
                lost = device;
            }
            closeLine();
            open();
            InputLine fresh = line;
            if (fresh == null) {
                return null;
            }
            try {
                fresh.start();
                return fresh;
            } catch (RuntimeException e) {
                log.warn("The replacement input did not start", e);
                return null;
            }
        }
    }

    /**
     * The one way a recording ends before the key is released. The line is stopped and the
     * meter cleared, so nothing on screen claims to be listening, and the session is told.
     * {@code reader} is left alone: what was recorded stays in the buffer until
     * {@link #stopRecording()} collects it.
     */
    private void endEarly(Thread me, CutShort reason) {
        Consumer<CutShort> listener;
        synchronized (lock) {
            if (reader != me) {
                return;
            }
            if (reason == CutShort.LIMIT) {
                log.warn("Reached the {} s limit, ending the recording", props.audio().maxSeconds());
            } else {
                log.warn("The microphone stopped delivering audio, ending the recording");
                lineDied = true;
                if (!device.isEmpty()) {
                    lost = device;
                }
            }
            InputLine stopping = line;
            if (stopping != null) {
                try {
                    stopping.stop();
                } catch (RuntimeException e) {
                    log.debug("Could not stop the input line", e);
                }
            }
            level = 0f;
            listener = onCutShort;
        }
        // Not on this thread: the session answers by calling stopRecording(), which waits
        // for this thread to end.
        background.execute(() -> listener.accept(reason));
    }

    @Override
    public float level() {
        return level;
    }

    /**
     * The frame's RMS, rescaled for the eye. Raw RMS is small and linear for speech:
     * the square root stretches the quiet end, so the meter moves at ordinary speaking
     * volume instead of only when you shout.
     */
    private static float loudness(byte[] pcm16le, int length) {
        int frames = length / 2;
        if (frames == 0) {
            return 0f;
        }
        double sum = 0;
        for (int i = 0; i < frames; i++) {
            int lo = pcm16le[i * 2] & 0xFF;
            int hi = pcm16le[i * 2 + 1];
            double sample = (short) ((hi << 8) | lo) / 32768.0;
            sum += sample * sample;
        }
        double rms = Math.sqrt(sum / frames);
        return (float) Math.min(1.0, Math.sqrt(rms) * 2.6);
    }

    public int recordedMillis() {
        return buffer.millis(props.audio().sampleRate());
    }

    @Override
    public void stop() {
        running = false;
        synchronized (lock) {
            reader = null;
            closeLine();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void destroy() {
        stop();
    }
}
