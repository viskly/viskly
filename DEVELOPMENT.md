# Developing Viskly

Java 25, Spring Boot, no web layer. A background agent with a menu bar icon, an
always-on-top indicator and one settings window. This file is for whoever changes the
code: how to build it, what already went wrong, and why things are the way they are.

## Commands

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)   # required; check it with java -version, see the traps
mvn validate                                        # once per machine: fetch the sherpa-onnx jars
mvn verify                                          # compile and run the tests
mvn spring-boot:run                                 # development
./scripts/build-app.sh --install                    # build Viskly.app into /Applications
./scripts/build-app.sh --dmg                        # also pack target/dist/Viskly-<version>-<arch>.dmg
./scripts/build-natives.sh                          # whisper.cpp from pinned source, see Releasing
./scripts/get-model.sh                              # fetch the default model outside the app
```

`mvn validate` has to come first on a machine that never built the project, and online: it
fetches the sherpa-onnx jars from their GitHub release into the local repository. Maven
resolves a build's dependencies before its first phase, so `mvn verify` alone fails there
with "Could not find artifact com.k2fsa.sherpa.onnx". After that one run everything works,
`mvn -o` included, and `build-app.sh` does it by itself.

A build meant for any other Mac needs a self-contained JDK such as Temurin 25:
`VISKLY_JDK=<its Contents/Home> ./scripts/build-app.sh`. Homebrew's openjdk works for
builds that stay on your own machine only; see the traps below.

**The model benchmark is opt-in.** `ModelBenchmark` is skipped unless `viskly.bench.models`
names a folder of models, which is why `mvn verify` needs no model on disk:

```bash
./scripts/make-bench-audio.sh /tmp/bench-audio      # synthetic recordings; needs the voices Zosia and Samantha
mvn test -Dtest=ModelBenchmark -Dsurefire.failIfNoSpecifiedTests=false \
    -Dviskly.bench.models=$HOME/.viskly/models -Dviskly.bench.audio=/tmp/bench-audio
```

`RealModelDictationTest` is opt-in the same way: `-Dviskly.e2e.models=<dir>
-Dviskly.e2e.audio=<dir>` dictates those recordings through real models and the wired
session.

`-Dviskly.bench.only=<id>,<id>` narrows it to some models and `-Dviskly.bench.floors=true`
repeats the audio-context measurement. It reads the models and writes
`target/model-benchmark.md`. What the numbers mean is in [docs/models.md](docs/models.md).

**Two harnesses show the interface without starting Viskly.** Both live in `src/test`, are
main classes and not tests, and point `user.home` at a temporary directory before anything
reads it, so they never touch the real `~/.viskly`, install no shortcut and open no
microphone.

```bash
mvn test-compile
CP="target/classes:target/test-classes:$(mvn -q dependency:build-classpath -Dmdep.outputFile=/dev/stdout)"
java -cp "$CP" -Dapple.awt.UIElement=true --enable-native-access=ALL-UNNAMED com.viskly.ui.SettingsPreview [directory]
java -cp "$CP" -Dapple.awt.UIElement=true com.viskly.ui.UiShots [directory]
```

`SettingsPreview` with no argument opens the settings window to click through, over fake
models served from localhost; with a directory it renders every section to PNG files there,
including the states that are awkward to reach by hand, and exits. `UiShots` draws the
history list, the recording pill and the menu bar glyph in each of their states into PNG
files (`target/ui-shots` by default) and shows nothing on screen.

Everything Viskly keeps is under `~/.viskly`:

| Path | What |
|---|---|
| `viskly.log` | the log; the packaged app has no console |
| `config.properties` | what the settings window saves; keys in `settings/Settings.java` and the README |
| `history.db` | the dictations, SQLite |
| `dictionary.tsv` | the dictionary; the format is in the comment lines at the top |
| `snippets.tsv` | the snippets; likewise |
| `models/` | a model of one file under its own name, a model of several in a folder named by its id, a download in progress as `<file>.part`, a copy from disk in progress as `<file>.incoming` |

## Conventions

- **Everything human-readable is in English**: code, comments, Javadoc, log messages, UI
  strings, documentation, commit messages.
- **No em dashes in prose that ships** (UI strings, README, these documents). Use a colon,
  a full stop, or restructure. En dashes in numeric ranges (`500–700 ms`) are correct.
- **Comments explain why, not what.** The code is full of decisions that look arbitrary
  until you know what went wrong without them. Keep that reasoning when you touch the code
  around it.
- **New behaviour is a new listener**, not a new call inside `DictationSession`, unless it
  changes the text every listener has to see. See Architecture.

## Releasing

Set the version in `pom.xml` (no `-SNAPSHOT`), commit, then `git tag v<version>` and push
the tag. `.github/workflows/release.yml` builds on an Apple Silicon and an Intel runner,
signs with the Developer ID, notarises, and publishes `Viskly-Apple-Silicon.dmg`,
`Viskly-Intel.dmg` and `latest.properties` as a GitHub release. The secrets it needs are
listed at the top of the workflow. The workflow refuses a tag that does not match the pom.

The workflow first runs `scripts/build-natives.sh`, which builds whisper.cpp and the
whisper-jni bridge from the commits pinned in that script, and hands the result to
`build-app.sh` through `VISKLY_WHISPER_NATIVES`. The prebuilt libraries inside the
whisper-jni jar are then removed, not signed: nothing that was not built here carries the
Developer ID. Moving to a newer whisper-jni means updating both the pom and the commits in
`build-natives.sh`, since the Java side and the libraries have to match.

Locally the same script signs for real when `VISKLY_SIGN_IDENTITY` and
`VISKLY_NOTARY_PROFILE` are set. Without them it signs ad-hoc, still under the hardened
runtime, so a missing entitlement shows up on your machine and not in a release.

## Traps that have already cost time

Every one of these was hit for real. They fail silently, which is why they are listed.

- **JDK 25 must be pinned explicitly.** `jpackage` bundles the runtime of whichever JDK
  runs it, and the `jpackage` on `PATH` is not necessarily the one `JAVA_HOME` points at.
  A mismatch builds fine and then dies on launch with `UnsupportedClassVersionError`.
  `build-app.sh` resolves the JDK itself and verifies the bundled runtime afterwards.
- **`/usr/libexec/java_home -v 25` can answer with another JDK.** When it knows no 25 (a
  Homebrew `openjdk@25` that was never linked into `/Library/Java` is one it does not
  know) it returns a newer or simply different one, and the build fails in the compiler
  with "release version 25 not supported". `build-app.sh` runs `java -version` on whatever
  it is given and takes only a 25: `VISKLY_JDK` first, then `java_home`, then `JAVA_HOME`,
  and stops with the list of installed JDKs if none is. For `mvn`, set `JAVA_HOME` to the
  JDK itself, for Homebrew `/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home`.
- **`java.awt.headless` must be set in `main()`, before `SpringApplication.run`.**
  `spring.main.headless` in `application.yml` is read after the logging and AWT decision
  has already been made, so it silently does nothing and the clipboard throws
  `HeadlessException`.
- **Nothing keeps a non-web Spring Boot app alive.** `main()` blocks on a latch released
  by `ContextClosedEvent`. Remove it and the JVM exits a fraction of a second after
  startup.
- **Modifier keys need no consent; every other key does.** A global NSEvent monitor for
  `flagsChanged` receives the modifiers with no consent at all, which is why the shortcut
  must be a modifier and why `MacModifierMonitor` needs nothing. The same monitor for
  `keyDown` needs Input Monitoring: without it, it installs, reports success and delivers
  nothing. Escape is therefore caught by `EscapeTap`, an active `CGEventTap`, which needs
  Accessibility instead. The session arms it through `HotkeyListener.recordingInProgress`:
  on when the microphone has actually started a recording, off when that dictation is
  discarded or cancelled, or when its result is claimed for delivery after the model has
  run. So it is armed through the whole recording, key held or not (a hands-free recording
  runs with the key up), and through the transcription, and it is off before the text is
  pasted. A press the session refuses never arms it. The listen-only tap this replaced
  needed Input Monitoring, put up macOS's "Keystroke Receiving" prompt at every launch
  without it, and needed a restart once it was granted.
- **Accessibility is live, and only a prompt puts the app on its list.**
  `AXIsProcessTrusted` turns true about a second after the switch goes on, no restart.
  `AXIsProcessTrustedWithOptions` with the prompt option is Apple's way to add the app to
  the list; the Permissions section calls it before opening the pane. Creating an active tap without the
  consent also prompts, so `EscapeTap` checks first rather than asking mid-sentence.
- **Consents are tied to the signature.** A local build is ad-hoc signed, so every rebuild
  looks like a new application to macOS and the Accessibility consent is wiped. While
  iterating, use `mvn spring-boot:run` and grant the consents to the terminal instead.
  After a rebuild the old Viskly entry stays in the list, ticked, and matches nothing:
  ticking it again does not help, it has to be removed with "-" and added again.
- **Quitting must not run on the AppKit thread.** The JDK's default handler for the quit
  Apple event (Cmd+Q, logout, `osascript ... quit`) calls `System.exit` on that thread, and
  the shutdown hook then waits for AWT work that needs it. The process hangs for good.
  `TrayUi` installs its own quit handler and closes the context on a separate thread, then
  exits explicitly: a settings window opened once keeps AWT, and so the JVM, alive.
- **An active CGEventTap upcall must not block.** Every key event waits for it, so
  blocking it freezes the keyboard for the whole machine until the timeout. `EscapeTap`
  runs on a thread of its own, reads nothing but the key code, and is enabled only from the
  start of a recording until its text is handed over. With a 5 minute limit and a model
  that can take tens of seconds, that is a much longer window than a held key used to be:
  one more reason the callback hands Escape on and returns.
- **The indicator window must never take focus.** If it does, the frontmost application
  stops being frontmost and the synthetic ⌘V pastes somewhere else.
- **`CFRunLoop` pins its thread.** It has to be a platform thread, never a virtual one.
- **The FFM arena is `ofAuto`, not `ofShared`.** The run loop sits inside a downcall for
  the life of the process, so a shared arena can never be closed
  (`Session is acquired by 1 clients`).
- **`java.awt.Component` clashes with Spring's `@Component`.** In Swing classes the AWT
  one stays fully qualified.
- **Native libraries hide inside jars inside the jar.** whisper-jni, sqlite-jdbc and
  sherpa-onnx ship their macOS `.dylib` files unsigned or ad-hoc signed, and notarisation rejects any
  unsigned binary in an archive. `build-app.sh` signs them in place before `jpackage`, or
  removes whisper's when `VISKLY_WHISPER_NATIVES` supplies our own; the nested jars have
  to go back in stored (`zip -0`), or Spring Boot refuses to read them.
- **The hardened runtime refuses the microphone silently** unless the app carries
  `com.apple.security.device.audio-input`. macOS does not even ask. The full set of
  exceptions the JVM needs is in `scripts/entitlements.plist`.
- **Homebrew's JDK links outside itself.** Its font, image and colour libraries point at
  `/opt/homebrew`, so a bundle made with it starts only where those packages are
  installed. Nothing said so while `disable-library-validation` was on; it surfaced when
  that went. `build-app.sh` now lists every such link and refuses a signed or `--dmg`
  build that has one. Temurin has none.
- **Temurin 25 has no packaged modules**, and refuses to put `jdk.jlink` into another
  image. `build-app.sh` leaves out `jdk.jlink` and `jdk.jpackage`, which are tools.
- **Released builds run under library validation** and must stay that way: without it, an
  application holding Accessibility lends that consent to any library slipped into it.
  Every library it loads is therefore signed by the team, and the natives are loaded from
  `Contents/app/natives` inside the sealed bundle (the `whisperjni.libdir`,
  `org.sqlite.lib.*` and `sherpa_onnx.native.path` options), not extracted to a temporary
  directory. Ad-hoc builds have
  no team and get `disable-library-validation` back; only they do.
- **A packaged build cannot be attached to.** `-XX:+DisableAttachMechanism` keeps other
  processes of the same user from injecting code that would inherit its consents, so
  `jcmd` and `jstack` do not reach it. Debug with `mvn spring-boot:run`. `JAVA_TOOL_OPTIONS`
  is still honoured by the JVM and cannot be switched off from inside; closing that needs
  a launcher that clears it before the JVM starts.
- **Spring needs to be told which constructor is its own.** A bean with a second
  constructor for tests (`Settings`, `HistoryStore`) needs `@Autowired` on the other one,
  or startup fails looking for a no-argument constructor. Two tests catch it.
  `WiringTest` builds eight beans of the core (settings, history, the text pipeline, the
  model store and the engine) in a bare context: it is quick, and when it fails it names
  the bean. `FullContextTest` starts the application as `main` does, with the real
  `application.yml`, a temporary home, no display, and only the microphone's input lines
  and the shortcut bean replaced: it covers every annotated class, found by scanning, so
  also `TrayUi`, `SettingsWindow`, `RecordingIndicator`, `MicrophoneCapture`, the two
  `@Configuration` classes and the binding of the properties, and it closes the context
  as quitting does.
- **A signed Viskly in /Applications cannot be replaced from a terminal.** Once opened, it
  falls under macOS's App Management protection: even `touch` inside the bundle fails.
  `build-app.sh --install` checks this first and says what to do: allow the terminal under
  App Management, or drag the build onto /Applications in Finder.
- **A copy made outside Finder runs translocated.** An app that still carries the
  quarantine attribute and was not moved by Finder is started from a random read-only
  path. Consents still match, but anything that expects /Applications does not; the
  drag-to-install layout of the disk image avoids it.
- **whisper.cpp aborts the process on an audio context Metal cannot align.** Above 256,
  an `audioCtx` that is not a multiple of 4 fails an assert in `ggml-metal.m` and
  whisper.cpp calls `abort()`. In 0.1.0 that killed three dictations in four longer than
  about three seconds. `WhisperCppEngine` rounds it up; keep it that way.
- **whisper.cpp returns nothing for less than a second of audio, and says so nowhere.**
  Version 1.7.1 decodes nothing below 101 mel frames, 1012.5 ms at 16 kHz: it returns
  success and no segments, so a spoken "yes" came back as "the model returned no text".
  `SpeechPadding` pads anything shorter than 1.1 s with zeros before the engine is called.
- **Short clips need a minimum audio context.** Trimming `audioCtx` to the length of a
  one-second clip makes whisper.cpp invent words or repeat one until the decoder gives up.
  `WhisperCppEngine.trimmedAudioContext` gives recordings under two seconds a floor of 768
  frames (`MIN_AUDIO_CONTEXT`), applied before the rounding to a multiple of 4 above.
  Longer ones do not need it and would pay for it; the measurements are in
  [docs/models.md](docs/models.md).
- **An engine that returns an empty string is saying "silence".** A failure has to be a
  `TranscriptionFailed`: a non-zero `whisper_full`, a native exception, a `LinkageError`,
  no model in memory. For a long time all of those came back as `""`, which the session
  can only read as "Nothing heard", or as a dead microphone when the room was quiet. The
  case that showed it: out of memory, Metal refuses every command buffer and `whisper_full`
  returns -6 within milliseconds, for every dictation. The session maps the exception to
  `DictationDiscarded(ERROR)` with the reason in `detail`; an `Error` anywhere on that
  path still disarms Escape and publishes the same event before it is thrown on.
- **Parakeet gets worse the longer the clip.** It was trained on short utterances and has
  no windowing of its own, so decoded whole, a long recording loses accuracy and uses more
  memory. `SherpaOnnxEngine` therefore cuts anything longer than 21 s into pieces of 15 to
  20 s with `AudioChunker`, which looks for the quietest point near each cut so it does not
  land inside a word. The last piece may be up to a second longer, so that no piece is
  ever a tail of a few tens of milliseconds; a piece that fails to decode is left out and
  logged, and the dictation fails only when every piece did. whisper.cpp needs none of this: it walks long audio in 30-second
  windows by itself.
- **sherpa-onnx is upstream's prebuilt binaries, re-signed by us.** It is not on Maven
  Central, so the pom fetches the Java jar and the native jar for the building machine's
  architecture (a Maven profile per architecture) from the project's GitHub release and
  refuses either unless its SHA-256 matches. Unlike whisper.cpp they are not rebuilt from
  source for a release: `build-app.sh` signs the two libraries, which makes them loadable
  under library validation and says nothing about what is inside them. Three consequences.
  The two libraries, `libsherpa-onnx-jni.dylib` and `libonnxruntime.dylib`, must stay in
  one directory, because the first finds the second through `@loader_path`; they are
  loaded from `Contents/app/natives` (`sherpa_onnx.native.path`), and without that option
  sherpa-onnx unpacks them into a temporary directory at first use. A newer release means
  changing the version and all three hashes in the pom together (the Java jar and both
  native jars). And the fetch is bound to `validate`, but Maven resolves dependencies
  before the first phase of a build, so on a machine that never built the project
  `mvn validate` has to be a run of its own before anything else; CI and `build-app.sh` do
  that.
- **A Swing Timer started by the indicator ticks inside tests.** The pill's meter starts a
  30 frames per second timer whenever it shows, and a test that counts frames by calling
  `tick()` gets frames of the timer's own in between. Tests build the meter with
  `selfDriven` false (`new Meter(source, resized, false)`): the timer still starts and
  stops, so that can be asserted, but it draws nothing by itself.
- **A native crash leaves nothing in `viskly.log`.** The log simply stops, often right
  after "recording". The reason is in `~/Library/Logs/DiagnosticReports/Viskly-*.ips`:
  the faulting thread's frames, and for an assert the call site, which `otool -tv` on
  the library shows next to the assert text.
- **Java reads unicode escapes inside comments.** A backslash followed by `u` in a
  Javadoc is compiled as an escape and fails the build.

## Architecture

Ports with adapters at every edge; everything else is portable and testable without an OS.

```
com.viskly
├─ session/
│  ├─ DictationSession         state machine IDLE → RECORDING → TRANSCRIBING → DELIVERING
│  ├─ TapGesture               pure: hold to talk, or two taps to latch hands-free
│  ├─ SessionEvents            what the session publishes
│  ├─ InjectionSink            listener: paste, or clipboard only
│  ├─ ConsoleSink              listener: the log
│  └─ LastDictation            listener: the last transcript, in memory, for the menu
├─ hotkey/
│  ├─ HotkeyListener           port → MacModifierMonitor (FFM) | ConsoleHotkeyListener
│  └─ EscapeTap                CGEventTap for Escape, armed by the session
├─ audio/
│  ├─ Recorder                 port → MicrophoneCapture (chosen input, pre-allocated buffer)
│  ├─ AudioInputs              port → JavaSoundInputs: the lines Java Sound offers
│  ├─ MicrophoneConsent        what macOS says, read by MacMicrophoneConsent without prompting
│  ├─ MicrophoneStatus         line, device, fallback, consent, silence: one snapshot
│  ├─ SpeechPadding            trailing silence for recordings under 1.1 s
│  └─ AudioLevel               signal level for the indicator
├─ asr/
│  ├─ SpeechEngine             the one model in memory; switchTo without a restart
│  ├─ TranscriptionEngine      port, one adapter per runtime:
│  ├─ WhisperCppEngine           whisper.cpp through whisper-jni (ggml files)
│  ├─ SherpaOnnxEngine           sherpa-onnx on ONNX Runtime (Parakeet, Moonshine)
│  └─ AudioChunker             cuts long audio at pauses for SherpaOnnxEngine
├─ model/
│  ├─ ModelCatalog             the models offered: URL pinned to a revision, size, SHA-256
│  ├─ ModelSpec, ModelFile     one catalogue row and one of its files
│  ├─ InstalledModel           a model on disk, from the catalogue or chosen by the user
│  └─ ModelStore               what is on disk; resumable download, verified; never loads
├─ text/
│  ├─ TextProcessor            port → TextPipeline: snippets, then fillers, then dictionary
│  ├─ Snippets                 ~/.viskly/snippets.tsv; whole-dictation triggers
│  ├─ FillerWords              removes um, uh, yyy; pure
│  ├─ Dictionary               ~/.viskly/dictionary.tsv; hint before, correction after
│  └─ TsvFile                  the hand-editable file both share
├─ inject/TextInjector         port → MacTextInjector (FFM, NSPasteboard) | ClipboardOnlyInjector
├─ history/
│  ├─ HistoryStore             listener: SQLite over plain JDBC; search, retention, delete
│  └─ HistoryExport            Markdown or JSON Lines
├─ health/
│  ├─ Health                   listener: reads shortcut, model, microphone, paste; one thread
│  └─ HealthSnapshot           the verdict, published as HealthChanged when it changes
├─ settings/Settings           writable config, read live rather than bound at startup
├─ update/UpdateCheck          on request only: compares with the latest GitHub release
└─ ui/
   ├─ RecordingIndicator       listener: the pill and its captions
   ├─ TrayUi                   listener: menu bar icon, menu, notifications
   ├─ SettingsWindow           listener: the window; hosts the History and Permissions sections
   ├─ ModelsPane, ModelRows, ModelCard, ModelActivity
   │                           the Models section; ModelActivity runs downloads and retries
   ├─ GeneralPane, Languages, Microphones, Retention, Diagnostics
   ├─ DictionaryPane, SnippetsPane, EntryList, Entries
   ├─ HistoryList              cards, search, export, single deletes
   └─ theme/                   the hand-drawn controls
```

**What the session calls, and what it only tells.** `DictationSession` drives four ports
directly, because it needs their answers to get from a key press to a text: the
`HotkeyListener` it subscribes to, the `Recorder` it starts and stops, and two that are new
with this layout. `SpeechEngine` turns the samples into text; it stands in front of
whichever `TranscriptionEngine` is loaded, so switching models never reaches the session
(the session sees it through the package-private `Transcriber`, which is what lets the
state machine be tested without a model). `TextProcessor` turns the model's text into the
text to deliver, and supplies the vocabulary hint the engine is given beforehand. The text
port is deliberately not one more listener on the transcript event: the listeners (paste,
history, log) all have to see the same final text, and listeners have no order to rely on.

Everything after the text exists is a listener. Eight components listen to
`SessionEvents`, and the session knows none of them:

| Listener | What it does with the events |
|---|---|
| `InjectionSink` | pastes the transcript, or leaves it on the clipboard |
| `RecordingIndicator` | the pill: bars, wave, captions |
| `TrayUi` | the icon's colour, the menu, the notifications |
| `ConsoleSink` | one log line per event |
| `HistoryStore` | records the transcript when history is on |
| `LastDictation` | remembers the transcript for Paste last and Copy last |
| `Health` | checks again after a dictation ended or failed |
| `SettingsWindow` | opens on Models when a press found no model |

`Health` publishes an event of its own, `HealthChanged`, and `TrayUi` and
`RecordingIndicator` listen to that as well. Adding any of these required no change to the
session. Keep it that way.

## Verification

macOS-only APIs (`jpackage`, `sips`, `codesign`, `CGEventTap`, `NSPasteboard`) cannot be
exercised anywhere but a Mac. `javac` on JDK 25 catches signature errors in FFM bindings
but proves nothing about runtime behaviour. In a pull request, say what you ran on which
macOS version and which Mac, and say plainly what you could not test.

## Open work

- Latency: the remaining fixed cost per model call, now that `audioCtx` trims the encoder.
- Quality: VAD, voice commands. Not planned as things stand: writing styles or any
  clean-up by a language model; everything after the speech model is string matching.
- First run: an onboarding checklist; a try-it area with a live microphone meter; start
  and stop sounds; a launch-at-login toggle in the window (today it is `build-app.sh
  --login` only).
- Access: keyboard and VoiceOver access to the custom controls in `ui/theme`.
- Models: retry with backoff and a typed failure reason inside `ModelStore` (the retry
  currently lives in `ui/ModelActivity`, and `ui/ModelRows` works the reason out of the
  text of the store's message); per-model cancel (the store has one transfer and one `cancel()`).
- Windows: shortcut and paste adapters. Nothing else should need to change; if it does,
  the ports were drawn in the wrong place.
- Distribution: the first real release. Signing, the Temurin build and the bundled natives
  ran with the Developer ID before sherpa-onnx joined the bundle. A Developer ID or
  notarised build with the re-signed sherpa-onnx and ONNX Runtime libraries has not been
  run; neither has notarisation at all, nor the Intel build, with or without them. The
  first notarisation is where a missed binary would show up. The update check only points
  at the download page.
- Security: a native launcher that clears `JAVA_TOOL_OPTIONS`, `_JAVA_OPTIONS` and
  `JDK_JAVA_OPTIONS` before starting the JVM, the one injection path still open; a
  maintained replacement for the archived CLA action; a tag ruleset so only maintainers
  can push `v*`.
