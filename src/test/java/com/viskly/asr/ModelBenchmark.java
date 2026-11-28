// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.asr.TranscriptionEngine.Request;
import com.viskly.config.VisklyProperties;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelCatalog;
import com.viskly.model.ModelSpec;
import com.viskly.model.ModelStore;
import com.viskly.settings.TestSettings;

/**
 * Runs the real engines on real model files and prints what docs/models.md reports: load
 * time, speed, word error rate and memory for each model. Not part of {@code mvn verify}:
 * it needs gigabytes of models and a few minutes.
 *
 * <pre>
 * ./scripts/make-bench-audio.sh /tmp/bench-audio
 * mvn test -Dtest=ModelBenchmark -Dsurefire.failIfNoSpecifiedTests=false \
 *     -Dviskly.bench.models=$HOME/.viskly/models -Dviskly.bench.audio=/tmp/bench-audio
 * </pre>
 *
 * <p>{@code viskly.bench.models} is a folder laid out like {@code ~/.viskly/models}; every
 * catalogue model found complete in it is measured, and any other ggml file with it, and
 * nothing in it is written. {@code viskly.bench.only} narrows that to some catalogue ids
 * or file names, comma-separated.
 * {@code -Dviskly.bench.floors=true} adds the table that decides the smallest audio context
 * (see {@code WhisperCppEngine.MIN_AUDIO_CONTEXT}); it is a thousand decodes per whisper
 * model, so it is worth narrowing to one. The tables go to standard output and to
 * {@code target/model-benchmark.md}.
 *
 * <p>The engines are loaded through the same {@code load} methods the application uses, so
 * this is also the test that each catalogue entry loads and transcribes at all.
 */
@EnabledIfSystemProperty(named = "viskly.bench.models", matches = ".+")
class ModelBenchmark {

    private static final int SAMPLE_RATE = 16_000;
    /** What DictationSession pads a short recording to before it calls the engine. */
    private static final int PADDED_SAMPLES = 17_600;

    record Clip(String name, String language, float[] samples, String reference) {
        double seconds() {
            return samples.length / (double) SAMPLE_RATE;
        }

        /** Only for the audio-context table; too short to say much about a model. */
        boolean isShort() {
            return name.startsWith("short-") || name.startsWith("mid-");
        }
    }

    @TempDir
    Path scratch;

    @Test
    void measureEveryInstalledModel() throws Exception {
        Path models = Path.of(System.getProperty("viskly.bench.models"));
        Path audio = Path.of(System.getProperty("viskly.bench.audio", "target/bench-audio"));
        List<String> only = Arrays.stream(System.getProperty("viskly.bench.only", "").split(","))
                .filter(id -> !id.isBlank()).toList();

        VisklyProperties props = TestSettings.props(models.resolve(ModelStore.FILE));
        ModelStore store = new ModelStore(models, TestSettings.in(scratch, models.resolve(ModelStore.FILE)),
                ModelCatalog.all());
        List<InstalledModel> installed = store.installed().stream()
                .filter(model -> only.isEmpty() || only.contains(label(model)))
                .toList();
        List<Clip> clips = clips(audio);
        assertThat(installed).as("models in %s", models).isNotEmpty();
        assertThat(clips).as("recordings in %s; make them with scripts/make-bench-audio.sh", audio).isNotEmpty();

        StringBuilder summary = new StringBuilder("""
                | Model | Load | Speed, short | Speed, long | WER pl | WER en | Peak memory |
                |---|---|---|---|---|---|---|
                """);
        StringBuilder detail = new StringBuilder("""
                | Model | Clip | Audio | Decode | RTF | WER | Heard |
                |---|---|---|---|---|---|---|
                """);
        StringBuilder floors = new StringBuilder();

        for (InstalledModel model : installed) {
            boolean englishOnly = model.family() == ModelSpec.Family.MOONSHINE;
            try (Memory memory = new Memory()) {
                long started = System.nanoTime();
                TranscriptionEngine engine = switch (model.runtime()) {
                    case WHISPER_CPP -> WhisperCppEngine.load(model.location(), props);
                    case SHERPA_ONNX -> SherpaOnnxEngine.load(model, props.effectiveThreads());
                };
                long loadMillis = millisSince(started);
                try {
                    // The first call pays for things no later one does (Metal compiles its
                    // shaders, ONNX Runtime sizes its arenas). A dictation tool is used
                    // more than once, so it is kept out of the numbers.
                    engine.transcribe(new float[2 * SAMPLE_RATE], new Request("en", ""));

                    double shortAudio = 0, shortDecode = 0, longAudio = 0, longDecode = 0;
                    int[] plErrors = new int[2];
                    int[] enErrors = new int[2];
                    for (Clip clip : clips) {
                        if (clip.isShort() || (englishOnly && !clip.language().equals("en"))) {
                            continue;
                        }
                        // The faster of two runs: on a machine doing anything else the
                        // slower one measures the something else.
                        String heard = "";
                        long millis = Long.MAX_VALUE;
                        for (int run = 0; run < 2; run++) {
                            long from = System.nanoTime();
                            heard = engine.transcribe(clip.samples(), new Request(clip.language(), ""));
                            millis = Math.min(millis, millisSince(from));
                        }
                        int errors = WordErrorRate.errors(clip.reference(), heard);
                        int words = WordErrorRate.words(clip.reference()).size();
                        int[] total = clip.language().equals("pl") ? plErrors : enErrors;
                        total[0] += errors;
                        total[1] += words;
                        if (clip.name().endsWith("-long")) {
                            longAudio += clip.seconds();
                            longDecode += millis / 1000.0;
                        } else {
                            shortAudio += clip.seconds();
                            shortDecode += millis / 1000.0;
                        }
                        detail.append(String.format(Locale.ROOT, "| %s | %s | %.1f s | %d ms | %.3f | %.1f%% | %s |%n",
                                label(model), clip.name(), clip.seconds(), millis,
                                millis / 1000.0 / clip.seconds(), 100.0 * errors / words, heard));
                    }
                    summary.append(String.format(Locale.ROOT, "| %s | %.1f s | %s | %s | %s | %s | %d MB |%n",
                            label(model), loadMillis / 1000.0,
                            speed(shortAudio, shortDecode), speed(longAudio, longDecode),
                            percent(plErrors), percent(enErrors), memory.peakMegabytes()));

                    if (engine instanceof WhisperCppEngine whisper && Boolean.getBoolean("viskly.bench.floors")) {
                        floors.append(audioContextFloors(model, whisper, clips));
                    }
                } finally {
                    engine.close();
                }
            }
        }

        String report = "## Models\n\n" + summary + "\n## Audio-context floor on short recordings\n\n"
                + floors + "\n## Every clip\n\n" + detail;
        System.out.println(report);
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target/model-benchmark.md"), report);
    }

    /**
     * How small the encoder context may get, with the same floor forced on every length
     * so that what it costs the longer ones shows. By length of recording: one or two words
     * padded with silence to the 1.1 s the session pads them to, sentences of two to three
     * seconds, and the ordinary sentences. 1500 is no trimming at all. The time is the
     * median, which is what a floor costs or saves on a typical dictation.
     */
    private static String audioContextFloors(InstalledModel model, WhisperCppEngine engine, List<Clip> clips) {
        int[] floors = {128, 256, 384, 512, 640, 768, 1024, 1500};
        List<List<Clip>> groups = List.of(
                clips.stream().filter(clip -> clip.name().startsWith("short-")).toList(),
                clips.stream().filter(clip -> clip.name().startsWith("mid-")).toList(),
                clips.stream().filter(clip -> !clip.isShort() && !clip.name().endsWith("-long")).toList());
        StringBuilder table = new StringBuilder("### " + label(model) + """


                | Floor | Words, 1.1 s | Median | Slowest | 2 to 3 s | Median | 3 to 12 s | Median | Wrong |
                |---|---|---|---|---|---|---|---|---|
                """);
        for (int floor : floors) {
            engine.floorForEveryLength(floor);
            table.append("| ").append(floor);
            List<String> wrong = new ArrayList<>();
            for (List<Clip> group : groups) {
                boolean sentences = group == groups.get(2);
                List<Long> times = new ArrayList<>();
                int right = 0;
                // Three rounds: whisper.cpp falls back to sampling when a decode looks
                // bad, so a clip on the edge comes out differently from call to call.
                for (int round = 0; round < 3; round++) {
                    for (Clip clip : group) {
                        float[] padded = clip.samples().length >= PADDED_SAMPLES
                                ? clip.samples() : Arrays.copyOf(clip.samples(), PADDED_SAMPLES);
                        long from = System.nanoTime();
                        String heard = engine.transcribe(padded, new Request(clip.language(), ""));
                        times.add(millisSince(from));
                        // "OK" for "Okay" is a spelling, not a mishearing.
                        int errors = WordErrorRate.errors(clip.reference(), heard.replaceAll("(?i)\\bok\\b", "okay"));
                        if (sentences) {
                            // Whole sentences are never word-perfect; what a floor must
                            // not do is make them worse, so the errors are added up.
                            right += errors;
                        } else if (errors == 0) {
                            right++;
                        } else {
                            wrong.add(clip.reference() + " → " + (heard.length() > 40 ? heard.substring(0, 40) + "…" : heard));
                        }
                    }
                }
                times.sort(null);
                int runs = times.size();
                table.append(sentences
                        ? String.format(Locale.ROOT, " | %d word errors | %d ms", right, times.get(runs / 2))
                        : String.format(Locale.ROOT, " | %d of %d | %d ms", right, runs, times.get(runs / 2)));
                if (group == groups.get(0)) {
                    table.append(String.format(Locale.ROOT, " | %d ms", times.get(runs - 1)));
                }
            }
            table.append(" | ").append(String.join("; ", wrong.stream().distinct().toList())).append(" |\n");
        }
        engine.floorForEveryLength(-1);
        return table.append('\n').toString();
    }

    /** The catalogue id, or the file name of a ggml file that is in the folder without one. */
    private static String label(InstalledModel model) {
        return model.custom() ? model.name() : model.id();
    }

    private static String speed(double audioSeconds, double decodeSeconds) {
        return audioSeconds == 0 ? "n/a"
                : String.format(Locale.ROOT, "%.0fx (RTF %.3f)", audioSeconds / decodeSeconds, decodeSeconds / audioSeconds);
    }

    private static String percent(int[] errorsAndWords) {
        return errorsAndWords[1] == 0 ? "n/a"
                : String.format(Locale.ROOT, "%.1f%%", 100.0 * errorsAndWords[0] / errorsAndWords[1]);
    }

    private static long millisSince(long nanos) {
        return (System.nanoTime() - nanos) / 1_000_000;
    }

    // ------------------------------------------------------------------ recordings

    private static List<Clip> clips(Path dir) throws IOException {
        List<Clip> clips = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path wav : files.filter(file -> file.toString().endsWith(".wav")).sorted().toList()) {
                String name = wav.getFileName().toString().replace(".wav", "");
                String reference = Files.readString(wav.resolveSibling(name + ".txt")).strip();
                String language = name.replaceFirst("^(short|mid)-", "").substring(0, 2);
                clips.add(new Clip(name, language, readWav(wav), reference));
            }
        }
        return clips;
    }

    /** 16-bit mono PCM, which is what the generator script writes. */
    static float[] readWav(Path file) throws IOException {
        ByteBuffer bytes = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN);
        int position = 12;
        while (position + 8 <= bytes.limit()) {
            int id = bytes.getInt(position);
            int size = bytes.getInt(position + 4);
            if (id == 0x61746164) { // "data"
                int count = Math.min(size, bytes.limit() - position - 8) / 2;
                float[] samples = new float[count];
                for (int i = 0; i < count; i++) {
                    samples[i] = bytes.getShort(position + 8 + 2 * i) / 32768f;
                }
                return samples;
            }
            position += 8 + size + (size & 1);
        }
        throw new IOException("No data chunk in " + file);
    }

    // ------------------------------------------------------------------ memory

    /**
     * The highest memory footprint of this process while it is open, sampled every 20 ms.
     * The footprint is what Activity Monitor shows as Memory; unlike the resident size it
     * includes what Metal holds for the process. It is the whole JVM, so about 150 MB of
     * it is not the model, and the models are measured one after another in one process:
     * what an earlier one did not give back is counted against the next.
     */
    private static final class Memory implements AutoCloseable {
        private static final int RUSAGE_INFO_V2 = 2;
        private static final long PHYS_FOOTPRINT = 72; // offset in struct rusage_info_v2

        private final AtomicLong peak = new AtomicLong();
        private final AtomicBoolean open = new AtomicBoolean(true);
        private final Thread sampler;

        Memory() {
            Linker linker = Linker.nativeLinker();
            MethodHandle rusage = linker.downcallHandle(
                    linker.defaultLookup().find("proc_pid_rusage").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            int pid = (int) ProcessHandle.current().pid();
            sampler = Thread.ofPlatform().daemon().name("viskly-bench-memory").start(() -> {
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment info = arena.allocate(512);
                    while (open.get()) {
                        if ((int) rusage.invoke(pid, RUSAGE_INFO_V2, info) == 0) {
                            peak.accumulateAndGet(info.get(ValueLayout.JAVA_LONG, PHYS_FOOTPRINT), Math::max);
                        }
                        Thread.sleep(20);
                    }
                } catch (Throwable e) {
                    // no memory column, then; the rest of the table is still good
                }
            });
        }

        long peakMegabytes() {
            return peak.get() / 1_000_000;
        }

        @Override
        public void close() throws InterruptedException {
            open.set(false);
            sampler.join();
        }
    }
}
