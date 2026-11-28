# Viskly

Local dictation on macOS. Hold a key, talk, let go: the text appears where your cursor
was. No byte of audio leaves the machine.

```
shortcut (NSEvent monitor) → microphone (16 kHz mono) → whisper.cpp | sherpa-onnx → text clean-up → clipboard + ⌘V
```

Everything in that line runs on the Mac. The network is used for two things, both only
when asked: downloading a speech model, and Check now under Updates. There is no cloud
transcription, no language model rewriting the text and no writing styles: what comes
after the speech model (snippets, filler removal, a dictionary) is string matching on this
machine.

How fast and how accurate each model is has been measured: see [docs/models.md](docs/models.md).

## Quick start

```bash
./scripts/build-app.sh --install
```

The app lands in `/Applications/Viskly.app`. Add `--login` to have it start with the
system.

No speech model is part of the package. On first launch the settings window opens on
Models by itself; download one there. `./scripts/get-model.sh` is optional: it fetches the
default model (Whisper large-v3-turbo, 574 MB) into `~/.viskly/models` ahead of time,
resumably and checked against its SHA-256, and Viskly finds it there. Given another name
(`./scripts/get-model.sh small-q5_1`) it fetches that ggml file from the whisper.cpp
repository and checks only its header and that it is not suspiciously small; the file then
appears in Models. It does not fetch the sherpa-onnx models; those come from the Models
section.

For working on the code, `mvn validate` once and `mvn spring-boot:run` after it is enough. It needs JDK 25
(`brew install openjdk@25`) and Maven; [DEVELOPMENT.md](DEVELOPMENT.md) has the rest.

## Permissions

macOS asks for **two consents**:

| Consent | What for | When |
|---|---|---|
| Microphone | recording | the system asks by itself |
| Accessibility | pasting text, and Escape to cancel | Settings → Permissions → Open Settings, then flip the switch |

**The shortcut needs no consent.** It is a modifier key, and Viskly watches only whether
modifiers go down and up, which macOS allows without asking. Ordinary keys reach the app
only during a dictation, from the start of the recording until the text is handed over, and
only to recognise Escape.

Accessibility takes effect as soon as the switch is on; there is no restart.

Released builds are signed with a Developer ID, and macOS keeps the consents across
updates. A build you make yourself is ad-hoc signed. macOS then identifies it by its
signature hash, so **every rebuild wipes the Accessibility consent**.

## Models

Six models over two runtimes: four Whisper models (large-v3-turbo, large-v3, small, base)
run by whisper.cpp, and Parakeet TDT 0.6B v3 and Moonshine base run by sherpa-onnx on ONNX
Runtime. Whisper large-v3-turbo is the default. Each is downloaded on request from an
address pinned to a revision and checked against a SHA-256 compiled into the application;
a ggml file you already have can be added with Choose a file. Which one to pick, what each
costs in disk and memory, and the benchmark behind that advice are in
[docs/models.md](docs/models.md). Two limits worth knowing before choosing: the language
setting and the dictionary's vocabulary hint reach the Whisper models only, and Moonshine
is English only.

## Configuration

`src/main/resources/application.yml`:

| Key | Default | Meaning |
|---|---|---|
| `viskly.hotkey.key` | `RIGHT_COMMAND` | also `LEFT_COMMAND`, `RIGHT_OPTION`, `LEFT_OPTION`, `RIGHT_CONTROL`, `LEFT_CONTROL`, `RIGHT_SHIFT`, `LEFT_SHIFT`, `FN` |
| `viskly.model-path` | `~/.viskly/models/ggml-large-v3-turbo-q5_0.bin` | the default model file; its folder is where every model is kept |
| `viskly.language` | `pl` | ISO-639-1 code |
| `viskly.threads` | `0` | `0` = half the cores |
| `viskly.audio.sample-rate` | `16000` | what the models expect |
| `viskly.audio.max-seconds` | `300` | hard limit on one dictation; the buffer for it, 19.2 MB, is allocated at startup |
| `viskly.audio.min-speech-millis` | `300` | below this we do not call the model |
| `viskly.inject.enabled` | `true` | `false` = the text only reaches the clipboard |
| `viskly.inject.settle-millis` | `40` | pause between writing the clipboard and sending ⌘V |
| `viskly.inject.restore-delay-millis` | `200` | when the previous clipboard content comes back |
| `viskly.ui.indicator-bottom-margin` | `40` | indicator distance from the top edge of the Dock |
| `viskly.asr.trim-audio-context` | `true` | trims the encoder input to the real recording length (whisper.cpp) |
| `viskly.asr.audio-context-padding` | `96` | safety margin in frames for the above |
| `viskly.asr.verbose-model-log` | `false` | `true` = whisper.cpp prints which backend it chose |

Pick a modifier for the shortcut: held on its own it types no character and fires no
system shortcut.

These are the defaults compiled into the application. What a user changes in the settings
window goes to `~/.viskly/config.properties` and wins over them. That file is safe to edit
by hand; a key it does not know is ignored, and an unknown shortcut name falls back to the
default.

| Key in `config.properties` | Default | Meaning |
|---|---|---|
| `hotkey` | `viskly.hotkey.key` | the shortcut, by the same names |
| `language` | `viskly.language` | ISO-639-1 code, or `auto` to let the model detect it |
| `inject.enabled` | `viskly.inject.enabled` | paste into the frontmost app; `false` = clipboard only |
| `inject.restoreDelayMillis` | `viskly.inject.restore-delay-millis` | read as 0 to 5000 |
| `ui.indicatorBottomMargin` | `viskly.ui.indicator-bottom-margin` | pixels between the pill and the Dock |
| `history.enabled` | `true` | keep dictations in `~/.viskly/history.db` |
| `history.retentionDays` | `0` | days a dictation stays in the history; `0` keeps it until deleted by hand |
| `model.id` | empty | catalogue id of the model in use; empty for a file of your own |
| `model.path` | `viskly.model-path` | the ggml file in use when `model.id` is empty or not installed; a leading `~/` is fine |
| `microphone` | empty | input device by name; empty = the system default |
| `handsfree.enabled` | `true` | double-tap the shortcut to record without holding it |
| `text.removeFillers` | `false` | remove "um", "uh", "yyy" and the like |

## Settings

The menu bar item opens one window with six sections.

**Models.** Every model in the catalogue and every file you added, one card each: download
size, memory, licence, state. A fresh install opens here by itself. A download shows its
progress and speed, one at a time. An interrupted one keeps what arrived: it tries again
by itself a few times on a connection that drops, and after that Resume continues from
where it stopped. Use switches to an installed model in a few seconds without a restart;
if the new one will not load, the card says why and the previous one stays in use. Delete
frees the disk space of any model but the one in use, being loaded or being downloaded. A
file you add is copied in and never replaces one that is already there: when the name is
taken by a different file, the copy is called `name-2.bin`.

**General.** Shortcut, hands-free on or off, microphone (the system default or an input
by name), language (a list, with Auto-detect), whether to paste, how long to wait before
restoring the clipboard, whether to clean up hesitations, whether to keep history and for
how long, where the indicator sits. A changed shortcut applies immediately, the rest from
the next dictation. Under Application: Check now asks GitHub for the latest release, and
nothing is asked until you press it; Show the log reveals `~/.viskly/viskly.log`; Copy
diagnostics puts versions and state on the clipboard for a bug report, with nothing you
dictated, no dictionary or snippet entries, no device names, and the home folder written as
a tilde.

**Dictionary.** Names and terms the model keeps getting wrong, in
`~/.viskly/dictionary.tsv`. An entry is either a spelling ("Viskly") or a rule: what the
model writes, and what you mean. Whisper models are told the spellings before they listen;
whole-word matches are corrected afterwards for every model. A rule is applied to every
match, whatever its case. A spelling fixes the case only where it cannot be mistaken for
an ordinary word: several words, a capital in the middle ("PostgreSQL", "iPhone"), or five
letters and more ("Viskly"). A short one such as "IT" or "Word" is only told to the model,
or every "it" would come out as "IT"; write it as a rule if you want it forced.

**Snippets.** A spoken phrase that stands for a longer text, in `~/.viskly/snippets.tsv`:
say "my address", get the address. In the text, `{{date}}` and `{{time}}` become the
current date and time. A snippet fires **only when its trigger is the whole dictation**.
Said in the middle of a sentence it stays as it is, on purpose.

**History.** Every dictation, kept in `~/.viskly/history.db` and never anywhere else. The
list shows the latest 200. Search filters as you type; click a card to copy it; the cross
on a card deletes that one after a second press. Export writes everything to Markdown, or
to JSON Lines if the file name ends in `.jsonl`. Show the file reveals the database, Delete
everything empties it. Retention is set in General: forever, or 7, 30, 90 or 365 days.

**Permissions.** Which of the two macOS consents is actually in force, with a button that
opens the right pane. The Microphone card shows what macOS reports and, where macOS says
nothing, whether the input is open and whether the last recording was pure silence. macOS
never reports a missing consent to the application by itself; this section is where that
becomes visible.

Both `.tsv` files are plain text and safe to edit by hand; the format is explained in the
comment lines Viskly writes at the top of each. Save them as UTF-8. One that is not is
still read, minus the letters that do not survive, and is copied to `<name>.bak` unchanged
before Viskly writes to it for the first time.

## Using it

**Hold the shortcut and talk.** A pill appears near the bottom of the screen with bars
showing the **actual signal level**: if they do not move, the microphone cannot hear you,
and you learn that during the sentence rather than after an empty transcript. Release the
key, the bars turn into an amber wave while the model runs, then the text goes into the
frontmost window.

**Double-tap the shortcut for hands-free.** Tap it twice and let go: the recording keeps
running with no key held, and the pill says which key finishes it. Press the shortcut once
more to transcribe. Both taps have to be taps: each shorter than 300 ms, the second
starting within 400 ms of the first. If you keep the second press down instead, it is an
ordinary dictation that began with the first tap and ends when you let go. A single tap on
its own is discarded as too short.

**Escape cancels**, while recording and while the model is still transcribing. Nothing is
pasted. It needs the Accessibility consent, like pasting.

**One dictation is at most 5 minutes.** At the limit the recording stops and what was
recorded is still transcribed: at once in hands-free, on release when the key is held. A
recording shorter than 300 ms is not sent to the model at all, and a short one is padded
with silence so that a single word still comes back.

**The pill says what a colour cannot.** Besides the bars and the wave it carries a short
caption in these cases:

| Caption | When |
|---|---|
| Press ⌘ to finish | hands-free recording (the symbol is your shortcut's) |
| Limit reached, release the key | the 5 minutes ran out with the key held |
| Microphone lost, release the key | the input went away with the key held |
| Still transcribing, Esc cancels | the shortcut was pressed while the previous dictation is with the model (without Accessibility: Still transcribing) |
| Too short | under 300 ms, or a lone tap |
| Nothing heard | the model ran and returned no text |
| No sound from the microphone | every sample was zero: muted input, or no consent |
| Nothing to paste | the clean-up removed everything |
| Could not transcribe, see the log | the model could not be run: an error in the speech runtime, the Mac out of memory, or no model in memory |

**The menu bar icon has three colours.** Grey: ready. Red: a dictation is in progress,
recording or transcribing. Amber: something dictation needs is missing, which is one of a
consent, the microphone, the model or the shortcut; the tooltip names the first problem.
It also flashes amber for an instant when a press is refused because the previous dictation
is still being transcribed.

The menu, top to bottom: the problems found, each opening the section of the settings that
fixes it, or when all is well the model and language in use; the shortcut hint; **Paste
last dictation** and **Copy last dictation**, for a paste that landed in the wrong window
(kept in memory only, forgotten on quit); Settings; Quit Viskly.

A notification appears only when a press came to nothing or audio was lost: the limit was
reached or the microphone stopped, no microphone is open, no model is installed, the model
is still loading or did not load, or the text could not be pasted.

Logs: `~/.viskly/viskly.log`. The packaged app has no console, so that is the only place
you will see an error.

## Structure

Ports with adapters at every edge. The rest of the code is portable and testable without
an operating system.

```
com.viskly
├─ session/DictationSession    state machine IDLE → RECORDING → TRANSCRIBING → DELIVERING
├─ session/TapGesture          hold to talk, or double-tap for hands-free
├─ session/SessionEvents       Spring events instead of direct calls
├─ session/LastDictation       the last transcript, for the menu's paste and copy
├─ hotkey/HotkeyListener       port → MacModifierMonitor (FFM) | ConsoleHotkeyListener
├─ audio/Recorder              port → MicrophoneCapture (TargetDataLine, chosen input)
├─ audio/AudioLevel            signal level port for the indicator
├─ asr/SpeechEngine            the model in use; switches without a restart
├─ asr/TranscriptionEngine     port → WhisperCppEngine (whisper-jni) | SherpaOnnxEngine
├─ model/ModelCatalog          the models offered, each pinned by URL and SHA-256
├─ model/ModelStore            what is on disk; resumable, verified download
├─ text/TextProcessor          port → TextPipeline: Snippets, FillerWords, Dictionary
├─ inject/TextInjector         port → MacTextInjector (FFM) | ClipboardOnlyInjector
├─ history/                    HistoryStore (SQLite), HistoryExport
├─ health/Health               what is missing, for the icon, the menu and the pill
├─ settings/Settings           ~/.viskly/config.properties, read live
└─ ui/                         recording indicator, menu bar icon, settings window
```

`DictationSession` calls the recorder, the speech engine and the text processor, and for
everything after that it publishes events. Pasting, the indicator, the icon, the log, the
history, the last dictation and the health check are independent components listening to
the same events; adding one takes no change in the session. The full map is in
[DEVELOPMENT.md](DEVELOPMENT.md).

## Decisions worth remembering

**The shortcut goes through Panama FFM, not JNI.** AppKit's NSEvent monitors are called
straight from Java, with no C. The alternative, JNativeHook, sits on a release from March
2022, a poor foundation for an application meant to survive future macOS versions. The
shortcut is watched with a monitor for modifier changes, which needs no consent and cannot
hold up the keyboard. The one event tap left, for Escape, is switched on only from the
start of a recording until its text is handed over, key held or not.

**The model and the microphone start with the application.** Loading a model takes
seconds, opening a `TargetDataLine` tens of milliseconds. Neither can happen after the key
goes down.

**The audio buffer is pre-allocated.** A GC pause in the middle of a sentence is audible
in the transcript. 300 s at 16 kHz is 19.2 MB, small enough to keep in memory.

**Three guards against hallucination.** Whisper invents lines of film subtitles on silence.
Active: a minimum-length gate, `suppressBlank`, `suppressNonSpeechTokens`. A fourth, VAD,
is still to come.

**The encoder input is trimmed to the recording.** Whisper processes a full 30 seconds by
default whatever you recorded, and that fixed cost dominates short dictations. `audioCtx`
cuts it to `samples / 320` plus a safety margin, with a floor for recordings under two
seconds, where trimming all the way made the model invent words.

**The text clean-up is deterministic.** Snippets, filler removal and the dictionary are
string matching. Filler removal is deliberately narrow: only sounds that are never words
("um", "uh", "yyy"), and the short ones only for Polish, English and auto-detect, because
"um" and "er" are words in other languages.

**The indicator must not take focus.** If it did, the frontmost application would stop
being frontmost and ⌘V would paste in the wrong place.

**The indicator window has a shape, not a transparent background.** The alpha-channel
version flickered over any non-empty content: Swing cleared the area to transparency before
every frame and the macOS compositor caught that intermediate state.

**`java.awt.headless` is set in `main()`, not in the yml.** `SpringApplication` reads that
property before it reads any configuration, so an entry in the file arrives too late.

**A latch in `main()` keeps the process alive.** An application with no web layer has
nothing to stop the JVM exiting a second after startup.

## State

Done: recording, transcription, pasting, the indicator, the menu bar icon, cancelling with
Escape, packaging into a `.app` and a `.dmg`, the settings window, a manual update check,
several models over two runtimes with in-app download and switching, a language list with
auto-detect, a choice of microphone, hands-free dictation, a dictionary, snippets, filler
removal, history with search, export, retention and single deletes, paste and copy of the
last dictation, the health check behind the amber icon, Show the log and Copy diagnostics.

Not there: writing styles or any rewriting of the text by a language model, voice
commands, VAD, snippets inside a sentence, anything that needs a network to dictate.

Next:

- **The first signed release.** Signing, notarisation and the release workflow are in
  place. A Developer ID signed, notarised build has not yet been run with sherpa-onnx and
  ONNX Runtime in the bundle; those two are upstream's prebuilt binaries, re-signed by the
  build. The Intel build has not been run either.
- **First run:** an onboarding checklist, a place to try the microphone, start and stop
  sounds, a launch-at-login switch in the window.
- **Access:** keyboard and VoiceOver access to the custom controls.
- **Quality:** VAD, voice commands.
- **Windows:** shortcut and paste adapters. Nothing else should need to change; if it
  does, the ports were drawn in the wrong place.

## Licence

GPL-3.0. The full text is in [LICENSE](LICENSE).

Copyright (C) 2026 Karol Krawczyk.

The choice is deliberate rather than a default. Viskly asks for the microphone and for
Accessibility, and Accessibility alone is enough to read every key pressed on the machine. The claim on the site is that no audio and no keystroke leaves the machine, and
in a closed binary that is a claim nobody can check. Readable source is what makes it
verifiable, and a copyleft licence is what keeps it readable in anything built on top of
this.

**The name is not part of the licence.** The GPL covers the code. *Viskly*, the wordmark
and the icon are not licensed for use in derived work, so a fork needs a name and an icon
of its own. Everything else the licence permits, it permits.

Contributions: see [CONTRIBUTING.md](CONTRIBUTING.md). Issues and pull requests are
welcome; code is merged once its author has signed the [contributor licence
agreement](CLA.md), and that file explains why it exists.

### Dependencies

Nothing in the stack imposes terms of its own: the licence above is a choice, not an
obligation inherited from a library.

| | Licence |
|---|---|
| [whisper.cpp](https://github.com/ggerganov/whisper.cpp) | MIT |
| [whisper-jni](https://github.com/GiviMAD/whisper-jni) | Apache-2.0 |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) | Apache-2.0 |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) | MIT |
| Spring Boot | Apache-2.0 |
| [sqlite-jdbc](https://github.com/xerial/sqlite-jdbc) | Apache-2.0 |
| Whisper model weights (OpenAI) | MIT |
| Moonshine base weights (Useful Sensors) | MIT |
| Parakeet TDT 0.6B v3 weights (NVIDIA) | CC-BY-4.0 |

No model is redistributed here. Each is downloaded from Hugging Face when you ask for it,
and verified by checksum. Parakeet's licence asks for attribution, which
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) gives, along with the versions and full
licence texts of everything in the bundle.
