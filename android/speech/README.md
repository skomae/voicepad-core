# voicepad-speech

Says a reply while it is still being written: each sentence the moment it closes, in order, and silence the
moment the reply is stopped or replaced. One small AAR with no native code and nothing to add.

| | |
|---|---|
| `SpokenStream` | text arriving in pieces → whole sentences out, one at a time, as they close |
| `SpeechText` | numbers, times and prices in words; stage directions and unsayable symbols removed; `chunks` for a reply that is already whole; `unknownWords` for a pronunciation dictionary |
| `Voice` | the playback side, implemented per app: `say(id, text, language)`, `stop()` |
| `SpokenReply` | `start` / `push` / `finish` / `stop` — a new reply silences the old one, a stopped reply says nothing more, and sentences reach the voice in call order |

It knows nothing about any particular voice or LLM: the TTS engine, the WAV cache, the audio session, which
language a sentence is spoken in, and the "read replies aloud" setting all stay in each app.

## Use it

1. Put the AAR from this repo's `speech-v*` releases in `app/libs` and add `implementation(files(...))`.
   Pin its SHA-256 when a build downloads it.
2. There is nothing else to add — no coroutines, no support library. Kotlin 2.1 and later can read the library.
   Android 8 and later.
3. Its manifest adds no permissions and no services.

```kotlin
// Once, in the app: the playback side.
class Player(private val speech: SpeechOutput) : Voice {
    override fun say(id: String, text: String, language: String) = speech.say(id, text, language)
    override fun stop() = speech.stop()
}

val reply = SpokenReply(SpokenStream(), Player(speech)) { sentence -> languageOf(sentence) }

reply.start("turn-42")          // silences whatever was playing, drops its leftovers
reply.push("The first sentence. ")   // says "The first sentence." now, mid-generation
reply.push("And the sec")
reply.finish()                  // says the unterminated tail
reply.stop()                    // user interrupted: nothing more from this reply
```

`say` is called in order from one writer, so an implementation needs no lock of its own. It may block.

## Rules the library owns

- **A sentence is said only once it is closed.** The boundary is `(?<=[.!?])\s+|\n+` — punctuation *and*
  whitespace after it — so `3.` is not a sentence while `3.5` may still be arriving. Everything still open is
  held until `finish()`, which is why the last sentence of a reply is said even without a full stop.
- **A boundary inside a `*stage direction*` is not a boundary.** Splitting there would leave the asterisks
  unbalanced and the direction would then be read out loud instead of skipped.
- **The output depends on the text, not on where the deltas fell.** The same reply arriving as one blob or as
  fifty tokens produces exactly the same sentences — which is what makes this testable without a device. A
  sentence longer than the cap (240 characters by default) is still hard-split, because the voice needs
  something it can say.
- **A new reply cancels the old one**, and a stopped reply says nothing more even if deltas keep arriving: the
  buffer is dropped, the voice is stopped, and the next `start()` begins again. Half-duplex holds because a stop
  has taken effect before it returns — the microphone can be opened straight after.
- **Ids are stable per reply**: `"turn-42-0"`, `"turn-42-1"`, in the order spoken, so a player that numbers or
  retries lines never mixes two replies up.

## What stays in the app

- The voice itself (`TextToSpeech`, a local Kitten/MeloTTS synthesizer), the WAV cache, `MediaPlayer`, audio
  attributes, muting the microphone while speaking.
- Which language a sentence is spoken in: `SpokenReply` asks `languageOf(sentence)`.
- The missing-voice rule. A voice that isn't installed is offered, never downloaded behind the user's back —
  that is a product decision, so it lives with the `Voice` implementation.
- The cleaner, if the language is not English: `SpokenStream(clean = ...)`. `SpeechText.forSpeech` is the English
  one, and the default.
- The setting and the UI.

## Build it

```sh
cd android
./gradlew :speech:testReleaseUnitTest :speech:assembleRelease
```

The unit tests came from splort, where this code grew, and are the acceptance tests for the port: every way of
cutting a reply into deltas produces the same sentences, stage directions and decimals are not sentence ends,
the tail is said, and `SpeechText`'s number, dictionary and chunking rules. `SpokenReplyTest` pins the ordering
and interruption rules, including deltas from several threads and a stop that must not be overtaken.

Releases are built by `.github/workflows/android-speech.yml`. Run it by hand with a version to publish
`speech-v<version>`, with the AAR and its SHA-256.
