# voicepad-recorder

Captures the microphone on Android: 16 kHz float samples in memory, a 16-bit WAV alongside, level meters, device
routing — and a warning when another app takes the microphone. One small AAR with no native code.

| | |
|---|---|
| `AudioRecorder` | records the microphone, pauses and resumes without ending the recording, rebuilds a stream that went quiet, splits into several files |
| `MicBusy` | whether another app has the microphone, and the words to say so |
| `WavFile` | the WAV header, its repair after a crash, and reading it back in pieces |
| `Levels` | RMS → 0..1 for meters (−50 dB … 0 dB) |
| `InputDeviceNaming` | the name of the mic in use, as the phone describes it |
| `AudioSources` | the audio sources that suit close speech, room sound and a distant loudspeaker |

It knows nothing about any particular app. Transcription, the note store, the watchdog that decides when to restart,
and every screen stay in each app.

## Use it

1. Put the AAR from this repo's `recorder-v*` releases in `app/libs` and add `implementation(files(...))`.
   Pin its SHA-256 when a build downloads it.
2. It needs `RECORD_AUDIO`, which its manifest asks for; ask for it at runtime yourself. Kotlin 2.1 and later can
   read the library. Android 8 and later. There is nothing else to add — no coroutines, no support library.
3. One recorder per process, kept across screens; the calls belong on the main thread.

```kotlin
val recorder = AudioRecorder(context)
recorder.onMicBusyChanged = { busy, reason -> if (busy) banner(reason) }
recorder.start(file, audioSource = AudioSources.NEAR_FIELD, channels = 1)

recorder.pause()           // the mic closes, a second of silence is appended, the file carries on
recorder.resume()          // same recording, same positions
recorder.restartCapture()  // a fresh AudioRecord when the stream went quiet; nothing else changes
recorder.switchSource(AudioSources.roomSound(context))
val cut = recorder.switchFile(nextFile) // audio before `cut` is in the old file, after it in the new
recorder.stop()            // the header is written here
```

- **16 kHz, mono float** in memory, because that is what Whisper and Parakeet want. Several channels are kept apart
  for `channelSamples(...)`, while `samples(...)` and the WAV get their average. Android may quietly give fewer
  channels than asked for: check `channelCount`.
- **The WAV header is written in `stop()` and `switchFile()` only.** Patching it while recording means an fsync on
  the capture thread every few seconds, and that fsync drops audio. Until then the file's sizes are zero, which is
  why `WavFile.repair(file)` exists: call it on a file from a session that didn't end, and it sizes the header from
  the audio that reached the disk.
- **`discardBefore(position)`** frees the audio already transcribed, so an hour-long recording doesn't fill RAM. It
  only copies once there are 30 seconds to drop, and gives a grown buffer back.
- **`restartCapture()`** is the fix for a microphone Android still calls open but has stopped feeding. Only a new
  `AudioRecord` brings it back; the recording, file and positions survive. It clears `captureError` when it works
  and says what happened when it doesn't.
- **`pause(silenceSeconds)` / `resume()`** close the mic without ending anything, and the system's microphone
  indicator goes off. The silence is recorded, not skipped, so a sentence that was under way sounds finished.
  Positions never shift.
- `samples(...)` and `channelSamples(...)` return copies, so they are safe to hand to another thread. `level` and
  `channelLevels` are live. Callbacks arrive on the main thread; the reads happen on the recorder's own thread.
- `details()` is for a microphone panel: what the open capture really does — source, buffer, device, noise
  suppressor, session id.

## Another app has the microphone

Android lets a call, a recorder or the assistant take the microphone, and a recording then goes silent with no
error at all. `micBusy` and `onMicBusyChanged` say when that looks to be happening, with a reason fit for the
screen. The recording is never stopped, paused or restarted by the library: what to do about it is the app's
decision, and the library shows no UI of its own.

| signal | where it comes from | how much to trust it |
|---|---|---|
| our capture is silenced | `AudioRecordingConfiguration.isClientSilenced()` (API 29+) | near certain: the framework says it is muting us because another app is capturing |
| the microphone would not open | `AudioRecord.Builder.build()` / state | near certain, and the usual case during a call |
| the capture path went to a call | our configuration's `getAudioSource()` is `VOICE_COMMUNICATION` while we asked for something else (API 29+) | strong |
| another app is recording | `AudioManager.getActiveRecordingConfigurations()` (API 29+), `registerAudioRecordingCallback` (API 24+) | usually right, see below |
| the microphone is muted | `AudioManager.isMicrophoneMute()` | true when it says so; some vendors report it late |
| the stream stopped | `AudioRecord.getRecordingState()` is no longer `RECORDING`, or `getRoutedDevice()` is null | weak on its own; counted after 3 checks (~6 s) |
| the read loop is failing | `read()` returning errors for ~2 s | always available, and the backstop that never needs a newer API |

Per API level, honestly:

- **Android 10 (API 29) and later** has `getActiveRecordingConfigurations()`, so the list can be read at any
  moment. Entries that belong to other apps are anonymised on recent versions: the package and uid are hidden and
  the source reads as `DEFAULT`, so our own entry is found by audio session id. When it can't be found at all, one
  listed recording might be ours, so contention is only claimed from two upwards. That is deliberately timid — a
  wrong "another app has the mic" banner is worse than a late one — and the read-stall backstop covers the rest.
- **Android 8 and 9 (API 26–28)** has the callback but no way to ask for the current list. Recordings that were
  running before we started are invisible; ones that start afterwards are not. `isClientSilenced` doesn't exist
  there at all.
- `getRoutedDevice()` and the recording state are available from Android 7. A phone can report no routed device
  while audio still flows, which is why that one has to persist before it counts.
- `isMicrophoneMute()` reflects the system-wide mute, including privacy switches on some builds. It is a hint, not a
  guarantee.
- The signals are ordered in `MicBusy.decide`, a pure function: the most confident one wins, so silence plus another
  recording plus a mute reads as the silencing, not as three separate complaints. It is unit-tested with no phone
  and no second app.

## Build it

```sh
cd android
./gradlew :recorder:testReleaseUnitTest :recorder:assembleRelease
```

The unit tests cover what can be checked without a microphone: the WAV header and its repair, the meter maths, the
pause and resume transitions, what `discardBefore` drops, and every microphone-busy verdict. Android's
`AudioRecord` can't run on a JVM, so the parts that touch it are kept small and the rest — the buffer, the file, the
meters — is plain Kotlin behind `CapturePipeline`.

Releases are built by `.github/workflows/android-recorder.yml`. Run it by hand with a version to publish
`recorder-v<version>`, with the AAR and its SHA-256.
