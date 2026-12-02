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
extern "C" JNIEXPORT jlong JNICALL Java_dev_renakoni_voicebox_model_omnivoice_Synth_open(JNIEnv* e,jclass,jstring root,jint bucket,jstring route,jstring libs) {
    try {
        setenv("ADSP_LIBRARY_PATH",(utf(e,libs)+";/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp").c_str(),1);
        return reinterpret_cast<jlong>(new Engine(utf(e,root),bucket,utf(e,route)));
    } catch(const std::exception& ex){fail(e,ex);return 0;}
}
extern "C" JNIEXPORT void JNICALL Java_dev_renakoni_voicebox_model_omnivoice_Synth_close(JNIEnv*,jclass,jlong handle) {
    delete reinterpret_cast<Engine*>(handle);
}
extern "C" JNIEXPORT jfloatArray JNICALL Java_dev_renakoni_voicebox_model_omnivoice_Synth_generate(
    JNIEnv* e, jclass, jlong handle, jintArray ids, jintArray ref, jint frames, jfloat rms, jint seed,
    jint steps, jfloat guidanceScale, jfloat positionTemperature, jboolean postprocessOutput, jstring noise) {
    try {
        std::vector<float> uniforms;
        if(noise) uniforms=read<float>(utf(e,noise));
        auto audio=reinterpret_cast<Engine*>(handle)->generate(
            ints(e,ids), ints(e,ref), frames, rms, seed, uniforms, steps, guidanceScale, positionTemperature, postprocessOutput);
        auto out=e->NewFloatArray(audio.pcm.size());
        if(out) e->SetFloatArrayRegion(out,0,audio.pcm.size(),audio.pcm.data());
        return out;
    } catch(const std::exception& ex){fail(e,ex);return nullptr;}
}
extern "C" JNIEXPORT jintArray JNICALL Java_dev_renakoni_voicebox_model_omnivoice_Synth_encode(JNIEnv* e,jclass,jstring root,jfloatArray pcm,jint rate,jfloatArray rms) {
    try {
        std::vector<float> samples(e->GetArrayLength(pcm));
        e->GetFloatArrayRegion(pcm,0,samples.size(),samples.data());
        auto voice=enroll(utf(e,root),samples,rate);
        e->SetFloatArrayRegion(rms,0,1,&voice.rms);
        auto out=e->NewIntArray(voice.codes.size());
        if(out) e->SetIntArrayRegion(out,0,voice.codes.size(),voice.codes.data());
        return out;
    } catch(const std::exception& ex){fail(e,ex);return nullptr;}
}
