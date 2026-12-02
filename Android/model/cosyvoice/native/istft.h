#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <numbers>
#include <span>
#include <stdexcept>
#include <vector>

inline std::vector<float> hift_istft(std::span<const float> magnitude, std::span<const float> phase) {
    constexpr std::size_t fft_size = 16, hop = 4, bins = fft_size / 2 + 1;
    if (magnitude.size() != phase.size() || magnitude.size() % bins != 0 || magnitude.size() < 2 * bins) {
        throw std::runtime_error("Inconsistent HiFT spectrum shapes");
    }
    const auto frames = magnitude.size() / bins;
    std::array<double, fft_size> window;
    std::array<std::array<double, bins>, fft_size> cosine, sine;
    for (std::size_t sample = 0; sample < fft_size; ++sample) {
        const double angle = 2 * std::numbers::pi * sample / fft_size;
        window[sample] = (1 - std::cos(angle)) * 0.5;
        for (std::size_t bin = 0; bin < bins; ++bin) {
            cosine[sample][bin] = std::cos(bin * angle);
            sine[sample][bin] = std::sin(bin * angle);
        }
    }
    const std::size_t samples = (frames - 1) * hop;
    std::vector<double> signal(samples + fft_size), envelope(samples + fft_size);
    for (std::size_t frame = 0; frame < frames; ++frame) {
        std::array<double, bins> real, imaginary;
        for (std::size_t bin = 0; bin < bins; ++bin) {
            const auto index = bin * frames + frame;
            if (!std::isfinite(magnitude[index]) || !std::isfinite(phase[index])) {
                throw std::runtime_error("Non-finite HiFT spectrum");
            }
            const double mag = std::min(magnitude[index], 100.0f);
            real[bin] = mag * std::cos(phase[index]);
            imaginary[bin] = mag * std::sin(phase[index]);
        }
        for (std::size_t sample = 0; sample < fft_size; ++sample) {
            double inverse = real[0] + real[bins - 1] * cosine[sample][bins - 1];
            for (std::size_t bin = 1; bin + 1 < bins; ++bin) {
                inverse += 2 * (real[bin] * cosine[sample][bin] - imaginary[bin] * sine[sample][bin]);
            }
            const auto index = frame * hop + sample;
            signal[index] += inverse * window[sample] / fft_size;
            envelope[index] += window[sample] * window[sample];
        }
    }
    std::vector<float> pcm(samples);
    for (std::size_t index = 0; index < samples; ++index) {
        const auto centered = index + fft_size / 2;
        pcm[index] = static_cast<float>(std::clamp(signal[centered] / envelope[centered], -0.99, 0.99));
    }
    return pcm;
}
