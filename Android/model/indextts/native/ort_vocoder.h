#pragma once
#include "snake_fir.h"
#include "ort_session.h"
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <array>
#include <filesystem>
#include <memory>

class OrtVocoder {
    using Samples = std::vector<float>;
    static constexpr int window = 184, halo = 38, hop = 256;
    Ort::Env env{ORT_LOGGING_LEVEL_WARNING, "vocoder"};
    SnakeFirOp op;
    Ort::CustomOpDomain domain{"indextts"};
    Ort::MemoryInfo memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    std::filesystem::path directory, cache;
    int threads;
    std::unique_ptr<Ort::Session> cpu, htp;
    bool htpFailed = false;

    std::unique_ptr<Ort::Session> session(const std::string &file, const GraphCache &graphs) {
        return std::make_unique<Ort::Session>(open_graph(env, directory / file,
            graphs, HtpGraph::Vocoder, threads, &domain));
    }

    Samples run(Ort::Session &graph, Samples &mel, int frames) {
        const int64_t shape[]{1, 80, frames};
        auto input = Ort::Value::CreateTensor<float>(memory, mel.data(), mel.size(), shape, 3);
        const char *in = "mel", *out = "wav";
        auto result = graph.Run(Ort::RunOptions{nullptr}, &in, &input, 1, &out, 1);
        const auto n = result.front().GetTensorTypeAndShapeInfo().GetElementCount();
        if (n != static_cast<size_t>(frames) * hop) throw std::runtime_error("Unexpected vocoder frame count");
        const float *y = result.front().GetTensorData<float>();
        if (!std::all_of(y, y + n, [](float v) { return std::isfinite(v); }))
            throw std::runtime_error("Nonfinite IndexTTS waveform");
        return {y, y + n};
    }

public:
    OrtVocoder(std::filesystem::path dir, std::filesystem::path compiled, int threads)
        : directory(std::move(dir)), cache(std::move(compiled)), threads(threads) {
        domain.Add(&op);
    }

    bool active() const { return htp != nullptr; }
    bool needs_htp(int frames) const { return !htp && !htpFailed && frames >= window; }
    void release_htp() { htp.reset(); }

    void prepare_htp(const CompileProgress &progress) {
        try {
            htp = session("bigvgan_fused184.onnx", {cache, false, progress});
        } catch (const std::exception &error) {
            disable_htp(error);
        }
    }

    Samples decode(Samples &mel, int frames, bool allow_htp, const CompileProgress &progress) {
        if (allow_htp && needs_htp(frames)) prepare_htp(progress);
        if (allow_htp && active() && frames >= window) {
            try {
                return decode_htp(mel, frames);
            } catch (const std::exception &error) {
                disable_htp(error);
            }
        }
        if (!cpu) cpu = session("bigvgan_fused.onnx", {});
        return run(*cpu, mel, frames);
    }

private:
    void disable_htp(const std::exception &error) {
        __android_log_print(ANDROID_LOG_WARN, "IndexTTS", "HTP vocoder failed, using CPU for mel: %s", error.what());
        release_htp();
        htpFailed = true;
    }

    Samples decode_htp(Samples &mel, int frames) {
        Samples pcm(frames * hop), tile(80 * window);
        int written = 0;
        for (int start = 0;; start = std::min(start + window - 2 * halo, frames - window)) {
            for (int band = 0; band < 80; ++band)
                std::copy_n(mel.data() + band * frames + start, window, tile.data() + band * window);
            auto block = run(*htp, tile, window);
            const bool last = start + window == frames;
            const int stop = last ? frames : start + window - halo;
            std::copy_n(block.data() + (written - start) * hop, (stop - written) * hop, pcm.data() + written * hop);
            written = stop;
            if (last) return pcm;
        }
    }
};
