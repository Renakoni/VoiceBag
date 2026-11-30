#include <jni.h>
#include <asm/hwcap.h>
#include <sys/auxv.h>
#define CL_TARGET_OPENCL_VERSION 120
#include <CL/cl.h>
#include <onnxruntime_cxx_api.h>
#include <dlfcn.h>
#include <cstdlib>
#include <cstring>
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

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_renakoni_voicebox_model_voxcpm15_VoxNative_hasAdreno(JNIEnv*, jobject) {
    void* library = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) return JNI_FALSE;
    auto platforms = reinterpret_cast<decltype(&clGetPlatformIDs)>(dlsym(library, "clGetPlatformIDs"));
    auto devices = reinterpret_cast<decltype(&clGetDeviceIDs)>(dlsym(library, "clGetDeviceIDs"));
    auto info = reinterpret_cast<decltype(&clGetDeviceInfo)>(dlsym(library, "clGetDeviceInfo"));
    cl_platform_id platform;
    cl_device_id device;
    char name[256]{};
    const bool adreno = platforms && devices && info &&
        platforms(1, &platform, nullptr) == CL_SUCCESS &&
        devices(platform, CL_DEVICE_TYPE_GPU, 1, &device, nullptr) == CL_SUCCESS &&
        info(device, CL_DEVICE_NAME, sizeof(name), name, nullptr) == CL_SUCCESS &&
        std::strstr(name, "Adreno");
    dlclose(library);
    return adreno;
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
    setenv("VOX_BIG_CORES", "1", 1);
    if (mode == "cpu") unsetenv("VOX_CL_AUDIO");
    else setenv("VOX_CL_AUDIO", (root + "/basic").c_str(), 1);
    std::unique_ptr<void, decltype(&dlclose)> ort(nullptr, &dlclose);
    if (mode == "htp") {
        ort.reset(dlopen((libs + "/libonnxruntime-qnn.so").c_str(), RTLD_NOW | RTLD_LOCAL));
        if (!ort) {
            reports << "ERROR Cannot load shared ORT QNN: " << dlerror() << std::endl;
            return;
        }
        const auto getApi = reinterpret_cast<decltype(&OrtGetApiBase)>(dlsym(ort.get(), "OrtGetApiBase"));
        const auto* api = getApi ? getApi()->GetApi(ORT_API_VERSION) : nullptr;
        if (!api) {
            reports << "ERROR Shared ORT QNN does not supply API " << ORT_API_VERSION << std::endl;
            return;
        }
        Ort::InitApi(api);
        setenv("VOX_QNN_BACKEND", (libs + "/libQnnHtp.so").c_str(), 1);
        setenv("VOX_FLOW_CACHE", from_java(env, cache).c_str(), 1);
        setenv("VOX_FLOW_SCHEDULES", from_java(env, schedules).c_str(), 1);
        setenv("ADSP_LIBRARY_PATH", (libs + ";/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp").c_str(), 1);
    }
    std::vector<std::string> args = {"voxcpm", root + "/official/q8-vae-f16.gguf", root + "/htp",
        mode == "htp" ? "htp" : "cpu", scratch, scratch + "/speech", "1", "serve"};
    std::vector<char*> argv;
    for (auto& arg : args) argv.push_back(arg.data());
    run_voxcpm(argv.size(), argv.data(), command_fd, reports);
}
