#include "reference_voice.h"

#include <cosyvoice-audio.h>
#include <cosyvoice-frontend.h>

#include <algorithm>
#include <cmath>
#include <fstream>
#include <iterator>
#include <numbers>
#include <numeric>
#include <span>
#include <stdexcept>
#include <vector>

namespace {
std::vector<float> resample(std::span<const float> input, int input_hz, int output_hz) {
    if (input_hz == output_hz) {
        return {input.begin(), input.end()};
    }
    const int gcd = std::gcd(input_hz, output_hz);
    const int input_step = input_hz / gcd, phases = output_hz / gcd;
    // Match the default Hann-windowed sinc transform used by the Python frontend.
    constexpr int lowpass_width = 6;
    const double cutoff = 0.99 * std::min(input_step, phases);
    const double radius = lowpass_width * input_step / cutoff;
    struct Kernel {
        int offset;
        std::vector<float> coefficients;
    };
    std::vector<Kernel> kernels(phases);
    for (int phase = 0; phase < phases; ++phase) {
        const double center = static_cast<double>(phase) * input_step / phases;
        auto &kernel = kernels[phase];
        kernel.offset = static_cast<int>(std::ceil(center - radius));
        const int last = static_cast<int>(std::floor(center + radius));
        for (int index = kernel.offset; index <= last; ++index) {
            const double angle = std::numbers::pi * (index - center) * cutoff / input_step;
            const double window = std::cos(angle / (2 * lowpass_width));
            const double sinc = angle == 0 ? 1 : std::sin(angle) / angle;
            kernel.coefficients.push_back(static_cast<float>(sinc * window * window * cutoff / input_step));
        }
    }
    const auto length = (input.size() * output_hz + input_hz - 1) / input_hz;
    std::vector<float> output(length);
    for (std::size_t index = 0; index < length; ++index) {
        const auto &kernel = kernels[index % phases];
        const auto start = static_cast<int64_t>(index / phases * input_step) + kernel.offset;
        const auto first = std::max<int64_t>(0, -start);
        const auto last = std::min<int64_t>(kernel.coefficients.size(), static_cast<int64_t>(input.size()) - start);
        float value = 0;
        for (auto i = first; i < last; ++i) {
            value = std::fma(input[start + i], kernel.coefficients[i], value);
        }
        output[index] = value;
    }
    return output;
}
}  // namespace

ReferenceVoice extract_reference_voice(const std::filesystem::path &tokenizer, const std::filesystem::path &speaker,
                                       const std::filesystem::path &wave, const std::filesystem::path &transcription) {
    std::ifstream transcript(transcription, std::ios::binary);
    std::string text((std::istreambuf_iterator<char>(transcript)), {});
    const auto last = text.find_last_not_of("\r\n");
    if (last == std::string::npos || text.find('\0') != std::string::npos) {
        throw std::runtime_error("The reference transcription must contain UTF-8 text");
    }
    text.resize(last + 1);
    float *raw = nullptr;
    ReferenceVoice result{};
    if (!cosyvoice_audio_load_from_file(wave.c_str(), &raw, &result.samples, &result.sample_rate)) {
        throw std::runtime_error("Cannot load " + wave.string());
    }
    std::unique_ptr<float, decltype(&cosyvoice_audio_free)> pcm(raw, cosyvoice_audio_free);
    const auto rate = result.sample_rate;
    const auto count = result.samples;
    if (!pcm || rate < 16000 || count < rate / 10 || count > 30ull * rate) {
        throw std::runtime_error("Reference audio requires 16 kHz or more and 0.1–30 seconds");
    }
    auto speech_16 = resample({pcm.get(), count}, rate, 16000);
    auto speech_24 = resample({pcm.get(), count}, rate, 24000);
    std::unique_ptr<cosyvoice_frontend_context, decltype(&cosyvoice_frontend_free)> frontend(
        cosyvoice_frontend_load_from_files(tokenizer.c_str(), speaker.c_str()), cosyvoice_frontend_free);
    if (!frontend) {
        throw std::runtime_error("Cannot load the reference encoders");
    }
    result.prompt.reset(cosyvoice_frontend_prompt_speech_direct(frontend.get(), speech_16.data(), speech_16.size(),
                                                                 speech_24.data(), speech_24.size(), text.c_str()));
    if (!result.prompt) {
        throw std::runtime_error("Cannot extract the reference voice");
    }
    return result;
}
