#pragma once

#include <onnxruntime_cxx_api.h>

#include <string>
#include <unordered_map>

inline Ort::SessionOptions session_options(int cpu_threads, const std::string &qnn_backend = {}) {
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(qnn_backend.empty() ? cpu_threads : 1);
    options.AddConfigEntry("session.intra_op.allow_spinning", "0");
    options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_BASIC);
    if (qnn_backend.empty()) {
        return options;
    }

    const std::unordered_map<std::string, std::string> provider{{"backend_path", qnn_backend},
        {"enable_htp_fp16_precision", "1"}, {"htp_performance_mode", "burst"}};
    options.AppendExecutionProvider("QNN", provider);
    options.AddConfigEntry("session.disable_cpu_ep_fallback", "1");
    return options;
}
