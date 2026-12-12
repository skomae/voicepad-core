# Hexagon NPU files

Qwen3-ASR can run on a Snapdragon's neural processor (see `Npu.kt`, `Qwen3Asr.kt` and `npu_asr_jni.cpp`). That takes two prebuilt files, both compiled from the same llama.cpp 1.0.0 source this build downloads (`ggml/src/ggml-hexagon`):

| File | Runs on | sha256 |
|---|---|---|
| `hexagon/arm64-v8a/libggml-hexagon.so` | the phone's CPU: ggml's NPU backend | `233d45bc9814feb03a8b2f4e7f74ef8b9cf050d0b55bbc5ce42bef0aa74caebf` |
| `src/main/assets/hexagon/libggml-htp-v81.so` | the NPU itself (v81) | `fb8e4d0c4a677334a4f54257094f1dc1b097b6b8619c86a57db83c730d970e69` |

They're prebuilt because they need Qualcomm's Hexagon toolchain, which only comes in a Linux container. `rebuild.sh` makes them again (it hasn't been run from this repo yet). The first one is committed without its debug information, as the app build would strip it anyway (9 MB to 1 MB).

**Rebuild both whenever llama.cpp is updated.** ggml's internal structures are shared between these files and the rest of the library. `npu_asr_jni.cpp` refuses a backend whose API version differs, but that doesn't catch every change.

## Why so few phones

This backend closes the app instead of falling back when something is wrong, so `Npu` allows only chips it was tested on. To add one: run `Qwen3Asr` on it, then add its name to `Npu.CHIPS`. A chip with another NPU generation also needs that generation's `libggml-htp-vNN.so`.

## The one operation kept off the NPU

`GGML_HEXAGON_OPFILTER=REPEAT`: without it, Qwen3-ASR's audio encoder aborts on the Find N6. With only that operation on the CPU, clips from 0.3 to 60 seconds, silence and noise all ran.
