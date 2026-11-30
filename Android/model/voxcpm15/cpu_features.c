#include <asm/hwcap.h>
#include <jni.h>
#include <sys/auxv.h>

JNIEXPORT jboolean JNICALL
Java_dev_renakoni_voicebox_model_voxcpm15_VoxNative_hasFastKernels(JNIEnv *env, jobject self) {
    const unsigned long required = HWCAP_ASIMDDP | HWCAP_FPHP | HWCAP_ASIMDHP;
    return (getauxval(AT_HWCAP) & required) == required && (getauxval(AT_HWCAP2) & HWCAP2_I8MM);
}
