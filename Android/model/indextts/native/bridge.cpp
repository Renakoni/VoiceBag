#include <android/log.h>
#include <jni.h>
#include "emotion.h"
#include "flow.h"
#include "ort_vocoder.h"
#include "engine/framework/audio/wav_writer.h"
#include "engine/framework/sampling/torch_random.h"
#include "engine/models/index_tts2/gpt.h"
#include "engine/models/index_tts2/tokenizer_text.h"

#include <chrono>
#include <future>
#include <set>
#include <sstream>

namespace {
constexpr int rate = 22050;
using Clock = std::chrono::steady_clock;

double elapsed(Clock::time_point start) {
    return std::chrono::duration<double>(Clock::now() - start).count();
}

std::shared_ptr<const idx::IndexTTS2Assets> load_assets(const fs::path &weights) {
    auto assets = std::make_shared<idx::IndexTTS2Assets>();
    assets->config.version = "2.5";
    assets->config.gpt.number_text_tokens = 60509;
    assets->resources.add_file("tiktoken", weights / "multilingual_zh_ja_yue_char_del.tiktoken");
    assets->gpt_weights = engine::assets::open_tensor_source(weights / "gpt.gguf");
    return assets;
}

struct TextSegment {
    std::vector<int32_t> tokens;
    int language;
};

struct SynthesisOptions {
    idx::IndexTTS2GptGenerationRequest gpt;
    int steps, interval_ms, segment_tokens;
    float duration, guidance;
};

class Synthesizer {
    fs::path weights, cache;
    int threads;
    Route route;
    std::shared_ptr<const idx::IndexTTS2Assets> assets;
    idx::IndexTTS2TextTokenizer tokenizer;
    engine::core::ExecutionContext execution;
    idx::IndexTTS2GptRuntime gpt;
    MnnGraph regulator, codec;
    Flow flow;
    OrtVocoder vocoder;
    std::set<FlowShape::Graphs> separateGraphs;

    idx::IndexTTS2GptGeneration generate(const TextSegment &segment, const Voice &voice,
                                        idx::IndexTTS2GptGenerationRequest request, size_t index) {
        request.text_tokens = segment.tokens;
        request.lang_id = segment.language;
        request.speaker_style = voice.style;
        request.emotion_vector = voice.emotion;
        request.seed += index;

        return gpt.generate_speech(request);
    }

    Floats render(const Voice &voice, const Floats &condition, const Floats &noise,
                  int target, const SynthesisOptions &options, Route &actual, const CompileProgress &progress) {
        const int frames = voice.frames() + target;
        actual = route == Route::Htp && frames < HtpTail::smallest ? Route::OpenCL : route;
        const FlowShape shape(frames, voice.frames(), condition, actual);
        bool separate = actual == Route::Htp && separateGraphs.count(shape.graphs);
        // Allocate the largest HTP context before the variable-length acoustic graphs.
        double vocoder_setup = 0;
        if (separate) {
            vocoder.release_htp();
        } else if (actual == Route::Htp && vocoder.needs_htp(target)) {
            flow = Flow{};
            const auto begin = Clock::now();
            vocoder.prepare_htp(progress);
            vocoder_setup = elapsed(begin);
        }
        auto start = Clock::now();
        for (;;) {
            try {
                auto mel = flow.solve(weights, {cache, vocoder.active(), progress}, actual, threads,
                                      shape, voice, condition, noise, options.steps, options.guidance);
                if (separate) flow = Flow{};
                double flow_s = elapsed(start);
                start = Clock::now();
                auto pcm = vocoder.decode(mel, target, actual == Route::Htp, progress);
                // Only remember a split that succeeded on this device and these graphs.
                if (separate && vocoder.active()) separateGraphs.insert(shape.graphs);
                __android_log_print(ANDROID_LOG_INFO, "IndexTTS", "route=%s steps=%d flow_s=%.3f vocoder_s=%.3f",
                    actual == Route::Htp ? "htp" : actual == Route::OpenCL ? "opencl" : "cpu",
                    options.steps, flow_s, vocoder_setup + elapsed(start));
                return pcm;
            } catch (const std::exception &error) {
                if (actual == Route::Cpu) throw;
                if (actual == Route::Htp && !separate && vocoder.active()) {
                    // Try Flow and the vocoder separately before leaving HTP. No audio was published.
                    __android_log_print(ANDROID_LOG_WARN, "IndexTTS", "Retrying HTP with separate sessions: %s", error.what());
                    flow = Flow{};
                    vocoder.release_htp();
                    separate = true;
                    continue;
                }
                __android_log_print(ANDROID_LOG_WARN, "IndexTTS", "%s failed, retrying segment: %s",
                    actual == Route::Htp ? "HTP" : "OpenCL", error.what());
                // Retry only the unpublished segment with its original codes and noise.
                flow = Flow{};
                vocoder.release_htp();
                const Route fallback = actual == Route::Htp ? Route::OpenCL : Route::Cpu;
                // A tiny segment may try OpenCL without ever running the selected HTP path.
                if (route == actual) route = fallback;
                actual = fallback;
                separate = false;
            }
        }
    }

public:
    Synthesizer(fs::path directory, fs::path compiled, int cpu_threads, int vocoder_threads, Route mode)
        : weights(std::move(directory)), cache(std::move(compiled)), threads(cpu_threads), route(mode), assets(load_assets(weights)),
          tokenizer(assets), execution({engine::core::BackendType::Cpu, 0, threads}),
          gpt(assets, execution, 32 << 20, 32 << 20, engine::assets::TensorStorageType::Native,
              engine::assets::TensorStorageType::Native),
          regulator(weights / "length_regulator_fp32.mnn", false, threads),
          codec(weights / "semantic_codec_decode_fp32.mnn", false, threads),
          vocoder(weights, cache, vocoder_threads) {}

    fs::path emotion_file() const { return weights / "emotions.f32"; }

    std::string speak(const Voice &voice, const std::string &text, const std::string &language,
                      const SynthesisOptions &options, const fs::path &output, const fs::path &stream,
                      const CompileProgress &progress) {
        const int budget = options.segment_tokens > 0 ? options.segment_tokens :
            std::clamp(static_cast<int>((1536 - voice.frames()) / (15 * options.duration)), 24, 96);
        std::vector<TextSegment> segments;
        std::istringstream paragraphs(text);
        for (std::string part; std::getline(paragraphs, part);) {
            if (part.find_first_not_of(" \t\r") == std::string::npos) continue;
            auto input = tokenizer.encode_for_inference(part, budget, language);
            for (auto &ids : input.segment_token_ids)
                segments.push_back({std::move(ids), tokenizer.lang_to_id(input.lang)});
        }
        if (segments.empty()) throw std::invalid_argument("No text tokens");
        bool opencl = false, htp = false;
        Floats audio;
        auto decode = [&](size_t index) {
            const auto start = Clock::now();
            auto generated = generate(segments[index], voice, options.gpt, index);
            if (generated.codes.empty()) throw std::runtime_error("GPT emitted no speech codes");
            __android_log_print(ANDROID_LOG_INFO, "IndexTTS", "segment=%zu/%zu codes=%zu gpt_s=%.3f",
                                index + 1, segments.size(), generated.codes.size(), elapsed(start));
            return generated;
        };
        std::future<idx::IndexTTS2GptGeneration> pending;
        for (size_t i = 0; i < segments.size(); ++i) {
            const uint32_t seed = options.gpt.seed + i;
            auto generated = pending.valid() ? pending.get() : decode(i);
            const int count = static_cast<int>(generated.codes.size());
            codec.shape("codes", {1, count});
            codec.prepare();
            codec.set("codes", generated.codes.data(), count);
            codec.run();
            auto latent = codec.get("latent");
            const int target = std::max(1, static_cast<int>((latent.size() / 1024) * 1.72 * options.duration));
            auto content = regulate(regulator, latent, target);
            Floats cond = voice.prompt;
            cond.insert(cond.end(), content.begin(), content.end());
            auto noise = engine::sampling::generate_torch_cuda_tensor_iterator_randn(
                80 * (voice.frames() + target), seed, generated.rng_offset_blocks,
                engine::sampling::TorchCudaSamplingPolicy{}, engine::sampling::TorchRandnPrecision::Float32);
            // One GPT owner, one segment ahead. Render and publish only in input order.
            if (route != Route::Cpu && i + 1 < segments.size())
                pending = std::async(std::launch::async, decode, i + 1);
            Route actual;
            auto pcm = render(voice, cond, noise, target, options, actual, progress);
            opencl |= actual == Route::OpenCL;
            htp |= actual == Route::Htp;
            if (i + 1 < segments.size()) {
                pcm.resize(pcm.size() + rate * options.interval_ms / 1000);
            } else {
                const size_t fade = std::min<size_t>(441, pcm.size());
                for (size_t k = 0; k < fade; ++k)
                    pcm[pcm.size() - fade + k] *= 0.5f * (1.f + std::cos(3.14159265f * k / (fade - 1)));
            }
            if (!stream.empty()) {
                std::vector<int16_t> samples(pcm.size());
                std::transform(pcm.begin(), pcm.end(), samples.begin(), [](float x) {
                    return static_cast<int16_t>(std::lrint(32767.f * std::clamp(x, -1.f, 1.f)));
                });
                auto fragment = stream / "fragment.tmp";
                std::ofstream file(fragment, std::ios::binary);
                file.write(reinterpret_cast<const char *>(samples.data()), samples.size() * sizeof(int16_t));
                file.close();
                if (!file) throw std::runtime_error("Cannot write IndexTTS stream");
                fs::rename(fragment, stream / (std::to_string(i) + ".pcm"));
            }
            audio.insert(audio.end(), pcm.begin(), pcm.end());
        }
        engine::audio::write_pcm16_wav(output, rate, 1, audio);
        std::string label = "CPU";
        if (opencl) label += " + OpenCL";
        if (htp) label += " + Hexagon";
        return label;
    }
};

std::string string_arg(JNIEnv *env, jstring value) {
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) throw std::runtime_error("Cannot read IndexTTS argument");
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

// A pending Java exception, including cancellation, must bypass accelerator retries.
struct CallbackFailed {};

void report(JNIEnv *env, const std::exception &error) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
}
}  // namespace

extern "C" JNIEXPORT jboolean JNICALL Java_dev_renakoni_voicebox_model_indextts_IndexNative_hasOpenCl(JNIEnv *, jclass) {
    try {
        MNN::ScheduleConfig config;
        config.type = MNN_FORWARD_OPENCL;
        config.mode = MNN_GPU_MEMORY_BUFFER | MNN_GPU_TUNING_FAST;
        const auto runtime = MNN::Interpreter::createRuntime({config});
        return runtime.first.count(MNN_FORWARD_OPENCL) > 0;
    } catch (const std::exception &) {
        return false;
    }
}

extern "C" JNIEXPORT void JNICALL Java_dev_renakoni_voicebox_model_indextts_IndexNative_extract(
    JNIEnv *env, jclass, jstring weights, jstring encoders, jstring audio, jstring output, jint threads) {
    try {
        extract_voice(string_arg(env, weights), string_arg(env, encoders), string_arg(env, audio), threads)
            .save(string_arg(env, output));
    } catch (const std::exception &error) { report(env, error); }
}

extern "C" JNIEXPORT jlong JNICALL Java_dev_renakoni_voicebox_model_indextts_IndexNative_open(
    JNIEnv *env, jclass, jstring weights, jstring cache, jint threads, jint vocoder_threads, jboolean gpu, jboolean npu) {
    try {
        auto route = npu ? Route::Htp : gpu ? Route::OpenCL : Route::Cpu;
        return reinterpret_cast<jlong>(new Synthesizer(string_arg(env, weights), string_arg(env, cache),
                                                        threads, vocoder_threads, route));
    } catch (const std::exception &error) {
        report(env, error);
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL Java_dev_renakoni_voicebox_model_indextts_IndexNative_close(
    JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<Synthesizer *>(handle);
}

extern "C" JNIEXPORT jstring JNICALL Java_dev_renakoni_voicebox_model_indextts_IndexNative_synthesize(
    JNIEnv *env, jclass, jlong handle, jstring prompt, jbyteArray text, jstring language, jint steps,
    jfloat duration, jfloat guidance, jint interval_ms, jint segment_tokens, jint max_mel_tokens,
    jfloat repetition_penalty, jint beams, jfloat length_penalty, jboolean do_sample, jfloat temperature,
    jint top_k, jfloat top_p, jint seed, jstring emotion_prompt, jfloat alpha, jfloatArray emotion_vector,
    jboolean random_emotion, jstring output, jstring stream, jobject callback) {
    try {
        auto *engine = reinterpret_cast<Synthesizer *>(handle);
        std::string utf8(env->GetArrayLength(text), '\0');
        env->GetByteArrayRegion(text, 0, utf8.size(), reinterpret_cast<jbyte *>(utf8.data()));
        if (env->ExceptionCheck()) return nullptr;
        auto method = env->GetMethodID(env->GetObjectClass(callback), "onProgress", "(II)V");
        if (!method) return nullptr;
        auto progress = [=](int done, int total) {
            env->CallVoidMethod(callback, method, done, total);
            if (env->ExceptionCheck()) throw CallbackFailed{};
        };
        SynthesisOptions options{{}, steps, interval_ms, segment_tokens, duration, guidance};
        auto &gpt = options.gpt;
        gpt.num_beams = beams;
        gpt.length_penalty = beams > 1 ? length_penalty : 0.f;
        gpt.max_mel_tokens = max_mel_tokens;
        gpt.repetition_penalty = repetition_penalty;
        gpt.seed = seed;
        gpt.do_sample = do_sample;
        gpt.temperature = do_sample ? temperature : 1.f;
        gpt.top_k = do_sample ? top_k : 0;
        gpt.top_p = do_sample ? top_p : 1.f;

        auto voice = Voice::load(string_arg(env, prompt));
        if (emotion_vector) {
            EmotionWeights scales;
            if (env->GetArrayLength(emotion_vector) != scales.size())
                throw std::invalid_argument("Expected eight IndexTTS emotion weights");
            env->GetFloatArrayRegion(emotion_vector, 0, scales.size(), scales.data());
            if (env->ExceptionCheck()) return nullptr;
            apply_emotion_weights(voice, engine->emotion_file(), scales, alpha, random_emotion, seed);
        } else if (env->GetStringLength(emotion_prompt)) {
            const auto other = Voice::load(string_arg(env, emotion_prompt));
            for (size_t i = 0; i < voice.emotion.size(); ++i)
                voice.emotion[i] = voice.base_emotion[i] + alpha * (other.emotion[i] - voice.base_emotion[i]);
        }
        auto label = engine->speak(voice, utf8, string_arg(env, language), options,
                                   string_arg(env, output), string_arg(env, stream), progress);
        return env->NewStringUTF(label.c_str());
    } catch (const CallbackFailed &) {
        return nullptr;
    } catch (const std::exception &error) {
        report(env, error);
        return nullptr;
    }
}
