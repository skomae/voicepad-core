# voicepad-speechoutput

Says a spoken reply through the app's local voices when there is one for the language and it is
installed, otherwise through the phone's own text-to-speech. Consolidates the `SpeechOutput` class
that each VoicePad-family app carried: one small Android AAR, no native code, no androidx.

| | |
|---|---|
| `SpeechOutput<V>` | the player: `say` replaces, `enqueue` queues with a `CompletableDeferred<Unit>`, `stop` cancels synchronously; playback, WAV cache, clip resolution, phone-TTS fallback, download state |
| `LocalVoiceSpec` | the facts the player needs about a local voice: `id` (cache key), `displayName`, `languages` |
| `LocalVoiceEngine` | one loaded on-device engine: `prepare`, `unknownWords`, `synthesize`, `release` |
| `Voices<V>` | the app's voices: `all`, `forLanguage`, `isInstalled`, `engine`, `install`, `discard` |
| `Messages` | the app's wording: `noSystemVoice`, `omittedWords` |
| `SpeechState<V>` | `activeId`, `generating`, `playing`, `useLocalVoices`, `voices`, `error` as a `StateFlow` |
| `VoiceStatus` | `NotDownloaded`, `Downloading(progress, source)`, `Ready`, `Failed(message)` |
| `Audio` / `Wav` | mono float samples + rate; peak-normalised 16-bit mono WAV writer (`saveNormalized`) |
| `defaultSystemLocale` | the shared phone-engine locale mapping: `yue` → `zh-HK` (overridable) |

## Use it

1. Put the AAR from this repo's `speechoutput-v*` releases in `app/libs` and add
   `implementation(files(...))`. Pin its SHA-256 when a build downloads it.
2. Add `org.jetbrains.kotlinx:kotlinx-coroutines-android` 1.10 or later. A plain AAR file can't ask
   for it; every app already has it. Kotlin 2.1 and later can read the library. Android 8 and later.
3. Its manifest adds one `<queries>` entry for `android.intent.action.TTS_SERVICE` (needed on
   Android 11+ to see the phone's engines). No permissions, no services.

```kotlin
enum class LocalVoice(
    val archive: String,
    override val displayName: String,
    override val languages: Set<String>,
) : LocalVoiceSpec {
    KITTEN_EN(..., "Kitten (English)", setOf("en")),
    MELO_ZH(..., "MeloTTS (Mandarin)", setOf("zh"));
    override val id get() = name // preserves cached clips
    companion object { fun forLanguage(language: String) = entries.firstOrNull { language in it.languages } }
}

class AppVoices(private val context: Context) : Voices<LocalVoice> {
    private val files = LocalVoiceFiles(context)
    override val all = LocalVoice.entries
    override fun forLanguage(language: String) = LocalVoice.forLanguage(language)
    override fun isInstalled(voice: LocalVoice) = files.isInstalled(voice)
    override suspend fun install(voice: LocalVoice, report: (Double, String?) -> Unit) =
        files.install(voice, progress = { report(it, null) })
    override suspend fun engine(voice: LocalVoice) = object : LocalVoiceEngine {
        private val synth = CrashGuard.during(Risky.LOCAL_VOICE) { LocalSynthesizer(voice, files.directory(voice)) }
        override fun prepare(text: String) = if (voice == LocalVoice.KITTEN_EN) SpeechText.spellNumbers(text) else text
        override fun unknownWords(text: String) =
            synth.knownWords?.let { SpeechText.unknownWords(text, it) }.orEmpty()
        override suspend fun synthesize(text: String) =
            CrashGuard.during(Risky.LOCAL_VOICE) { synth.generate(text) }?.let { Audio(it.samples, it.sampleRate) }
        override fun release() = synth.release()
    }
}

object AppMessages : Messages {
    override fun noSystemVoice(language: String, declinedVoice: String?) =
        if (declinedVoice != null) "This phone has no text-to-speech engine, and $declinedVoice doesn't know a word in this line."
        else "This phone has no text-to-speech engine, and VoicePad's own voices only cover English and Mandarin — not “$language”."
    override fun omittedWords(words: List<String>) =
        "Kitten has no pronunciation for ${words.joinToString(", ") { "“$it”" }}, so it left " +
            (if (words.size == 1) "that word" else "those words") + " out."
}

val speech = SpeechOutput(
    context = this,
    voices = AppVoices(this),
    messages = AppMessages,
    localVoicesEnabled = prefs.getBoolean("useLocalVoices", true),
    onLocalVoicesChanged = { prefs.edit { putBoolean("useLocalVoices", it) } },
    log = { m, e -> DebugLog.w("SpeechOutput", m, e) },
)
```

`systemLocale` defaults to `defaultSystemLocale` (`yue` → `zh-HK`); pass your own lambda to override.
The deferred from `enqueue` completes once the clip played, fails if the line couldn't be made, and
is **cancelled** (`CancellationException`) if `stop()` or a replacing `say()` drops it — a retry
predicate should retry failures but not cancellations.

## Rules the library owns

- **Queue:** `say(id, text, language)` replaces everything playing or queued, and saying the same
  `activeId` again toggles it off; `enqueue` appends in call order and returns a
  `CompletableDeferred<Unit>`; `stop()` drops the queue, cancels every dropped deferred, releases the
  player and leaves `state.playing == false` before it returns.
- **Clip resolution:** local voice if `useLocalVoices` and installed → prepare → cache hit → else
  unknown-word check; unknown words on a phone that can speak the language fall back to phone TTS,
  otherwise the line is synthesised locally and the omitted words are named. No local voice (or
  declined) → phone TTS.
- **Cache:** `cache/tts`, key `SHA-256("2|engine|language|text").take(32).wav` (`engine` is the voice
  `id` or `"system"`), `.part` then rename, mtime touched on hit, trimmed to 150 MB oldest first
  (`cacheBytes` overridable).
- **Phone TTS:** engine presence checked once via `queryIntentServices(TTS_SERVICE)`; one
  `TextToSpeech` under a mutex with an 8 s init timeout and dead-instance release; per-language
  `systemCanSpeak` cached once per language; `synthesizeToFile` cached as `"system"`.
- **Downloads:** one job per voice, percent-throttled progress, `Downloading(progress, source)` →
  `Ready`/`Failed`; a failed install calls `Voices.discard(voice)`; `installNow` joins a running
  download and waits.
- **Half-duplex:** `state.playing` is true exactly while audio is audible and `stop()` clears it
  synchronously; muting the app's microphone while `playing` stays in the app.

## What stays in the app

- The voices, the synthesizer (`sherpa-onnx`, `LocalVoiceSpec`/`LocalVoiceEngine`), the download
  bytes/files (`Voices.install`/`discard`), `CrashGuard`, the voice list and `knownWords`.
- The missing-voice rule: **the library neither downloads nor blocks behind the app's back.** Return an
  uninstalled voice from `Voices.forLanguage` to have the player download it in the background
  (VoicePad/Universal); return `null` when it isn't installed to keep the offer/refuse decision in
  the app (splort).
- `useLocalVoices` persistence and UI, wording (`Messages`), the retry budget and turn unmarking, and
  the microphone/echo window.

## Build it

```sh
cd android
./gradlew :speechoutput:testReleaseUnitTest :speechoutput:assembleRelease
```

Unit tests pin the cache-key golden values, the WAV writer bytes against the existing apps' output,
queue order/toggle/failure/cancellation semantics against a fake player, and the per-language
phone-voice decision including the `yue` → `zh-HK` default.

Releases are built by `.github/workflows/android-speechoutput.yml`. Run it by hand with a version to
publish `speechoutput-v<version>`, with the AAR and its SHA-256.
