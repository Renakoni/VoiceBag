#pragma once

#include <cosyvoice.h>

#include <filesystem>
#include <memory>
#include <span>
#include <string>
#include <vector>

struct AcousticResult {
    std::vector<float> mel;
    std::vector<float> pcm;
};

class AcousticPipeline {
public:
    AcousticPipeline(const std::filesystem::path &directory, cosyvoice_prompt_speech_t prompt,
                     const std::filesystem::path &opencl_cache, bool streaming, int cpu_threads,
                     const std::filesystem::path &decoder, const std::string &qnn_backend,
                     const std::filesystem::path &context_cache);
    ~AcousticPipeline();
    void set_reference(cosyvoice_prompt_speech_t prompt);
    AcousticResult synthesize(std::span<const int> tokens, float speed);
    AcousticResult infer_mel(std::span<const int> tokens, bool finalize);
    void render_pcm(AcousticResult &result, std::size_t from_frame = 0);
    std::size_t prompt_token_count() const;
    std::size_t speech_token_budget(float speed) const;

private:
    struct State;
    std::unique_ptr<State> state_;
};
