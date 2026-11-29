#include <jni.h>
#include <algorithm>
#include <vector>

extern "C" JNIEXPORT void JNICALL
Java_dev_renakoni_voicebox_model_gptsovits_checkpoint_lora_LoraMatrix_merge(
    JNIEnv* env, jobject, jfloatArray values, jfloatArray a, jfloatArray b,
    jint first_row, jint rows, jint columns, jint rank) {
    if (first_row < 0 || rows <= 0 || columns <= 0 || rank <= 0 ||
        env->GetArrayLength(values) != static_cast<jlong>(rows) * columns ||
        env->GetArrayLength(a) != static_cast<jlong>(rank) * columns ||
        env->GetArrayLength(b) < (static_cast<jlong>(first_row) + rows) * rank) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Invalid LoRA matrix dimensions");
        return;
    }
    jfloat* weights = env->GetFloatArrayElements(values, nullptr);
    if (!weights) return;
    jfloat* left = env->GetFloatArrayElements(b, nullptr);
    if (!left) { env->ReleaseFloatArrayElements(values, weights, JNI_ABORT); return; }
    jfloat* right = env->GetFloatArrayElements(a, nullptr);
    if (!right) {
        env->ReleaseFloatArrayElements(b, left, JNI_ABORT);
        env->ReleaseFloatArrayElements(values, weights, JNI_ABORT);
        return;
    }
    std::vector<float> delta(columns);
    for (int row = 0; row < rows; ++row) {
        std::fill(delta.begin(), delta.end(), 0.0f);
        for (int k = 0; k < rank; ++k) {
            const float scale = left[(first_row + row) * rank + k];
            const float* source = right + k * columns;
            for (int column = 0; column < columns; ++column) delta[column] += scale * source[column];
        }
        for (int column = 0; column < columns; ++column) weights[row * columns + column] += delta[column];
    }
    env->ReleaseFloatArrayElements(a, right, JNI_ABORT);
    env->ReleaseFloatArrayElements(b, left, JNI_ABORT);
    env->ReleaseFloatArrayElements(values, weights, 0);
}
