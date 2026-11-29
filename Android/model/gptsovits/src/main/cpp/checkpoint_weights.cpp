#include <jni.h>
#include <array>
#include <cstdint>
#include <cstring>

namespace {
constexpr int float32 = 0;
constexpr int float16 = 1;
constexpr int bfloat16 = 2;

uint32_t widen_half(uint32_t bits) {
    const uint32_t sign = (bits & 0x8000) << 16;
    const uint32_t exponent = (bits >> 10) & 31;
    uint32_t mantissa = bits & 1023;
    if (exponent == 31) return sign | 0x7f800000 | (mantissa << 13);
    if (exponent != 0) return sign | ((exponent + 112) << 23) | (mantissa << 13);
    if (mantissa == 0) return sign;
    uint32_t adjusted = 113;
    while ((mantissa & 1024) == 0) {
        mantissa <<= 1;
        --adjusted;
    }
    return sign | (adjusted << 23) | ((mantissa & 1023) << 13);
}

const std::array<uint32_t, 65536>& half_values() {
    static const auto values = [] {
        std::array<uint32_t, 65536> table{};
        for (uint32_t i = 0; i < table.size(); ++i) table[i] = widen_half(i);
        return table;
    }();
    return values;
}

// Binary16 round-to-nearest, ties-to-even. Keep signed zero and subnormals.
uint32_t round_half(uint32_t bits) {
    const uint32_t sign = (bits >> 16) & 0x8000;
    const int exponent = static_cast<int>((bits >> 23) & 255) - 127;
    if (exponent > 15) return sign | 0x7c00;
    if (exponent < -25) return sign;
    const int shift = exponent < -14 ? -exponent - 1 : 13;
    const uint32_t fraction = bits & 0x7fffff;
    const uint32_t mantissa = exponent < -14 ? fraction | 0x800000 : fraction;
    const uint32_t rounded = (mantissa + (1u << (shift - 1)) - 1 + ((mantissa >> shift) & 1)) >> shift;
    return sign | (exponent < -14 ? rounded : ((exponent + 15) << 10) + rounded);
}

template<int Storage, bool Round>
int convert(const jbyte* input, jbyte* output, int count, const uint32_t* halves) {
    for (int i = 0; i < count; ++i) {
        uint32_t bits;
        if constexpr (Storage == float32) {
            std::memcpy(&bits, input + i * 4, 4);
        } else {
            uint16_t narrow;
            std::memcpy(&narrow, input + i * 2, 2);
            bits = Storage == float16 ? halves[narrow] : static_cast<uint32_t>(narrow) << 16;
        }
        if ((bits & 0x7f800000) == 0x7f800000) return 1;
        if constexpr (Round) {
            const uint32_t half = round_half(bits);
            if ((half & 0x7c00) == 0x7c00) return 2;
            bits = halves[half];
        }
        std::memcpy(output + i * 4, &bits, 4);
    }
    return 0;
}
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_renakoni_voicebox_model_gptsovits_checkpoint_NativeWeightConversion_convert(
    JNIEnv* env, jobject, jbyteArray source, jbyteArray destination, jint count, jint storage, jboolean round) {
    const int width = storage == float32 ? 4 : 2;
    if (storage < float32 || storage > bfloat16 || count < 0 ||
        count > env->GetArrayLength(source) / width || count > env->GetArrayLength(destination) / 4) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Invalid checkpoint conversion block");
        return 1;
    }
    const auto* halves = (round || storage == float16) ? half_values().data() : nullptr;
    const auto* input = static_cast<jbyte*>(env->GetPrimitiveArrayCritical(source, nullptr));
    if (!input) return 1;
    auto* output = static_cast<jbyte*>(env->GetPrimitiveArrayCritical(destination, nullptr));
    int result = 1;
    if (output) {
        switch (storage) {
            case float32:
                result = round ? convert<float32, true>(input, output, count, halves)
                               : convert<float32, false>(input, output, count, halves);
                break;
            case float16:
                result = convert<float16, false>(input, output, count, halves);
                break;
            default:
                result = round ? convert<bfloat16, true>(input, output, count, halves)
                               : convert<bfloat16, false>(input, output, count, halves);
                break;
        }
        env->ReleasePrimitiveArrayCritical(destination, output, 0);
    }
    env->ReleasePrimitiveArrayCritical(source, const_cast<jbyte*>(input), JNI_ABORT);
    return result;
}
