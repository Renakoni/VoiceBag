#include "reference.h"
#include <jni.h>

using namespace omni;
static std::string utf(JNIEnv* e,jstring s) {
    auto p=e->GetStringUTFChars(s,nullptr);
    if(!p) throw std::runtime_error("String allocation failed");
    std::string out(p); e->ReleaseStringUTFChars(s,p);return out;
}
static std::vector<int> ints(JNIEnv* e,jintArray a) {
    std::vector<int> out(e->GetArrayLength(a));
    if(!out.empty()) e->GetIntArrayRegion(a,0,out.size(),out.data());
    return out;
}
static void fail(JNIEnv* e,const std::exception& exc) {
    e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),exc.what());
}
static void fail(JNIEnv* e, const QnnError& error) {
    const char* type = error.htp ? "dev/renakoni/voicebox/model/omnivoice/Synth$HtpFailure"
                                 : "dev/renakoni/voicebox/model/omnivoice/Synth$GpuFailure";
    e->ThrowNew(e->FindClass(type), error.what());
}
extern "C" JNIEXPORT jlong JNICALL Java_dev_renakoni_voicebox_model_omnivoice_Synth_open(
    JNIEnv* e, jclass, jstring root, jint bucket, jint split, jint gpuLayers, jstring gpu, jstring htp, jstring cache) {
    try {
        return reinterpret_cast<jlong>(new Engine(utf(e,root), bucket, split, gpuLayers, utf(e,gpu),
                                                   htp ? utf(e,htp) : "", cache ? utf(e,cache) : ""));
    } catch (const QnnError& error) {
        fail(e,error);
        return 0;
    } catch(const std::exception& ex){fail(e,ex);return 0;}
}
extern "C" JNIEXPORT void JNICALL Java_dev_renakoni_voicebox_model_omnivoice_Synth_close(JNIEnv*,jclass,jlong handle) {
    delete reinterpret_cast<Engine*>(handle);
}
extern "C" JNIEXPORT jfloatArray JNICALL Java_dev_renakoni_voicebox_model_omnivoice_Synth_generate(
    JNIEnv* e, jclass, jlong handle, jintArray ids, jintArray ref, jint frames, jfloat rms, jint seed,
    jint steps, jfloat guidanceScale, jfloat positionTemperature, jboolean postprocessOutput) {
    try {
        auto pcm=reinterpret_cast<Engine*>(handle)->generate(
            ints(e,ids), ints(e,ref), frames, rms, seed, steps, guidanceScale, positionTemperature, postprocessOutput);
        auto out=e->NewFloatArray(pcm.size());
        if(out) e->SetFloatArrayRegion(out,0,pcm.size(),pcm.data());
        return out;
    } catch (const QnnError& error) {
        fail(e,error);
        return nullptr;
    } catch(const std::exception& ex){fail(e,ex);return nullptr;}
}
extern "C" JNIEXPORT jintArray JNICALL Java_dev_renakoni_voicebox_model_omnivoice_Synth_encode(
    JNIEnv* e,jclass,jstring root,jfloatArray pcm,jint rate,jint maxFrames,jfloatArray rms) {
    try {
        std::vector<float> samples(e->GetArrayLength(pcm));
        e->GetFloatArrayRegion(pcm,0,samples.size(),samples.data());
        auto voice=enroll(utf(e,root),samples,rate,maxFrames);
        e->SetFloatArrayRegion(rms,0,1,&voice.rms);
        auto out=e->NewIntArray(voice.codes.size());
        if(out) e->SetIntArrayRegion(out,0,voice.codes.size(),voice.codes.data());
        return out;
    } catch (const std::invalid_argument& ex) {
        e->ThrowNew(e->FindClass("java/lang/IllegalArgumentException"),ex.what());
        return nullptr;
    } catch(const std::exception& ex){fail(e,ex);return nullptr;}
}
