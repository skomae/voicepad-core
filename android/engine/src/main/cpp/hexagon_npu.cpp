// The phone's Hexagon NPU: the one registration both models use.
//
// Lifted out of npu_asr_jni.cpp unchanged, so a text LLM opens the NPU exactly the way
// Qwen3-ASR does — same library, same kernel directory, same op filter, same version
// check — instead of carrying a second copy of this and a second llama.cpp with it.

#include "hexagon_npu.h"

#include <android/log.h>
#include <dlfcn.h>

#include <cstdlib>

#include "ggml-backend-impl.h"

namespace voicepad::hexagon {

namespace {

constexpr const char * kTag = "VoicePadEngine";

}  // namespace

void * lib(const std::string & native_lib_dir) {
    // Never closed: ggml keeps pointers into it once registered.
    static void * handle = nullptr;
    if (!handle) {
        handle = dlopen((native_lib_dir + "/libggml-hexagon.so").c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!handle) __android_log_print(ANDROID_LOG_INFO, kTag, "no Hexagon backend (%s)", dlerror());
    }
    return handle;
}

void * preload_cdsp_driver() {
    static void * handle = nullptr;
    if (handle) return handle;
    const char * candidates[] = {
        "libcdsprpc.so",
        "/vendor/lib64/libcdsprpc.so",
        "/system/lib64/libcdsprpc.so",
        "/odm/lib64/libcdsprpc.so",
        "/vendor/lib64/cdsp/libcdsprpc.so",
    };
    for (const char * path : candidates) {
        handle = dlopen(path, RTLD_NOW | RTLD_LOCAL);
        if (handle) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "dspArch: loaded cDSP driver from %s", path);
            return handle;
        }
        __android_log_print(ANDROID_LOG_INFO, kTag, "dspArch: cDSP driver not found at %s (%s)", path, dlerror());
    }
    return nullptr;
}

ggml_backend_dev_t register_npu(const std::string & native_lib_dir, const std::string & skel_dir) {
    if (ggml_backend_dev_t dev = ggml_backend_dev_by_name("HTP0")) return dev;
    preload_cdsp_driver();
    void * handle = lib(native_lib_dir);
    if (!handle) return nullptr;
    if (skel_dir.empty() || skel_dir[0] != '/') {
        // Not fatal here, and not fatal later either: it shows up as a failed session.
        __android_log_print(
            ANDROID_LOG_WARN, kTag, "the NPU's kernel directory must be absolute, got \"%s\"", skel_dir.c_str());
    }

    // Both are read once, while registering or opening the first session.
    setenv("GGML_HEXAGON_LIBHTP_DIR", skel_dir.c_str(), 1);
    // The audio encoder's one REPEAT (its position embeddings) makes the NPU backend
    // abort, so the CPU does that operation. See hexagon/README.md. Measured to change
    // nothing for a dense text model (REPEAT never appears in one), so it stays.
    setenv("GGML_HEXAGON_OPFILTER", "REPEAT", 1);

    using reg_fn = ggml_backend_reg_t (*)();
    auto make = reinterpret_cast<reg_fn>(dlsym(handle, "ggml_backend_hexagon_reg"));
    ggml_backend_reg_t reg = make ? make() : nullptr;
    if (!reg || reg->api_version != GGML_BACKEND_API_VERSION) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "the Hexagon backend doesn't match this build");
        return nullptr;
    }
    ggml_backend_register(reg);
    return ggml_backend_dev_by_name("HTP0");
}

}  // namespace voicepad::hexagon
