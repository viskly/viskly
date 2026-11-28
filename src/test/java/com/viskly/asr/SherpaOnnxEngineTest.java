// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.model.InstalledModel;
import com.viskly.model.ModelSpec;

/** What can be checked without a model on disk; ModelBenchmark runs the real ones. */
class SherpaOnnxEngineTest {

    @TempDir
    Path dir;

    @Test
    void aQuietRecordingIsAmplifiedAndTheOriginalLeftAlone() {
        float[] quiet = {0.001f, -0.002f, 0.0005f};

        float[] louder = SherpaOnnxEngine.normalised(quiet);

        assertThat(louder).isNotSameAs(quiet);
        assertThat(louder[1]).isEqualTo(-SherpaOnnxEngine.TARGET_PEAK);
        assertThat(louder[0]).isEqualTo(SherpaOnnxEngine.TARGET_PEAK / 2);
        assertThat(quiet[1]).isEqualTo(-0.002f);
    }

    @Test
    void anOrdinaryRecordingAndPureSilenceAreNotTouched() {
        float[] ordinary = {0.02f, -0.3f, 0.1f};
        float[] silence = new float[100];

        assertThat(SherpaOnnxEngine.normalised(ordinary)).isSameAs(ordinary);
        assertThat(SherpaOnnxEngine.normalised(silence)).isSameAs(silence);
    }

    // ---------- pieces that fail ----------

    private static final float[] MINUTE = new float[60 * 16_000];
    private static final List<AudioChunker.Chunk> THREE = List.of(
            new AudioChunker.Chunk(0, 320_000), new AudioChunker.Chunk(320_000, 640_000),
            new AudioChunker.Chunk(640_000, 960_000));

    @Test
    void thePiecesAreJoinedInOrderWithEmptyOnesLeftOut() {
        List<Integer> lengths = new ArrayList<>();
        String[] says = {"one", "", "three"};

        String text = SherpaOnnxEngine.decodeAll("Parakeet", MINUTE, THREE, piece -> {
            lengths.add(piece.length);
            return says[lengths.size() - 1];
        });

        assertThat(text).isEqualTo("one three");
        assertThat(lengths).containsExactly(320_000, 320_000, 320_000);
    }

    @Test
    void onePieceThatFailsIsLeftOutAndTheRestIsDelivered() {
        // The try used to be around the whole loop: twenty bad seconds cost five minutes.
        int[] calls = {0};

        String text = SherpaOnnxEngine.decodeAll("Parakeet", MINUTE, THREE, piece -> {
            if (++calls[0] == 2) {
                throw new Exception("onnxruntime: invalid input");
            }
            return "piece " + calls[0];
        });

        assertThat(text).isEqualTo("piece 1 piece 3");
    }

    @Test
    void whenEveryPieceFailsItIsAFailureAndNotSilence() {
        assertThatThrownBy(() -> SherpaOnnxEngine.decodeAll("Parakeet", MINUTE, THREE, piece -> {
            throw new IllegalStateException("onnxruntime: out of memory");
        })).isInstanceOf(TranscriptionFailed.class)
                .hasMessageContaining("Parakeet failed")
                .hasMessageContaining("out of memory")
                .hasCauseInstanceOf(IllegalStateException.class);

        float[] brief = new float[16_000];
        assertThatThrownBy(() -> SherpaOnnxEngine.decodeAll("Moonshine", brief,
                List.of(new AudioChunker.Chunk(0, brief.length)), piece -> {
                    throw new Exception("decode failed");
                })).as("the usual case: one piece, and it failed").isInstanceOf(TranscriptionFailed.class);
    }

    @Test
    void aRuntimeThatDoesNotLinkFailsAtOnceAndNeverEscapesAsAnError() {
        int[] calls = {0};

        assertThatThrownBy(() -> SherpaOnnxEngine.decodeAll("Parakeet", MINUTE, THREE, piece -> {
            calls[0]++;
            throw new UnsatisfiedLinkError("no sherpa-onnx-jni");
        })).isInstanceOf(TranscriptionFailed.class).hasCauseInstanceOf(UnsatisfiedLinkError.class);

        assertThat(calls[0]).as("it would not link for the next piece either").isEqualTo(1);
    }

    @Test
    void aRecordingInOnePieceIsHandedOverAsItIsAndNotCopied() {
        float[] audio = new float[32_000];

        SherpaOnnxEngine.decodeAll("Parakeet", audio, List.of(new AudioChunker.Chunk(0, audio.length)), piece -> {
            assertThat(piece).isSameAs(audio);
            return "";
        });
    }

    @Test
    void anIncompleteFolderIsReportedByNameAndNotHandedToTheRuntime() throws Exception {
        Files.writeString(dir.resolve("tokens.txt"), "a 0\n");
        InstalledModel model = new InstalledModel("parakeet", "Parakeet", ModelSpec.Family.NEMO_TRANSDUCER,
                dir, 0, 1300);

        assertThatThrownBy(() -> SherpaOnnxEngine.load(model, 4))
                .isInstanceOf(ModelLoadException.class)
                .hasMessageContaining("encoder.int8.onnx is missing");
    }

    @Test
    void aGgmlModelIsRefusedRatherThanGuessedAt() throws Exception {
        Files.writeString(dir.resolve("tokens.txt"), "a 0\n");
        InstalledModel model = new InstalledModel("", "ggml-x.bin", ModelSpec.Family.WHISPER, dir, 0, 100);

        assertThatThrownBy(() -> SherpaOnnxEngine.load(model, 4))
                .isInstanceOf(ModelLoadException.class)
                .hasMessageContaining("not a sherpa-onnx model");
    }
}
