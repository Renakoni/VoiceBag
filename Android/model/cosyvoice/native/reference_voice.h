#pragma once

#include <cosyvoice.h>

#include <filesystem>
#include <memory>

struct ReferenceVoice {
    std::unique_ptr<cosyvoice_prompt_speech, decltype(&cosyvoice_prompt_speech_free)> prompt{
        nullptr, cosyvoice_prompt_speech_free};
    uint32_t samples;
    uint32_t sample_rate;
};

ReferenceVoice extract_reference_voice(const std::filesystem::path &tokenizer, const std::filesystem::path &speaker,
                                       const std::filesystem::path &wave, const std::filesystem::path &transcription);
