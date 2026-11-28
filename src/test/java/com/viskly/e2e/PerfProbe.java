// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.e2e;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

import org.slf4j.LoggerFactory;

import com.viskly.asr.EngineProbes;
import com.viskly.asr.SherpaOnnxEngine;
import com.viskly.asr.SpeechEngine;
import com.viskly.asr.TranscriptionEngine;
import com.viskly.asr.TranscriptionEngine.Request;
import com.viskly.asr.WhisperCppEngine;
import com.viskly.config.VisklyProperties;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelCatalog;
import com.viskly.model.ModelStore;
import com.viskly.session.SessionEvents;
import com.viskly.settings.TestSettings;

/**
 * Measures the running application without running it: the figures in docs/performance.md
 * come from here. A developer tool, started by scripts/perf.sh, never by {@code mvn verify}.
 *
 * <p>The application itself cannot be started for a measurement on a machine somebody is
 * working at: it would listen to their shortcut and record them. So each probe builds the
 * dictation path of {@link DictationRig}, the real beans with stand-ins for the shortcut,
 * the microphone and the paste, in a JVM of its own and with a home folder of its own.
 * What that leaves out is said in the document: Spring Boot's own start, AWT, the tray,
 * the indicator, and opening the input device.
 *
 * <pre>
 * startup &lt;models&gt; &lt;id|none&gt;                      one line: JVM, context, model, ready
 * memory  &lt;models&gt; &lt;audio&gt; &lt;id&gt; &lt;dictations&gt;      footprint idle, and after dictating
 * latency &lt;models&gt; &lt;audio&gt; &lt;id&gt; &lt;clip&gt; &lt;runs&gt;     key release to paste, and where it went
 * threads &lt;models&gt; &lt;audio&gt; &lt;id&gt; &lt;rounds&gt; n,n,n    decoding time by number of threads
 * </pre>
 */
public final class PerfProbe {

    private PerfProbe() {
    }

    public static void main(String[] args) throws Exception {
        long mainAt = System.currentTimeMillis();
        // No Spring Boot here to set the levels from application.yml, and logback's own
        // default is to print everything, which would be most of what gets measured.
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).setLevel(Level.WARN);
        ((Logger) LoggerFactory.getLogger("com.viskly")).setLevel(
                Boolean.getBoolean("viskly.perf.verbose") ? Level.INFO : Level.WARN);

        Path models = Path.of(args[1]);
        switch (args[0]) {
            case "startup" -> startup(mainAt, models, args[2]);
            case "memory" -> memory(models, Path.of(args[2]), args[3], Integer.parseInt(args[4]));
            case "latency" -> latency(models, Path.of(args[2]), args[3], args[4], Integer.parseInt(args[5]));
            case "threads" -> threads(models, Path.of(args[2]), args[3], Integer.parseInt(args[4]), args[5]);
            default -> throw new IllegalArgumentException(args[0]);
        }
        // The JNI libraries leave non-daemon threads behind; a probe is over when it says so.
        System.exit(0);
    }

    // ------------------------------------------------------------------ startup

    /**
     * From the start of the JVM to the point where the tray icon and the shortcut would
     * exist (the context is up and has said so), and to the point where a dictation would
     * be taken (a model is in memory).
     */
    private static void startup(long mainAt, Path models, String id) throws IOException {
        long jvmAt = ManagementFactory.getRuntimeMXBean().getStartTime();
        Path home = home(id);
        AtomicLong loadMillis = new AtomicLong(-1);
        try (DictationRig rig = new DictationRig(home, props(models, 0), timed(props(models, 0), loadMillis))) {
            long upAt = System.currentTimeMillis();
            boolean expectModel = !id.equals("none");
            if (expectModel) {
                DictationRig.await("the model", () -> !rig.speech.isStarting() && rig.speech.isReady());
            }
            long readyAt = System.currentTimeMillis();
            System.out.printf(Locale.ROOT,
                    "startup model=%s jvm=%d context=%d up=%d modelLoad=%d ready=%d footprintMB=%d%n",
                    id, mainAt - jvmAt, upAt - mainAt, upAt - jvmAt, loadMillis.get(),
                    expectModel ? readyAt - jvmAt : -1, footprintMegabytes());
        }
    }

    // ------------------------------------------------------------------ memory

    /** The footprint of a process that holds one model and waits, and after it has worked. */
    private static void memory(Path models, Path audio, String id, int dictations) throws Exception {
        Path home = home(id);
        long empty = footprintMegabytes();
        try (DictationRig rig = new DictationRig(home, props(models, 0), null)) {
            long context = footprintMegabytes();
            boolean expectModel = !id.equals("none");
            if (expectModel) {
                DictationRig.await("the model", () -> !rig.speech.isStarting() && rig.speech.isReady());
            }
            DictationRig.sleep(2000);
            long loaded = footprintMegabytes();
            long afterOne = -1;
            long afterMany = -1;
            long peak = loaded;
            int heard = 0;
            if (expectModel && dictations > 0) {
                String language = id.startsWith("moonshine") ? "en" : "pl";
                rig.settings.language(language);
                rig.settings.handsFreeEnabled(false);
                List<float[]> clips = new ArrayList<>();
                for (String name : List.of("-05", "-08", "-01", "-long")) {
                    clips.add(EngineProbes.readWav(audio.resolve(language + name + ".wav")));
                }
                for (int i = 0; i < dictations; i++) {
                    int pasted = rig.injector.inserted.size();
                    rig.dictate(clips.get(i % clips.size()));
                    heard += rig.injector.inserted.size() - pasted;
                    peak = Math.max(peak, footprintMegabytes());
                    if (i == 0) {
                        afterOne = footprintMegabytes();
                    }
                }
                DictationRig.sleep(5000);
                afterMany = footprintMegabytes();
            }
            Runtime runtime = Runtime.getRuntime();
            System.out.printf(Locale.ROOT,
                    "memory model=%s jvmMB=%d contextMB=%d loadedIdleMB=%d afterOneMB=%d after%dIdleMB=%d "
                            + "transcribed=%d peakSeenMB=%d heapUsedMB=%d heapCommittedMB=%d rssMB=%d%n",
                    id, empty, context, loaded, afterOne, dictations, afterMany, heard, peak,
                    (runtime.totalMemory() - runtime.freeMemory()) >> 20, runtime.totalMemory() >> 20,
                    residentMegabytes());
        }
    }

    // ------------------------------------------------------------------ latency

    /**
     * One clip dictated again and again: the time from the key coming up to the text being
     * handed to the injector, and how much of it was the model. What remains is the
     * session's own work: stopping the recording, padding, the thread hop, the text
     * pipeline and the listeners that run before the paste.
     */
    private static void latency(Path models, Path audio, String id, String clip, int runs) throws Exception {
        Path home = home(id);
        float[] samples = EngineProbes.readWav(audio.resolve(clip + ".wav"));
        try (DictationRig rig = new DictationRig(home, props(models, 0), null)) {
            DictationRig.await("the model", () -> !rig.speech.isStarting() && rig.speech.isReady());
            rig.settings.language(clip.replaceFirst("^(short|mid)-", "").substring(0, 2));
            rig.settings.handsFreeEnabled(false);
            rig.dictionary.add("", "Viskly");
            rig.dictate(samples); // the first call pays for what no later one does
            if (rig.injector.inserted.isEmpty()) {
                throw new IllegalStateException(id + " heard nothing in " + clip
                        + "; run with -Dviskly.perf.verbose=true to see why");
            }

            List<Long> total = new ArrayList<>();
            List<Long> model = new ArrayList<>();
            List<Long> rest = new ArrayList<>();
            for (int i = 0; i < runs; i++) {
                rig.events.clear();
                rig.microphone.willReturn(samples);
                rig.hotkey.press();
                int outcomes = rig.events.outcomes();
                int pasted = rig.injector.inserted.size();
                long released = System.nanoTime();
                rig.hotkey.release();
                DictationRig.await("the paste", () -> rig.injector.inserted.size() > pasted
                        || rig.events.outcomes() > outcomes);
                long micros = (System.nanoTime() - released) / 1000;
                rig.awaitOutcome(outcomes);
                List<SessionEvents.TranscriptReady> ready = rig.events.of(SessionEvents.TranscriptReady.class);
                if (ready.isEmpty()) {
                    continue;
                }
                total.add(micros / 1000);
                model.add((long) ready.getFirst().asrMillis());
                rest.add(micros / 1000 - ready.getFirst().asrMillis());
            }
            System.out.printf(Locale.ROOT,
                    "latency model=%s clip=%s audio=%.1fs runs=%d releaseToPaste=%s model=%s rest=%s%n",
                    id, clip, samples.length / 16000.0, total.size(), spread(total), spread(model), spread(rest));
        }
    }

    // ------------------------------------------------------------------ threads

    /**
     * Decoding time of a short and a long sentence by number of threads. The engine is
     * loaded afresh for every figure and the thread counts take turns, round after round,
     * so that whatever else the machine is doing falls on all of them alike.
     */
    private static void threads(Path models, Path audio, String id, int rounds, String counts) throws Exception {
        Path home = home(id);
        ModelStore store = new ModelStore(models, TestSettings.in(home, models.resolve(ModelStore.FILE)),
                ModelCatalog.all());
        InstalledModel model = store.installed(id).orElseThrow();
        String language = id.startsWith("moonshine") ? "en" : "pl";
        float[] brief = EngineProbes.readWav(audio.resolve(language + "-05.wav"));
        float[] longer = EngineProbes.readWav(audio.resolve(language + "-08.wav"));
        List<Integer> each = Stream.of(counts.split(",")).map(Integer::valueOf).toList();
        List<List<Long>> briefMillis = new ArrayList<>();
        List<List<Long>> longerMillis = new ArrayList<>();
        each.forEach(count -> {
            briefMillis.add(new ArrayList<>());
            longerMillis.add(new ArrayList<>());
        });
        for (int round = 0; round < rounds; round++) {
            for (int i = 0; i < each.size(); i++) {
                int count = each.get(i);
                TranscriptionEngine engine = switch (model.runtime()) {
                    case WHISPER_CPP -> WhisperCppEngine.load(model.location(), props(models, count));
                    case SHERPA_ONNX -> EngineProbes.sherpa(model, count);
                };
                try {
                    Request request = new Request(language, "");
                    engine.transcribe(new float[2 * 16_000], request);
                    if (engine.transcribe(brief, request).isBlank()) {
                        // An engine that fails answers with nothing, and at once: without
                        // this, a graphics chip refusing the work reads as a model that
                        // decodes four seconds of speech in four milliseconds.
                        throw new IllegalStateException(id + " heard nothing in a recording of speech; "
                                + "run with -Dviskly.perf.verbose=true to see why");
                    }
                    for (int repeat = 0; repeat < 3; repeat++) {
                        long from = System.nanoTime();
                        engine.transcribe(brief, request);
                        briefMillis.get(i).add((System.nanoTime() - from) / 1_000_000);
                        from = System.nanoTime();
                        engine.transcribe(longer, request);
                        longerMillis.get(i).add((System.nanoTime() - from) / 1_000_000);
                    }
                } finally {
                    engine.close();
                }
            }
        }
        for (int i = 0; i < each.size(); i++) {
            System.out.printf(Locale.ROOT, "threads model=%s n=%d clip=%.1fs %s clip=%.1fs %s%n",
                    id, each.get(i), brief.length / 16000.0, spread(briefMillis.get(i)),
                    longer.length / 16000.0, spread(longerMillis.get(i)));
        }
    }

    // ------------------------------------------------------------------ shared

    /** The shipped configuration, with the model folder and thread count of the probe. */
    private static VisklyProperties props(Path models, int threads) {
        return new VisklyProperties(models.resolve(ModelStore.FILE), "pl", threads,
                new VisklyProperties.Hotkey("RIGHT_COMMAND"),
                new VisklyProperties.Audio(16_000, 300, 300),
                new VisklyProperties.Inject(true, 40, 200),
                new VisklyProperties.Ui(40),
                new VisklyProperties.Asr(true, 96, Boolean.getBoolean("viskly.perf.verbose")));
    }

    /** The application's own way of loading a model, with a stopwatch around it. */
    private static SpeechEngine.Loader timed(VisklyProperties props, AtomicLong millis) {
        return model -> {
            long from = System.nanoTime();
            try {
                return switch (model.runtime()) {
                    case WHISPER_CPP -> WhisperCppEngine.load(model.location(), props);
                    case SHERPA_ONNX -> SherpaOnnxEngine.load(model, props.effectiveThreads());
                };
            } finally {
                millis.set((System.nanoTime() - from) / 1_000_000);
            }
        };
    }

    /**
     * A home folder for this run alone, whose settings name the model asked for. "none"
     * names one that is not there, which is how a fresh install starts.
     */
    private static Path home(String id) throws IOException {
        Path home = Files.createTempDirectory("viskly-perf");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> delete(home)));
        Files.createDirectories(home.resolve(".viskly"));
        String settings = id.equals("none")
                ? "model.path=" + home.resolve("no-such-model.bin") + "\n"
                : "model.id=" + id + "\n";
        Files.writeString(home.resolve(".viskly").resolve("config.properties"), settings);
        return home;
    }

    private static void delete(Path dir) {
        try (Stream<Path> files = Files.walk(dir)) {
            files.sorted(Comparator.reverseOrder()).forEach(file -> file.toFile().delete());
        } catch (IOException e) {
            // a temporary folder left behind is not worth a stack trace
        }
    }

    /** Median, with the fastest and the slowest: one figure hides what a busy machine does. */
    private static String spread(List<Long> millis) {
        if (millis.isEmpty()) {
            return "n/a";
        }
        List<Long> sorted = millis.stream().sorted().toList();
        return String.format(Locale.ROOT, "median=%dms min=%dms max=%dms n=%d",
                sorted.get(sorted.size() / 2), sorted.getFirst(), sorted.getLast(), sorted.size());
    }

    /**
     * What Activity Monitor shows as Memory. Unlike the resident size it includes what
     * Metal holds for the process, which is most of a whisper.cpp model.
     */
    private static long footprintMegabytes() {
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            MethodHandle rusage = linker.downcallHandle(
                    linker.defaultLookup().find("proc_pid_rusage").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            MemorySegment info = arena.allocate(512);
            int rusageInfoV2 = 2;
            long physFootprint = 72; // offset in struct rusage_info_v2
            if ((int) rusage.invoke((int) ProcessHandle.current().pid(), rusageInfoV2, info) != 0) {
                return -1;
            }
            return info.get(ValueLayout.JAVA_LONG, physFootprint) / 1_000_000;
        } catch (Throwable e) {
            return -1;
        }
    }

    private static long residentMegabytes() {
        try {
            Process ps = new ProcessBuilder("ps", "-o", "rss=", "-p",
                    String.valueOf(ProcessHandle.current().pid())).start();
            String kilobytes = new String(ps.getInputStream().readAllBytes()).strip();
            return Long.parseLong(kilobytes) / 1000;
        } catch (IOException | NumberFormatException e) {
            return -1;
        }
    }
}
