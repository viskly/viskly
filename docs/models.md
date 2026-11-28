# Models

Which speech models Viskly can run, how they compare on this hardware, and what it takes to
add another.

## Which one to pick

The Models section of the settings lists the models below. Each is downloaded on request, from a pinned address
and checked against a SHA-256, and switching between installed ones takes a few seconds and
no restart.

| Model | Runtime | Languages | Download | Memory in use | Pick it when |
|---|---|---|---|---|---|
| **Whisper large-v3-turbo** (q5_0) | whisper.cpp | 99, including Polish | 574 MB | 0.9 GB | **The default.** Close to the full model in Polish at twice its speed, and fast on Apple Silicon because the graphics chip does the work. |
| Whisper large-v3 (q5_0) | whisper.cpp | 99, including Polish | 1.08 GB | 1.7 GB | The full model that turbo was distilled from. The most accurate here, at about half the speed and twice the memory. Worth it on difficult audio (accents, noise). |
| Whisper small (q5_1) | whisper.cpp | 99, including Polish | 190 MB | 0.6 GB | Disk or memory is short. English stays good; Polish loses endings and names. |
| Whisper base (q5_1) | whisper.cpp | 99, including Polish | 60 MB | 0.4 GB | Short English only. Polish is not worth reading. |
| Parakeet TDT 0.6B v3 (int8) | sherpa-onnx | 25 European, including Polish | 671 MB | 1.7 GB | You switch languages while dictating (it works out the language by itself), or whisper.cpp is slow on your Mac: it runs on the processor alone. About twice the word errors of large-v3-turbo in Polish. |
| Moonshine base (quantized) | sherpa-onnx | English | 141 MB | 0.6 GB | Dictating in English only, on any Mac. Small and quick. |

Two things the table cannot show:

- **The vocabulary hint and the language setting reach whisper.cpp only.** Parakeet and
  Moonshine take neither: Parakeet detects the language from the audio, Moonshine knows
  only English. A list of names that keeps a Whisper model from misspelling them does
  nothing for the other two.
- **Parakeet's weights are CC-BY-4.0**, not MIT like the rest. That asks for attribution,
  which THIRD-PARTY-NOTICES.md gives; it places no limit on what is dictated with it.

## Measured

Apple M2 Max (12 cores), 32 GB, macOS 27.0 (26A428), JDK 25.0.4.1, on 28 November 2026.
whisper.cpp from the whisper-jni 1.7.1 jar with Metal; sherpa-onnx 2.0.3 on four threads;
whisper.cpp on six. `trim-audio-context` on, as shipped.

**The Mac was not idle.** Other builds were running on it throughout, with a load average
between 27 and 49 on 12 cores. The speeds are therefore lower than this machine gives when
left alone, and they moved by a third between one run and the next; read them as an order,
not as figures. The error rates and the memory do not depend on it.

| Model | Load | Speed, 3 to 12 s | Speed, 43 s | WER Polish | WER English | Peak memory |
|---|---|---|---|---|---|---|
| Whisper large-v3-turbo | 0.8 s | 13x | 11x | 5.1% | 1.3% | 884 MB |
| Whisper large-v3 | 1.3 s | 6x | 5x | 4.6% | 1.7% | 1726 MB |
| Whisper small | 0.4 s | 29x | 20x | 10.6% | 2.3% | 558 MB |
| Whisper base | 0.6 s | 57x | 47x | 24.0% | 2.0% | 375 MB |
| Parakeet TDT 0.6B v3 | 2.6 s | 16x | 18x | 9.7% | 1.7% | 1725 MB |
| Moonshine base | 1.0 s | 35x | 38x | not run | 2.0% | 598 MB |

How to read it:

- **This is synthetic speech.** The recordings are macOS text-to-speech (the voices Zosia
  and Samantha): no accent, no hesitation, no room, no microphone, no noise. It ranks the
  models against each other on clean speech. It says little about how any of them copes
  with a person, and the error rates of real dictation will be higher for all of them.
- **Speed** is audio time over decoding time, so 20x means a 10-second dictation takes half
  a second. The first call after loading is left out; it pays for start-up work no later
  call does. Each clip is decoded twice and the faster run counts.
- **WER** is the word error rate against the text that was spoken: 8 sentences and one
  43-second passage per language, 217 words of Polish and 298 of English, with names, numbers and, in Polish, every diacritic.
  Case and punctuation are ignored; a wrong letter in a word is a wrong word; numbers are
  compared as written, so "fourteen" for "14" counts against a model that was otherwise
  right. `WordErrorRate` in the tests has the rules.
- **Peak memory** is the footprint of the whole process (what Activity Monitor calls
  Memory) while that model was loaded and working, each model in a process of its own.
  About 150 MB of it is the Java runtime.
- **Load** is from a warm disk cache. The first load after a restart of the Mac reads the
  file from disk and takes several seconds longer.

What it shows, with that in mind:

- **In English every model is within a few words of every other.** One word is a third of
  a percent here, and most of what is counted is spelling: "Dr." for "Doctor", "$1,350" for
  "1350 dollars". Nothing in this set separates them; a real voice might.
- **In Polish they come apart.** large-v3 and large-v3-turbo miss about one word in twenty,
  mostly in the pangram ("Zażółć gęślą jaźń") and in numbers written out; Parakeet and
  small miss one in ten, with wrong endings ("wróciłem" for "wróciłam") and letters dropped
  from names; base misses one in four and runs words together.
- **The Whisper figures move from run to run.** whisper.cpp falls back to sampling when a
  decode looks poor, so the same clip can come out differently. Across three runs of this
  set large-v3-turbo scored 5.1% to 5.5% in Polish and large-v3 3.7% to 4.6%. Parakeet and
  Moonshine gave the same text every time.
- **Parakeet is as fast as large-v3-turbo without using the graphics chip.** On a Mac whose
  graphics chip is weak or busy, or on Intel, that gap should widen in its favour. Neither
  was measured.
- **Past 30 seconds nothing is lost.** The 43-second passages came back whole from every
  model, at the same error rate as the short sentences or better.

Startup time, memory at rest, the time from key release to paste and the effect of the
number of threads are measured separately, on the application's own dictation path, in
[performance.md](performance.md).

### Running it yourself

```bash
./scripts/make-bench-audio.sh /tmp/bench-audio      # needs the voices Zosia and Samantha
mvn test -Dtest=ModelBenchmark -Dsurefire.failIfNoSpecifiedTests=false \
    -Dviskly.bench.models=$HOME/.viskly/models -Dviskly.bench.audio=/tmp/bench-audio
```

It measures every catalogue model found in that folder and any other ggml file in it,
reads them only, and writes the
tables to `target/model-benchmark.md`, with what each model heard for every clip.
`-Dviskly.bench.only=<id>,<id>` narrows it, and one model per run is what gives each its
own memory figure. Without `viskly.bench.models` the test is skipped, which is why `mvn
verify` does not need gigabytes of models. Add your own recordings to the audio folder as
`pl-<name>.wav` or `en-<name>.wav` (16 kHz, mono, 16-bit) with the text in a `.txt` of the
same name: a few minutes of your own voice says more than this table.

## Two runtimes

A model is run by one of two native libraries, and `TranscriptionEngine` has one
implementation for each. `SpeechEngine` holds whichever is in use; nothing else in the
application knows there are two.

### whisper.cpp, through whisper-jni 1.7.1

A JNI wrapper around a pinned copy of whisper.cpp (submodule at `ebca09a3`, which is
whisper.cpp v1.7.1 of October 2024). Two consequences:

**Only ggml `.bin` files work.** Not safetensors, not ONNX, not Core ML packages, not
GGUF from another project.

**Metal is on. The Neural Engine is not.** This distinction is the important one, and it
is easy to get wrong, because whisper-jni's `CMakeLists.txt` forwards no GPU flag at all:
only `GGML_AVX`, `GGML_AVX2`, `GGML_FMA`, `GGML_F16C`, `GGML_STATIC` and `GGML_NATIVE`. An
absent flag does not mean a disabled backend here: whisper.cpp turns it on itself. The
chain:

1. That release's `ggml/CMakeLists.txt` has `if (APPLE) set(GGML_METAL_DEFAULT ON)`, and
   `option(GGML_METAL ... ${GGML_METAL_DEFAULT})`. Metal is on by default.
2. ggml is not yet split into per-backend libraries at this version. `ggml-metal.m` goes
   into `GGML_SOURCES_METAL`, which goes straight into `add_library(ggml ...)`, so Metal
   lives *inside* `libggml.dylib`, the file `build-natives.sh` puts into the bundle.
3. `GGML_METAL_EMBED_LIBRARY` defaults to `${GGML_METAL}`, so the shaders are embedded in
   the binary and no `.metal` file has to ship beside it.
4. `whisper_context_default_params()` sets `use_gpu = true`, whisper-jni's
   `WhisperContextParams` has `useGPU = true`, and `WhisperCppEngine` calls
   `whisper.init(path)`, which takes those defaults.

What is absent is `WHISPER_COREML`. It appears nowhere in this build, so the encoder does
**not** use the Apple Neural Engine.

Confirming it takes a minute in a development run (`mvn spring-boot:run`), where
`application.yml` can be edited:

```yaml
viskly:
  asr:
    verbose-model-log: true
```

whisper.cpp's own log then goes to `~/.viskly/viskly.log`, prefixed `whisper.cpp:`. Its
system line should read `METAL = 1`. If it somehow reads `0`, CPU against GPU dwarfs any
choice of model.

**Recordings longer than 30 seconds** are not cut short. The encoder context is trimmed to
the length of the recording (see below) only up to the model's own 1500 frames; past about
28 seconds whisper.cpp gets the full context and walks the audio in 30-second windows, as
it does by default. The 43-second passages in the table above go down that path.

### sherpa-onnx 2.0.3, with ONNX Runtime 1.28.2

The second runtime, for models whisper.cpp cannot load. It reads ONNX files and runs them
on the processor.

- **The processor, not Core ML.** The Core ML provider was measured with Parakeet on the
  same M2 Max before this was written: slower, and 3.5 GB of resident memory against
  1.3 GB.
- **At most four threads**, however many the configuration asks for. Four is what it was
  measured with, and the interface has to stay smooth while a transcription runs.
- **Long recordings are cut into pieces of 15 to about 20 seconds**, at the quietest point near
  each boundary, and the texts joined. The publishers of the Parakeet export measured why:
  three minutes decoded whole came out with 66% word errors and 1.6 GB of extra memory,
  against 15% and 142 MB in pieces. A cut can land between two clauses, and the model then
  ends the first with a full stop where the speaker made a comma. `AudioChunker` is the
  function; whisper.cpp does its own windowing and does not use it.
- **Very quiet recordings are amplified first.** The feature extraction in sherpa-onnx
  loses quiet input (k2-fsa/sherpa-onnx issue 4024). A recording that peaks below a tenth
  of full scale is scaled to peak at half; anything louder is passed on untouched.
- **The libraries are upstream's binaries.** whisper.cpp is rebuilt from pinned source for
  a release (`build-natives.sh`); sherpa-onnx and the ONNX Runtime inside it are not. They
  are the jars from the sherpa-onnx GitHub release, each pinned by SHA-256 in `pom.xml`,
  and `build-app.sh` signs the two libraries in them again so they load under library
  validation. See DEVELOPMENT.md.

## The smallest audio context

Whisper's encoder takes 30 seconds of audio whatever the recording, and `audioCtx` trims
that to what was recorded, which is where the speed on short dictations comes from.
Trimmed all the way down to a one-second recording it stops working: at about 150 frames
of the model's 1500, short words come back as other words, or as the same word repeated
until the decoder gives up, seconds later.

So a recording shorter than two seconds gets at least `WhisperCppEngine.MIN_AUDIO_CONTEXT`,
768 frames, and a longer one gets its own length plus the padding, as before. Both numbers
come from this, measured with large-v3-turbo on the same machine and under the same
conditions as the table above. The recordings are 16 one- and two-word phrases ("Tak",
"Dziękuję", "Okay", "Save the document") of 0.5 to 1.5 seconds, padded with silence to the
1.1 seconds `DictationSession` pads them to; 12 sentences of 1.9 to 2.7 seconds; and the 16
sentences of 3 to 12 seconds from the main table. Each was decoded three times with the
same floor forced on every length, so that what a floor costs the longer ones shows:

| Floor | 1.1 s: right | median | slowest | 2 to 3 s: right | median | 3 to 12 s: word errors | median |
|---|---|---|---|---|---|---|---|
| 128 (no floor) | 27 of 48 | 193 ms | 2011 ms | 27 of 36 | 248 ms | 33 | 501 ms |
| 256 | 41 of 48 | 257 ms | 1230 ms | 27 of 36 | 244 ms | 33 | 464 ms |
| 384 | 45 of 48 | 361 ms | 1120 ms | 27 of 36 | 381 ms | 33 | 460 ms |
| 512 | 46 of 48 | 483 ms | 1479 ms | 27 of 36 | 490 ms | 36 | 503 ms |
| 640 | 48 of 48 | 583 ms | 750 ms | 27 of 36 | 598 ms | 36 | 685 ms |
| **768** | 48 of 48 | 730 ms | 816 ms | 27 of 36 | 737 ms | 36 | 798 ms |
| 1024 | 48 of 48 | 990 ms | 1433 ms | 30 of 36 | 1015 ms | 33 | 1042 ms |
| 1500 (no trimming) | 48 of 48 | 1712 ms | 2058 ms | 30 of 36 | 1681 ms | 30 | 1795 ms |

- **One-word dictations need it.** Without a floor 21 of 48 came back wrong: "Dzięki" as
  "Jinche", "Sure" as "he cute", "No" five times over, "New paragraph" as a line of another
  language. The wrong ones are also the slow ones, because the decoder retries: the slowest
  took two seconds. 640 and 768 got all 48 right; 768 was also the value that cleared the
  corpus of the audit that reported the problem, which is why it is the one used.
- **What it costs them:** a one-word dictation takes about 730 ms on this (busy) machine
  where the unfloored median was 190 ms. Against that, its slowest case went from 2011 ms
  to 816 ms, and it is right.
- **Longer recordings do not need it, and it would cost them dearly.** From 1.9 seconds up
  the result was the same at every floor up to 768: the nine misses in the 2 to 3 second
  column are three sentences three times each ("8" for "eight", and two the synthetic voice
  seems to mispronounce), and they are there at every floor. A floor of 768 for everything
  would have made those sentences three times slower (248 ms to 737 ms) and the ordinary
  ones 60% slower (501 ms to 798 ms) for nothing. Hence the limit of two seconds.
- No trimming at all is a little more accurate on everything (30 word errors against 33)
  and three to seven times slower. That trade was made when trimming was introduced.

The floor is applied before the rounding to a multiple of four, which the Metal backend
requires (see the trap in DEVELOPMENT.md), and below the ceiling of 1500.
`-Dviskly.bench.floors=true` on the benchmark above repeats the measurement.

## Other ggml files

Any multilingual or English-only ggml model can be added with **Choose a file** in the
Models section, without a catalogue entry. These are the ones worth knowing about, all from
`huggingface.co/ggerganov/whisper.cpp`:

| Model | Size | When it makes sense |
|---|---|---|
| `large-v3-turbo-q8_0` | 874 MB | The default's weights with a gentler quantisation. The accuracy q5_0 gives up comes back for 300 MB and a little speed. The first thing to try if a word keeps coming out wrong. |
| `large-v3-turbo` | 1.62 GB | Unquantised. Rarely worth triple the file over q8_0. |
| `medium-q5_0` | 539 MB | The size of the default and worse at Polish. No reason to pick it. |
| `tiny-q5_1` | 32.2 MB | Only for checking that the pipeline works at all. |

The pattern: below `small`, Polish falls apart much faster than English does, because the
training data is far thinner. This is why `large-v3-turbo` is the floor rather than the
ceiling for a Polish dictation tool.

A file chosen from disk is checked for being a whisper.cpp model at all: at least 10 MB,
and opening with the ggml magic number, which on disk reads as `lmgg`. A truncated model
passes that check, so the file is then loaded, and one that will not load is removed again
and never written to the settings. No checksum is known for such a file; only the
catalogue's downloads are verified.

## Where models live and how one is chosen

`ModelCatalog` is the list: for each model an id, the texts the window shows, and for each
of its files a URL pinned to a commit, the size and the SHA-256. `ModelStore` downloads any
of them, resumably, and knows what is on disk:

```
~/.viskly/models/
├─ ggml-large-v3-turbo-q5_0.bin       a model of one file, under its own name
├─ ggml-small-q5_1.bin
├─ ggml-something-of-yours.bin        a file added with Choose a file
├─ parakeet-tdt-0.6b-v3-int8/         a model of several files, in a folder named by its id
│  ├─ encoder.int8.onnx  decoder.int8.onnx  joiner.int8.onnx  tokens.txt
└─ moonshine-base-en/
   └─ encoder_model.ort  decoder_model_merged.ort  tokens.txt
```

A download in progress is `<file>.part` beside where the file will be.

The model in use is remembered in `~/.viskly/config.properties`:

- `model.id` is the catalogue id, or empty for a file of your own.
- `model.path` is the ggml file. It decides when `model.id` is empty or names something
  that is not installed. A leading `~/` is fine.

An install from before there was a catalogue has an empty `model.id` and a `model.path`
pointing at `ggml-large-v3-turbo-q5_0.bin`. That is recognised as the catalogue entry it
is, and the file is left as it was.

Both keys are written by `SpeechEngine`, after the model has loaded and never before. A
model that will not load, whether it was downloaded, chosen from disk or named by hand,
leaves the previous one in use and the settings alone, and the reason is shown in the Model
tab (for a ggml file, whisper.cpp's own words, such as "not all tensors loaded from model
file").

Switching between two models that together would take more than about 1 GB frees the old
one first, so a Mac with 8 GB does not hold Parakeet and large-v3-turbo at once. If the new
one then fails to load, the old one is loaded again. Only the small ones (small, base,
Moonshine) are loaded side by side for a moment.

### Adding a model to the catalogue

1. Find it published as plain files. Hugging Face serves every file of a repository at
   `https://huggingface.co/<owner>/<repo>/resolve/<commit>/<file>`. An archive will not do:
   the sherpa-onnx project's own downloads are `.tar.bz2`, the JDK has no bzip2, and a
   compression library is not worth a model. The same files are usually published one by
   one under `csukuangfj` or `csukuangfj2`.
2. Pin the commit, download each file from exactly that URL, and take the size and
   `shasum -a 256` from what arrived. Do not copy hashes from a web page.
3. Add the entry to `ModelCatalog`. A new kind of sherpa-onnx model also needs a `Family`
   and its wiring in `SherpaOnnxEngine.load`.
4. Run the benchmark with the model in the folder, put its row into the table above and
   its memory figure into the entry.
5. Add the licence of the weights to THIRD-PARTY-NOTICES.md.

`ModelCatalogTest` holds every entry to the rules: unique ids, https, a pinned commit, a
64-digit hash.

## What is not here, and why

### Core ML encoder for Whisper: the one worth the work

whisper.cpp can run the **encoder** on the Apple Neural Engine through Core ML, keeping the
decoder on CPU. Hugging Face publishes a matching `.mlmodelc` for every model, including
`ggml-large-v3-turbo-encoder.mlmodelc.zip`.

This lines up exactly with where the time goes. The encoder is the fixed cost per call (it
is the reason `audioCtx` trimming was added), and the ANE is the part of the chip designed
for it.

The catch is that it cannot be switched on from Java. whisper-jni would have to be rebuilt
with `-DWHISPER_COREML=1`, the resulting dylibs packaged, and the `.mlmodelc` shipped
beside the `.bin`. `build-natives.sh` already builds whisper-jni from source, so the
rebuild itself is a flag away; the Core ML model beside the `.bin`, and keeping that
working across whisper.cpp versions, is the real day of work.

### Apple SpeechAnalyzer: ruled out by language

macOS 26 introduced `SpeechAnalyzer` / `SpeechTranscriber`: on-device, free, no model to
download, reportedly around twice as fast as Whisper large-v3.

**It does not support Polish.** The list is Cantonese, Chinese, English, French, German,
Italian, Japanese, Korean, Portuguese and Spanish. For an application whose default
language is `pl`, it cannot be the engine. It could be an optional fast path for people
dictating in English, at the cost of a third engine to maintain and an FFM binding to the
Speech framework.

### Other sherpa-onnx models

The runtime loads far more than the two in the catalogue: SenseVoice, Whisper exported to
ONNX, streaming Zipformer transducers, the larger Parakeet exports. Each would be a
`Family` and a catalogue entry, and each has to earn its row: a language or a kind of Mac
the list does not serve yet. The English-only Parakeet v2 is the obvious candidate if
English accuracy on long dictations matters more than one model for every language.

### Polish fine-tunes of Whisper

Community fine-tunes of Whisper on Polish exist, such as `bardsai/whisper-large-v2-pl-v2`.
They are built on **large-v2**, which predates v3 and the turbo distillation, and they ship
in the Transformers format, so converting to ggml is a step you would own. The gain over
`large-v3-turbo` is not established; the older base is a real cost. Not recommended without
measuring on your own audio first, which the benchmark above makes a matter of putting the
converted file into the folder.
