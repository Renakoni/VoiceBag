#pragma once
#include "ort_session.h"
#include <algorithm>
#include <array>
#include <filesystem>
#include <stdexcept>
#include <vector>

// The eight noncausal 5-tap WaveNet layers see 16 frames to either side.
// The transformer preceding this graph still attends over the entire segment.
class HtpTail {
public:
    static constexpr int halo = 16;
    static constexpr int smallest = 128;
    const int window;

    // Retain both halos between windows. Choose the least work that covers the generated suffix.
    static int choose(int total, int prefix) {
        int best = smallest, cost = 0;
        for (int size : {smallest, 320, 512}) {
            if (size > total) break;
            const int left = std::max(0, prefix - halo);
            const int extra = std::max(0, total - left - size);
            const int stride = size - 2 * halo;
            const int frames = (1 + (extra + stride - 1) / stride) * size;
            if (!cost || frames < cost) {
                best = size;
                cost = frames;
            }
        }
        return best;
    }

    HtpTail(const std::filesystem::path &weights, const GraphCache &cache, int size)
        : window(size), env(ORT_LOGGING_LEVEL_WARNING, "indextts"),
          session(open_graph(env, weights / ("wavenet" + std::to_string(size) + ".onnx"), cache, HtpGraph::WaveNet)),
          memory(Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault)),
          input(2 * window * 512), output(2 * 80 * window) {}

    std::vector<float> velocity(const std::vector<float> &hidden, int total, float t, int prompt) {
        // The transformer output keeps its padded row stride. Read only valid frames.
        const size_t stride = hidden.size() / 2;
        if (total < window || prompt < 0 || prompt >= total || stride < total * 512)
            throw std::invalid_argument("Invalid HTP WaveNet input");
        const int64_t hs[]{2, window, 512}, ts[]{2}, vs[]{2, 80, window};
        const char *names[]{"/Add_141_output_0", "t"}, *out_name = "v";
        float times[]{t, t};
        std::array args{Ort::Value::CreateTensor<float>(memory, input.data(), input.size(), hs, 3),
                        Ort::Value::CreateTensor<float>(memory, times, 2, ts, 1)};
        auto result = Ort::Value::CreateTensor<float>(memory, output.data(), output.size(), vs, 3);
        std::vector<float> v(2 * 80 * total);
        // Euler only updates the generated suffix. Keep the full receptive
        // field on its left; every retained output still sees the same inputs.
        int written = prompt;
        for (int start = std::clamp(prompt - halo, 0, total - window);;
             start = std::min(start + window - 2 * halo, total - window)) {
            for (int b = 0; b < 2; ++b)
                std::copy_n(hidden.data() + b * stride + start * 512, window*512, input.data() + b*window*512);
            session.Run(Ort::RunOptions{nullptr}, names, args.data(), 2, &out_name, &result, 1);
            const bool last = start + window == total;
            const int stop = last ? total : start + window - halo;
            for (int row = 0; row < 160; ++row)
                std::copy_n(output.data() + row * window + written-start, stop-written,
                            v.data() + row*total + written);
            written = stop;
            if (last) break;
        }
        return v;
    }

private:
    Ort::Env env;
    Ort::Session session;
    Ort::MemoryInfo memory;
    std::vector<float> input, output;
};
