// Qwen3-ASR on the Snapdragon's neural processor (Hexagon NPU).
//
// The Hexagon backend aborts the process instead of falling back when the NPU can't
// be used, so nothing here may run before Npu (Kotlin) has said yes. dspArch() is
// the exception: it only asks the driver which NPU this is.

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <exception>
#include <memory>
#include <string>

#include "ggml-backend.h"
#include "hexagon_npu.h"
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

namespace {

constexpr const char * kTag = "VoicePadEngine";
constexpr int kCdspDomainId = 3;

// 50 s of audio is ~650 positions; the rest is room for the text.
constexpr uint32_t kContextTokens = 2048;
constexpr uint32_t kBatchTokens = 1024;
constexpr int kMaxReplyTokens = 600;

struct AsrHandle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    mtmd_context * audio = nullptr;
    llama_sampler * sampler = nullptr;

    ~AsrHandle() {
        if (sampler) llama_sampler_free(sampler);
        if (audio) mtmd_free(audio);
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
    }
};

std::string to_std(JNIEnv * env, jstring s) {
    if (!s) return {};
    const char * p = env->GetStringUTFChars(s, nullptr);
    if (!p) return {};
    std::string out(p);
    env->ReleaseStringUTFChars(s, p);
    return out;
}

}  // namespace

extern "C" {

// The NPU's generation (81 for v81), or -1. Opens no session, so it can't abort.
JNIEXPORT jint JNICALL
Java_com_voicepad_engine_NpuAsrJni_dspArch(JNIEnv * env, jclass, jstring native_lib_dir) {
    void * lib = voicepad::hexagon::lib(to_std(env, native_lib_dir));
    if (!lib) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "dspArch: no Hexagon backend library");
        return -1;
    }
    if (!voicepad::hexagon::preload_cdsp_driver()) {
        __android_log_print(
            ANDROID_LOG_WARN, kTag,
            "dspArch: libcdsprpc.so could not be loaded; does the app manifest declare "
            "<uses-native-library android:name=\"libcdsprpc.so\">?");
    }
    auto init = reinterpret_cast<int (*)()>(dlsym(lib, "htpdrv_init"));
    auto arch_of = reinterpret_cast<int (*)(int, int *)>(dlsym(lib, "htpdrv_get_arch"));
    if (!init || !arch_of) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "dspArch: driver symbols missing (init=%p, arch=%p)",
                            reinterpret_cast<void *>(init), reinterpret_cast<void *>(arch_of));
        return -1;
    }
    int init_rc = init();
    if (init_rc != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "dspArch: htpdrv_init failed (rc=%d)", init_rc);
        return -1;
    }
    int arch = 0;
    int arch_rc = arch_of(kCdspDomainId, &arch);
    if (arch_rc != 0 || arch <= 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "dspArch: htpdrv_get_arch failed (rc=%d, arch=%d)",
                            arch_rc, arch);
        return -1;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "dspArch: init ok, arch=v%d", arch);
    return arch;
}

// Loads both halves of the model onto the NPU. 0 on failure.
JNIEXPORT jlong JNICALL
Java_com_voicepad_engine_NpuAsrJni_create(
    JNIEnv * env, jclass, jstring native_lib_dir, jstring skel_dir, jstring text_model, jstring audio_model,
    jint threads) {
    try {
        ggml_backend_dev_t npu = voicepad::hexagon::register_npu(to_std(env, native_lib_dir), to_std(env, skel_dir));
        if (!npu) return 0;
        auto h = std::make_unique<AsrHandle>();

        ggml_backend_dev_t devices[2] = {npu, nullptr};
        llama_model_params mp = llama_model_default_params();
        mp.devices = devices;
        mp.n_gpu_layers = -1;
        h->model = llama_model_load_from_file(to_std(env, text_model).c_str(), mp);
        if (!h->model) return 0;

        llama_context_params cp = llama_context_default_params();
        cp.n_ctx = kContextTokens;
        cp.n_batch = kBatchTokens;
        cp.n_threads = threads;
        cp.n_threads_batch = threads;
        h->ctx = llama_init_from_model(h->model, cp);
        if (!h->ctx) return 0;

        mtmd_context_params ap = mtmd_context_params_default();
        ap.use_gpu = true;
        ap.device = npu;
        ap.n_threads = threads;
        ap.print_timings = false;
        h->audio = mtmd_init_from_file(to_std(env, audio_model).c_str(), h->model, ap);
        if (!h->audio || !mtmd_support_audio(h->audio)) return 0;

        h->sampler = llama_sampler_init_greedy();
        return reinterpret_cast<jlong>(h.release());
    } catch (const std::exception & e) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "load failed: %s", e.what());
        return 0;
    }
}

// The model's raw reply ("language English<asr_text>…") to 16 kHz mono samples, as
// UTF-8 bytes, or null on failure or once [stop] (an AtomicBoolean, or null) is true:
// checked between steps, the longest being one stretch of audio. Each call starts from
// an empty context.
JNIEXPORT jbyteArray JNICALL
Java_com_voicepad_engine_NpuAsrJni_transcribe(
    JNIEnv * env, jclass, jlong handle, jfloatArray samples, jobject stop) {
    auto * h = reinterpret_cast<AsrHandle *>(handle);
    if (!h || !samples) return nullptr;
    jmethodID get = stop ? env->GetMethodID(env->GetObjectClass(stop), "get", "()Z") : nullptr;
    const auto stopped = [&] { return get && env->CallBooleanMethod(stop, get) == JNI_TRUE; };
    try {
        std::unique_ptr<mtmd_bitmap, decltype(&mtmd_bitmap_free)> clip(nullptr, mtmd_bitmap_free);
        {
            jfloat * pcm = env->GetFloatArrayElements(samples, nullptr);
            if (!pcm) return nullptr;
            clip.reset(mtmd_bitmap_init_from_audio(static_cast<size_t>(env->GetArrayLength(samples)), pcm));
            env->ReleaseFloatArrayElements(samples, pcm, JNI_ABORT);
        }
        if (!clip) return nullptr;

        const std::string prompt = std::string("<|im_start|>system\n<|im_end|>\n<|im_start|>user\n") +
            mtmd_default_marker() + "<|im_end|>\n<|im_start|>assistant\n";
        mtmd_input_text text{};
        text.text = prompt.c_str();
        text.text_len = prompt.size();
        text.add_special = false;
        text.parse_special = true;
        const mtmd_bitmap * clips[1] = {clip.get()};
        std::unique_ptr<mtmd_input_chunks, decltype(&mtmd_input_chunks_free)> chunks(
            mtmd_input_chunks_init(), mtmd_input_chunks_free);
        if (mtmd_tokenize(h->audio, chunks.get(), &text, clips, 1) != 0) return nullptr;

        llama_memory_clear(llama_get_memory(h->ctx), true);
        llama_pos past = 0;
        const size_t n_chunks = mtmd_input_chunks_size(chunks.get());
        for (size_t i = 0; i < n_chunks; i++) {
            if (stopped()) return nullptr;
            if (mtmd_helper_eval_chunk_single(
                    h->audio, h->ctx, mtmd_input_chunks_get(chunks.get(), i), past, 0, kBatchTokens, i + 1 == n_chunks,
                    &past) != 0) {
                return nullptr;
            }
        }

        const llama_vocab * vocab = llama_model_get_vocab(h->model);
        const int room = static_cast<int>(llama_n_ctx(h->ctx)) - static_cast<int>(past) - 1;
        std::string out;
        for (int i = 0; i < kMaxReplyTokens && i < room; i++) {
            if (stopped()) return nullptr;
            llama_token token = llama_sampler_sample(h->sampler, h->ctx, -1);
            if (llama_vocab_is_eog(vocab, token)) break;
            char piece[256];
            const int n = llama_token_to_piece(vocab, token, piece, sizeof piece, 0, true);
            if (n > 0) out.append(piece, n);
            if (llama_decode(h->ctx, llama_batch_get_one(&token, 1)) != 0) return nullptr;
        }

        jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
        if (!result) return nullptr;
        env->SetByteArrayRegion(
            result, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte *>(out.data()));
        return result;
    } catch (const std::exception & e) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "transcribe failed: %s", e.what());
        return nullptr;
    }
}

JNIEXPORT void JNICALL
Java_com_voicepad_engine_NpuAsrJni_release(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<AsrHandle *>(handle);
}

}  // extern "C"
