#include "acoustic_pipeline.h"

#include "cosyvoice-internal.h"
#include "istft.h"
#include "ort_backend.h"
#include "dimensity.h"

#include <MNN/Interpreter.hpp>
#include <MNN/Tensor.hpp>

#include <algorithm>
#include <array>
#include <cmath>
#include <fstream>
#include <stdexcept>

namespace {
namespace fs = std::filesystem;
constexpr int channels = 80;
constexpr int samples_per_frame = 480;
constexpr int spectrum_frames_per_mel = 120;
constexpr int decoder_window_frames = 448;
constexpr int decoder_history_frames = 32;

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

Ort::Session htp_decoder_session(const Ort::Env &environment, const fs::path &source,
                                 const std::string &backend, const fs::path &cache) {
    auto options = session_options(1, backend);
    if (fs::is_regular_file(cache)) {
        try {
            return Ort::Session(environment, cache.c_str(), options);
        } catch (const Ort::Exception &) {
            fs::remove(cache);
        }
    }
    const auto pending = fs::path(cache.string() + ".partial.onnx");
    fs::remove(pending);
    options.AddConfigEntry("ep.context_enable", "1");
    options.AddConfigEntry("ep.context_embed_mode", "1");
    options.AddConfigEntry("ep.context_file_path", pending.c_str());
    try {
        Ort::Session session(environment, source.c_str(), options);
        if (fs::is_regular_file(pending)) fs::rename(pending, cache);
        return session;
    } catch (...) {
        std::error_code ignored;
        fs::remove(pending, ignored);
        throw;
    }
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
    bool htp;
    std::unique_ptr<MNN::Interpreter, decltype(&MNN::Interpreter::destroy)> interpreter;
    MNN::Session *flow = nullptr;
    std::array<MNN::Tensor *, 6> flow_inputs{};
    MNN::Tensor *flow_output = nullptr;
    std::array<std::unique_ptr<MNN::Tensor>, 6> host_inputs;
    std::unique_ptr<MNN::Tensor> host_output;
    std::vector<int64_t> prompt_tokens;
    std::vector<float> flow_noise;
    std::vector<float> hift_noise;
    cosyvoice_prompt_speech_t prompt = nullptr;
    fs::path flow_cache;
    bool streaming;
    int flow_frames = 0;

    State(const fs::path &directory, cosyvoice_prompt_speech_t voice, const fs::path &cache,
          bool stream, int cpu_threads, const fs::path &decoder, const std::string &qnn_backend,
          const fs::path &context_cache)
        : conditioner(environment, (directory / "flow-conditioner-offline.onnx").c_str(), session_options(cpu_threads)),
          htp(!qnn_backend.empty()),
          interpreter(MNN::Interpreter::createFromFile(
                          (directory / "flow.cfg-student-2step.batch1.fp16.mnn").c_str()),
                      MNN::Interpreter::destroy),
          flow_noise(read_noise(directory / "flow-noise.f32", channels)),
          hift_noise(read_noise(directory / "hift-noise.f32", 9)),
          flow_cache(cache), streaming(stream) {
        const double t_ctor = vb::nowMs();
        vb::info("acoustic init streaming=%d ort_threads=%d htp=%d", streaming ? 1 : 0, cpu_threads, htp ? 1 : 0);
        set_reference(voice);
        const auto cpu = session_options(cpu_threads);
        if (streaming) {
            stream_conditioner = Ort::Session(environment, (directory / "flow-conditioner-stream.onnx").c_str(), cpu);
        }
        const bool split_hift = streaming || htp;
        hift = Ort::Session(environment, (directory / (split_hift ? "hift-prefix.onnx" : "hift.onnx")).c_str(), cpu);
        if (split_hift) {
            hift_post = Ort::Session(environment, (directory / "hift-post.onnx").c_str(), cpu);
        }
        if (htp) {
            hift_decoder = htp_decoder_session(environment, decoder, qnn_backend, context_cache);
        } else if (streaming) {
            hift_decoder = Ort::Session(environment, (directory / "hift-decoder-dynamic.onnx").c_str(), cpu);
        }
        if (!interpreter) {
            throw std::runtime_error("Cannot load the two-step Flow graph");
        }
        interpreter->setCacheFile(flow_cache.c_str());
        MNN::BackendConfig config;
        // Mali-G925 verification (Dimensity 9400, OpenCL 3.0): Precision_High keeps
        // the fp32 flow numerics finite. Precision_Normal/Low switch the backend to
        // fp16 buffers and overflow to NaN on this graph, so High stays the default.
        const int precision = vb::envInt("VOICEBOX_COSY_MNN_PRECISION", static_cast<int>(MNN::BackendConfig::Precision_High));
        const int power = vb::envInt("VOICEBOX_COSY_MNN_POWER", static_cast<int>(MNN::BackendConfig::Power_High));
        config.precision = static_cast<MNN::BackendConfig::PrecisionMode>(precision);
        config.power = static_cast<MNN::BackendConfig::PowerMode>(power);
        MNN::ScheduleConfig schedule;
        // Buffer + Wide tuning is the fastest steady-state combination measured on
        // Mali-G925. IMAGE mode hangs in resizeSession and Fast/None tuning is slower.
        const int mnn_type = vb::envInt("VOICEBOX_COSY_MNN_TYPE", static_cast<int>(MNN_FORWARD_OPENCL));
        const int mnn_backup = vb::envInt("VOICEBOX_COSY_MNN_BACKUP", static_cast<int>(MNN_FORWARD_OPENCL));
        const int mnn_mode = vb::envInt("VOICEBOX_COSY_MNN_MODE", static_cast<int>(MNN_GPU_MEMORY_BUFFER | MNN_GPU_TUNING_WIDE));
        schedule.type = static_cast<MNNForwardType>(mnn_type);
        schedule.backupType = static_cast<MNNForwardType>(mnn_backup);
        schedule.mode = static_cast<uint32_t>(mnn_mode);
        schedule.backendConfig = &config;
        const double t_session = vb::nowMs();
        flow = interpreter->createSession(schedule);
        int backends[2]{};
        const bool info_ok = flow && interpreter->getSessionInfo(flow, MNN::Interpreter::BACKENDS, backends);
        vb::info("MNN createSession forward=%d backup=%d mode=0x%x precision=%d power=%d ok=%d backends=[%d,%d] ms=%.1f",
                 mnn_type, mnn_backup, mnn_mode, precision, power, flow ? 1 : 0, backends[0], backends[1],
                 vb::nowMs() - t_session);
        if (!flow || !info_ok || backends[0] != static_cast<MNNForwardType>(mnn_type)) {
            throw std::runtime_error("Cannot initialize the MNN OpenCL session");
        }
        vb::info("acoustic init done ms=%.1f", vb::nowMs() - t_ctor);
        const char *const names[]{"x", "mu", "mask", "spks", "cond", "t"};
        const auto inputs = interpreter->getSessionInputAll(flow);
        for (std::size_t i = 0; i < flow_inputs.size(); ++i) {
            flow_inputs[i] = inputs.at(names[i]);
        }
    }

    void set_reference(cosyvoice_prompt_speech_t voice) {
        const auto &[speech, count] = voice->tokens;
        prompt_tokens.assign(speech.get(), speech.get() + count);
        prompt = voice;
    }

    void resize_flow(int frames) {
        const double t_resize = vb::nowMs();
        const std::array<std::vector<int>, 6> shapes{
            {{1, channels, frames}, {1, channels, frames}, {1, 1, frames},
             {1, channels}, {1, channels, frames}, {1}}};
        for (std::size_t i = 0; i < flow_inputs.size(); ++i) {
            interpreter->resizeTensor(flow_inputs[i], shapes[i]);
        }
        interpreter->resizeSession(flow);
        const double t_resized = vb::nowMs();
        const bool update_cache = vb::envBool("VOICEBOX_COSY_MNN_UPDATE_CACHE", true);
        if (update_cache) interpreter->updateCacheFile(flow);
        vb::info("MNN resize_flow frames=%d resize_ms=%.1f update_cache=%d update_ms=%.1f",
                 frames, t_resized - t_resize, update_cache ? 1 : 0, vb::nowMs() - t_resized);
        flow_output = interpreter->getSessionOutput(flow, "estimator_out");
        if (!flow_output || flow_output->elementSize() != channels * frames) {
            throw std::runtime_error("Unexpected Flow output shape");
        }
        for (std::size_t i = 0; i < flow_inputs.size(); ++i) {
            host_inputs[i] = std::make_unique<MNN::Tensor>(flow_inputs[i], MNN::Tensor::CAFFE);
            std::size_t expected = 1;
            for (const auto extent : shapes[i]) expected *= extent;
            if (host_inputs[i]->elementSize() != expected) {
                throw std::runtime_error("Unexpected Flow input shape");
            }
        }
        host_output = std::make_unique<MNN::Tensor>(flow_output, MNN::Tensor::CAFFE);
        flow_frames = frames;
    }

    std::vector<Ort::Value> run_hift(std::array<Ort::Value, 2> &inputs, std::size_t frames, std::size_t left_frame) {
        const char *const input_names[]{"speech_feat", "noise"};
        const char *const output_names[]{"magnitude", "phase"};
        const Ort::RunOptions run{nullptr};
        if (!htp && !streaming) {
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
        if (streaming) {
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
        constexpr std::size_t bucket_stft = decoder_window_frames * spectrum_frames_per_mel + 1;
        constexpr std::array<std::size_t, 2> bucket_widths{decoder_window_frames, bucket_stft};
        constexpr int decoder_channels = 64;
        if (frames == decoder_window_frames) {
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
            const auto input_frames = std::min<std::size_t>(decoder_window_frames, frames - offset);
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
                                   const fs::path &opencl_cache, bool streaming, int cpu_threads,
                                   const fs::path &decoder, const std::string &qnn_backend, const fs::path &context_cache)
    : state_(std::make_unique<State>(directory, prompt, opencl_cache, streaming, cpu_threads, decoder, qnn_backend,
                                     context_cache)) {}

AcousticPipeline::~AcousticPipeline() = default;

void AcousticPipeline::set_reference(cosyvoice_prompt_speech_t prompt) {
    state_->set_reference(prompt);
}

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
    if (frames > noise_stride) {
        throw std::runtime_error("Request exceeds the available Flow noise table");
    }
    std::vector<int64_t> generated(tokens.begin(), tokens.end());
    const char *const conditioner_inputs[]{"tokens", "prompt_tokens", "prompt_mel", "speaker"};
    const char *const conditioner_outputs[]{"mu", "mask", "spks", "cond"};
    std::array inputs{
        tensor(s.memory, generated.data(), std::array<int64_t, 2>{1, static_cast<int64_t>(generated.size())}),
        tensor(s.memory, s.prompt_tokens.data(), std::array<int64_t, 2>{1, static_cast<int64_t>(s.prompt_tokens.size())}),
        tensor(s.memory, s.prompt->feat.data, std::array<int64_t, 3>{1, prompt_frames, channels}),
        tensor(s.memory, s.prompt->embedding.data, std::array<int64_t, 2>{1, 192})};
    auto &conditioner = finalize ? s.conditioner : s.stream_conditioner;
    const double t_cond = vb::nowMs();
    auto cond = conditioner.Run(Ort::RunOptions{nullptr}, conditioner_inputs, inputs.data(), inputs.size(),
                                conditioner_outputs, std::size(conditioner_outputs));
    vb::info("ORT conditioner finalize=%d tokens=%zu prompt_tokens=%zu prompt_frames=%d target_frames=%zu flow_frames=%zu ms=%.1f",
             finalize ? 1 : 0, tokens.size(), s.prompt_tokens.size(), prompt_frames, target_frames, flow_frames, vb::nowMs() - t_cond);
    if (prompt_frames > 480) {
        vb::warn("prompt_frames=%d is large; Flow cost grows with prompt frames on Mali - a 5-10 s reference is much faster", prompt_frames);
    }
    AcousticResult result{};
    if (s.flow_frames != static_cast<int>(flow_frames)) {
        s.resize_flow(static_cast<int>(flow_frames));
    }
    std::vector<float> x(channels * flow_frames);
    for (std::size_t band = 0; band < channels; ++band) {
        std::copy_n(s.flow_noise.data() + band * noise_stride, frames, x.data() + band * flow_frames);
    }
    const auto copy_to_gpu = [&](std::size_t i, const float *data, std::size_t width, std::size_t padded,
                                 std::size_t rows) {
        auto &host = *s.host_inputs[i];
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
        const double t_run = vb::nowMs();
        const auto run_status = s.interpreter->runSession(s.flow);
        const double t_run_done = vb::nowMs();
        const bool copied = run_status == MNN::NO_ERROR && s.flow_output->copyToHostTensor(s.host_output.get());
        vb::info("MNN flow step=%zu status=%d run_ms=%.1f copy_wait_ms=%.1f copied=%d",
                 step, static_cast<int>(run_status), t_run_done - t_run, vb::nowMs() - t_run_done, copied ? 1 : 0);
        if (!copied) {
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
        const auto bad = std::count_if(result.mel.begin(), result.mel.end(), [](float value) { return !std::isfinite(value); });
        vb::error("non-finite Flow output values=%lld/%zu (check VOICEBOX_COSY_MNN_PRECISION; fp16 overflows on Mali)",
                  static_cast<long long>(bad), result.mel.size());
        throw std::runtime_error("Non-finite Flow output");
    }
    return result;
}

void AcousticPipeline::render_pcm(AcousticResult &result, std::size_t from_frame) {
    auto &s = *state_;
    const auto target_frames = result.mel.size() / channels;
    const auto samples = target_frames * samples_per_frame;
    if (from_frame >= target_frames || result.mel.size() % channels != 0 || samples > s.hift_noise.size() / 9) {
        throw std::runtime_error("Invalid HiFT Mel length");
    }
    const double t_hift = vb::nowMs();
    std::array hift_values{
        tensor(s.memory, result.mel.data(), std::array<int64_t, 3>{1, channels, static_cast<int64_t>(target_frames)}),
        tensor(s.memory, s.hift_noise.data(), std::array<int64_t, 3>{1, static_cast<int64_t>(samples), 9})};
    const auto left = s.streaming && from_frame > decoder_history_frames
        ? from_frame - decoder_history_frames : 0;
    auto spectrum = s.run_hift(hift_values, target_frames, left);
    const double t_after_hift = vb::nowMs();
    result.pcm = hift_istft({spectrum[0].GetTensorData<float>(), spectrum[0].GetTensorTypeAndShapeInfo().GetElementCount()},
                           {spectrum[1].GetTensorData<float>(), spectrum[1].GetTensorTypeAndShapeInfo().GetElementCount()});
    vb::info("HiFT frames=%zu hift_ms=%.1f istft_ms=%.1f", target_frames, t_after_hift - t_hift, vb::nowMs() - t_after_hift);
    if (result.pcm.size() != (target_frames - left) * samples_per_frame) {
        throw std::runtime_error("Unexpected HiFT PCM length");
    }
    result.pcm.erase(result.pcm.begin(), result.pcm.begin() + (from_frame - left) * samples_per_frame);
}

std::size_t AcousticPipeline::speech_token_budget(float speed) const {
    const auto &s = *state_;
    const auto flow_frames = s.flow_noise.size() / channels;
    const auto prompt_frames = s.prompt->feat.shape[0];
    if (flow_frames <= prompt_frames) return 0;
    const auto decoder_frames = s.hift_noise.size() / (9 * samples_per_frame);
    return std::min(flow_frames - prompt_frames, static_cast<std::size_t>(decoder_frames * speed)) / 2;
}
