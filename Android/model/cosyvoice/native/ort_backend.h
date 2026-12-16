#pragma once

#include <onnxruntime_cxx_api.h>

#include <string>
#include <unordered_map>

#include "dimensity.h"

inline Ort::SessionOptions session_options(int cpu_threads, const std::string &qnn_backend = {}) {
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(qnn_backend.empty() ? cpu_threads : 1);
    // Optional, off by default: verified on Mali-G925 that the defaults below are
    // already the fastest combination (spinning/ALL_OPT gave no measurable gain).
    const bool allow_spinning = vb::envBool("VOICEBOX_COSY_ORT_SPIN", false);
    options.AddConfigEntry("session.intra_op.allow_spinning", allow_spinning ? "1" : "0");
    const bool all_opt = vb::envBool("VOICEBOX_COSY_ORT_ALL_OPT", false);
    options.SetGraphOptimizationLevel(all_opt ? GraphOptimizationLevel::ORT_ENABLE_ALL
                                              : GraphOptimizationLevel::ORT_ENABLE_BASIC);
    vb::info("ORT session options intra_op_threads=%d qnn=%d allow_spinning=%d all_opt=%d",
             qnn_backend.empty() ? cpu_threads : 1, qnn_backend.empty() ? 0 : 1,
             allow_spinning ? 1 : 0, all_opt ? 1 : 0);
    if (qnn_backend.empty()) {
        return options;
    }

    const std::unordered_map<std::string, std::string> provider{{"backend_path", qnn_backend},
        {"enable_htp_fp16_precision", "1"}, {"htp_performance_mode", "burst"}};
    options.AppendExecutionProvider("QNN", provider);
    options.AddConfigEntry("session.disable_cpu_ep_fallback", "1");
    return options;
}
