#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <filesystem>
#include <string>
#include <vector>

static void publish_pcm(const std::string& directory, size_t index, const std::vector<float>& samples) {
    std::vector<int16_t> pcm;
    pcm.reserve(samples.size());
    for (float sample : samples) {
        pcm.push_back(std::lround(std::clamp(sample, -1.0f, 1.0f) * 32767.0f));
    }
    const auto temp = directory + "/fragment.tmp";
    save_binary(temp, pcm);
    std::filesystem::rename(temp, directory + "/" + std::to_string(index) + ".pcm");
}
