// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import io.github.givimad.whisperjni.WhisperContext;
import io.github.givimad.whisperjni.WhisperFullParams;
import io.github.givimad.whisperjni.WhisperJNI;
import io.github.givimad.whisperjni.WhisperSamplingStrategy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.viskly.config.VisklyProperties;

/**
 * whisper.cpp over JNI, holding one ggml model.
 *
 * <p>An instance is a loaded model: {@link #load} either returns one that is ready or
 * throws, and {@link #close} ends it. Which file that is, and when it is replaced by
 * another, is {@link SpeechEngine}'s business. Loading large-v3-turbo takes a few seconds,
 * so it happens at startup and on a switch, never after the key is pressed.
 *
 * <p>A whisper.cpp context is not thread-safe, hence the lock around transcription.
 * With push-to-talk there is never more than one in flight anyway.
 */
public final class WhisperCppEngine implements TranscriptionEngine {

    private static final Logger log = LoggerFactory.getLogger(WhisperCppEngine.class);

    /**
     * The fewest encoder frames a short recording gets. Trimmed to the length of a
     * one-second clip (about 150 frames) whisper.cpp starts inventing: of 16 one- and
     * two-word phrases padded to 1.1 s, decoded three times each, 27 of 48 came back
     * right, the rest as other words ("Dzięki" as "Jinche") or as the same word until the
     * decoder gave up two seconds later. At 384 it was 45, at 512 it was 46, and from 640
     * up all 48; 768 is also what fixed the corpus of the audit that found this.
     */
    static final int MIN_AUDIO_CONTEXT = 768;
    /**
     * Recordings shorter than this get the floor, and only those. From two seconds up the
     * recording's own length plus the padding is enough: 12 sentences of 2 to 3 s and 18
     * of 3 to 12 s came out the same at every floor from 128 to 768, while a floor of 768
     * for all of them tripled the time the first took and added more than half to the
     * second. Measurements are in docs/models.md.
     */
    static final int SHORT_SAMPLES = 2 * 16_000;

    private final VisklyProperties props;
    private final WhisperJNI whisper;
    private final Object lock = new Object();

    /** Set only by the benchmark, to measure a floor at every length on a loaded model. */
    private volatile int floorForEveryLength = -1;

    // Volatile: cleared by close() on one thread and read by isReady() on the hotkey thread.
    private volatile WhisperContext context;

    private WhisperCppEngine(VisklyProperties props, WhisperJNI whisper, WhisperContext context) {
        this.props = props;
        this.whisper = whisper;
        this.context = context;
    }

    /**
     * Loads a ggml file.
     *
     * <p>Synchronized on the class because whisper.cpp's log callback is one per process,
     * and it is borrowed here to learn why a file was refused.
     *
     * @throws ModelLoadException when the file is not there, whisper.cpp will not take it,
     *                            or the native library itself does not load
     */
    public static synchronized WhisperCppEngine load(Path model, VisklyProperties props)
            throws ModelLoadException {
        if (!Files.isRegularFile(model)) {
            throw new ModelLoadException("There is no model file at " + model + ".");
        }
        boolean verbose = props.asr().verboseModelLog();
        LastComplaint complaint = new LastComplaint();
        try {
            WhisperJNI.loadLibrary();
            // whisper.cpp says why it refuses a file ("not all tensors loaded", "bad
            // magic") only in its log, which is otherwise switched off because it floods
            // the console. Listening for the length of init() is what turns "it did not
            // load" into a reason.
            WhisperJNI.setLibraryLogger(line -> {
                complaint.hear(line);
                if (verbose) {
                    log.info("whisper.cpp: {}", line.strip());
                }
            });
            WhisperJNI whisper = new WhisperJNI();

            long started = System.currentTimeMillis();
            // null, not an exception, is how whisper-jni reports a file whisper.cpp
            // rejected. Unchecked, that used to log "loaded in N ms" for a model that
            // was not there, and leave dictation off with nothing saying why.
            WhisperContext context = whisper.init(model);
            if (context == null) {
                String detail = complaint.text();
                throw new ModelLoadException("whisper.cpp could not load " + model.getFileName()
                        + ": the file is incomplete, damaged or not a whisper.cpp model"
                        + (detail.isEmpty() ? "." : " (" + detail + ")."));
            }
            log.info("Model {} loaded in {} ms ({} threads)", model.getFileName(),
                    System.currentTimeMillis() - started, props.effectiveThreads());
            return new WhisperCppEngine(props, whisper, context);
        } catch (ModelLoadException e) {
            throw e;
        } catch (Exception | LinkageError e) {
            // LinkageError: a native library that will not load throws UnsatisfiedLinkError,
            // an Error, which used to escape here and abort the whole startup. Worded so
            // the settings window does not blame the file for it.
            throw new ModelLoadException("The whisper.cpp runtime could not start: " + e, e);
        } finally {
            if (!verbose) {
                // Turn it on in configuration when you want to see which backend it
                // chose: that is the only way to tell whether Metal is doing the work or
                // we are on the CPU.
                WhisperJNI.setLibraryLogger(null);
            }
        }
    }

    /** For tests: an engine over a whisper-jni that is not the native one. */
    static WhisperCppEngine over(VisklyProperties props, WhisperJNI whisper, WhisperContext context) {
        return new WhisperCppEngine(props, whisper, context);
    }

    /** Remembers the last line of whisper.cpp's log that reads like a refusal. */
    private static final class LastComplaint {
        private String line = "";

        synchronized void hear(String text) {
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.contains("error") || lower.contains("invalid") || lower.contains("failed")) {
                line = text.strip();
            }
        }

        synchronized String text() {
            // "whisper_model_load: ERROR not all tensors..." reads better without the
            // function name in front.
            int colon = line.indexOf(": ");
            return colon >= 0 ? line.substring(colon + 2) : line;
        }
    }

    @Override
    public boolean isReady() {
        return context != null;
    }

    @Override
    public String transcribe(float[] samples, Request request) {
        if (samples.length == 0) {
            return "";
        }
        WhisperFullParams params = new WhisperFullParams(WhisperSamplingStrategy.GREEDY);
        params.language = request.language();
        params.detectLanguage = false; // "auto" picks the language and still transcribes
        if (!request.hint().isEmpty()) {
            params.initialPrompt = request.hint();
        }
        params.nThreads = props.effectiveThreads();
        params.printProgress = false;
        params.printTimestamps = false;
        params.printSpecial = false;
        params.translate = false;
        // Without this the model will "guess the continuation" of the previous call.
        params.noContext = true;
        // Two guards against hallucination on quiet audio. The third (a length gate)
        // lives in DictationSession, the fourth (VAD) is still to come.
        params.suppressBlank = true;
        params.suppressNonSpeechTokens = true;
        params.audioCtx = audioContextFor(samples.length);

        synchronized (lock) {
            WhisperContext context = this.context;
            if (context == null) {
                // Closed while this call waited for the lock. Not silence: nothing listened.
                throw new TranscriptionFailed("the model was unloaded before it could transcribe");
            }
            int result;
            try {
                result = whisper.full(context, params, samples, samples.length);
                if (result == 0) {
                    StringBuilder text = new StringBuilder();
                    int segments = whisper.fullNSegments(context);
                    for (int i = 0; i < segments; i++) {
                        text.append(whisper.fullGetSegmentText(context, i));
                    }
                    return text.toString().trim();
                }
            } catch (RuntimeException | LinkageError e) {
                // LinkageError as well: an Error from the native side must cost one
                // dictation, never the thread it happened on.
                log.error("whisper.cpp failed on {} samples", samples.length, e);
                throw new TranscriptionFailed("whisper.cpp failed: " + e, e);
            }
            // An error, not a warning: the dictation is lost. whisper.cpp explains itself
            // in its own log, which is off unless verbose-model-log is set, so what the
            // code is known to mean is said here, and handed on: returning an empty text
            // for this told the user "Nothing heard" about a sentence the model never ran on.
            log.error("whisper.cpp could not transcribe {} samples: whisper_full returned {}{}",
                    samples.length, result, meaning(result));
            throw new TranscriptionFailed("whisper_full returned " + result + meaning(result));
        }
    }

    /**
     * What a code of whisper_full stands for, for the one that has been met. -6 is
     * whisper.cpp's "failed to encode", and it was seen for real: with the Mac out of
     * swap, Metal refused every command buffer ("failed with status 5", "Internal Error")
     * for every model, in every new process, until memory was free again. Nothing was
     * wrong with the model or the recording, and each call came back within milliseconds.
     */
    private static String meaning(int code) {
        return code == -6
                ? " (the encoder failed. With Metal that is the graphics chip refusing the work, "
                        + "which happens when the Mac is very short of memory)"
                : "";
    }

    /**
     * Whisper's encoder chews through a full 30 seconds by default, no matter how much
     * you actually recorded, and that is the fixed cost which dominates everything else
     * on a two-second utterance. {@code audioCtx} trims the encoder input to the real
     * length of the recording.
     *
     * <p>The arithmetic: one mel frame is 160 samples and the encoder's convolution halves
     * them, so the context is {@code samples / 320}. A full 30 s gives 1500, exactly the
     * model's default.
     *
     * <p>The padding is deliberate: trimming too tightly damages the end of an utterance.
     * If quality drops, raise the padding or turn trimming off and compare.
     *
     * <p>Recordings longer than 30 s are not cut by this. From about 28 s the value is
     * 1500, the model's own, and whisper.cpp then walks the audio in 30-second windows as
     * it does without trimming.
     *
     * @return 0 when trimming is disabled, and whisper.cpp then uses the full value
     */
    private int audioContextFor(int samples) {
        if (!props.asr().trimAudioContext()) {
            return 0;
        }
        int padding = props.asr().audioContextPadding();
        int trimmed = floorForEveryLength < 0
                ? trimmedAudioContext(samples, padding)
                : trimmedAudioContext(samples, padding, floorForEveryLength);
        log.debug("audioCtx {} instead of 1500 ({} samples)", trimmed, samples);
        return trimmed;
    }

    /** A negative value goes back to the rule the application uses. */
    void floorForEveryLength(int frames) {
        floorForEveryLength = frames;
    }

    static int trimmedAudioContext(int samples, int padding) {
        return trimmedAudioContext(samples, padding, samples < SHORT_SAMPLES ? MIN_AUDIO_CONTEXT : 0);
    }

    /**
     * Rounded up to a multiple of 4, and that is not tidiness. The Metal backend of
     * whisper.cpp 1.7.1 asserts that rows of a half-precision matrix start on an 8-byte
     * boundary ({@code nb01 % 8 == 0}, ggml-metal.m line 1710), and an audio context above
     * 256 that is not a multiple of 4 breaks it. The assert calls abort(): the process dies
     * while transcribing, and nothing reaches the log. Measured on an M-series Mac with
     * large-v3-turbo: 257, 1297, 1298 and 1299 abort, every multiple of 4 from 148 to 1500
     * passes. Without the rounding three dictations in four longer than about three seconds
     * killed the application.
     *
     * <p>The floor, for short recordings (see {@link #MIN_AUDIO_CONTEXT}), is applied
     * before the rounding, so whatever it is set to, the result still obeys the rule above.
     */
    static int trimmedAudioContext(int samples, int padding, int floor) {
        int needed = Math.max((samples + 319) / 320 + padding, floor);
        return Math.clamp((needed + 3) & ~3, 128, 1500);
    }

    /**
     * Under the same lock as transcription: quitting, or switching models, while
     * whisper.full() runs used to free the context out from under the native call.
     */
    @Override
    public void close() {
        synchronized (lock) {
            WhisperContext closing = context;
            context = null;
            if (closing != null) {
                closing.close();
            }
        }
    }
}
