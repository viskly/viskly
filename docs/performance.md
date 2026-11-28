# Performance

Where the time and the memory of the running application go, what was changed because of
it, and what was left alone on purpose. The models themselves, their accuracy and their
speed against each other, are in [models.md](models.md).

## How this was measured

Apple M2 Max (8 performance and 4 efficiency cores), 32 GB, macOS 27.0, JDK 25.0.4.1, on
28 November 2026. whisper.cpp from the whisper-jni 1.7.1 jar with Metal, sherpa-onnx 2.0.3.

**Not by running Viskly.** The application listens for the shortcut and records whoever is
at the keyboard, so it cannot be started for a measurement on a machine somebody is working
at. `PerfProbe` in the tests builds the dictation path instead: the real settings,
dictionary, snippets, pipeline, history, model store, engine, session and its three
listeners, wired by Spring, with stand-ins for the shortcut, the microphone and the paste.
Each figure comes from a JVM of its own, started with the options the bundle had when this
was measured, which is before the change under Memory below. What that leaves out: Spring Boot's own start (configuration, logging), AWT, the tray icon, the
indicator, the settings window, opening the input device, and the pasteboard. So the
startup figures are a lower bound for the real ones, and the memory figures are short by
whatever AWT and the 19 MB recording buffer add.

```bash
./scripts/make-bench-audio.sh /tmp/bench-audio
./scripts/perf.sh ~/.viskly/models /tmp/bench-audio startup    # or memory, latency, threads
VISKLY_PERF_JAVA_OPTS="-XX:TieredStopAtLevel=1" ./scripts/perf.sh ... memory   # one more option
VISKLY_PERF_HEAP_OPTS="" ./scripts/perf.sh ... memory     # the JVM's default heap, as before
```

**The Mac was very busy, and that limits what the times can say.** Other builds and a
browser were running throughout. The load average was between 27 and 440 on 12 cores, the
swap file between 33 and 39 GB. Every time below is a median of repeated runs with the
fastest run beside it, and the load at that moment is given. The fastest run is the better
guide to what a machine at rest does; the median shows what this one did. Differences
smaller than the spread between runs are not reported as findings. Memory does not depend
on the load, with one caveat given where it applies.

## Startup

**Found: the model was loaded before the icon and the shortcut existed.** `SpeechEngine`
loaded its model in `afterPropertiesSet`, inside the refresh of the Spring context. The
tray icon is set up when the refresh ends and the shortcut when the application reports
ready, so both waited for the model, and for those seconds there was nothing on screen.

**Changed: the model loads on a thread of its own.** The context no longer waits for it.

Time from the start of the JVM, seven runs each, median (fastest):

| | Icon and shortcut possible | Dictation possible | Load average |
|---|---|---|---|
| No model, before | 1.2 s (0.9 s) | n/a | 43 |
| No model, after | 2.4 s (0.9 s) | n/a | 247 |
| large-v3-turbo, before | 2.9 s (2.5 s) | 2.9 s (2.5 s) | 44 |
| large-v3-turbo, after | 1.9 s (0.9 s) | 3.0 s (1.8 s) | 339 |
| Parakeet, before | 14.8 s (6.9 s) | 14.8 s (6.9 s) | 80 |
| Parakeet, after | 1.2 s (0.9 s) | 9.0 s (3.8 s) | 412 |

The "after" runs happened under a load several times that of the "before" runs, which is
why the medians of the no-model rows went the wrong way; the fastest runs, 0.9 s in all
three "after" rows and in the no-model row before, are the comparison that holds. The
interface no longer pays for the model: 2.5 s became 0.9 s with large-v3-turbo and 6.9 s
became 0.9 s with Parakeet. The moment a dictation can be taken did not move, and was not
meant to. The load of the model alone took 1.0 to 5.1 s for large-v3-turbo and 3.0 to 27 s
for Parakeet in these runs; models.md has 0.8 s and 2.6 s from a quieter hour.

While the model loads:

- `SpeechEngine.isStarting()` is true and `isReady()` false. A press of the shortcut is
  refused exactly as it is with no model at all, so nothing is recorded that could end up
  with no model to go to. "Loading", not "missing", is what the interface should say then.
- `SpeechEngine.onChange(Runnable)` tells a listener when the load is over.
- Quitting waits for the load and frees what it loaded. A load that has not begun when the
  application quits does not begin.

The thread is a platform thread, `viskly-model-load`. The load is one native call that
lasts seconds; a virtual thread would be pinned to its carrier for all of it and gain
nothing, and a platform thread gets the stack the bundle sets with `-Xss4m` and a name in a
crash report.

## Memory

The footprint of the process (what Activity Monitor calls Memory), each model in a process
of its own, with the options the bundle had until now. "Idle" is two seconds after the
model loaded; "after 20" is five seconds after twenty dictations of 3 to 43 seconds.

| Model | Idle | After 20 dictations |
|---|---|---|
| No model | 96 MB | n/a |
| Whisper base | 210 MB | 296 MB |
| Whisper small | 391 MB | 470 MB |
| Moonshine base | 385 to 441 MB | 401 to 508 MB |
| Whisper large-v3-turbo | 747 MB | 860 MB |
| Parakeet TDT 0.6B v3 | 1050 MB | 1381 MB |

The figures in models.md are higher because they are peaks while decoding the whole
benchmark. The caveat: with the Mac deep in swap, macOS compresses and pages out memory
that is not being touched, and the footprint of the two sherpa-onnx models moved by 50 MB
and more between identical runs. The Whisper figures were steady.

**Found: the Java heap was sized for a server.** The memory this application needs is the
model, which is native. The Java side held 15 to 50 MB of live objects in every run. Left
to its defaults on a 32 GB Mac, the JVM starts with a 512 MB heap under G1.

**Changed: `-XX:+UseSerialGC -Xms16m` in the bundle** (`scripts/build-app.sh`).

| | Shipped until now | Serial, 16 MB initial heap | With C1 only as well |
|---|---|---|---|
| No model (the JVM's own share) | 96, 96, 97, 96 MB | 66, 69, 64 MB | 56 MB |
| large-v3-turbo, idle | 747 MB | 714 MB | 704 MB |
| large-v3-turbo, after 20 | 860 MB | 831 MB | 798 MB |
| base, idle | 210 MB | 176 MB | 167 MB |
| base, after 20 | 296 MB | 236 MB | 229 MB |

About 30 MB less at rest, a third of what the JVM itself takes, and 30 to 60 MB less after
use: a young generation sized for a 512 MB heap is dirtied by garbage before it is first
collected, and those pages stay. `-Xms` is where the heap starts, not a limit. A serial
collector pauses the application while it works; with a heap this small that is a few
milliseconds, and nothing here is sensitive to it. G1 with the same initial heap and
`-XX:G1PeriodicGCInterval=30000` was also tried and saved less (84 MB with no model, 732
and 841 MB with large-v3-turbo).

**Not changed: `-XX:TieredStopAtLevel=1`** (the last column, one run each). Another 10 to
30 MB, because the optimising compiler and its code cache go. It would also slow the Java
code that runs per sample in the microphone reader, which the probe does not exercise, so
it is left for someone who can measure the application itself.

**Not done: class data sharing for the application's classes.** The JDK's own archive is
in use already. An archive of Spring's and Viskly's classes needs the classes in plain
jars, where the bundle has one jar of nested jars, and a training run of the application
at build time. It would have to live inside the signed bundle: an archive in a folder the
user can write to would be a way to put classes into a process that holds the
Accessibility consent. The gain could not be measured on a machine this busy.

### Freeing the model when idle: considered, not built

Parakeet holds 1.05 to 1.4 GB for as long as the application runs, large-v3-turbo 0.75 to
0.86 GB. Freeing the model after some minutes without a dictation and loading it again at
the next press was considered and left out:

- **The cost lands on the dictation.** Loading takes 0.8 s for large-v3-turbo and 2.6 s
  for Parakeet on a quiet machine, and it took 3 to 27 s for Parakeet on this busy one,
  which is exactly when memory is short. That wait would come after the key is pressed,
  where every other choice in this application goes the other way.
- **macOS already does the cheap half.** Memory nobody touches is compressed and paged
  out under pressure. In these runs the resident size of an idle Parakeet process was
  519 MB of a 1381 MB footprint.
- **It cannot be done inside the engine alone.** A press while the model is away has to
  start a load and record meanwhile, where today `isReady()` false means the press is
  refused. That is the session's decision, and the setting would be a new field of the
  configuration record that every test constructs.

If it is built, it should be off by default and say "loading" on the indicator.

## From key release to paste

One recording dictated fifteen times, timed from the release of the shortcut to the text
being handed to the injector. "Session" is everything that is not the model: stopping the
recording, padding, the hop to the transcription thread, the text pipeline with a
dictionary, and whichever listeners ran before the paste. Median (fastest), with the load
average between 135 and 205:

| Model | Recording | Release to hand-over | Of which model | Session |
|---|---|---|---|---|
| large-v3-turbo | "Tak.", 0.6 s | 913 ms (804) | 898 ms (799) | 6 ms |
| large-v3-turbo | English, 3.4 s | 518 ms (302) | 507 ms (288) | 10 ms |
| large-v3-turbo | Polish, 4.3 s | 638 ms (493) | 636 ms (488) | 4 ms |
| large-v3-turbo | Polish, 11.8 s | 1317 ms (1062) | 1309 ms (1060) | 7 ms |
| Parakeet | "Tak.", 0.6 s | 296 ms (136) | 293 ms (126) | 9 ms |
| Parakeet | English, 3.4 s | 462 ms (301) | 457 ms (298) | 4 ms |
| Parakeet | Polish, 11.8 s | 2620 ms (1317) | 2608 ms (1306) | 11 ms |
| Moonshine | "Okay.", 0.7 s | 111 ms (62) | 97 ms (57) | 5 ms |
| Moonshine | English, 3.4 s | 220 ms (150) | 215 ms (147) | 2 ms |

- **The model is the latency.** Everything the application itself does between the key
  coming up and the hand-over takes 2 to 12 ms at the median, on a machine doing a great
  deal else. There is nothing to optimise in the session, the padding or the pipeline.
- **Then 40 ms more, fixed.** `MacTextInjector` waits `inject.settle-millis` between
  writing the pasteboard and sending Cmd+V, so that the target application does not paste
  the previous content. For a three-second dictation on large-v3-turbo that is about an
  eighth of the whole. It was not lowered: the value guards against a fault that only
  real applications show, and none could be driven from here. Restoring the previous
  clipboard happens later and delays nothing.
- **One word is the slowest thing to dictate with Whisper.** A recording under two seconds
  gets 768 frames of encoder context so that it is heard right (models.md, "The smallest
  audio context"), and so "Tak." takes longer than a four-second sentence. The table there
  has 640 frames also getting all 48 short phrases right in a fifth less time. Moving to
  640 would need that accuracy measurement repeated, which the state of the machine did
  not allow; it is the one latency change that looks worth a measurement.

## Threads

Decoding time of one sentence by number of threads, median (fastest) of fifteen decodes
over five rounds, the model loaded afresh for each round and the thread counts taking turns.
Load average 27 to 72.

| Model | Recording | 2 | 4 | 6 | 8 |
|---|---|---|---|---|---|
| large-v3-turbo | 4.3 s | 297 ms (230) | 427 ms (253) | 457 ms (233) | 407 ms (232) |
| large-v3-turbo | 11.8 s | 980 ms (853) | 999 ms (851) | 1009 ms (826) | 1114 ms (918) |
| Parakeet | 4.3 s | 482 ms (308) | 394 ms (278) | 339 ms (300) | 450 ms (207) |
| Parakeet | 11.8 s | 1316 ms (879) | 925 ms (747) | 878 ms (654) | 974 ms (571) |
| Moonshine | 3.4 s | 121 ms (91) | 135 ms (68) | 135 ms (86) | 228 ms (118) |
| Moonshine | 11.0 s | 446 ms (342) | 419 ms (245) | 461 ms (278) | 571 ms (396) |

- **whisper.cpp: the number of threads does not matter on Apple Silicon.** The fastest
  runs are within about 10% of each other from 2 to 8 threads at both lengths, and the medians
  differ by less than the runs do: Metal does the work. `viskly.threads: 0`, half the
  cores, is left as it is. It is the right default where there is no Metal to do the work,
  on Intel, which was not measured.
- **sherpa-onnx: four stays the cap.** Two threads are slower on the long recording (1316
  against 925 ms). Between four and six the medians are within the spread. At eight
  Moonshine is slower at both lengths and Parakeet no faster at the median, though its
  fastest runs suggest that a machine at rest would gain 10% to 25% on a long recording
  from six or eight. That is not enough, on this evidence, to take two more cores from an
  interface that has to stay smooth while a transcription runs.

## A failure met on the way

With the swap file at 36.7 of 37.9 GB, Metal began to refuse every command buffer
("failed with status 5", "Internal Error (00000206)"), for every Whisper model and in every
new process, for about twenty minutes. `whisper_full` then returns -6 within milliseconds.
The application answers that with no text, and the user is told the model heard nothing.
Nothing in the model or the recording is wrong, and nothing in the application can repair
it; what changed is that the log now says what -6 means and why it is likely to happen.
The sherpa-onnx models run on the processor and were not affected.

## End-to-end tests

`WiredDictationTest` runs with every build: 22 scenarios on the same wiring with a stand-in
model. `RealModelDictationTest` runs on request, with real models and the benchmark's
recordings:

```bash
mvn test -Dtest=RealModelDictationTest -Dsurefire.failIfNoSpecifiedTests=false \
    -Dviskly.e2e.models=$HOME/.viskly/models -Dviskly.e2e.audio=/tmp/bench-audio
```

On the date above, every dictation through the full path:

| Model | Polish, 8 sentences | English, 8 sentences | 43 s passage, Polish | 43 s passage, English | "Tak." and "Okay." |
|---|---|---|---|---|---|
| Whisper large-v3-turbo | 8 of 116 words wrong | 3 of 151 | 101 of 101 words back, 3.0% wrong | 148 of 148, 0.7% | both right |
| Whisper small | 18 of 116 | 4 of 151 | 101 of 101, 5.0% | 148 of 148, 2.0% | both right |
| Whisper base | 39 of 116 | 3 of 151 | 99 of 101, 12.9% | 148 of 148, 2.0% | both right |
| Parakeet TDT 0.6B v3 | 14 of 116 | 2 of 151 | 101 of 101, 6.9% | 148 of 148, 2.0% | not asserted |
| Moonshine base | not run | 3 of 151 | not run | 148 of 148, 2.0% | not asserted |

A dictionary rule fired on the real output of all five, and switching from large-v3-turbo
to Parakeet and back inside one process left each model transcribing correctly.
