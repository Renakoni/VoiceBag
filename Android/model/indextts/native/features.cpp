#include <asm/hwcap.h>
#include <jni.h>
#include <sys/auxv.h>

extern "C" JNIEXPORT jboolean JNICALL Java_dev_renakoni_voicebox_model_indextts_IndexNative_hasFp16(JNIEnv *, jclass) {
    constexpr unsigned long fp16 = HWCAP_FPHP | HWCAP_ASIMDHP;
    return (getauxval(AT_HWCAP) & fp16) == fp16;
}
