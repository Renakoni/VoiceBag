#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <stdexcept>
#include <utility>
#include <vector>

// Long utterances keep one Euler state and one initial noise realization. Each
// window sees the complete voice prompt. Blend velocities before each update so
// neighboring windows use the same state in their overlap at the next step.
class FlowWindows {
    using Floats = std::vector<float>;
    struct Window { int start; Floats fade; };
    int total, prompt, width;
    std::vector<Window> windows;
    const Floats &conditioning;
public:
    FlowWindows(int frames, int prefix, int bucket, const Floats &cond)
        : total(frames), prompt(prefix), conditioning(cond) {
        const int target = total - prompt, capacity = bucket - prompt;
        if (capacity <= 0 || target <= capacity || cond.size() != size_t(total)*512)
            throw std::invalid_argument("Invalid long Flow window dimensions");
        const int overlap = std::min(48, capacity / 4);
        const int stride = capacity - overlap;
        const int n = (target - overlap + stride - 1) / stride;
        width = std::max(256 - prompt, (target + (n-1)*overlap + n-1) / n);
        for (int i = 0; i < n; ++i) {
            const int start = int(int64_t(i) * (target - width) / (n-1));
            const int shared = i ? windows.back().start + width - start : 0;
            Window w{start, Floats(shared)};
            for (int k = 0; k < shared; ++k)
                w.fade[k] = 0.5f - 0.5f * std::cos(3.14159265f * (k+1)/(shared+1));
            windows.push_back(std::move(w));
        }
    }
    int count() const { return static_cast<int>(windows.size()); }
    int frames() const { return prompt + width; }

    template<class Evaluate>
    Floats velocity(const Floats &state, Evaluate evaluate) const {
        Floats result(160*total), tile(160*frames()), condition(512*frames());
        std::copy_n(conditioning.begin(), prompt*512, condition.begin());
        for (const auto &w : windows) {
            std::copy_n(conditioning.data()+(prompt+w.start)*512, width*512, condition.data()+prompt*512);
            for (int row = 0; row < 160; ++row)
                std::copy_n(state.data()+row*total+prompt+w.start, width, tile.data()+row*frames()+prompt);
            const auto v = evaluate(tile, condition);
            for (int row = 0; row < 160; ++row) {
                auto *dst = result.data()+row*total+prompt+w.start;
                const auto *src = v.data()+row*frames()+prompt;
                const auto shared = w.fade.size();
                for (size_t k = 0; k < shared; ++k) dst[k] += w.fade[k]*(src[k]-dst[k]);
                std::copy(src+shared, src+width, dst+shared);
            }
        }
        return result;
    }
};
