#include "acoustic_pipeline.h"

#include "cosyvoice-internal.h"
#include "istft.h"
#include "ort_backend.h"

#include <MNN/Interpreter.hpp>
#include <MNN/Tensor.hpp>

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <fstream>
#include <stdexcept>

namespace {
namespace fs = std::filesystem;
using Clock = std::chrono::steady_clock;
constexpr int channels = 80;
constexpr int samples_per_frame = 480;
constexpr int spectrum_frames_per_mel = 120;
constexpr int decoder_bucket_size = 64;
constexpr int decoder_window_frames = 448;
constexpr int decoder_history_frames = 32;

double elapsed_ms(Clock::time_point start) {
    return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
}

std::vector<float> read_noise(const fs::path &file, std::size_t row_width) {
    const auto bytes = fs::file_size(file);
    if (bytes == 0 || bytes % (row_width * sizeof(float)) != 0) {
        throw std::runtime_error("Invalid noise table " + file.string());
    }
    std::vector<float> noise(bytes / sizeof(float));
    std::ifstream input(file, std::ios::binary);
    if (!input.read(reinterpret_cast<char *>(noise.data()), bytes)) {
        throw std::runtime_error("Cannot read noise table " + file.string());
    }
    return noise;
}

template<class T, std::size_t Rank>
Ort::Value tensor(const Ort::MemoryInfo &memory, T *data, const std::array<int64_t, Rank> &shape) {
    std::size_t size = 1;
    for (const auto extent : shape) {
        size *= extent;
    }
    return Ort::Value::CreateTensor<T>(memory, data, size, shape.data(), shape.size());
}
}  // namespace

struct AcousticPipeline::State {
    Ort::Env environment{ORT_LOGGING_LEVEL_WARNING, "cosy-acoustic"};
    Ort::MemoryInfo memory{Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault)};
    Ort::Session conditioner;
    Ort::Session stream_conditioner{nullptr};
    Ort::Session hift{nullptr};
    Ort::Session hift_post{nullptr};
    Ort::Session hift_decoder{nullptr};
    fs::path model_directory;
    std::string hift_backend;
    std::size_t decoder_frames = 0;
    std::unique_ptr<MNN::Interpreter, decltype(&MNN::Interpreter::destroy)> interpreter;
    MNN::Session *flow = nullptr;
    std::array<MNN::Tensor *, 6> flow_inputs{};
    MNN::Tensor *flow_output = nullptr;
    std::array<std::unique_ptr<MNN::Tensor>, 6> host_inputs;
    std::unique_ptr<MNN::Tensor> host_output;
    std::vector<int64_t> prompt_tokens;
    std::vector<float> flow_noise;
    std::vector<float> hift_noise;
    cosyvoice_prompt_speech_t prompt;
    fs::path flow_cache;
    bool streaming;
    int flow_frames = 0;

    State(const fs::path &directory, cosyvoice_prompt_speech_t voice, const std::string &backend,
          const fs::path &cache, bool stream)
        : conditioner(environment, (directory / "flow-conditioner-offline.onnx").c_str(), session_options("cpu")),
          model_directory(directory), hift_backend(backend),
          interpreter(MNN::Interpreter::createFromFile(
                          (directory / "flow.cfg-student-2step.batch1.fp16.mnn").c_str()),
                      MNN::Interpreter::destroy),
          flow_noise(read_noise(directory / "flow-noise.f32", channels)),
          hift_noise(read_noise(directory / "hift-noise.f32", 9)),
          prompt(voice), flow_cache(cache), streaming(stream) {
        const auto cpu = session_options("cpu");
        if (streaming) {
            stream_conditioner = Ort::Session(environment, (directory / "flow-conditioner-stream.onnx").c_str(), cpu);
        }
        const bool split_hift = streaming || backend != "cpu";
        hift = Ort::Session(environment, (directory / (split_hift ? "hift-prefix.onnx" : "hift.onnx")).c_str(), cpu);
        if (split_hift) {
            hift_post = Ort::Session(environment, (directory / "hift-post.onnx").c_str(), cpu);
        }
        if (streaming && backend == "cpu") {
            hift_decoder = Ort::Session(environment, (directory / "hift-decoder-dynamic.onnx").c_str(), cpu);
        }
        const auto &[speech, count] = prompt->tokens;
        if (count == 0 || prompt->feat.shape[0] != count * 2 || prompt->feat.shape[1] != channels ||
            prompt->feat.stride != channels || prompt->embedding.shape[0] != 1 || prompt->embedding.shape[1] != 192) {
            throw std::runtime_error("Incompatible CosyVoice3 voice features");
        }
        prompt_tokens.assign(speech.get(), speech.get() + count);
        if (!interpreter) {
            throw std::runtime_error("Cannot load the two-step Flow graph");
        }
        if (flow_cache.empty()) {
            if (const char *path = std::getenv("COSYVOICE_OPENCL_CACHE")) {
                flow_cache = path;
            }
        }
        if (!flow_cache.empty()) {
            interpreter->setCacheFile(flow_cache.c_str());
        }
        MNN::BackendConfig config;
        config.precision = MNN::BackendConfig::Precision_High;
        config.power = MNN::BackendConfig::Power_High;
        MNN::ScheduleConfig schedule;
        schedule.type = MNN_FORWARD_OPENCL;
        schedule.backupType = MNN_FORWARD_OPENCL;
        schedule.mode = MNN_GPU_MEMORY_BUFFER | MNN_GPU_TUNING_WIDE;
        schedule.backendConfig = &config;
        flow = interpreter->createSession(schedule);
        int backends[2]{};
        if (!flow || !interpreter->getSessionInfo(flow, MNN::Interpreter::BACKENDS, backends) ||
            backends[0] != MNN_FORWARD_OPENCL) {
            throw std::runtime_error("Cannot initialize the MNN OpenCL session");
        }
        const char *const names[]{"x", "mu", "mask", "spks", "cond", "t"};
        const auto inputs = interpreter->getSessionInputAll(flow);
        for (std::size_t i = 0; i < flow_inputs.size(); ++i) {
            flow_inputs[i] = inputs.at(names[i]);
        }
    }

    void resize_flow(int frames) {
        const std::array<std::vector<int>, 6> shapes{
            {{1, channels, frames}, {1, channels, frames}, {1, 1, frames},
             {1, channels}, {1, channels, frames}, {1}}};
        for (std::size_t i = 0; i < flow_inputs.size(); ++i) {
            interpreter->resizeTensor(flow_inputs[i], shapes[i]);
        }
        interpreter->resizeSession(flow);
        if (!flow_cache.empty()) {
            interpreter->updateCacheFile(flow);
        }
        flow_output = interpreter->getSessionOutput(flow, "estimator_out");
        if (!flow_output || flow_output->elementSize() != channels * frames) {
            throw std::runtime_error("Unexpected Flow output shape");
        }
        for (std::size_t i = 0; i < flow_inputs.size(); ++i) {
            host_inputs[i] = std::make_unique<MNN::Tensor>(flow_inputs[i], MNN::Tensor::CAFFE);
        }
        host_output = std::make_unique<MNN::Tensor>(flow_output, MNN::Tensor::CAFFE);
        flow_frames = frames;
    }

    void prepare_hift(std::size_t frames) {
        const auto bucket = (frames + decoder_bucket_size - 1) / decoder_bucket_size * decoder_bucket_size;
        auto count = bucket;
        const auto model_path = [&](std::size_t size) {
            const auto stem = "hift-decoder-" + std::to_string(size);
            const auto context = model_directory / (stem + ".htp.onnx");
            if (hift_backend == "htp" && fs::is_regular_file(context)) {
                return context;
            }
            return model_directory / (stem + ".onnx");
        };
        auto model = model_path(count);
        if (!fs::is_regular_file(model)) {
            count = decoder_window_frames;
            model = model_path(count);
        }
        if (decoder_frames == count) {
            return;
        }
        hift_decoder = Ort::Session(environment, model.c_str(), session_options(hift_backend == "htp" ? "htp" : "cpu"));
        decoder_frames = count;
    }

    std::vector<Ort::Value> run_hift(std::array<Ort::Value, 2> &inputs, std::size_t frames, std::size_t left_frame) {
        const char *const input_names[]{"speech_feat", "noise"};
        const char *const output_names[]{"magnitude", "phase"};
        const Ort::RunOptions run{nullptr};
        if (hift_backend == "cpu" && !streaming) {
            return hift.Run(run, input_names, inputs.data(), inputs.size(), output_names, std::size(output_names));
        }

        const char *const prefix_names[]{"/conv_pre/Conv_output_0", "/Conv_output_0"};
        const char *const decoder_name[]{"/Div_5_output_0"};
        auto features = hift.Run(run, input_names, inputs.data(), inputs.size(), prefix_names, std::size(prefix_names));
        const auto stft_frames = frames * spectrum_frames_per_mel + 1;
        const std::array widths{frames, stft_frames};
        const std::array<std::size_t, 2> feature_channels{512, 18};
        for (std::size_t i = 0; i < features.size(); ++i) {
            if (features[i].GetTensorTypeAndShapeInfo().GetElementCount() != feature_channels[i] * widths[i]) {
                throw std::runtime_error("Unexpected HiFT prefix output shape");
            }
        }
        if (streaming && hift_backend == "cpu") {
            const std::array starts{left_frame, left_frame * spectrum_frames_per_mel};
            std::array<std::vector<float>, 2> slices;
            for (std::size_t i = 0; i < features.size() && left_frame; ++i) {
                const auto kept = widths[i] - starts[i];
                const auto *source = features[i].GetTensorData<float>();
                slices[i].resize(feature_channels[i] * kept);
                for (std::size_t band = 0; band < feature_channels[i]; ++band) {
                    std::copy_n(source + band * widths[i] + starts[i], kept, slices[i].data() + band * kept);
                }
                features[i] = tensor(memory, slices[i].data(), std::array<int64_t, 3>{
                    1, static_cast<int64_t>(feature_channels[i]), static_cast<int64_t>(kept)});
            }
            auto decoded = hift_decoder.Run(run, prefix_names, features.data(), features.size(), decoder_name, 1);
            return hift_post.Run(run, decoder_name, decoded.data(), decoded.size(), output_names, std::size(output_names));
        }
        const auto bucket_stft = decoder_frames * spectrum_frames_per_mel + 1;
        const std::array bucket_widths{decoder_frames, bucket_stft};
        constexpr int decoder_channels = 64;
        if (frames == decoder_frames) {
            auto decoded = hift_decoder.Run(run, prefix_names, features.data(), features.size(), decoder_name, 1);
            return hift_post.Run(run, decoder_name, decoded.data(), decoded.size(), output_names, std::size(output_names));
        }

        std::array<std::vector<float>, 2> buffers;
        std::array<Ort::Value, 2> decoder_inputs{Ort::Value{nullptr}, Ort::Value{nullptr}};
        for (std::size_t i = 0; i < buffers.size(); ++i) {
            buffers[i].resize(feature_channels[i] * bucket_widths[i]);
            decoder_inputs[i] = tensor(memory, buffers[i].data(), std::array<int64_t, 3>{
                1, static_cast<int64_t>(feature_channels[i]), static_cast<int64_t>(bucket_widths[i])});
        }
        std::vector<float> cropped(decoder_channels * stft_frames);
        for (std::size_t emitted = 0; emitted < frames;) {
            // Skip the warm-up region of later causal windows. Preserve the final STFT frame once.
            const auto history = std::min<std::size_t>(emitted, decoder_history_frames);
            const auto offset = emitted - history;
            const auto input_frames = std::min(decoder_frames, frames - offset);
            const auto input_stft = input_frames * spectrum_frames_per_mel + 1;
            const std::array starts{offset, offset * spectrum_frames_per_mel};
            const std::array lengths{input_frames, input_stft};
            for (std::size_t i = 0; i < buffers.size(); ++i) {
                const auto source = features[i].GetTensorData<float>();
                for (std::size_t band = 0; band < feature_channels[i]; ++band) {
                    auto destination = buffers[i].data() + band * bucket_widths[i];
                    std::copy_n(source + band * widths[i] + starts[i], lengths[i], destination);
                    std::fill_n(destination + lengths[i], bucket_widths[i] - lengths[i], 0.0f);
                }
            }
            auto decoded = hift_decoder.Run(run, prefix_names, decoder_inputs.data(), decoder_inputs.size(), decoder_name, 1);
            if (decoded.front().GetTensorTypeAndShapeInfo().GetElementCount() != decoder_channels * bucket_stft) {
                throw std::runtime_error("Unexpected HiFT decoder output shape");
            }
            const auto data = decoded.front().GetTensorData<float>();
            const auto output_frames = input_frames - history;
            const auto output_stft = output_frames * spectrum_frames_per_mel + (emitted + output_frames == frames);
            for (int band = 0; band < decoder_channels; ++band) {
                std::copy_n(data + band * bucket_stft + history * spectrum_frames_per_mel, output_stft,
                            cropped.data() + band * stft_frames + emitted * spectrum_frames_per_mel);
            }
            emitted += output_frames;
        }
        auto combined = tensor(memory, cropped.data(),
                               std::array<int64_t, 3>{1, decoder_channels, static_cast<int64_t>(stft_frames)});
        return hift_post.Run(run, decoder_name, &combined, 1, output_names, std::size(output_names));
    }
};

AcousticPipeline::AcousticPipeline(const fs::path &directory, cosyvoice_prompt_speech_t prompt,
                                   const std::string &hift_backend, const fs::path &opencl_cache, bool streaming)
    : state_(std::make_unique<State>(directory, prompt, hift_backend, opencl_cache, streaming)) {}

AcousticPipeline::~AcousticPipeline() = default;

AcousticResult AcousticPipeline::synthesize(std::span<const int> tokens, float speed) {
    auto result = infer_mel(tokens, true);
    if (speed != 1.f) {
        const auto frames = result.mel.size() / channels;
        const auto resized_frames = std::max<std::size_t>(1, static_cast<std::size_t>(frames / speed));
        std::vector<float> resized(channels * resized_frames);
        const auto scale = static_cast<double>(frames) / resized_frames;
        for (std::size_t frame = 0; frame < resized_frames; ++frame) {
            const auto position = std::clamp((frame + 0.5) * scale - 0.5, 0., static_cast<double>(frames - 1));
            const auto left = static_cast<std::size_t>(position);
            const auto right = std::min(left + 1, frames - 1);
            const auto fraction = static_cast<float>(position - left);
            for (std::size_t channel = 0; channel < channels; ++channel) {
                resized[channel * resized_frames + frame] = std::lerp(
                    result.mel[channel * frames + left], result.mel[channel * frames + right], fraction);
            }
        }
        result.mel = std::move(resized);
    }
    render_pcm(result);
    return result;
}

std::size_t AcousticPipeline::prompt_token_count() const {
    return state_->prompt_tokens.size();
}

AcousticResult AcousticPipeline::infer_mel(std::span<const int> tokens, bool finalize) {
    auto &s = *state_;
    const auto lookahead = finalize ? 0u : 3u;
    if (tokens.size() <= lookahead || (!finalize && !s.streaming)) {
        throw std::runtime_error("Missing Flow input or streaming conditioner");
    }
    const auto target_frames = (tokens.size() - lookahead) * 2;
    const auto prompt_frames = s.prompt->feat.shape[0];
    const auto frames = target_frames + prompt_frames;
    const auto flow_frames = s.streaming ? (frames + 63) / 64 * 64 : frames;
    const auto noise_stride = s.flow_noise.size() / channels;
    const auto samples = target_frames * samples_per_frame;
    if (target_frames == 0 || frames > noise_stride || samples > s.hift_noise.size() / 9) {
        throw std::runtime_error("Request exceeds the available acoustic noise tables");
    }
    auto started = Clock::now();
    std::vector<int64_t> generated(tokens.begin(), tokens.end());
    const char *const conditioner_inputs[]{"tokens", "prompt_tokens", "prompt_mel", "speaker"};
    const char *const conditioner_outputs[]{"mu", "mask", "spks", "cond"};
    std::array inputs{
        tensor(s.memory, generated.data(), std::array<int64_t, 2>{1, static_cast<int64_t>(generated.size())}),
        tensor(s.memory, s.prompt_tokens.data(), std::array<int64_t, 2>{1, static_cast<int64_t>(s.prompt_tokens.size())}),
        tensor(s.memory, s.prompt->feat.data, std::array<int64_t, 3>{1, prompt_frames, channels}),
        tensor(s.memory, s.prompt->embedding.data, std::array<int64_t, 2>{1, 192})};
    auto &conditioner = finalize ? s.conditioner : s.stream_conditioner;
    auto cond = conditioner.Run(Ort::RunOptions{nullptr}, conditioner_inputs, inputs.data(), inputs.size(),
                                conditioner_outputs, std::size(conditioner_outputs));
    AcousticResult result{};
    result.conditioner_ms = elapsed_ms(started);
    if (s.flow_frames != static_cast<int>(flow_frames)) {
        started = Clock::now();
        s.resize_flow(static_cast<int>(flow_frames));
        result.flow_resize_ms = elapsed_ms(started);
    }
    started = Clock::now();
    std::vector<float> x(channels * flow_frames);
    for (std::size_t band = 0; band < channels; ++band) {
        std::copy_n(s.flow_noise.data() + band * noise_stride, frames, x.data() + band * flow_frames);
    }
    const auto copy_to_gpu = [&](std::size_t i, const float *data, std::size_t width, std::size_t padded,
                                 std::size_t rows) {
        auto &host = *s.host_inputs[i];
        if (host.elementSize() != rows * padded) {
            throw std::runtime_error("Unexpected Flow input shape");
        }
        for (std::size_t row = 0; row < rows; ++row) {
            auto *target = host.host<float>() + row * padded;
            std::copy_n(data + row * width, width, target);
            std::fill(target + width, target + padded, 0.0f);
        }
        if (!s.flow_inputs[i]->copyFromHostTensor(&host)) {
            throw std::runtime_error("Cannot copy Flow input");
        }
    };
    const std::array<std::size_t, 4> widths{frames, frames, channels, frames};
    const std::array<std::size_t, 4> padded{flow_frames, flow_frames, channels, flow_frames};
    const std::array<std::size_t, 4> rows{channels, 1, 1, channels};
    for (std::size_t i = 0; i < cond.size(); ++i) {
        if (cond[i].GetTensorTypeAndShapeInfo().GetElementCount() != rows[i] * widths[i]) {
            throw std::runtime_error("Unexpected Flow conditioner output shape");
        }
    }
    const std::array times{0.0f, 1.0f - std::cos(std::numbers::pi_v<float> / 4), 1.0f};
    for (std::size_t step = 0; step + 1 < times.size(); ++step) {
        copy_to_gpu(0, x.data(), x.size(), x.size(), 1);
        // MNN can reuse the input storage while evaluating the estimator.
        for (std::size_t i = 0; i < cond.size(); ++i) {
            copy_to_gpu(i + 1, cond[i].GetTensorData<float>(), widths[i], padded[i], rows[i]);
        }
        copy_to_gpu(5, times.data() + step, 1, 1, 1);
        if (s.interpreter->runSession(s.flow) != MNN::NO_ERROR ||
            !s.flow_output->copyToHostTensor(s.host_output.get())) {
            throw std::runtime_error("MNN OpenCL Flow evaluation failed");
        }
        const float delta = times[step + 1] - times[step];
        const float *velocity = s.host_output->host<float>();
        for (std::size_t i = 0; i < x.size(); ++i) {
            x[i] += delta * velocity[i];
        }
    }
    result.mel.resize(channels * target_frames);
    for (std::size_t band = 0; band < channels; ++band) {
        std::copy_n(x.data() + band * flow_frames + prompt_frames, target_frames,
                    result.mel.data() + band * target_frames);
    }
    if (!std::all_of(result.mel.begin(), result.mel.end(), [](float value) { return std::isfinite(value); })) {
        throw std::runtime_error("Non-finite Flow output");
    }
    result.flow_ms = elapsed_ms(started);
    return result;
}

void AcousticPipeline::render_pcm(AcousticResult &result, std::size_t from_frame) {
    auto &s = *state_;
    const auto target_frames = result.mel.size() / channels;
    const auto samples = target_frames * samples_per_frame;
    if (from_frame >= target_frames || result.mel.size() % channels != 0 || samples > s.hift_noise.size() / 9) {
        throw std::runtime_error("Invalid HiFT Mel length");
    }
    auto started = Clock::now();
    if (s.hift_backend != "cpu") {
        started = Clock::now();
        s.prepare_hift(target_frames);
        result.hift_prepare_ms = elapsed_ms(started);
    }
    started = Clock::now();
    std::array hift_values{
        tensor(s.memory, result.mel.data(), std::array<int64_t, 3>{1, channels, static_cast<int64_t>(target_frames)}),
        tensor(s.memory, s.hift_noise.data(), std::array<int64_t, 3>{1, static_cast<int64_t>(samples), 9})};
    const auto left = s.streaming && s.hift_backend == "cpu" && from_frame > decoder_history_frames
        ? from_frame - decoder_history_frames : 0;
    auto spectrum = s.run_hift(hift_values, target_frames, left);
    result.pcm = hift_istft({spectrum[0].GetTensorData<float>(), spectrum[0].GetTensorTypeAndShapeInfo().GetElementCount()},
                           {spectrum[1].GetTensorData<float>(), spectrum[1].GetTensorTypeAndShapeInfo().GetElementCount()});
    if (result.pcm.size() != (target_frames - left) * samples_per_frame) {
        throw std::runtime_error("Unexpected HiFT PCM length");
    }
    result.pcm.erase(result.pcm.begin(), result.pcm.begin() + (from_frame - left) * samples_per_frame);
    result.hift_ms = elapsed_ms(started);
}
