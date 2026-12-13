# voicepad-capability

Decides what a phone can run: which speech model suits the languages someone speaks, which model to step down
to when that one is too slow, and whether the recogniser is keeping up. One small AAR with no native code and
nothing to add.

| | |
|---|---|
| `SpeechEngines` | the ladder: the languages each model reads, its download size, `ranked` (best first, Whisper turbo always last), `recommended` (installed first, else the best to download), and `lighter` — the step down that refuses to lose a language |
| `Tier` | the static gate: weak RAM, few cores or a 32-bit ABI is LITE, with the line drawn by `Limits` |
| `Speed` | real-time factor, the rolling window that says "too slow", and `behindSeconds` — how much finished speech is waiting for a model call |

Strings and numbers in, a decision out. It never reads the device: RAM, cores, ABIs, what is installed and how
long a turn took are all arguments.

## Use it

1. Put the AAR from this repo's `capability-v*` releases in `app/libs` and add `implementation(files(...))`.
   Pin its SHA-256 when a build downloads it.
2. There is nothing else to add — no coroutines, no support library. Kotlin 2.1 and later can read the library.
   Android 8 and later.
3. Its manifest adds no permissions and no services.

```kotlin
val tier = Tier.detect(info.totalMem, Runtime.getRuntime().availableProcessors(), Build.SUPPORTED_ABIS.toList())

val engine = SpeechEngines.recommended(spokenLanguages, installed = installedEngines)
val down = SpeechEngines.lighter(engine, spokenLanguages)   // null: tell the truth, see below

if (Speed.tooSlow(recentRtfs)) stepDown()                   // last 3 turns averaged over 1.5× real time
val behind = Speed.behindSeconds(audioEnd, oldestPendingEnd, sampleRate)  // 0 while it keeps up
```

## The ladder

Best first. Whisper turbo is always last, and only answers when the language is outside everything above it.

| rank | model | reads | MB |
|---|---|---|---|
| 1 | `PARAKEET_V3` | the 25 European languages, per sentence | 490 |
| 2 | `AUTO_ASIAN` | Parakeet v3 + SenseVoice: European and East Asian together | 655 |
| 3 | `PARAKEET_V2` | English only | 480 |
| 4 | `SENSE_VOICE` | Mandarin, Cantonese, Japanese, Korean, English | 165 |
| 5 | `WHISPER_SMALL` | ~100 languages | 640 |
| 6 | `WHISPER_SMALL_EN` | English only | 640 |
| 7 | `WHISPER_BASE_EN` | English only | 210 |
| 8 | `WHISPER_TINY_EN` | English only | 120 |
| 9 | `WHISPER_TURBO` | ~100 languages — **last resort** | 560 |

Two columns of that table are policy, not arithmetic:

- **Turbo is the last resort.** An app that ranks by coverage alone hands Whisper turbo to everyone, which is
  what three apps did before this: it is the most accurate Whisper and the slowest model of the lot. Here it is
  reachable only for a language nothing else reads, and an installed turbo is not a reason to use it either.
- **Without English, SenseVoice takes Auto Asian's place.** With English spoken, Auto Asian's Parakeet half is
  what reads it better and that is what the extra 490 MB buys. Without it, SenseVoice does the same job for a
  quarter of the download.

## Stepping down

`lighter(from, languages)` returns the next rung down only if that rung still understands everything the user
speaks, and **null** when it doesn't. Parakeet v3 → Parakeet v2 drops 24 European languages for English only,
which is what VoicePad did silently; here a French speaker gets null and the app can say "this phone can't keep
up" — its own words, its own screen.

| from | to | null when |
|---|---|---|
| `PARAKEET_V3` | `PARAKEET_V2` | anything other than English is spoken |
| `AUTO_ASIAN`, `WHISPER_TURBO`, `WHISPER_SMALL` | `SENSE_VOICE` | a language outside English and East Asian is spoken |
| `WHISPER_SMALL_EN` | `WHISPER_BASE_EN` | a language other than English is spoken |
| `PARAKEET_V2`, `SENSE_VOICE`, `WHISPER_BASE_EN`, `WHISPER_TINY_EN` | — | always: already the lightest rung |

## What stays in the app

- Download URLs, archive names, hashes, whether a model is installed, and the load/release itself.
- The thresholds: `Tier.Limits` (3.8 GB / 6 cores by default — VoicePad's numbers, because they are the stricter
  of the two) and `Speed.Window` (3 turns / 1.5× by default). A phone that is fast for long notes may be slow for
  short turns, so each app passes its own.
- The RTF accumulator: it has to clear the list when the engine changes, since one model's slowness says nothing
  about another's.
- What the UI says, and when. Crash-driven downgrade too: it is a per-app dialog.

## Build it

```sh
cd android
./gradlew :capability:testReleaseUnitTest :capability:assembleRelease
```

The unit tests are the fixtures: the language tables, the full ranking for each kind of language set (pinned, so
a change to the order is a deliberate edit), `understands` per model, the sizes, the `Tier` boundaries, the RTF
window rule, the backlog arithmetic, and every `lighter` rung including the nulls.

Releases are built by `.github/workflows/android-capability.yml`. Run it by hand with a version to publish
`capability-v<version>`, with the AAR and its SHA-256.
