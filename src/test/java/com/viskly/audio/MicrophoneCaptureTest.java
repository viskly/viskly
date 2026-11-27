// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.LineUnavailableException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.viskly.audio.AudioInputs.InputLine;
import com.viskly.audio.Recorder.CutShort;
import com.viskly.config.VisklyProperties;

/**
 * The real capture class over lines that are not there: which one it opens, what it does
 * when one disappears, and that a recording always gets a reader.
 */
class MicrophoneCaptureTest {

    private static final String USB = "USB microphone";

    /** One second of buffer, so reaching the limit takes fifty reads and not five minutes. */
    private static final VisklyProperties PROPS = new VisklyProperties(
            Path.of("model.bin"), "pl", 0,
            new VisklyProperties.Hotkey("RIGHT_COMMAND"),
            new VisklyProperties.Audio(16_000, 1, 300),
            new VisklyProperties.Inject(true, 40, 200),
            new VisklyProperties.Ui(40),
            new VisklyProperties.Asr(true, 96, false));

    private final FakeInputs inputs = new FakeInputs();
    private final List<CutShort> cutShort = new CopyOnWriteArrayList<>();
    private volatile String wanted = "";
    private volatile MicrophoneConsent consent = MicrophoneConsent.AUTHORIZED;
    private MicrophoneCapture microphone;

    private MicrophoneCapture started() {
        // Background work runs inline: what a test asserts after a call has already happened.
        microphone = new MicrophoneCapture(PROPS, () -> wanted, inputs, () -> consent, Runnable::run);
        microphone.start();
        return microphone;
    }

    @AfterEach
    void close() {
        if (microphone != null) {
            microphone.stop();
        }
    }

    // ---------- which device ----------

    @Test
    void withNothingChosenTheSystemDefaultIsOpened() {
        inputs.present(USB);

        started();

        assertThat(microphone.isOpen()).isTrue();
        assertThat(microphone.activeDevice()).isEmpty();
        assertThat(microphone.status().fallback()).isFalse();
        assertThat(inputs.opened).containsExactly("");
    }

    @Test
    void theChosenDeviceIsOpenedByName() {
        inputs.present(USB, "Webcam");
        wanted = USB;

        started();

        assertThat(microphone.activeDevice()).isEqualTo(USB);
        assertThat(microphone.status()).isEqualTo(
                new MicrophoneStatus(true, USB, false, MicrophoneConsent.AUTHORIZED, false));
        assertThat(microphone.devices()).containsExactly(USB, "Webcam");
    }

    @Test
    void aChosenDeviceThatIsMissingFallsBackToTheDefault() {
        wanted = USB;

        started();

        assertThat(microphone.isOpen()).as("not deaf").isTrue();
        assertThat(microphone.activeDevice()).isEmpty();
        assertThat(microphone.status().fallback()).isTrue();
        assertThat(record(100)).isNotEmpty();
    }

    @Test
    void aSavedSettingReopensTheLineWithoutARestart() {
        inputs.present(USB);
        started();
        InputLine first = inputs.lines.getLast();

        wanted = USB;
        microphone.settingsChanged();

        assertThat(microphone.activeDevice()).isEqualTo(USB);
        assertThat(((FakeLine) first).closed).as("the old line is released").isTrue();

        wanted = "";
        microphone.settingsChanged();
        assertThat(microphone.activeDevice()).isEmpty();
        assertThat(microphone.status().fallback()).isFalse();
    }

    @Test
    void aSavedSettingThatDidNotTouchTheMicrophoneLeavesTheLineAlone() {
        started();

        microphone.settingsChanged();
        microphone.settingsChanged();

        assertThat(inputs.opened).hasSize(1);
    }

    @Test
    void aDeviceThatComesBackIsUsedAgainAfterTheNextDictation() {
        wanted = USB;
        started();
        assertThat(microphone.status().fallback()).isTrue();

        inputs.present(USB);
        record(60);

        assertThat(microphone.activeDevice()).isEqualTo(USB);
        assertThat(microphone.status().fallback()).isFalse();
    }

    // ---------- recording ----------

    @Test
    void everyRecordingGetsAReaderHoweverTheThreadsAreScheduled() {
        // The reader used to be started first and stored second, and could end before its
        // first read: an empty recording about once in two hundred. Any miss fails this.
        started();
        for (int i = 0; i < 400; i++) {
            assertThat(microphone.startRecording(cutShort::add)).isTrue();
            await(() -> microphone.recordedMillis() > 0);
            assertThat(microphone.stopRecording()).as("recording %d", i).isNotEmpty();
        }
        assertThat(cutShort).isEmpty();
    }

    @Test
    void stoppingHandsBackWhatWasReadAndOnlyOnce() {
        started();

        float[] samples = record(200);

        assertThat(samples.length).isGreaterThanOrEqualTo(3_200);
        assertThat(samples[0]).isEqualTo(FakeLine.LEVEL / 32768f);
        assertThat(microphone.stopRecording()).as("the same audio is not handed out twice").isEmpty();
        assertThat(microphone.level()).isZero();
    }

    @Test
    void reachingTheLimitStopsTheLineKeepsTheAudioAndSaysSo() {
        started();
        FakeLine line = inputs.lines.getLast();

        microphone.startRecording(cutShort::add);
        await(() -> !cutShort.isEmpty());

        assertThat(cutShort).containsExactly(CutShort.LIMIT);
        assertThat(line.started).as("no longer listening").isFalse();
        assertThat(microphone.level()).isZero();
        assertThat(microphone.stopRecording()).as("everything up to the limit").hasSize(16_000);

        assertThat(record(100)).as("and the next dictation works").isNotEmpty();
    }

    @Test
    void withNoInputAtAllARecordingIsRefusedUntilOneAppears() {
        inputs.defaultAvailable = false;
        started();

        assertThat(microphone.isOpen()).isFalse();
        assertThat(microphone.status().usable()).isFalse();
        assertThat(microphone.startRecording(cutShort::add)).isFalse();
        assertThat(microphone.stopRecording()).isEmpty();

        inputs.defaultAvailable = true;
        assertThat(microphone.startRecording(cutShort::add)).as("that press looked again").isFalse();
        assertThat(microphone.isOpen()).isTrue();
        assertThat(record(100)).isNotEmpty();
    }

    // ---------- a device that goes away ----------

    @Test
    void aDeviceUnpluggedBetweenDictationsDoesNotCostTheNextOne() {
        inputs.present(USB);
        wanted = USB;
        started();
        assertThat(record(100)).isNotEmpty();

        inputs.unplug(USB);
        float[] samples = record(200);

        assertThat(samples).as("recorded on the default instead").isNotEmpty();
        assertThat(cutShort).isEmpty();
        assertThat(microphone.activeDevice()).isEmpty();
        assertThat(microphone.status().fallback()).isTrue();
    }

    @Test
    void aDeviceThatDiesWhileStillListedIsNotReopenedAfterEveryDictation() {
        inputs.present(USB);
        wanted = USB;
        started();

        inputs.kill(USB); // dead, but the JDK's cached list still names it
        assertThat(record(200)).isNotEmpty();
        assertThat(microphone.activeDevice()).isEmpty();
        int opens = inputs.opened.size();

        assertThat(record(100)).isNotEmpty();
        assertThat(inputs.opened).as("no going back to the dead one").hasSize(opens);

        // Seen to leave, then seen again: that is a device plugged back in.
        inputs.unplug(USB);
        record(60);
        inputs.present(USB);
        record(60);
        assertThat(microphone.activeDevice()).isEqualTo(USB);
    }

    @Test
    void aDeviceLostInMidSentenceKeepsWhatWasSaidAndRecoversForTheNext() {
        inputs.present(USB);
        wanted = USB;
        started();

        microphone.startRecording(cutShort::add);
        await(() -> microphone.recordedMillis() >= 100);
        inputs.unplug(USB);
        await(() -> !cutShort.isEmpty());

        assertThat(cutShort).containsExactly(CutShort.DEVICE_LOST);
        assertThat(microphone.stopRecording().length).isGreaterThanOrEqualTo(1_600);

        assertThat(microphone.isOpen()).isTrue();
        assertThat(microphone.activeDevice()).isEmpty();
        assertThat(record(100)).as("the next dictation is heard").isNotEmpty();
    }

    @Test
    void whenTheOnlyInputGoesAwayTheRecordingEndsInsteadOfSpinning() {
        started();
        inputs.defaultAvailable = false;
        inputs.lines.getLast().dead = true;

        microphone.startRecording(cutShort::add);
        await(() -> !cutShort.isEmpty());

        assertThat(cutShort).containsExactly(CutShort.DEVICE_LOST);
        assertThat(microphone.stopRecording()).isEmpty();
        assertThat(microphone.isOpen()).isFalse();
    }

    // ---------- the consent ----------

    @Test
    void aLineThatDeliversOnlyZerosIsReported() {
        consent = MicrophoneConsent.UNKNOWN;
        started();
        assertThat(microphone.status().usable()).isTrue();

        inputs.lines.getLast().level = 0; // what macOS hands an application without the consent
        float[] silence = record(400);

        assertThat(silence).isNotEmpty().containsOnly(0f);
        assertThat(microphone.status().lastRecordingSilent()).isTrue();
        assertThat(microphone.status().usable()).isFalse();

        inputs.lines.getLast().level = FakeLine.LEVEL;
        record(400);
        assertThat(microphone.status().lastRecordingSilent()).as("cleared by a recording with sound").isFalse();
    }

    @Test
    void theConsentIsPassedOnAsMacOsReportsIt() {
        consent = MicrophoneConsent.DENIED;
        started();

        assertThat(microphone.isOpen()).as("the line opens all the same").isTrue();
        assertThat(microphone.status().consent()).isEqualTo(MicrophoneConsent.DENIED);
        assertThat(microphone.status().usable()).isFalse();
    }

    // ---------- helpers ----------

    private float[] record(int atLeastMillis) {
        assertThat(microphone.startRecording(cutShort::add)).isTrue();
        await(() -> microphone.recordedMillis() >= atLeastMillis);
        return microphone.stopRecording();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("timed out waiting").isLessThan(deadline);
            Thread.onSpinWait();
        }
    }

    /** A line that delivers a constant sample as fast as it is read, a little slower than free. */
    private static final class FakeLine implements InputLine {

        static final short LEVEL = 8_000;

        private final String name;
        private volatile short level = LEVEL;
        private volatile boolean started;
        private volatile boolean closed;
        private volatile boolean dead;

        FakeLine(String name) {
            this.name = name;
        }

        @Override
        public void start() {
            started = true;
        }

        @Override
        public void stop() {
            started = false;
        }

        @Override
        public void flush() {
        }

        @Override
        public int read(byte[] into, int offset, int length) {
            if (dead || closed || !started) {
                return 0;
            }
            try {
                Thread.sleep(0, 200_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return 0;
            }
            short value = level;
            for (int i = offset; i + 1 < offset + length; i += 2) {
                into[i] = (byte) value;
                into[i + 1] = (byte) (value >> 8);
            }
            return length;
        }

        @Override
        public void close() {
            closed = true;
            started = false;
        }
    }

    private static final class FakeInputs implements AudioInputs {

        private final CopyOnWriteArrayList<String> listed = new CopyOnWriteArrayList<>();
        private final List<String> deadNames = new CopyOnWriteArrayList<>();
        private final List<String> opened = new CopyOnWriteArrayList<>();
        private final CopyOnWriteArrayList<FakeLine> lines = new CopyOnWriteArrayList<>();
        private volatile boolean defaultAvailable = true;

        void present(String... names) {
            deadNames.removeAll(Arrays.asList(names));
            for (String name : names) {
                listed.addIfAbsent(name);
            }
        }

        /** Gone from the list, and every line open on it stops delivering. */
        void unplug(String name) {
            listed.remove(name);
            kill(name);
        }

        /** Stops delivering but stays listed, as a stale device list would have it. */
        void kill(String name) {
            deadNames.add(name);
            lines.stream().filter(line -> line.name.equals(name)).forEach(line -> line.dead = true);
        }

        @Override
        public List<String> names(AudioFormat format) {
            return new ArrayList<>(listed);
        }

        @Override
        public InputLine open(String name, AudioFormat format, int bufferBytes) throws LineUnavailableException {
            if (name.isEmpty() ? !defaultAvailable : !listed.contains(name)) {
                throw new LineUnavailableException("no input named '" + name + "'");
            }
            FakeLine line = new FakeLine(name);
            line.dead = deadNames.contains(name);
            opened.add(name);
            lines.add(line);
            return line;
        }
    }
}
