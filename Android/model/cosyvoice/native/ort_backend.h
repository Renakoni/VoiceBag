#pragma once

#include <onnxruntime_cxx_api.h>

#include <cstdlib>
#include <string>
#include <unordered_map>

inline Ort::SessionOptions session_options(bool htp = false) {
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(htp ? 1 : 6);
    options.AddConfigEntry("session.intra_op.allow_spinning", "0");
    options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_BASIC);
    if (!htp) {
        return options;
    }

    const auto path = std::getenv("COSYVOICE_QNN_LIBRARY_PATH");
    const std::unordered_map<std::string, std::string> provider{{"backend_path", path ? path : "libQnnHtp.so"},
        {"enable_htp_fp16_precision", "1"}, {"htp_performance_mode", "burst"}};
    options.AppendExecutionProvider("QNN", provider);
    options.AddConfigEntry("session.disable_cpu_ep_fallback", "1");
    return options;
}
