// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import static org.assertj.core.api.Assertions.assertThat;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;

import io.github.givimad.whisperjni.WhisperContext;
import io.github.givimad.whisperjni.WhisperFullParams;
import io.github.givimad.whisperjni.WhisperJNI;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.settings.TestSettings;

class WhisperCppEngineTest {

    @TempDir
    Path dir;

    private static final int PADDING = 96;

    @Test
    void audioContextIsAlwaysAMultipleOfFourBecauseMetalAbortsOnAnythingElse() {
        // Every length a dictation can have, up to the 60-second limit, one frame at a time.
        for (int samples = 0; samples <= 60 * 16_000; samples += 320) {
            assertThat(WhisperCppEngine.trimmedAudioContext(samples, PADDING) % 4)
                    .as("audioCtx for %d samples", samples)
                    .isZero();
        }
    }

    @Test
    void audioContextStillCoversTheWholeRecording() {
        for (int samples = 1; samples <= 30 * 16_000; samples += 97) {
            int frames = (samples + 319) / 320;
            assertThat(WhisperCppEngine.trimmedAudioContext(samples, PADDING))
                    .as("audioCtx for %d samples", samples)
                    .isGreaterThanOrEqualTo(Math.min(frames + PADDING, 1500));
        }
    }

    @Test
    void audioContextStaysWithinWhatTheModelAccepts() {
        assertThat(WhisperCppEngine.trimmedAudioContext(0, PADDING)).isEqualTo(WhisperCppEngine.MIN_AUDIO_CONTEXT);
        assertThat(WhisperCppEngine.trimmedAudioContext(60 * 16_000, PADDING)).isEqualTo(1500);
        // 25 seconds: 1250 frames + 96 = 1346, which 0.1.0 passed on as it was, and aborted.
        assertThat(WhisperCppEngine.trimmedAudioContext(25 * 16_000, PADDING)).isEqualTo(1348);
    }

    @Test
    void aShortRecordingGetsTheFloorAndALongerOneDoesNot() {
        // 17,600 samples is what the session pads a one-word dictation to. Trimmed to its
        // own length it would get 152 frames, which is where whisper.cpp starts inventing.
        assertThat(WhisperCppEngine.trimmedAudioContext(17_600, PADDING)).isEqualTo(768);
        assertThat(WhisperCppEngine.trimmedAudioContext(WhisperCppEngine.SHORT_SAMPLES - 1, PADDING)).isEqualTo(768);
        // From two seconds up the floor would only cost time: 100 frames + 96 = 196.
        assertThat(WhisperCppEngine.trimmedAudioContext(WhisperCppEngine.SHORT_SAMPLES, PADDING)).isEqualTo(196);
        assertThat(WhisperCppEngine.trimmedAudioContext(5 * 16_000, PADDING)).isEqualTo(348);
        assertThat(WhisperCppEngine.MIN_AUDIO_CONTEXT % 4).isZero();
    }

    // ---------- a failure is not silence ----------

    /** whisper-jni with the native calls replaced: what whisper_full answers is the test's to say. */
    private static final class ScriptedWhisper extends WhisperJNI {
        int result;
        Error error;
        String segment = " Dzień dobry. ";

        @Override
        public int full(WhisperContext context, WhisperFullParams params, float[] samples, int numSamples) {
            if (error != null) {
                throw error;
            }
            return result;
        }

        @Override
        public int fullNSegments(WhisperContext context) {
            return 1;
        }

        @Override
        public String fullGetSegmentText(WhisperContext context, int index) {
            return segment;
        }

        @Override
        public void free(WhisperContext context) {
        }
    }

    private static WhisperCppEngine over(ScriptedWhisper whisper) {
        return WhisperCppEngine.over(TestSettings.props(Path.of("model.bin")), whisper,
                new WhisperContext(whisper, 1) { });
    }

    private static final TranscriptionEngine.Request REQUEST = new TranscriptionEngine.Request("pl", "");

    @Test
    void aCallThatSucceedsReturnsItsTextAndAnEmptyOneIsStillJustEmpty() {
        ScriptedWhisper whisper = new ScriptedWhisper();
        WhisperCppEngine engine = over(whisper);

        assertThat(engine.transcribe(new float[16_000], REQUEST)).isEqualTo("Dzień dobry.");

        whisper.segment = "  ";
        assertThat(engine.transcribe(new float[16_000], REQUEST)).as("heard nothing: not an error").isEmpty();
    }

    @Test
    void aNonZeroResultIsAFailureAndNotAnEmptyTranscript() {
        // -6 within milliseconds is what every call returned while the Mac was out of
        // memory and Metal refused the work. It came back as "", and the pill said
        // "Nothing heard" to someone who had just spoken a sentence.
        ScriptedWhisper whisper = new ScriptedWhisper();
        whisper.result = -6;
        WhisperCppEngine engine = over(whisper);

        assertThatThrownBy(() -> engine.transcribe(new float[16_000], REQUEST))
                .isInstanceOf(TranscriptionFailed.class)
                .hasMessageContaining("whisper_full returned -6")
                .hasMessageContaining("short of memory");

        whisper.result = -3;
        assertThatThrownBy(() -> engine.transcribe(new float[16_000], REQUEST))
                .isInstanceOf(TranscriptionFailed.class)
                .hasMessage("whisper_full returned -3");
    }

    @Test
    void aNativeErrorIsAFailureWithItsCauseAndNeverEscapesAsAnError() {
        ScriptedWhisper whisper = new ScriptedWhisper();
        whisper.error = new UnsatisfiedLinkError("whisper_full");
        WhisperCppEngine engine = over(whisper);

        assertThatThrownBy(() -> engine.transcribe(new float[16_000], REQUEST))
                .isInstanceOf(TranscriptionFailed.class)
                .hasCause(whisper.error);
    }

    @Test
    void anEngineThatWasClosedSaysSoRatherThanReturningNothing() {
        WhisperCppEngine engine = over(new ScriptedWhisper());
        engine.close();

        assertThat(engine.isReady()).isFalse();
        assertThatThrownBy(() -> engine.transcribe(new float[16_000], REQUEST))
                .isInstanceOf(TranscriptionFailed.class);
        assertThat(engine.transcribe(new float[0], REQUEST)).as("nothing to transcribe is not a failure").isEmpty();
    }

    @Test
    void theFloorIsRoundedLikeEverythingElse() {
        // Whatever floor is tried, the Metal rule still holds and the ceiling still caps it.
        for (int floor = 0; floor <= 1700; floor++) {
            int context = WhisperCppEngine.trimmedAudioContext(17_600, PADDING, floor);
            assertThat(context % 4).as("audioCtx at floor %d", floor).isZero();
            assertThat(context).as("audioCtx at floor %d", floor).isBetween(128, 1500);
        }
        assertThat(WhisperCppEngine.trimmedAudioContext(17_600, PADDING, 0)).isEqualTo(152);
        assertThat(WhisperCppEngine.trimmedAudioContext(17_600, PADDING, 257)).isEqualTo(260);
    }

    @Test
    void aFileWhisperCppRejectsIsAFailureWithAReasonNotAModelThatIsSilentlyOff() throws Exception {
        // whisper-jni answers null for a file whisper.cpp will not take. Unchecked, that
        // was logged as "loaded" and left dictation off with nothing saying why.
        Path damaged = dir.resolve("ggml-damaged.bin");
        Files.write(damaged, new byte[1_000_000]);

        assertThatThrownBy(() -> WhisperCppEngine.load(damaged, TestSettings.props(damaged)))
                .isInstanceOf(ModelLoadException.class)
                .hasMessageContaining("ggml-damaged.bin")
                .hasMessageContaining("incomplete, damaged or not a whisper.cpp model");
    }

    @Test
    void aMissingFileIsAFailureToo() {
        Path missing = dir.resolve("ggml-missing.bin");

        assertThatThrownBy(() -> WhisperCppEngine.load(missing, TestSettings.props(missing)))
                .isInstanceOf(ModelLoadException.class)
                .hasMessageContaining("no model file");
    }
}
