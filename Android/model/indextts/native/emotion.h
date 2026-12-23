#pragma once
#include "voice.h"

#include <array>
#include <limits>
#include <numeric>
#include <random>

using EmotionWeights = std::array<float, 8>;

// Match webui.py's normalize_emo_vec and the v2.5 reference implementation.
inline void apply_emotion_weights(Voice &voice, const fs::path &file, EmotionWeights weights,
                                  float alpha, bool random, uint32_t seed) {
    constexpr float bias[]{0.9375f, 0.875f, 1.f, 1.f, 0.9375f, 0.9375f, 0.6875f, 0.5625f};
    constexpr int counts[]{3, 17, 2, 8, 4, 5, 10, 24};
    for (size_t i = 0; i < weights.size(); ++i) weights[i] *= bias[i];
    const float sum = std::accumulate(weights.begin(), weights.end(), 0.f);
    if (sum == 0.f || alpha == 0.f) return;
    for (float &weight : weights) {
        if (sum > 0.8f) weight *= 0.8f / sum;
        if (alpha != 1.f) weight = std::floor(weight * alpha * 10000.f) / 10000.f;
    }

    const int rows = std::accumulate(std::begin(counts), std::end(counts), 0);
    Floats speakers(rows * voice.style.size()), emotions(rows * voice.emotion.size());
    std::ifstream data(file, std::ios::binary);
    if (!data.read(reinterpret_cast<char *>(speakers.data()), speakers.size() * sizeof(float)) ||
        !data.read(reinterpret_cast<char *>(emotions.data()), emotions.size() * sizeof(float)))
        throw std::runtime_error("Cannot read IndexTTS emotion matrices");

    const float original = 1.f - std::accumulate(weights.begin(), weights.end(), 0.f);
    for (float &value : voice.emotion) value *= original;
    std::mt19937 rng(seed);
    int offset = 0;
    for (size_t i = 0; i < weights.size(); ++i) {
        int selected = offset;
        if (random) {
            selected += std::uniform_int_distribution<int>(0, counts[i] - 1)(rng);
        } else {
            // The query norm is constant across all candidate rows.
            float best = -std::numeric_limits<float>::infinity();
            for (int j = offset; j < offset + counts[i]; ++j) {
                const auto row = speakers.begin() + j * voice.style.size();
                float dot = std::inner_product(voice.style.begin(), voice.style.end(), row, 0.f);
                float norm = std::inner_product(row, row + voice.style.size(), row, 0.f);
                float score = dot / std::max(std::sqrt(norm), 1e-8f);
                if (score > best) {
                    best = score;
                    selected = j;
                }
            }
        }
        for (size_t k = 0; k < voice.emotion.size(); ++k)
            voice.emotion[k] += weights[i] * emotions[selected * voice.emotion.size() + k];
        offset += counts[i];
    }
}
