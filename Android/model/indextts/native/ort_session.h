#pragma once
#include <onnxruntime_cxx_api.h>
#include <cstdlib>
#include <filesystem>
#include <functional>

using CompileProgress = std::function<void(int, int)>;
enum class HtpGraph { Vocoder, Transformer, WaveNet };

struct GraphCache {
    std::filesystem::path directory;
    bool shared = false;
    CompileProgress progress;
};

// BigVGAN uses a host SnakeFIR kernel. Both Flow graphs must run entirely on HTP.
inline Ort::Session open_graph(Ort::Env &env, const std::filesystem::path &source,
        const GraphCache &cache, HtpGraph graph, int threads = 1, Ort::CustomOpDomain *domain = nullptr) {
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(threads);
    // The hybrid vocoder alternates short CPU kernels and HTP partitions.
    // Keep workers ready between kernels, then release them at the end of Run.
    const bool hybrid = domain && !cache.directory.empty();
    options.AddConfigEntry("session.intra_op.allow_spinning", hybrid ? "1" : "0");
    if (hybrid) options.AddConfigEntry("session.force_spinning_stop", "1");
    options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_BASIC);
    if (domain) options.Add(*domain);
    if (cache.directory.empty()) return Ort::Session(env, source.c_str(), options);

    const auto *path = std::getenv("INDEXTTS_QNN_LIBRARY_PATH");
    options.AppendExecutionProvider("QNN", {{"backend_path", path ? path : "libQnnHtp.so"},
        {"enable_htp_fp16_precision", "1"}, {"htp_performance_mode", "burst"}});
    if (!domain) options.AddConfigEntry("session.disable_cpu_ep_fallback", "1");

    const auto compiled = cache.directory / source.filename();
    if (std::filesystem::is_regular_file(compiled)) {
        try {
            return Ort::Session(env, compiled.c_str(), options);
        } catch (const Ort::Exception &) {
            // First retry without a resident vocoder. Resource pressure does not invalidate the cache.
            if (cache.shared) throw;
            std::filesystem::remove(compiled);
        }
    }
    const auto pending = cache.directory / ("pending-" + source.filename().string());
    std::filesystem::remove(pending);
    // Count the graphs needed by this segment, including those already resident.
    // Only a cache miss (or an invalid context) should enter the compiling state.
    const bool with_vocoder = graph == HtpGraph::Vocoder || cache.shared;
    const int total = with_vocoder ? 3 : 2;
    const int done = graph == HtpGraph::Vocoder ? 0 : total - (graph == HtpGraph::Transformer ? 2 : 1);
    if (cache.progress) cache.progress(done, total);
    try {
        // The source session retains the FP32 weights and compiler data.
        // Release it before loading the new context or compiling the next graph.
        {
            auto compiler = options.Clone();
            compiler.AddConfigEntry("ep.context_enable", "1");
            compiler.AddConfigEntry("ep.context_embed_mode", "1");
            compiler.AddConfigEntry("ep.context_file_path", pending.c_str());
            Ort::Session session(env, source.c_str(), compiler);
        }
        // A valid compiled graph may only fit after the vocoder has been released.
        // Keep it for that retry instead of compiling the same graph twice.
        std::filesystem::rename(pending, compiled);
        Ort::Session session(env, compiled.c_str(), options);
        if (cache.progress) cache.progress(0, 0);
        return session;
    } catch (const std::exception &) {
        std::filesystem::remove(pending);
        if (cache.progress) cache.progress(0, 0);
        throw;
    }
}
