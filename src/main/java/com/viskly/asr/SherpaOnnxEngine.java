// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.viskly.model.InstalledModel;

/**
 * sherpa-onnx over JNI: the models whisper.cpp cannot load, run by ONNX Runtime.
 *
 * <p>Like {@link WhisperCppEngine}, an instance is one loaded model. These models take no
 * language and no hint: Parakeet works out the language from the audio, Moonshine knows
 * only English. Both parts of the request are ignored.
 *
 * <p>On the processor, not Core ML. Measured with Parakeet on an M2 Max, the Core ML
 * provider was slower and took 3.5 GB of resident memory where the plain one took 1.3 GB.
 */
public final class SherpaOnnxEngine implements TranscriptionEngine {

    private static final Logger log = LoggerFactory.getLogger(SherpaOnnxEngine.class);

    private static final int SAMPLE_RATE = 16_000;
    /**
     * Longer recordings are decoded in pieces of 15 to 20 seconds, cut at pauses: what the
     * publishers of the Parakeet export prescribe. See {@link AudioChunker}.
     */
    static final int MAX_CHUNK_SECONDS = 20;
    static final int CHUNK_SEARCH_SECONDS = 5;
    /**
     * What these models were measured with. More is not known to help, and the interface
     * has to stay smooth while a transcription runs.
     */
    private static final int MAX_THREADS = 4;
    /** Below this peak a recording is amplified first; see {@link #normalised}. */
    static final float QUIET_PEAK = 0.1f;
    static final float TARGET_PEAK = 0.5f;

    private final String name;
    private final Object lock = new Object();
    // Volatile for the same reason as the context in WhisperCppEngine.
    private volatile OfflineRecognizer recognizer;

    private SherpaOnnxEngine(String name, OfflineRecognizer recognizer) {
        this.name = name;
        this.recognizer = recognizer;
    }

    /**
     * @param model   its location is the folder holding the files of the family
     * @param threads what the configuration asks for; capped, see {@link #MAX_THREADS}
     * @throws ModelLoadException when a file is missing or refused, or the native library
     *                            is not there, as on a platform no natives are shipped for
     */
    public static SherpaOnnxEngine load(InstalledModel model, int threads) throws ModelLoadException {
        return loadWithThreads(model, Math.clamp(threads, 1, MAX_THREADS));
    }

    /** Exactly this many threads, for the measurement that {@link #MAX_THREADS} rests on. */
    static SherpaOnnxEngine loadWithThreads(InstalledModel model, int used) throws ModelLoadException {
        Path dir = model.location();
        try {
            // Before any sherpa-onnx class is touched, so an incomplete folder is reported
            // as that even where the runtime itself is not available.
            String tokens = file(dir, "tokens.txt");
            OfflineModelConfig.Builder config = OfflineModelConfig.builder()
                    .setTokens(tokens)
                    .setNumThreads(used)
                    .setProvider("cpu")
                    .setDebug(false);
            switch (model.family()) {
                case NEMO_TRANSDUCER -> config
                        .setTransducer(OfflineTransducerModelConfig.builder()
                                .setEncoder(file(dir, "encoder.int8.onnx"))
                                .setDecoder(file(dir, "decoder.int8.onnx"))
                                .setJoiner(file(dir, "joiner.int8.onnx"))
                                .build())
                        .setModelType("nemo_transducer");
                case MOONSHINE -> config
                        .setMoonshine(OfflineMoonshineModelConfig.builder()
                                .setEncoder(file(dir, "encoder_model.ort"))
                                .setMergedDecoder(file(dir, "decoder_model_merged.ort"))
                                .build());
                default -> throw new ModelLoadException(model.name() + " is not a sherpa-onnx model.");
            }
            long started = System.currentTimeMillis();
            OfflineRecognizer recognizer = new OfflineRecognizer(OfflineRecognizerConfig.builder()
                    .setOfflineModelConfig(config.build())
                    .setDecodingMethod("greedy_search")
                    .build());
            log.info("Model {} loaded in {} ms ({} threads)", model.name(),
                    System.currentTimeMillis() - started, used);
            return new SherpaOnnxEngine(model.name(), recognizer);
        } catch (ModelLoadException e) {
            throw e;
        } catch (LinkageError e) {
            // The classes are always there; the native library is not. An
            // UnsatisfiedLinkError is an Error and would otherwise take the caller down,
            // at startup that is the whole application.
            throw new ModelLoadException("The sherpa-onnx runtime could not start: " + e, e);
        } catch (Exception e) {
            // sherpa-onnx turns ONNX Runtime's refusal of a file into a plain Exception
            // whose message names the file, e.g. "Load model from ... failed:Protobuf
            // parsing failed."
            throw new ModelLoadException("sherpa-onnx could not load " + model.name() + ": " + e.getMessage(), e);
        }
    }

    private static String file(Path dir, String name) throws ModelLoadException {
        Path file = dir.resolve(name);
        // Checked here because a missing file gets no better answer from the native side
        // than "Invalid OfflineRecognizerConfig".
        if (!Files.isRegularFile(file)) {
            throw new ModelLoadException("The model is incomplete: " + name + " is missing from " + dir + ".");
        }
        return file.toString();
    }

    @Override
    public boolean isReady() {
        return recognizer != null;
    }

    @Override
    public String transcribe(float[] samples, Request request) {
        if (samples.length == 0) {
            return "";
        }
        float[] audio = normalised(samples);
        List<AudioChunker.Chunk> chunks =
                AudioChunker.split(audio, SAMPLE_RATE, MAX_CHUNK_SECONDS, CHUNK_SEARCH_SECONDS);

        synchronized (lock) {
            OfflineRecognizer recognizer = this.recognizer;
            if (recognizer == null) {
                // Closed while this call waited for the lock. Not silence: nothing listened.
                throw new TranscriptionFailed("the model was unloaded before it could transcribe");
            }
            return decodeAll(name, audio, chunks, piece -> decode(recognizer, piece));
        }
    }

    /** One piece of audio to its text. The seam that lets the loop below run without a model. */
    @FunctionalInterface
    interface Decoder {
        String decode(float[] piece) throws Exception;
    }

    /**
     * Decodes the pieces in order and joins what they say.
     *
     * <p>A piece that fails is left out and the rest is delivered: of a five minute
     * recording, one bad piece is twenty seconds, and throwing the other four and a half
     * minutes away with it would be the worse loss. It is said in the log, since the text
     * then has a gap nobody was told about. Only when every piece failed is the dictation
     * a failure, and it is reported as one and not as silence.
     *
     * <p>A {@link LinkageError} ends it at the first piece: a runtime that does not link
     * will not link for the next one either.
     */
    static String decodeAll(String name, float[] audio, List<AudioChunker.Chunk> chunks, Decoder decoder) {
        StringBuilder text = new StringBuilder();
        int failed = 0;
        Exception last = null;
        for (int i = 0; i < chunks.size(); i++) {
            AudioChunker.Chunk chunk = chunks.get(i);
            float[] piece = chunks.size() == 1
                    ? audio
                    : java.util.Arrays.copyOfRange(audio, chunk.from(), chunk.to());
            String part;
            try {
                part = decoder.decode(piece);
            } catch (LinkageError e) {
                log.error("{} failed on {} samples", name, audio.length, e);
                throw new TranscriptionFailed(name + " failed: " + e, e);
            } catch (Exception e) {
                // The native side reports its failures as Java exceptions, a checked one
                // included. A dictation is lost at worst; the application must not be.
                failed++;
                last = e;
                log.warn("{} failed on piece {} of {} ({} samples), leaving it out",
                        name, i + 1, chunks.size(), piece.length, e);
                continue;
            }
            if (part != null && !part.isEmpty()) {
                if (!text.isEmpty()) {
                    text.append(' ');
                }
                text.append(part);
            }
        }
        if (failed == chunks.size() && failed > 0) {
            log.error("{} failed on {} samples", name, audio.length);
            throw new TranscriptionFailed(name + " failed: " + last, last);
        }
        if (failed > 0) {
            log.warn("{} delivered a transcript with {} of {} pieces missing", name, failed, chunks.size());
        }
        return text.toString();
    }

    private static String decode(OfflineRecognizer recognizer, float[] samples) {
        OfflineStream stream = recognizer.createStream();
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE);
            recognizer.decode(stream);
            return recognizer.getResult(stream).getText().strip();
        } finally {
            stream.release();
        }
    }

    /**
     * Amplifies a recording that is very quiet. The feature extraction in sherpa-onnx
     * loses quiet input (k2-fsa/sherpa-onnx issue 4024), and the Parakeet export's own
     * notes say to normalise gain before the model sees it. A recording at an ordinary
     * level is passed on untouched, and never modified in place: the caller keeps its
     * samples.
     */
    static float[] normalised(float[] samples) {
        float peak = 0;
        for (float sample : samples) {
            peak = Math.max(peak, Math.abs(sample));
        }
        if (peak <= 0 || peak >= QUIET_PEAK) {
            return samples;
        }
        float gain = TARGET_PEAK / peak;
        float[] louder = new float[samples.length];
        for (int i = 0; i < samples.length; i++) {
            louder[i] = samples[i] * gain;
        }
        return louder;
    }

    /** Under the same lock as transcription, so it waits for a call in flight. */
    @Override
    public void close() {
        synchronized (lock) {
            OfflineRecognizer closing = recognizer;
            recognizer = null;
            if (closing != null) {
                closing.release();
            }
        }
    }
}
