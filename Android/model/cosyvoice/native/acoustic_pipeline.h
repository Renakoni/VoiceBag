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
    double conditioner_ms;
    double flow_resize_ms;
    double flow_ms;
    double hift_prepare_ms;
    double hift_ms;
};

class AcousticPipeline {
public:
    AcousticPipeline(const std::filesystem::path &directory, cosyvoice_prompt_speech_t prompt,
                     const std::string &hift_backend, const std::filesystem::path &opencl_cache = {},
                     bool streaming = false);
    ~AcousticPipeline();
    AcousticResult synthesize(std::span<const int> tokens, float speed);
    AcousticResult infer_mel(std::span<const int> tokens, bool finalize);
    void render_pcm(AcousticResult &result, std::size_t from_frame = 0);
    std::size_t prompt_token_count() const;

private:
    struct State;
    std::unique_ptr<State> state_;
};
