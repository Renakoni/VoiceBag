#include <asm/hwcap.h>
#include <dlfcn.h>
#include <jni.h>
#include <sys/auxv.h>

#include <cstdint>
#include <vector>

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_hasInt8Kernels(JNIEnv *, jclass) {
    return (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) && (getauxval(AT_HWCAP2) & HWCAP2_I8MM);
}

extern "C" JNIEXPORT jboolean JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_hasOpenCl(JNIEnv *, jclass) {
    auto library = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) return false;
    using GetPlatforms = int (*)(unsigned, void **, unsigned *);
    using GetDevices = int (*)(void *, uint64_t, unsigned, void **, unsigned *);
    const auto platforms = reinterpret_cast<GetPlatforms>(dlsym(library, "clGetPlatformIDs"));
    const auto devices = reinterpret_cast<GetDevices>(dlsym(library, "clGetDeviceIDs"));
    unsigned count = 0;
    bool available = false;
    if (platforms && devices && platforms(0, nullptr, &count) == 0 && count <= 256 && count > 0) {
        std::vector<void *> ids(count);
        if (platforms(count, ids.data(), nullptr) == 0) {
            for (const auto platform : ids) {
                unsigned gpu = 0;
                if (devices(platform, 1ull << 2, 0, nullptr, &gpu) == 0 && gpu > 0) {
                    available = true;
                    break;
                }
            }
        }
    }
    dlclose(library);
    return available;
}
