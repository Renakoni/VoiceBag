#pragma once

#include <onnxruntime_cxx_api.h>

#include <cstdlib>
#include <string>
#include <unordered_map>

inline Ort::SessionOptions session_options(const std::string &backend, const std::string &profile = {}) {
    Ort::SessionOptions options;
    if (std::getenv("COSY_ORT_VERBOSE")) {
        options.SetLogSeverityLevel(0);
        Ort::ThrowOnError(Ort::GetApi().SetSessionLogVerbosityLevel(options, 1));
    }
    options.SetIntraOpNumThreads(backend == "cpu" ? 6 : 1);
    options.AddConfigEntry("session.intra_op.allow_spinning", "0");
    options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_BASIC);
    if (backend == "cpu") {
        return options;
    }

    std::unordered_map<std::string, std::string> provider;
    if (backend == "htp") {
        const auto path = std::getenv("COSYVOICE_QNN_LIBRARY_PATH");
        provider = {{"backend_path", path ? path : "libQnnHtp.so"},
                    {"enable_htp_fp16_precision", "1"},
                    {"htp_performance_mode", "burst"}};
        if (!profile.empty()) {
            provider.emplace("profiling_level", "basic");
            provider.emplace("profiling_file_path", profile);
        }
    } else {
        provider = {{"backend_path", "libQnnGpu.so"}};
    }
    options.AppendExecutionProvider("QNN", provider);
    options.AddConfigEntry("session.disable_cpu_ep_fallback", "1");
    return options;
}
