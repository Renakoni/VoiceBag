#include <jni.h>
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
    try {
        ClRuntime cl(from_java(env, source));
        // Exercise the decoder's tiled FP16 projection and its 64-wide elementwise launch.
        constexpr int frames = 16, in = 16, out = 64;
        float x[frames * in], bias[out]{}, alpha[out], y[frames * out];
        uint16_t weights[in * out]{};
        for (int i = 0; i < frames * in; ++i) x[i] = static_cast<float>(i % 11);
        for (int i = 0; i < out; ++i) weights[(i % in) * out + i] = 0x3800; // FP16 0.5
        std::fill_n(alpha, out, 1.f);
        auto input = cl.buffer(sizeof(x), x);
        auto filter = cl.buffer(sizeof(weights), weights);
        auto offset = cl.buffer(sizeof(bias), bias);
        auto scale = cl.buffer(sizeof(alpha), alpha);
        auto projected = cl.buffer(sizeof(y));
        auto output = cl.buffer(sizeof(y));
        cl.launch("dense", out / 4, 4, 16, 4, input, filter, offset, offset, projected, frames, in, out / 4, 1, 0);
        cl.launch("snake", frames * out / 4, 1, 64, 1, projected, scale, output, out / 4, frames * out / 4);
        cl.read(output, y, sizeof(y));
        for (int i = 0; i < frames * out; ++i) {
            const float value = .5f * x[(i / out) * in + i % in];
            const float sine = std::sin(value);
            if (!(std::abs(y[i] - (value + sine * sine)) < .001f)) return false;
        }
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
