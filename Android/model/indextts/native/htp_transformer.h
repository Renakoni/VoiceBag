#pragma once
#include "ort_session.h"
#include <algorithm>
#include <array>
#include <filesystem>
#include <vector>

// A padded query attends only to valid keys. Each valid query therefore has
// the same context as the dynamic full-length transformer.
class HtpTransformer {
    using Floats = std::vector<float>;
    Ort::Env env{ORT_LOGGING_LEVEL_WARNING, "dit"};
    Ort::Session session{nullptr};
    Ort::MemoryInfo memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    int bucket, frames = 0;
    Floats x, prompt, style, condition, bias, hidden;
    std::array<float, 2> times{};
    std::vector<Ort::Value> inputs;
    Ort::Value output{nullptr};
    static constexpr const char *names[]{"x", "prompt_x", "t", "style", "cond", "attention_bias"};
public:
    HtpTransformer(const std::filesystem::path &model, const GraphCache &cache, int size)
        : bucket(size), x(160 * size), prompt(160 * size), style(384), condition(2 * size * 512),
          bias(size), hidden(2 * size * 512) {
        session = open_graph(env, model, cache, HtpGraph::Transformer);
        auto tensor = [&](auto &data, std::initializer_list<int64_t> dims) {
            return Ort::Value::CreateTensor<float>(memory, data.data(), data.size(), dims.begin(), dims.size());
        };
        inputs.push_back(tensor(x, {2, 80, size}));
        inputs.push_back(tensor(prompt, {2, 80, size}));
        inputs.push_back(tensor(times, {2}));
        inputs.push_back(tensor(style, {2, 192}));
        inputs.push_back(tensor(condition, {2, size, 512}));
        inputs.push_back(tensor(bias, {1, 1, 1, size}));
        output = tensor(hidden, {2, size, 512});
    }

    void prepare(int total, const Floats &ref, const Floats &speaker, const Floats &cond) {
        if (total < 1 || total > bucket || ref.size() % 80 || ref.size()/80 > total ||
            speaker.size() != 192 || cond.size() != total * 512)
            throw std::invalid_argument("Invalid transformer bucket input");
        frames = total;
        const int prefix = static_cast<int>(ref.size()/80);
        std::fill(x.begin(), x.end(), 0.f);
        std::fill(prompt.begin(), prompt.end(), 0.f);
        std::fill(condition.begin(), condition.end(), 0.f);
        std::copy(cond.begin(), cond.end(), condition.begin());
        std::copy(speaker.begin(), speaker.end(), style.begin());
        for (int c = 0; c < 80; ++c)
            std::copy_n(ref.data() + c * prefix, prefix, prompt.data() + c * bucket);
        std::fill_n(bias.begin(), frames, 0.f);
        std::fill(bias.begin() + frames, bias.end(), -10000.f);
    }

    const Floats &run(const Floats &state, float t) {
        if (state.size() != 160 * frames) throw std::invalid_argument("Invalid CFG state");
        for (int row = 0; row < 160; ++row)
            std::copy_n(state.data() + row * frames, frames, x.data() + row * bucket);
        times.fill(t);
        const char *name = "/Add_141_output_0";
        session.Run(Ort::RunOptions{nullptr}, names, inputs.data(), inputs.size(), &name, &output, 1);
        return hidden;
    }
};
