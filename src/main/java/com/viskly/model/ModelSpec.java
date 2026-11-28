// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.model;

import java.util.List;

/**
 * A model the application knows how to fetch and verify: one row of {@link ModelCatalog}.
 *
 * @param id           stable, never shown; stored in the settings and, for a model of
 *                     several files, the name of its folder
 * @param name         what the settings window calls it
 * @param languages    for a person choosing, not for code: "99 languages", "English"
 * @param ramMegabytes roughly what the process grows by while the model is loaded,
 *                     measured on an Apple Silicon Mac; see docs/models.md
 * @param goodFor      one line on when to pick it
 * @param licence      of the weights, as an SPDX identifier
 */
public record ModelSpec(String id, String name, Family family, String languages,
                        int ramMegabytes, String goodFor, String licence, List<ModelFile> files) {

    /** The native library that runs a model. */
    public enum Runtime { WHISPER_CPP, SHERPA_ONNX }

    /**
     * What kind of model it is. One runtime runs several kinds, and each kind is wired up
     * differently: which files it consists of, and how the recogniser is configured.
     */
    public enum Family {
        /** A single ggml file for whisper.cpp. */
        WHISPER(Runtime.WHISPER_CPP),
        /** NVIDIA NeMo transducer (Parakeet TDT): encoder, decoder, joiner and tokens. */
        NEMO_TRANSDUCER(Runtime.SHERPA_ONNX),
        /** Moonshine: encoder, merged decoder and tokens. */
        MOONSHINE(Runtime.SHERPA_ONNX);

        private final Runtime runtime;

        Family(Runtime runtime) {
            this.runtime = runtime;
        }

        public Runtime runtime() {
            return runtime;
        }
    }

    public ModelSpec {
        files = List.copyOf(files);
    }

    public Runtime runtime() {
        return family.runtime();
    }

    /** What the download fetches in total. */
    public long downloadBytes() {
        return files.stream().mapToLong(ModelFile::bytes).sum();
    }
}
