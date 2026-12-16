#include <asm/hwcap.h>
#include <dlfcn.h>
#include <jni.h>
#include <sys/auxv.h>

#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_hasInt8Kernels(JNIEnv *, jclass) {
    return (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) && (getauxval(AT_HWCAP2) & HWCAP2_I8MM);
}

namespace {
using GetPlatforms = int (*)(unsigned, void **, unsigned *);
using GetPlatformInfo = int (*)(void *, unsigned, size_t, void *, size_t *);
using GetDevices = int (*)(void *, uint64_t, unsigned, void **, unsigned *);
using GetDeviceInfo = int (*)(void *, unsigned, size_t, void *, size_t *);

struct OpenClApi {
    void *library = nullptr;
    GetPlatforms platforms = nullptr;
    GetPlatformInfo platformInfo = nullptr;
    GetDevices devices = nullptr;
    GetDeviceInfo deviceInfo = nullptr;

    explicit OpenClApi(void *handle) : library(handle) {
        if (!library) return;
        platforms = reinterpret_cast<GetPlatforms>(dlsym(library, "clGetPlatformIDs"));
        platformInfo = reinterpret_cast<GetPlatformInfo>(dlsym(library, "clGetPlatformInfo"));
        devices = reinterpret_cast<GetDevices>(dlsym(library, "clGetDeviceIDs"));
        deviceInfo = reinterpret_cast<GetDeviceInfo>(dlsym(library, "clGetDeviceInfo"));
    }
    ~OpenClApi() {
        if (library) dlclose(library);
    }
    bool complete() const { return platforms && devices && deviceInfo; }

    std::string deviceString(void *device, unsigned param) const {
        size_t size = 0;
        if (!deviceInfo || deviceInfo(device, param, 0, nullptr, &size) != 0 || size == 0 || size > 65536) return {};
        std::vector<char> buffer(size + 1, 0);
        if (deviceInfo(device, param, size, buffer.data(), nullptr) != 0) return {};
        return std::string(buffer.data());
    }
    template <class T>
    T deviceScalar(void *device, unsigned param, T fallback) const {
        T value{};
        if (!deviceInfo || deviceInfo(device, param, sizeof(T), &value, nullptr) != 0) return fallback;
        return value;
    }
};

std::string jsonEscape(const std::string &value) {
    std::string out;
    out.reserve(value.size() + 8);
    for (const char c : value) {
        switch (c) {
            case '\\': out += "\\\\"; break;
            case '"': out += "\\\""; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) < 0x20) {
                    char escaped[8];
                    std::snprintf(escaped, sizeof(escaped), "\\u%04x", static_cast<unsigned char>(c));
                    out += escaped;
                } else {
                    out += c;
                }
        }
    }
    return out;
}

// Keeps only the cl_khr_fp16 / subgroup capability booleans the OpenCL backend depends on.
bool hasToken(const std::string &extensions, const char *token) {
    return extensions.find(token) != std::string::npos;
}
}  // namespace

extern "C" JNIEXPORT jboolean JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_hasOpenCl(JNIEnv *, jclass) {
    OpenClApi api(dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL));
    if (!api.complete()) return false;
    unsigned count = 0;
    bool available = false;
    if (api.platforms(0, nullptr, &count) == 0 && count <= 256 && count > 0) {
        std::vector<void *> ids(count);
        if (api.platforms(count, ids.data(), nullptr) == 0) {
            for (const auto platform : ids) {
                unsigned gpu = 0;
                if (api.devices(platform, 1ull << 2, 0, nullptr, &gpu) == 0 && gpu > 0) {
                    available = true;
                    break;
                }
            }
        }
    }
    return available;
}

// Returns one JSON object describing the first OpenCL GPU (or "{}" when none).
// Does not upload anything; used only for VB-DIMENSITY diagnostics.
extern "C" JNIEXPORT jstring JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_openClInfo(JNIEnv *env, jclass) {
    std::string body = "{}";
    OpenClApi api(dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL));
    if (api.complete()) {
        unsigned count = 0;
        if (api.platforms(0, nullptr, &count) == 0 && count > 0 && count <= 64) {
            std::vector<void *> platforms(count);
            if (api.platforms(count, platforms.data(), nullptr) == 0) {
                for (const auto platform : platforms) {
                    unsigned gpuCount = 0;
                    if (api.devices(platform, 1ull << 2, 0, nullptr, &gpuCount) != 0 || gpuCount == 0) continue;
                    std::vector<void *> devices(gpuCount);
                    if (api.devices(platform, 1ull << 2, gpuCount, devices.data(), nullptr) != 0) continue;
                    void *device = devices[0];
                    auto platformString = [&](unsigned param) -> std::string {
                        if (!api.platformInfo) return {};
                        size_t size = 0;
                        if (api.platformInfo(platform, param, 0, nullptr, &size) != 0 || size == 0 || size > 65536) return {};
                        std::vector<char> buffer(size + 1, 0);
                        if (api.platformInfo(platform, param, size, buffer.data(), nullptr) != 0) return {};
                        return std::string(buffer.data());
                    };
                    const auto name = api.deviceString(device, 0x102B);
                    const auto vendor = api.deviceString(device, 0x102C);
                    const auto driver = api.deviceString(device, 0x102D);
                    const auto version = api.deviceString(device, 0x102F);
                    const auto extensions = api.deviceString(device, 0x1030);
                    const auto profile = api.deviceString(device, 0x102E);
                    const auto platformName = platformString(0x0902);
                    const auto platformVersion = platformString(0x0901);
                    const auto computeUnits = api.deviceScalar<uint32_t>(device, 0x1002, 0);
                    const auto maxWorkGroup = api.deviceScalar<size_t>(device, 0x1004, 0);
                    const auto localMemory = api.deviceScalar<uint64_t>(device, 0x1023, 0);
                    const auto globalMemory = api.deviceScalar<uint64_t>(device, 0x101F, 0);
                    std::string json = "{";
                    json += "\"platform\":\"" + jsonEscape(platformName) + "\",";
                    json += "\"platformVersion\":\"" + jsonEscape(platformVersion) + "\",";
                    json += "\"name\":\"" + jsonEscape(name) + "\",";
                    json += "\"vendor\":\"" + jsonEscape(vendor) + "\",";
                    json += "\"driver\":\"" + jsonEscape(driver) + "\",";
                    json += "\"version\":\"" + jsonEscape(version) + "\",";
                    json += "\"profile\":\"" + jsonEscape(profile) + "\",";
                    json += std::string("\"fp16\":") + (hasToken(extensions, "cl_khr_fp16") ? "true" : "false") + ",";
                    json += std::string("\"subgroups\":") + (hasToken(extensions, "cl_khr_subgroups") ? "true" : "false") + ",";
                    json += "\"computeUnits\":" + std::to_string(computeUnits) + ",";
                    json += "\"maxWorkGroupSize\":" + std::to_string(maxWorkGroup) + ",";
                    json += "\"localMemory\":" + std::to_string(localMemory) + ",";
                    json += "\"globalMemory\":" + std::to_string(globalMemory) + "}";
                    body = std::move(json);
                    break;
                }
            }
        }
    }
    return env->NewStringUTF(body.c_str());
}
