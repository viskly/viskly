// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import java.io.IOException;
import java.nio.file.Path;

import com.viskly.model.InstalledModel;

/**
 * What the measuring tools in other test packages need from this one and cannot reach:
 * an engine on a chosen number of threads, and the recordings of the benchmark.
 */
public final class EngineProbes {

    private EngineProbes() {
    }

    /** sherpa-onnx on exactly this many threads, past the cap the application applies. */
    public static TranscriptionEngine sherpa(InstalledModel model, int threads) throws ModelLoadException {
        return SherpaOnnxEngine.loadWithThreads(model, threads);
    }

    /** A recording as scripts/make-bench-audio.sh writes them: 16 kHz, mono, 16-bit. */
    public static float[] readWav(Path file) throws IOException {
        return ModelBenchmark.readWav(file);
    }

    /** Word errors between what was said and what was heard; see {@link WordErrorRate}. */
    public static int wordErrors(String reference, String heard) {
        return WordErrorRate.errors(reference, heard);
    }

    public static int words(String text) {
        return WordErrorRate.words(text).size();
    }
}
