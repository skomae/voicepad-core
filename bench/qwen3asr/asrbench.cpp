// Times Qwen3-ASR per clip: audio encoder, prompt (audio embeddings + text) and token generation.
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "ggml-backend.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
static bool verbose = false; static int fa = -1;
static void logcb(ggml_log_level l, const char * t, void *) { if (verbose || l == GGML_LOG_LEVEL_ERROR || l == GGML_LOG_LEVEL_WARN) fputs(t, stderr); }
static double ms(int64_t a, int64_t b) { return (b - a) / 1000.0; }
static std::string esc(const std::string & s) { std::string o; for (char c : s) { if (c=='"'||c=='\\') o+='\\'; if (c=='\n') o+="\\n"; else o+=c; } return o; }
static ggml_backend_dev_t dev(const std::string & n) {
    if (n == "cpu") return nullptr;
    auto d = ggml_backend_dev_by_name(n.c_str());
    if (!d) { fprintf(stderr, "no device %s; have:", n.c_str()); for (size_t i = 0; i < ggml_backend_dev_count(); i++) fprintf(stderr, " %s", ggml_backend_dev_name(ggml_backend_dev_get(i))); fputs("\n", stderr); exit(3); }
    return d;
}
int main(int argc, char ** argv) {
    std::string m, mm, llm = "cpu", enc = "cpu", dir; int reps = 3, th = 4; std::vector<std::string> clips;
    for (int i = 1; i < argc; i++) { std::string a = argv[i];
        if (a == "-m") m = argv[++i]; else if (a == "--mmproj") mm = argv[++i]; else if (a == "--llm") llm = argv[++i];
        else if (a == "--enc") enc = argv[++i]; else if (a == "-r") reps = atoi(argv[++i]); else if (a == "-t") th = atoi(argv[++i]);
        else if (a == "--dir") dir = argv[++i]; else if (a == "--fa") fa = atoi(argv[++i]); else if (a == "-v") verbose = true; else clips.push_back(a); }
    llama_log_set(logcb, nullptr); mtmd_helper_log_set(logcb, nullptr);
    if (dir.empty()) ggml_backend_load_all(); else ggml_backend_load_all_from_path(dir.c_str());
    llama_backend_init();
    int64_t t0 = ggml_time_us();
    auto mp = llama_model_default_params();
    ggml_backend_dev_t dl[2] = { dev(llm), nullptr }; mp.devices = dl; mp.n_gpu_layers = dl[0] ? -1 : 0;
    llama_model * model = llama_model_load_from_file(m.c_str(), mp); if (!model) return 1;
    auto cp = llama_context_default_params(); cp.n_ctx = 1024; cp.n_batch = 1024; cp.n_ubatch = 512; cp.n_threads = cp.n_threads_batch = th;
    llama_context * ctx = llama_init_from_model(model, cp); if (!ctx) return 1;
    auto p = mtmd_context_params_default(); p.device = dev(enc); p.use_gpu = p.device != nullptr; p.n_threads = th; p.print_timings = false; p.warmup = true; p.flash_attn_type = (llama_flash_attn_type) fa;
    mtmd_context * mc = mtmd_init_from_file(mm.c_str(), model, p); if (!mc) return 1;
    fprintf(stderr, "loaded in %.0f ms\n", ms(t0, ggml_time_us()));
    const llama_vocab * v = llama_model_get_vocab(model);
    llama_sampler * s = llama_sampler_init_greedy();
    std::string prompt = std::string("<|im_start|>system\n<|im_end|>\n<|im_start|>user\n") + mtmd_default_marker() + "<|im_end|>\n<|im_start|>assistant\n";
    for (auto & c : clips) for (int r = 0; r < reps; r++) {
        auto w = mtmd_helper_bitmap_init_from_file(mc, c.c_str(), false, mtmd_helper_init_opt_default()); if (!w.bitmap) return 1;
        double secs = mtmd_bitmap_get_n_bytes(w.bitmap) / 4.0 / mtmd_get_audio_sample_rate(mc);
        llama_memory_clear(llama_get_memory(ctx), true);
        int64_t a = ggml_time_us();
        auto chunks = mtmd_input_chunks_init(); const mtmd_bitmap * bm[1] = { w.bitmap };
        mtmd_input_text tx{}; tx.text = prompt.c_str(); tx.text_len = prompt.size(); tx.add_special = false; tx.parse_special = true;
        if (mtmd_tokenize(mc, chunks, &tx, bm, 1)) return 1;
        double te = ms(a, ggml_time_us()), tp = 0; llama_pos n = 0; size_t N = mtmd_input_chunks_size(chunks);
        for (size_t i = 0; i < N; i++) { auto ch = mtmd_input_chunks_get(chunks, i); int64_t x = ggml_time_us(); int rc;
            if (mtmd_input_chunk_get_type(ch) == MTMD_INPUT_CHUNK_TYPE_TEXT) rc = mtmd_helper_eval_chunk_single(mc, ctx, ch, n, 0, 1024, i == N - 1, &n);
            else { if (mtmd_encode_chunk(mc, ch)) return 1; int64_t y = ggml_time_us(); te += ms(x, y); x = y;
                   rc = mtmd_helper_decode_image_chunk(mc, ctx, ch, mtmd_get_output_embd(mc), n, 0, 1024, &n, nullptr, nullptr); }
            if (rc) { fprintf(stderr, "eval failed %d\n", rc); return 1; } llama_synchronize(ctx); tp += ms(x, ggml_time_us()); }
        int64_t g = ggml_time_us(); std::string out; int k = 0;
        for (; k < 400; k++) { llama_token t = llama_sampler_sample(s, ctx, -1); if (llama_vocab_is_eog(v, t)) break;
            char b[256]; int l = llama_token_to_piece(v, t, b, sizeof b, 0, true); out.append(b, l);
            if (llama_decode(ctx, llama_batch_get_one(&t, 1))) { fprintf(stderr, "decode failed\n"); return 1; } }
        int64_t e = ggml_time_us();
        printf("{\"clip\":\"%s\",\"rep\":%d,\"llm\":\"%s\",\"enc\":\"%s\",\"threads\":%d,\"secs\":%.2f,\"encode_ms\":%.0f,\"prompt_ms\":%.0f,\"gen_ms\":%.0f,\"tokens\":%d,\"total_ms\":%.0f,\"text\":\"%s\"}\n",
            c.substr(c.find_last_of('/') + 1).c_str(), r, llm.c_str(), enc.c_str(), th, secs, te, tp, ms(g, e), k, ms(a, e), esc(out).c_str()); fflush(stdout);
        mtmd_input_chunks_free(chunks); mtmd_bitmap_free(w.bitmap);
    }
    fflush(stdout); _Exit(0); // skip teardown: only the timings matter
}
