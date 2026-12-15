#pragma once
// MediaTek Dimensity / Mali diagnostics and tunables for the CosyVoice bridge.
// All logging uses the VB-DIMENSITY tag. When VOICEBOX_COSY_TRACE is set to a
// writable path, the same lines are also appended to that file (useful on
// devices whose log daemon hides third-party Info logs, e.g. some MIUI builds).

#include <android/log.h>

#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>

namespace vb {

constexpr const char* kTag = "VB-DIMENSITY";

inline std::mutex& traceMutex() {
    static std::mutex m;
    return m;
}

inline double nowMs() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

inline int envInt(const char* name, int fallback) {
    const char* value = std::getenv(name);
    if (!value || !*value) return fallback;
    return static_cast<int>(std::strtol(value, nullptr, 0));
}

inline bool envBool(const char* name, bool fallback) {
    const char* value = std::getenv(name);
    if (!value || !*value) return fallback;
    return value[0] == '1' || value[0] == 't' || value[0] == 'T' || value[0] == 'y' || value[0] == 'Y';
}

inline void writeTrace(const char* line) {
    const char* path = std::getenv("VOICEBOX_COSY_TRACE");
    if (!path || !*path) return;
    std::lock_guard<std::mutex> lock(traceMutex());
    FILE* file = std::fopen(path, "a");
    if (!file) return;
    std::fprintf(file, "[+%.1fms] %s\n", nowMs(), line);
    std::fclose(file);
}

inline void logLine(int priority, const char* fmt, va_list args) {
    char line[1024];
    va_list copy;
    va_copy(copy, args);
    std::vsnprintf(line, sizeof(line), fmt, args);
    __android_log_vprint(priority, kTag, fmt, copy);
    vb::writeTrace(line);
    va_end(copy);
}

inline void info(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
inline void warn(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
inline void error(const char* fmt, ...) __attribute__((format(printf, 1, 2)));

inline void info(const char* fmt, ...) {
    va_list args;
    va_start(args, fmt);
    logLine(ANDROID_LOG_INFO, fmt, args);
    va_end(args);
}

inline void warn(const char* fmt, ...) {
    va_list args;
    va_start(args, fmt);
    logLine(ANDROID_LOG_WARN, fmt, args);
    va_end(args);
}

inline void error(const char* fmt, ...) {
    va_list args;
    va_start(args, fmt);
    logLine(ANDROID_LOG_ERROR, fmt, args);
    va_end(args);
}

}  // namespace vb
