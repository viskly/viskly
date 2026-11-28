// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;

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
