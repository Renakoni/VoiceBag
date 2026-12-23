#pragma once
#include "mnn_graph.h"
#include "engine/framework/audio/wav_reader.h"
#include "engine/models/index_tts2/audio_features.h"

#include <algorithm>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <stdexcept>
#include <vector>

namespace fs = std::filesystem;
namespace idx = engine::models::index_tts2;
using Floats = std::vector<float>;

// One little-endian F32 file per voice. The time axis is shared by mel and prompt.
struct Voice {
    Floats style, emotion, base_emotion, mel, prompt;
    int frames() const { return static_cast<int>(mel.size() / 80); }

    void save(const fs::path &path) const {
        if (style.size() != 192 || emotion.size() != 1280 || base_emotion.size() != 1280 || !frames() ||
            mel.size() != frames() * 80 || prompt.size() != frames() * 512)
            throw std::runtime_error("Invalid reference tensor dimensions");
        std::ofstream file(path, std::ios::binary);
        for (const auto *part : {&style, &emotion, &base_emotion, &mel, &prompt}) {
            if (!std::all_of(part->begin(), part->end(), [](float x) { return std::isfinite(x); }))
                throw std::runtime_error("Invalid reference audio");
            file.write(reinterpret_cast<const char *>(part->data()), part->size() * sizeof(float));
        }
        if (!file.flush()) throw std::runtime_error("Cannot save reference features");
    }

    static Voice load(const fs::path &path) {
        const auto bytes = fs::file_size(path);
        constexpr size_t fixed = 192 + 2 * 1280, channels = 80 + 512;
        if (bytes < (fixed + channels) * sizeof(float))
            throw std::runtime_error("Incomplete IndexTTS reference file");
        const auto frames = (bytes / sizeof(float) - fixed) / channels;
        if (frames > 1292 || bytes != (fixed + frames * channels) * sizeof(float))
            throw std::runtime_error("Invalid IndexTTS reference file");
        Voice voice{Floats(192), Floats(1280), Floats(1280), Floats(frames * 80), Floats(frames * 512)};
        std::ifstream file(path, std::ios::binary);
        for (auto *part : {&voice.style, &voice.emotion, &voice.base_emotion, &voice.mel, &voice.prompt}) {
            if (!file.read(reinterpret_cast<char *>(part->data()), part->size() * sizeof(float)))
                throw std::runtime_error("Cannot read IndexTTS reference file");
        }
        return voice;
    }
};

inline Floats regulate(MnnGraph &graph, Floats &input, int frames) {
    graph.shape("x", {1, static_cast<int>(input.size() / 1024), 1024});
    // Only the shape of the second input is used for interpolation.
    graph.shape("template", {1, frames, 1});
    graph.prepare();
    graph.set("x", input.data(), input.size());
    graph.run();
    return graph.get("out");
}

inline Voice extract_voice(const fs::path &weights, const fs::path &encoders, const fs::path &audio, int threads) {
    auto wav = engine::audio::read_wav_f32(audio);
    if (wav.samples.size() < size_t(wav.sample_rate) * wav.channels / 2)
        throw std::invalid_argument("IndexTTS needs at least 0.5 s of speech");
    // The upstream speaker and emotion branches use different resampling paths.
    auto dsp = [&](bool speaker) {
        return idx::prepare_index_tts2_reference_audio(wav.samples, wav.sample_rate, wav.channels,
                                                       idx::IndexTTS2S2MelConfig{}, threads, speaker);
    };
    auto speaker = dsp(true);
    Floats spk, emo;
    {
        MnnGraph semantic(encoders / "semantic_model_fp16.mnn", false, threads);
        auto encode = [&](idx::IndexTTS2SemanticFeatureOutput &features) {
            int t = static_cast<int>(features.frames);
            semantic.shape("input_features", {1, t, static_cast<int>(features.dims)});
            semantic.shape("attention_mask", {1, t});
            semantic.prepare();
            semantic.set("input_features", features.values.data(), features.values.size());
            semantic.set("attention_mask", features.attention_mask.data(), features.attention_mask.size());
            semantic.run();
            return semantic.get("semantic_feat");
        };
        spk = encode(speaker.semantic_features);
        auto emotion = dsp(false);
        emo = encode(emotion.semantic_features);
    }
    Voice voice;
    voice.mel = std::move(speaker.mel.values);
    {
        MnnGraph graph(weights / "length_regulator_fp32.mnn", false, threads);
        voice.prompt = regulate(graph, spk, voice.frames());
    }
    {
        MnnGraph encoder(encoders / "emo_vec_fp16.mnn", false, threads);
        auto project = [&](const Floats &features) {
            int t = static_cast<int>(features.size() / 1024);
            encoder.shape("feat", {1, t, 1024});
            encoder.shape("ilens", {1});
            encoder.prepare();
            encoder.set("feat", features.data(), features.size());
            encoder.set("ilens", &t, 1);
            encoder.run();
            return encoder.get("emo_vec");
        };
        // merge_emovec uses the speaker branch as the base for a separate emotion recording.
        voice.base_emotion = project(spk);
        voice.emotion = project(emo);
    }
    MnnGraph camp(encoders / "campplus_fp32.mnn", false, threads);
    auto &fb = speaker.campplus_fbank;
    camp.shape("fbank", {1, static_cast<int>(fb.frames), static_cast<int>(fb.dims)});
    camp.prepare();
    camp.set("fbank", fb.values.data(), fb.values.size());
    camp.run();
    voice.style = camp.get("spk_emb");
    return voice;
}
