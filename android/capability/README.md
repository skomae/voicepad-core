# voicepad-capability

Decides what a phone can run: which speech model suits the languages someone speaks, which model to step down
to when that one is too slow, and whether the recogniser is keeping up. One small AAR with no native code and
nothing to add.

| | |
|---|---|
| `SpeechEngines` | the ladder: the languages each model reads, its download size, `ranked` (best first, Whisper turbo always last), `recommended` (installed first, else the best to download), and `lighter` — the step down that refuses to lose a language |
| `Tier` | the static gate: weak RAM, few cores or a 32-bit ABI is LITE, with the line drawn by `Limits` |
| `Speed` | real-time factor, the rolling window that says "too slow", and `behindSeconds` — how much finished speech is waiting for a model call |
| `Gpu` | the Vulkan gate: the Adreno model parsed out of a renderer string, the 830 floor, and the blocklist of drivers that compute nonsense |
| `Soc` | the chip id out of `Build.SOC_MODEL`, `ro.soc.model` or the `Hardware :` line of `/proc/cpuinfo` |
| `Npu` | the Hexagon gate: which chip ships which generation, and the one decision (verified chip, shipped generation, kernel unpacked, user opted in) with a `Reason` for the log |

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

val gpu = Gpu.allowsOffload(renderer, backendBuilt = true)  // renderer from your EGL probe; false = CPU
val soc = Soc.chipId(Build.SOC_MODEL) ?: Soc.chipId(Soc.hardwareFromCpuInfo(readProcCpuInfo()))
val npu = Npu.allowsRun(soc, arch, kernelUnpacked = skelOnDisk(), optedIn = settings.npuOn)
log("npu: " + Npu.explain(soc, arch, kernelUnpacked = skelOnDisk(), optedIn = settings.npuOn))
```

## The GPU and the NPU

The two accelerators fail in opposite ways, and both failures are worse than being slow.

**Vulkan fails quietly.** The Adreno 650 in the Retroid Pocket Flip 2 (SD865, 2023 driver) hands out non-null
loader stubs for Vulkan 1.2 entry points it never implemented — calling one is a SIGSEGV — and its shader
compiler cannot link the backend's SPIR-V. **The Adreno 840 in the OPPO Find N6 fails the other way:** the
driver runs the backend at full speed and computes wrong results, so the output is nonsense rather than a crash.

So `Gpu` is an allow list with a floor and a blocklist:

- `MIN_ADRENO_MODEL = 830`. Below it, a non-Adreno, or a probe that returned null/empty/garbage → CPU-only, which
  is where KLEIDIAI is the verified fast path.
- **Untested 830 and later models are allowed.** The floor is a driver *generation*, not a list of phones: an
  Adreno 835 or 850 nobody has run is the same family as the ones that work, and requiring a test per phone would
  make the gate a device allow list that only grows by shipping an app update.
- `BROKEN_MODELS = setOf(840)`. Membership means exactly one thing: *the driver runs the backend and computes
  wrong results.* Fast is not the question.

### Why the 840 is blocked (decided 2026-12-13)

LFM3-1.7B and Qwen3-ASR both produced nonsense on the Find N6's Adreno 840 on 2026-12-12 — measured by the user
and, independently, by a previous session, with the same models fine on the CPU. splort's committed gate had it
the other way round on a note reading "~19.7 tok/s verified"; that was a **speed** measurement and never a
correctness one.

The rule that came out of that session, and the reason a floor alone can never be enough:

> Before allowing a model, read the text it writes. Speed alone proves nothing.

A gate that only asks "is it fast enough" cannot see this bug: the tokens per second were excellent. Correctness
has to be read off the output, and until it has been, the model number belongs in `BROKEN_MODELS`.

### The NPU aborts instead

The Hexagon backend has **no CPU fallback**: at session open it either brings the NPU up or throws, and that throw
through JNI kills the process. Three facts must agree, and each is one the app already holds:

| fact | from | why it must be checked |
|---|---|---|
| the chip | `Soc.chipId` of `Build.SOC_MODEL`, `ro.soc.model` or `/proc/cpuinfo` `Hardware :` | a chip nobody ran is a chip nobody read the output of |
| the generation | the FastRPC capability query (safe: opens no session, loads no kernel) | it must equal `Npu.NPUS[chip]` — the generation *that chip* ships — not one constant for every phone |
| the state | the unpacked kernel on disk; the user's switch | a kernel not in the APK, or not extracted, is itself an abort |

`NPUS = {SM8850 → 81}` today: Snapdragon 8 Elite Gen 5 on Hexagon v81, verified on the Find N6. The Snapdragon
8 Gen 2 (SM8550, v73) is deliberately absent — no v73 kernel ships, and the AYN Thor's device tree disables the
CDSP entirely, so the query answers -1 and the model never loads. Listing it would only make every app on that
phone try and fail.

`allowsRun` answers yes only when all four hold; `explain` answers the same question with the first fact that
failed — `UnknownChip`, `WrongGeneration`, `NoKernel`, `NotOptedIn` — so every app's log line says the same
thing. `Reason.AppShipsNoNpu` is there for the app that ships no kernel at all: no decision here returns it,
because such an app never asks.

### What stays in the app

- **`backendBuilt`** — whether the APK contains `libggml-vulkan.so`. The engine's does not; splort's does. Nothing
  in here can see that, so the app that built the native code says so.
- **The probes.** The EGL renderer string and the FastRPC arch number are platform reads. They stay in the
  engine's JNI (or splort's `LlamaJni`) and arrive here as arguments. `Soc` parses text; it does not read
  `/proc/cpuinfo` itself.
- **The opt-in default.** `optedIn` has no default on purpose: splort ships the NPU **off** (slower than Adreno for
  the 4B–8B models it chats with, and an unsupported op aborts), VoicePad and Universal ship it **on** (Qwen3-ASR
  is 5–10× faster there). Both are right for their app.
- **Crash marking**, and the "offer the CPU next start" dialog. `CrashGuard` differs per app; the gate only ever
  says yes or no.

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

`GpuTest`, `SocTest` and `NpuTest` are splort's `VulkanGateTest`/`HtpGateTest` ported case for case — the real
`GL_RENDERER` strings, `Build.SOC_MODEL` and cpuinfo lines, and `htpdrv_get_arch` values — so a policy that two
apps share cannot drift back apart. One case is reversed from splort's committed copy on purpose: the Adreno 840
is blocked (see above), and `GpuTest` fails if anything re-admits it without reading a model's output first.

Releases are built by `.github/workflows/android-capability.yml`. Run it by hand with a version to publish
`capability-v<version>`, with the AAR and its SHA-256.
