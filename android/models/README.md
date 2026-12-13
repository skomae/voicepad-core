# voicepad-models

Downloads model files on Android, and checks them without making anyone wait. One small AAR with no native
code, so apps that bring their own llama.cpp can use it too.

| | |
|---|---|
| `ModelFetcher` | downloads a file: continues after a dropped connection or a closed app, hashes it on the way, and can unpack an archive while it arrives |
| `BlindLoad` | loads a model at once and checks its files behind it |
| `FileCheck` | remembers which files were found whole, so each is read only once |
| `NotificationKeepAlive` | keeps a download going with the screen locked |
| `MobileDataGate` | asks before a big download on mobile data, or waits for Wi-Fi |

It knows nothing about any particular model: names, addresses, hashes and where files go stay in each app.
Unpacking does too, since every app already has a library for it.

## Use it

1. Put the AAR from this repo's `models-v*` releases in `app/libs` and add `implementation(files(...))`.
   Pin its SHA-256 when a build downloads it.
2. Add `org.jetbrains.kotlinx:kotlinx-coroutines-android` 1.10 or later. A plain AAR file can't ask for it.
   Kotlin 2.1 and later can read the library. Android 8 and later.
3. Its manifest adds a `dataSync` foreground service and the permissions for it. On Android 13 and later the
   notification shows only if the app has `POST_NOTIFICATIONS`; the download runs either way.

```kotlin
val fetcher = ModelFetcher(appScope, NotificationKeepAlive(context, R.drawable.ic_download, "Model downloads", "Downloading", 4100))
val blind = BlindLoad(appScope)

val source = ModelSource(url, bytes = 428_000_000, sha256 = "…")
val fetched = fetcher.fetch(source, file, "Speech model") { progress = it }
val model = blind.load(listOf(ModelFile(fetched.file, source.sha256)), onDamaged = { unloadAndDownloadAgain() }) {
    Model.load(fetched.file)
}
```

- **Hashes:** GitHub states one for each release asset (`digest` in its API) and Hugging Face for each large
  file (`lfs.oid`). Use a Hugging Face link with the commit in it, not `main`, or an updated file will look damaged.
- **Never load code blind.** `BlindLoad` is for model data. Check a `.so` first with `FileCheck.check`.
- **A damaged file can crash native code.** The next start then checks before loading. Ask
  `BlindLoad.closedUnchecked` before blaming such a crash on the NPU or GPU.
- **Copy a model elsewhere only once it's checked**, and leave out `*.checked`, `*.unchecked`, `*.part` and `*.part.from`.
- **Archives:** `fetchAndUnpack` returns only when the archive was found whole, because what was unpacked has no
  published hash of its own. Hashing happens during the download, so this costs no waiting.
- **Sign-in tokens** go in `ModelSource.token`. Only the site in `url` gets it, never one it redirects to.
- Download one file to one place at a time.

## Build it

```sh
cd android
./gradlew :models:testReleaseUnitTest :models:assembleRelease
```

Releases are built by `.github/workflows/android-models.yml`.
