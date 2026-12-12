// An NPU backend built for static registration, so it lacks the
// entry point the dynamic loader calls. This forwards to it.
typedef struct ggml_backend_reg * ggml_backend_reg_t;
extern ggml_backend_reg_t ggml_backend_hexagon_reg(void);
__attribute__((visibility("default"))) ggml_backend_reg_t ggml_backend_init(void) { return ggml_backend_hexagon_reg(); }
__attribute__((visibility("default"))) int ggml_backend_score(void) { return 1; }
