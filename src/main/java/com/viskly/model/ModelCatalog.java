// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.model;

import java.util.List;
import java.util.Optional;

import com.viskly.model.ModelSpec.Family;

/**
 * The models the application can download, and everything it needs to know about each.
 *
 * <p>Deliberately a short list compiled in, not a file fetched from somewhere: the only
 * network use this application has is a download the user asked for, from an address and
 * with a checksum that shipped inside the signed bundle. Every entry costs a hash, a size,
 * a measurement and a line in docs/models.md, so it stays short.
 *
 * <p>Every URL names a revision. The sizes and hashes were taken by downloading each file
 * from exactly that URL; for the sherpa-onnx models they were also compared with the files
 * inside the archives the sherpa-onnx project publishes on its GitHub releases.
 */
public final class ModelCatalog {

    /** What a fresh install is offered first, and what installs from before the catalogue have. */
    public static final String DEFAULT_ID = "large-v3-turbo-q5_0";

    private static final String WHISPER_REPO = "https://huggingface.co/ggerganov/whisper.cpp/resolve/";
    /** Where large-v3-turbo-q5_0 has been fetched from since the first release. Not moved. */
    private static final String WHISPER_TURBO_REVISION = "98aa99a0a9db05ae2342309f5096248665f7cba3";
    private static final String WHISPER_REVISION = "5359861c739e955e79d9a303bcbc70fb988958b1";

    // The same files as sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2 from the
    // sherpa-onnx "asr-models" release, published one by one. The archive is not used
    // because the JDK cannot unpack bzip2 and a compression library is not worth a model.
    private static final String PARAKEET_REPO =
            "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/"
                    + "ed5d745623472f97cfc2e6c2916ee248798fc5a8/";
    private static final String MOONSHINE_REPO =
            "https://huggingface.co/csukuangfj2/sherpa-onnx-moonshine-base-en-quantized-2026-02-27/resolve/"
                    + "8f4d6c58c03d40bcea40043bb7120a878f2bbef6/";

    private static final List<ModelSpec> ALL = List.of(
            whisper(DEFAULT_ID, "Whisper large-v3-turbo", 750,
                    "The default. Accurate in Polish, and quick on Apple Silicon.",
                    WHISPER_TURBO_REVISION, "ggml-large-v3-turbo-q5_0.bin",
                    "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2", 574_041_195L),
            whisper("large-v3-q5_0", "Whisper large-v3", 1550,
                    "The full model behind turbo. The most accurate, at about half the speed.",
                    WHISPER_REVISION, "ggml-large-v3-q5_0.bin",
                    "d75795ecff3f83b5faa89d1900604ad8c780abd5739fae406de19f23ecd98ad1", 1_081_140_203L),
            whisper("small-q5_1", "Whisper small", 400,
                    "A third of the download. Weaker on Polish endings and names.",
                    WHISPER_REVISION, "ggml-small-q5_1.bin",
                    "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb", 190_085_487L),
            whisper("base-q5_1", "Whisper base", 220,
                    "The smallest. Usable for short English; Polish comes out poor.",
                    WHISPER_REVISION, "ggml-base-q5_1.bin",
                    "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898", 59_707_625L),
            new ModelSpec("parakeet-tdt-0.6b-v3-int8", "Parakeet TDT 0.6B v3", Family.NEMO_TRANSDUCER,
                    "25 European languages, including Polish", 1600,
                    "Runs on the processor alone, and fast. Detects the language by itself.",
                    "CC-BY-4.0", List.of(
                    new ModelFile("encoder.int8.onnx", PARAKEET_REPO + "encoder.int8.onnx",
                            "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479", 652_282_294L),
                    new ModelFile("decoder.int8.onnx", PARAKEET_REPO + "decoder.int8.onnx",
                            "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5", 11_845_274L),
                    new ModelFile("joiner.int8.onnx", PARAKEET_REPO + "joiner.int8.onnx",
                            "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98", 6_355_277L),
                    new ModelFile("tokens.txt", PARAKEET_REPO + "tokens.txt",
                            "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939L))),
            new ModelSpec("moonshine-base-en", "Moonshine base", Family.MOONSHINE,
                    "English", 450,
                    "English only. Small and quick, for dictating in English on any Mac.",
                    "MIT", List.of(
                    new ModelFile("encoder_model.ort", MOONSHINE_REPO + "encoder_model.ort",
                            "7c66495948d0d08ec1af454cd4b5514862ae6511e94712a60e6d83eaec8dc8cf", 31_326_816L),
                    new ModelFile("decoder_model_merged.ort", MOONSHINE_REPO + "decoder_model_merged.ort",
                            "d9d7b333af34bc552580576ddcf248a1c6c839e0d3b43b09afb9376ed009899d", 109_424_400L),
                    new ModelFile("tokens.txt", MOONSHINE_REPO + "tokens.txt",
                            "2870d843e14c1e187bf1913a521562a63b53933814bd7f2145120468f494a049", 549_350L))));

    private ModelCatalog() {
    }

    public static List<ModelSpec> all() {
        return ALL;
    }

    public static Optional<ModelSpec> find(String id) {
        return ALL.stream().filter(spec -> spec.id().equals(id)).findFirst();
    }

    /** The multilingual ggml builds only; the {@code .en} ones would add rows, not choice. */
    private static ModelSpec whisper(String id, String name, int ramMegabytes, String goodFor,
                                     String revision, String file, String sha256, long bytes) {
        return new ModelSpec(id, name, Family.WHISPER, "99 languages, including Polish", ramMegabytes,
                goodFor, "MIT",
                List.of(new ModelFile(file, WHISPER_REPO + revision + "/" + file, sha256, bytes)));
    }
}
