#include <jni.h>
#include <asm/hwcap.h>
#include <sys/auxv.h>
#include "cl_runtime.h"
#include "provider_probe.h"
#include <android/log.h>
#include <algorithm>
#include <cstdint>
#include <dlfcn.h>
#include <cstdlib>
#include <fstream>
#include <memory>
#include <string>
#include <vector>

int run_voxcpm(int argc, char** argv, int command_fd, std::ostream& reports);

static std::string from_java(JNIEnv* env, jstring value) {
    const char* utf = env->GetStringUTFChars(value, nullptr);
    std::string result(utf);
    env->ReleaseStringUTFChars(value, utf);
    return result;
}

using OrtLibrary = std::unique_ptr<void, decltype(&dlclose)>;

static OrtLibrary load_qnn(const std::string& libs) {
    OrtLibrary ort(dlopen((libs + "/libonnxruntime-qnn.so").c_str(), RTLD_NOW | RTLD_LOCAL), &dlclose);
    if (!ort) throw std::runtime_error(dlerror());
    const auto getApi = reinterpret_cast<decltype(&OrtGetApiBase)>(dlsym(ort.get(), "OrtGetApiBase"));
    const auto* api = getApi ? getApi()->GetApi(ORT_API_VERSION) : nullptr;
    if (!api) throw std::runtime_error("Incompatible ORT QNN API");
    Ort::InitApi(api);
    setenv("VOX_QNN_BACKEND", (libs + "/libQnnHtp.so").c_str(), 1);
    setenv("ADSP_LIBRARY_PATH", (libs + ";/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp").c_str(), 1);
    return ort;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_renakoni_voicebox_model_voxcpm15_VoxNative_probeGpu(JNIEnv* env, jobject, jstring source) {
    if (!(getauxval(AT_HWCAP2) & HWCAP2_I8MM)) return false;
    try {
        ClRuntime cl(from_java(env, source));
        float x[] = {1, 2, 3, 4}, bias[] = {.25f, .25f, .25f, .25f}, y[4]{};
        uint16_t weights[7 * 4]{};
        std::fill_n(weights + 6 * 4, 4, 0x3800); // 0.5 in the decoder's FP16 layout
        auto input = cl.buffer(sizeof(x), x);
        auto filter = cl.buffer(sizeof(weights), weights);
        auto offset = cl.buffer(sizeof(bias), bias);
        auto output = cl.buffer(sizeof(y));
        cl.launch("depth", 1, 1, 1, 1, input, filter, offset, output, 1, 1, 1);
        cl.read(output, y, sizeof(y));
        for (int i = 0; i < 4; ++i) if (y[i] != .5f * x[i] + bias[i]) return false;
        return true;
    } catch (const std::exception& error) {
        __android_log_print(ANDROID_LOG_WARN, "VoxCPM", "OpenCL probe: %s", error.what());
        return false;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_renakoni_voicebox_model_voxcpm15_VoxNative_probeHtp(JNIEnv* env, jobject, jstring libs, jstring graph) {
    try {
        auto ort = load_qnn(from_java(env, libs));
        Ort::Env environment(ORT_LOGGING_LEVEL_WARNING, "vox-htp-probe");
        Ort::SessionOptions options;
        options.AddConfigEntry("session.disable_cpu_ep_fallback", "1");
        options.AppendExecutionProvider("QNN", {{"backend_path", std::getenv("VOX_QNN_BACKEND")},
            {"enable_htp_fp16_precision", "1"}, {"offload_graph_io_quantization", "0"}});
        return run_provider_probe(environment, from_java(env, graph), options);
    } catch (const std::exception& error) {
        __android_log_print(ANDROID_LOG_WARN, "VoxCPM", "HTP probe: %s", error.what());
        return false;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_renakoni_voicebox_model_voxcpm15_VoxNative_serve(
        JNIEnv* env, jobject, jstring models, jstring libraries, jstring work, jstring route,
        jstring cache, jstring schedules, jint command_fd, jint report_fd) {
    std::ofstream reports("/proc/self/fd/" + std::to_string(report_fd));
    if (!(getauxval(AT_HWCAP2) & HWCAP2_I8MM)) {
        reports << "ERROR VoxCPM 1.5 requires Arm I8MM" << std::endl;
        return;
    }
    const auto root = from_java(env, models);
    const auto libs = from_java(env, libraries);
    const auto scratch = from_java(env, work);
    const auto mode = from_java(env, route);
    if (mode == "cpu") unsetenv("VOX_CL_AUDIO");
    else setenv("VOX_CL_AUDIO", (root + "/basic").c_str(), 1);
    OrtLibrary ort(nullptr, &dlclose);
    if (mode == "htp") {
        try {
            ort = load_qnn(libs);
        } catch (const std::exception& error) {
            reports << "ERROR " << error.what() << std::endl;
            return;
        }
        setenv("VOX_FLOW_CACHE", from_java(env, cache).c_str(), 1);
        setenv("VOX_FLOW_SCHEDULES", from_java(env, schedules).c_str(), 1);
    }
    std::vector<std::string> args = {"voxcpm", root + "/official/q8-vae-f16.gguf", root + "/htp",
        mode == "htp" ? "htp" : "cpu", scratch, scratch + "/speech", "1", "serve"};
    std::vector<char*> argv;
    for (auto& arg : args) argv.push_back(arg.data());
    run_voxcpm(argv.size(), argv.data(), command_fd, reports);
}
