#pragma once

#include <cosyvoice.h>

#include <filesystem>
#include <memory>
#include <string>

using ReferenceVoice = std::unique_ptr<cosyvoice_prompt_speech, decltype(&cosyvoice_prompt_speech_free)>;

ReferenceVoice extract_reference_voice(const std::filesystem::path &tokenizer, const std::filesystem::path &speaker,
                                       const std::filesystem::path &wave, const std::string &transcript);
