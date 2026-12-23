#pragma once
#include "flow_windows.h"
#include "htp_tail.h"
#include "htp_transformer.h"
#include "voice.h"

#include <array>
#include <optional>

enum class Route { Cpu, OpenCL, Htp };

// Select the graphs once per segment, including when the same segment needs a retry.
struct FlowShape {
    using Graphs = std::pair<int, int>;
    std::optional<FlowWindows> windows;
    int width;
    Graphs graphs{};

    FlowShape(int frames, int prefix, const Floats &cond, Route route) : width(frames) {
        constexpr std::array sizes{256, 384, 512, 640, 768, 896, 1024, 1280, 1536, 2048};
        if (frames > sizes.back()) {
            windows.emplace(frames, prefix, sizes.back(), cond);
            width = windows->frames();
        }
        if (route == Route::Htp) {
            const auto size = std::lower_bound(sizes.begin(), sizes.end(), width);
            if (size == sizes.end()) throw std::invalid_argument("IndexTTS Flow window is too large");
            graphs = {*size, HtpTail::choose(width, prefix)};
        }
    }
};

class Flow {
    std::unique_ptr<MnnGraph> estimator;
    Floats suffix, style, paddedCondition;
    std::unique_ptr<HtpTail> tail;
    std::unique_ptr<HtpTransformer> body;
    int bucket = 0;

    void prepare_htp(const fs::path &weights, const GraphCache &cache, FlowShape::Graphs graphs) {
        const auto [size, window] = graphs;
        // Free both obsolete contexts before allocating either replacement, largest first.
        if (bucket != size) body.reset();
        if (tail && tail->window != window) tail.reset();
        if (!body) {
            body = std::make_unique<HtpTransformer>(
                weights / ("transformer" + std::to_string(size) + ".onnx"), cache, size);
            bucket = size;
        }
        if (!tail) tail = std::make_unique<HtpTail>(weights, cache, window);
    }

    Floats dynamic_velocity(const Floats &state, const Voice &voice, float time) {
        int frames = static_cast<int>(state.size() / 160);
        const int prefix = voice.frames(), target = frames - prefix;
        for (int band = 0; band < 80; ++band)
            std::copy_n(state.data() + band * frames + prefix, target, suffix.data() + band * target);
        float times[]{time, time};
        // MNN can reuse input memory. Restore the CFG conditions on every step.
        estimator->set("x", suffix.data(), suffix.size());
        estimator->set("prompt_x", voice.mel.data(), voice.mel.size());
        estimator->set("cond", paddedCondition.data(), paddedCondition.size());
        estimator->set("style", style.data(), style.size());
        estimator->set("t", times, 2);
        estimator->run();
        auto output = estimator->get("v");
        // The transformer sees the full prompt. Only WaveNet drops frames outside its receptive field.
        const int width = target + std::min(HtpTail::halo, prefix);
        if (output.size() != 160 * width) throw std::runtime_error("Unexpected WaveNet output");
        Floats result(state.size());
        for (int row = 0; row < 160; ++row)
            std::copy_n(output.data() + (row + 1) * width - target, target, result.data() + row * frames + prefix);
        return result;
    }

public:
    Floats solve(const fs::path &weights, const GraphCache &cache, Route route, int threads,
                 const FlowShape &shape, const Voice &voice, const Floats &cond,
                 const Floats &noise, int steps, float guidance) {
        const int frames = static_cast<int>(cond.size() / 512), prefix = voice.frames();
        const size_t plane = frames * 80;
        if (frames <= prefix || noise.size() != plane || cond.size() != frames * 512)
            throw std::runtime_error("Invalid IndexTTS Flow inputs");

        const auto &windows = shape.windows;
        const int width = shape.width;
        if (route == Route::Htp) {
            estimator.reset();
            prepare_htp(weights, cache, shape.graphs);
            if (!windows) body->prepare(frames, voice.mel, voice.style, cond);
        } else {
            body.reset();
            tail.reset();
            if (!estimator) estimator = std::make_unique<MnnGraph>(weights / "cfm_estimator_fp32.mnn",
                route == Route::OpenCL, threads, cache.directory / "flow-opencl.cache");
            estimator->shape("x", {1, 80, width - prefix});
            estimator->shape("prompt_x", {1, 80, prefix});
            estimator->shape("cond", {2, width, 512});
            estimator->shape("style", {2, 192});
            estimator->shape("t", {2});
            estimator->prepare();
            suffix.resize(80 * (width - prefix));
            style = voice.style;
            style.resize(384);
            paddedCondition.assign(2 * width * 512, 0.f);
            if (!windows) std::copy(cond.begin(), cond.end(), paddedCondition.begin());
        }

        Floats x(2 * plane);
        std::copy(noise.begin(), noise.end(), x.begin());
        for (int band = 0; band < 80; ++band) std::fill_n(x.data() + band * frames, prefix, 0.f);
        for (int step = 0; step < steps; ++step) {
            const float t = static_cast<float>(step) / steps;
            const float dt = static_cast<float>(step + 1) / steps - t;
            // The dynamic graph duplicates the CFG state internally.
            if (route == Route::Htp) std::copy_n(x.data(), plane, x.data() + plane);
            auto velocity = [&](const Floats &state, const Floats &condition) {
                if (route != Route::Htp) {
                    if (windows) std::copy(condition.begin(), condition.end(), paddedCondition.begin());
                    return dynamic_velocity(state, voice, t);
                }
                if (windows) body->prepare(width, voice.mel, voice.style, condition);
                return tail->velocity(body->run(state, t), width, t, prefix);
            };
            auto v = windows ? windows->velocity(x, velocity) : velocity(x, cond);
            for (int band = 0; band < 80; ++band) {
                for (int k = band * frames + prefix; k < (band + 1) * frames; ++k)
                    x[k] += dt * ((1.f + guidance) * v[k] - guidance * v[plane + k]);
            }
        }
        __android_log_print(ANDROID_LOG_INFO, "IndexTTS", "frames=%d windows=%d htp_bucket=%d htp_steps=%d",
            frames, windows ? windows->count() : 1, route == Route::Htp ? bucket : 0,
            route == Route::Htp ? steps * (windows ? windows->count() : 1) : 0);

        Floats mel;
        mel.reserve(80 * (frames - prefix));
        for (int band = 0; band < 80; ++band)
            mel.insert(mel.end(), x.begin() + band * frames + prefix, x.begin() + (band + 1) * frames);
        return mel;
    }
};
