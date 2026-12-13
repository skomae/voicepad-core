# voicepad-core

What the VoicePad apps share:

- **`core/`**: the rules every app has to agree on, written once in Rust and called from
  Kotlin, Swift, Python and C#. It holds six rules: the transcript guard, what the model
  says when it heard nothing, the user's own words, the final pass's decisions, when to
  start a new note, and whether a short sound stands out of the room. No app uses it yet.
- **`android/engine/`**: on-device models for Android, as one AAR: llama.cpp for text models, and
  Qwen3-ASR on a Snapdragon's neural processor. See its [README](android/engine/README.md).
- **`android/models/`**: downloads model files on Android and checks them in the background, as a second
  small AAR. See its [README](android/models/README.md).
- **`android/recorder/`**: captures the microphone — 16 kHz float, up to eight channels, a WAV beside
  it, meters and routing; pauses and resumes without ending the note, rebuilds a mic that went quiet,
  and says so when another app takes the microphone. See its [README](android/recorder/README.md).
- **`android/capability/`**: which speech model suits the languages someone speaks, which to step down to
  when that one is too slow, and whether the recogniser is behind — decisions only, as a small AAR.
  See its [README](android/capability/README.md).
- **`android/speech/`**: speaks a reply while it is still being written, one sentence at a time, and stops
  when it is interrupted. See its [README](android/speech/README.md).

## Try the Rust rules

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
checks/run.sh
```

This builds the library, generates the bindings (UniFFI), and runs every file in
`fixtures/` through Rust, Python, Swift, Kotlin and C#. It covers
macOS only: the Rust part has not been built for Android, iPhone, Linux, Windows or the web yet.

Each rule has its own fixture file (`fixtures/transcript_guard.json`,
`silence_text.json`, `words.json`, `final_pass.json`, `split_timing.json`, `room_noise.json`), and every case
names its rule, so each checker dispatches on it and one run covers all of them.
`core/tests/fixtures.rs` runs one `#[test]` per rule against the same files, with no tool
chain beyond cargo.

Outcome names are the Rust enum variants (`KeptTooShort`, `Take`), never the UI strings: the
same event is worded differently in each app, and each app maps these names to its own words.

C# is checked too when its generator is on the `PATH` (and skipped with a message when
it is not). `--locked` matters: without it the generator does not compile.

```sh
cargo install --locked uniffi-bindgen-cs --git https://github.com/NordSecurity/uniffi-bindgen-cs --tag v0.12.1+v0.32.2
```

## Why

- The fix for a speech model repeating itself was written four times in different apps, and some
  apps still lack it.
- Run on the same 28 inputs, the existing guards disagree on 7.
- Same-named Kotlin files in the Android apps, counting only lines identical to the first copy
  (2026-12-12):

| Kind | Files | Repeated lines | Where it can go |
| --- | --- | --- | --- |
| Plain logic | 53 | about 5,600 | here |
| Uses Android | 54 | about 15,900 | a shared Kotlin Android library |

The plain logic is also rewritten by hand in Swift, Python and C#, which that table leaves out.

## What belongs in the Rust part

Decisions only: text in, text out; numbers in, numbers out. Microphone, files,
downloads, Bluetooth, speech models and UI stay native. If a function needs a
callback into the platform, it probably does not belong.

Rust cannot remove the larger Android row. `AudioRecorder`, `ModelFolder`,
`SpeechOutput` and the G1 Bluetooth code need ordinary Kotlin libraries, like `android/engine`.

## Why Rust and not Kotlin Multiplatform

Kotlin Multiplatform would suit Android plus iPhone. It has no good route to the Python app,
and the guard already lives there too. Rust reaches all of them.

Costs to accept:

- Android apps gain the JNA dependency and one `.so` per ABI.
- UniFFI's Kotlin works on Android and the JVM, not in Kotlin Multiplatform's shared iPhone code.
- The web app needs a separate wasm-bindgen wrapper; UniFFI does not cover it here.
- The Linux Flatpak and the `voicepad-cli` wheel need a compiled library per platform.
  The wheel is pure Python today.

## Order of work

1. **Transcript guard**: run the fixtures through the current Kotlin guard on a phone, to
   see whether switching changes anything there. Then one app at a time, deleting each local copy.
2. **Already the same in every Android app**: `ChunkPlanner`, `AudioLevel`, G1 message encoding.
3. **Larger text code**: pinyin, dictionaries, word breakdown, note search, cleanup and
   export, backlog.
4. **Final pass and note processing**: see below.
5. **Conversation code**: turns, stage, language cut, speaker clustering.

For each rule: write fixtures, run the existing versions on them, settle any
disagreement, then write the Rust.

## Final pass and note processing

Read 2026-12-12. Models, loading, timeouts, power readings and downloads stay native.
The rules around them belong here.

**Final pass** (Qwen3-ASR transcribes the finished note again). The accept/reject rule is
the same on Mac, Android and Linux, but what surrounds it is not:

| | Mac | Android | Linux |
| --- | --- | --- | --- |
| Longest note | 25 s | 20 s | 300 s |
| Wait before giving up | 5 s | 10 s | none, added later |
| Word count | Apple's tokenizer | per CJK character, incl. Hangul | per Han/kana character |

Shared: skip and accept rules, word count, outcome names. Passed in: the limits, which
depend on the device.

**Note processing** (a language model cleans up the text). Shared: prompts, the same-language
rule, example-leak removal, vocabulary, reply budget, clean-up, task and date parsing. Without the
explicit same-language rule, VoicePad's `docs/llm-transform-investigation.md` found Mandarin being
translated. Fixtures can check prompts and reply handling exactly; model quality needs a scored run.

### Starting the final pass early (built for Android's NPU; proposed elsewhere)

VoicePad on Android redoes the whole note at each pause instead of joining pieces; see
[what was measured](android/engine/README.md). The rest is the original proposal.

Start at the first pause instead of after auto-split, so the text is ready when the note ends.

- **Speech that follows a pause does not make the earlier audio wrong.** So keep the finished
  piece and transcribe only what is new, rather than throwing it away.
- At the split, use the best text ready: the whole note in one go, else the joined pieces,
  else the live words. Short notes can be redone whole at each pause; long ones add pieces.
- Pieces may read worse than a whole pass (a full stop mid-sentence, less context). Not
  measured; measure this first.
- **Time available.** With a 3 s auto-split, silence is confirmed after 0.25 s but only
  noticed on the next 1.2 s tick, which leaves about 1.5 to 2.75 s. From the speeds in the
  code comments that covers roughly 8 to 20 s of audio on an M4 Max and 2 to 7 s on a phone. This is a head start on top of
  today's 5 s (Mac) or 10 s (Android) wait, not a replacement for it.
- **Stopping.** The Mac can stop between words. Android's call cannot be interrupted, so it
  must run to the end, which is one more reason to keep the piece. The split must also take
  over a pass already running: today Android sees the model busy and keeps the live text.
- **Busy computer.** No app reads load or heat today. Use how far behind the live text is,
  power mode, heat and the last pass's speed. CPU load misses the Neural Engine, where the
  Mac model runs. Live text always goes first.
- Nothing is saved, copied or pasted until the note really ends.

The planner (pauses, time and speed in; start, keep, join or stop out) is plain logic and
belongs here. Each app runs the model.

## Decisions

Settled by what most existing guards do, and open to change:

- Words split on Unicode whitespace, so U+3000 and no-break spaces count. Kotlin on a
  desktop JVM disagrees. Android's regex engine is believed to be Unicode-aware, which
  would mean phones already behave this way, but that has not been checked on a device.
- Accents are compared as written. Swift treats composed and decomposed é as equal.
- The unit separator (U+001F) is not whitespace. Python says it is.
- **The dictionary is a list of pairs, `spoken → written`.** A bare spelling entry — what
  VoicePad and Apple store today — is the case where the two are equal, so the migration is
  mechanical. This is the one signature that changes their stored format.
- **Auto-split carries "every N minutes" in the shared rule** although Android has no such
  mode yet; an app still chooses which modes it offers. The default stays 3 s (5 s on Linux).
- **A note is never split while the detector is more than one tick (1.2 s) behind the
  recorder.** That one guard is the PR #136 fix, and keeping it in the shared rule is what
  stops a new app reintroducing the bug.
- **Room noise never drops audio.** Once someone has spoken, a sound of up to 1.1 s and under
  6 dB over the room no longer holds off the end of the note, but it is still transcribed. Real
  words were measured 3 to 5 dB over a Mac's room level.
- **The filler list is the Mac's longer one**, because it was measured on Parakeet noise:
  `mm-hmm`, `mhmm`, `mhm`, `uh-huh` and the rest are answers to silence, not speech.

Open:

- **Auto-split has split in two.** voicepad Android has 1 s, 4 s and custom silences and
  no "every N minutes". Coder, Apple and Linux have "every 5, 15 or 30 minutes"; Linux
  also has custom. The default is 3 s everywhere except Linux, where it is 5 s.
- **UniFFI is held at 0.32.2** because the C# generator (`uniffi-bindgen-cs` 0.12.1) targets
  it. C# passes all 28 fixtures, run on a Mac with .NET 8; not yet run on Windows.
- **How apps get the Rust library.** Prebuilt packages from releases, as `android/engine` does, look
  better than a submodule: CI and many checkouts would not each need Rust.
