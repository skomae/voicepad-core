#pragma once

#include <string>

#include "ggml-backend.h"

// The phone's Hexagon NPU, as one device any model in this library can be loaded onto:
// Qwen3-ASR (npu_asr_jni.cpp) and text LLMs (llama_jni.cpp). Both are linked into
// libvoicepad_engine.so, so this is also the only place that can set the environment
// variables the backend reads while registering — the first caller decides them and
// every later one gets the same device back.
//
// None of this may run before Npu (Kotlin) has said yes: the NPU's driver code closes
// the app instead of returning an error.
namespace voicepad::hexagon {

// The loaded libggml-hexagon.so, or null when this build has none. Never closed: ggml
// keeps pointers into it once registered.
void * lib(const std::string & native_lib_dir);

// Loads the Snapdragon NPU's driver library before htpdrv_init tries to. The bare
// name only resolves when the app's manifest declares libcdsprpc.so with
// <uses-native-library> (the engine AAR's manifest does that, so manifest merging
// carries it into every app). If the bare name still fails, try the known vendor
// paths before giving up. Never closed: the driver stays loaded for the process.
// Returns the loaded handle, or null when every candidate failed.
void * preload_cdsp_driver();

// Registers the Hexagon backend and returns its device, or null. ggml's own loader skips
// this library (built with GGML_BACKEND_DL=OFF, it has no ggml_backend_init), which is
// what we want: it's only ever registered on a phone Npu.kt approved. Calling it twice
// returns the device registered the first time.
//
// [skel_dir] must be absolute: the backend builds `file://<skel_dir>/libggml-htp-vNN.so`,
// and a relative one becomes `file:///libggml-htp-vNN.so`, which fails at session open
// with 0x80000406.
ggml_backend_dev_t register_npu(const std::string & native_lib_dir, const std::string & skel_dir);

}  // namespace voicepad::hexagon
