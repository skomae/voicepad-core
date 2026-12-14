# voicepad-engine

On-device models for Android, as one AAR with no dependencies besides Kotlin's standard library:

| | |
|---|---|
| `LlamaModel` | GGUF text models on the CPU or the Hexagon NPU (llama.cpp): streaming, or held to a grammar |
| `Npu` | whether this phone's Hexagon NPU may be used |
| `Qwen3Asr` | Qwen3-ASR 0.6B speech recognition on the NPU |

It holds no app decisions: settings, downloads, prompts and when to run a model stay in each app.
`arm64-v8a` and `x86_64`, Android 8 and later. The NPU is `arm64-v8a` only, and only on chips it was
tested on (`Npu.CHIPS`).

## Use it

1. Put the AAR from this repo's releases in `app/libs` and add `implementation(files(...))`.
   Pin its SHA-256 when a build downloads it.
2. Set `packaging { jniLibs.useLegacyPackaging = true }`. llama.cpp picks its CPU code at runtime
   from the extracted library folder.
3. Don't also ship another copy of llama.cpp: both carry `libllama.so` and `libggml*.so`.
4. **Mark every NPU call on disk before it starts and clear the mark after.** The NPU's driver code can
   close the app instead of returning an error, so this is how the app knows to offer the CPU at the next
   start. VoicePad's `CrashGuard` is an example.
5. Run one NPU job at a time. All calls block, so use a background thread.

A text model goes on the NPU with the same kernel directory the ASR uses, and stays on the CPU when it
is left out:

```kotlin
val model = LlamaModel.load(file, context.applicationInfo.nativeLibraryDir, threads = 4, npuKernelDir = null)
val onNpu = LlamaModel.load(file, dir, threads = 4, npuKernelDir = Npu.unpackKernel(context).absolutePath)
    ?: LlamaModel.load(file, dir, threads = 4) // the caller decides, after its own mark on disk
```

Measured on the Find N6 (LFM2.5-1.2B Q4_K_M, 4 threads): 54.7 against 32.1 tokens/s, a 129-token prompt
in 56 ms against 1548 ms, and 54-55 tokens/s where the CPU drops to 6-32 under load. Loading for the NPU
never falls back to the CPU by itself: it returns null instead.

An app must include the notices in `assets/licenses/voicepad-engine.txt`; the AAR adds that file to the APK.
The AAR's manifest also declares `libcdsprpc.so` as an optional native library
(`<uses-native-library>`); manifest merging carries it into the app, which is what lets the
NPU probe load the Snapdragon driver on Android 12+. Never strip that declaration.

## Build it

```sh
cd android
./gradlew :engine:testReleaseUnitTest :engine:assembleRelease
```

The AAR lands in `engine/build/outputs/aar/`. Needs JDK 17 and the Android SDK; the NDK, CMake and
llama.cpp 1.0.0 are fetched. Releases are built by `.github/workflows/android-engine.yml`, so no
one's folder names end up in them. The NPU's own files are prebuilt: see [hexagon/](hexagon/README.md).

## Speed on the Find N6 (Snapdragon 8 Elite Gen 5)

Qwen3-ASR on the NPU took 1.1-1.25 s for 10 s of speech, 2.0-2.4 s for 20 s and 5.4-6.0 s for 49 s,
inside an installed app. It holds about 2.1 GB while loaded. The same model in llama.cpp on the CPU took
12.3 s for 20 s, on a warm phone running from adb.
