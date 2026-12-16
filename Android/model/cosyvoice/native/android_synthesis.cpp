#include "acoustic_pipeline.h"
#include "reference_voice.h"
#include "streaming_synthesis.h"

#include <android/log.h>
#include <cosyvoice-internal.h>
#include <cosyvoice-lowlevel.h>
#include <cosyvoice-text-chunk.h>
#include <ggml-backend.h>
#include <ggml-cpu.h>
#include <jni.h>
#include <sched.h>

#include "dimensity.h"

#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <stdexcept>

namespace {
namespace fs = std::filesystem;
using Clock = std::chrono::steady_clock;
constexpr const char *tag = "CosyVoiceNative";
constexpr int default_seed = 1986;

double elapsed_ms(Clock::time_point start) {
    return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
}

std::string string_arg(JNIEnv *jni, jstring arg) {
    const auto *value = jni->GetStringUTFChars(arg, nullptr);
    if (!value) throw std::runtime_error("Cannot read Java string");
    std::string result(value);
    jni->ReleaseStringUTFChars(arg, value);
    return result;
}

std::string utf8_arg(JNIEnv *jni, jbyteArray arg) {
    std::string result(jni->GetArrayLength(arg), '\0');
    jni->GetByteArrayRegion(arg, 0, static_cast<jsize>(result.size()), reinterpret_cast<jbyte *>(result.data()));
    if (jni->ExceptionCheck() || result.find('\0') != std::string::npos) {
        throw std::invalid_argument("Synthesis requires UTF-8 text");
    }
    return result;
}

void report_error(JNIEnv *jni, const std::exception &error) {
    vb::error("native error: %s", error.what());
    if (!jni->ExceptionCheck()) {
        jni->ThrowNew(jni->FindClass("java/lang/IllegalStateException"), error.what());
    }
}

struct Synthesizer {
    fs::path directory;
    fs::path cache;
    std::unique_ptr<ggml_threadpool, decltype(&ggml_threadpool_free)> pool{nullptr, ggml_threadpool_free};
    std::unique_ptr<cosyvoice_context, decltype(&cosyvoice_free)> engine{nullptr, cosyvoice_free};
    std::unique_ptr<cosyvoice_prompt_speech, decltype(&cosyvoice_prompt_speech_free)> voice{
        nullptr, cosyvoice_prompt_speech_free};
    std::unique_ptr<cosyvoice_prompt, decltype(&cosyvoice_prompt_free)> prompt{nullptr, cosyvoice_prompt_free};
    std::unique_ptr<cosyvoice_tts_context, decltype(&cosyvoice_tts_context_free)> stream{
        nullptr, cosyvoice_tts_context_free};
    std::unique_ptr<AcousticPipeline> acoustic;
    std::string backend;
    int ort_threads;

    Synthesizer(fs::path models, fs::path flow_cache, int threads, int acoustic_threads)
        : directory(std::move(models)), cache(std::move(flow_cache)), ort_threads(acoustic_threads) {
        const double t_ctor = vb::nowMs();
        // Optional overrides (defaults keep the values chosen by CosyRuntime).
        const int tune_threads = vb::envInt("VOICEBOX_COSY_LLM_THREADS", 0);
        if (tune_threads > 0) threads = tune_threads;
        const int tune_ort_threads = vb::envInt("VOICEBOX_COSY_ORT_THREADS", 0);
        if (tune_ort_threads > 0) ort_threads = tune_ort_threads;
        const int affinity = vb::envInt("VOICEBOX_COSY_AFFINITY", 0);  // bitmask, 0 = leave scheduler alone
        if (affinity > 0) {
            cpu_set_t set;
            CPU_ZERO(&set);
            for (int cpu = 0; cpu < 64; ++cpu) {
                if (affinity & (1 << cpu)) CPU_SET(cpu, &set);
            }
            const int rc = sched_setaffinity(0, sizeof(set), &set);
            vb::info("affinity mask=0x%x rc=%d", affinity, rc);
        }
        vb::info("synthesizer init llm_threads=%d ort_threads=%d", threads, ort_threads);
        if (setenv("COSYVOICE_REPACK_CPU_Q4", "1", 1)) {
            throw std::runtime_error("Cannot initialize Q4 weight repacking");
        }
        cosyvoice_init_backend();
        const auto device = ggml_backend_dev_by_name("CPU");
        auto cpu = device ? ggml_backend_dev_init(device, nullptr) : nullptr;
        if (!cpu) throw std::runtime_error("CosyVoice CPU backend unavailable");

        cosyvoice_context_params_v4_t params{};
        auto &base = params.base_params.base_params.base_params;
        cosyvoice_init_default_context_params(&base);
        base.seed = default_seed;
        base.llm_kv_cache_type = COSYVOICE_KV_CACHE_TYPE_F32;
        base.inference_buffer_policy = COSYVOICE_INFERENCE_BUFFER_POLICY_DEDICATED;
        params.base_params.base_params.n_workers = 1;
        params.strict_seed_mode = true;
        const double t_load = vb::nowMs();
        engine.reset(cosyvoice_load_from_file_ext((directory / "model.gguf").c_str(), &params, cpu, threads));
        if (!engine || cosyvoice_get_sample_rate(engine.get()) != 24000) {
            throw std::runtime_error("Expected a 24 kHz CosyVoice3 model");
        }
        vb::info("llm load_ms=%.1f", vb::nowMs() - t_load);
        // Reuse the CPU workers across autoregressive decode graphs and streaming chunks.
        auto pool_params = ggml_threadpool_params_default(threads);
        pool.reset(ggml_threadpool_new(&pool_params));
        if (!pool) throw std::runtime_error("Cannot create the CosyVoice CPU thread pool");
        ggml_backend_cpu_set_threadpool(cpu, pool.get());
        __android_log_print(ANDROID_LOG_INFO, tag, "llm_threads=%d", threads);
        vb::info("synthesizer init done ms=%.1f", vb::nowMs() - t_ctor);
    }

    void set_voice(const fs::path &path) {
        const double t_voice = vb::nowMs();
        decltype(voice) next_voice(cosyvoice_prompt_speech_load_from_file(path.c_str()), cosyvoice_prompt_speech_free);
        if (!next_voice) throw std::runtime_error("Cannot load the CosyVoice reference features");
        // CosyVoice uses two Mel frames per prompt token.
        const auto count = std::min(next_voice->tokens.second, next_voice->feat.shape[0] / 2);
        if (count == 0 || next_voice->feat.shape[1] != 80 || next_voice->feat.stride != 80 ||
            next_voice->embedding.shape[0] != 1 || next_voice->embedding.shape[1] != 192) {
            throw std::runtime_error("Incompatible CosyVoice3 voice features");
        }
        next_voice->tokens.second = count;
        next_voice->feat.shape[0] = count * 2;
        decltype(prompt) next_prompt(cosyvoice_prompt_init_from_prompt_speech(engine.get(), next_voice.get()),
                                     cosyvoice_prompt_free);
        if (!next_prompt) throw std::runtime_error("Cannot initialize the CosyVoice prompt");
        if (acoustic) acoustic->set_reference(next_voice.get());
        if (stream) {
            stream.reset();
            backend.clear();
        }
        prompt = std::move(next_prompt);
        voice = std::move(next_voice);
        vb::info("set_voice tokens=%u feat_frames=%lld ms=%.1f", static_cast<unsigned>(voice->tokens.second),
                 static_cast<long long>(voice->feat.shape[0]), vb::nowMs() - t_voice);
    }

    void set_mode(const std::string &mode, const std::string &decoder, const std::string &qnn_backend,
                  const std::string &context_cache) {
        if (backend == mode) return;
        const double t_mode = vb::nowMs();
        vb::info("set_mode mode=%s", mode.c_str());
        acoustic.reset();
        backend.clear();
        if (mode == "stream-cpu") {
            if (!stream) {
                stream.reset(cosyvoice_tts_context_new(engine.get(), prompt.get()));
                if (!stream) throw std::runtime_error("Cannot initialize CPU synthesis");
                cosyvoice_tts_context_set_text_normalization_enabled(stream.get(), false);
                cosyvoice_tts_context_set_split_text_enabled(stream.get(), false);
                cosyvoice_tts_context_set_fast_split_text_enabled(stream.get(), false);
                cosyvoice_tts_context_set_fade_in_enabled(stream.get(), false);
            }
        } else {
            stream.reset();
            acoustic = std::make_unique<AcousticPipeline>(directory / "acoustic", voice.get(), cache,
                mode == "stream-gpu", ort_threads, decoder, qnn_backend, context_cache);
            vb::info("set_mode acoustic ms=%.1f", vb::nowMs() - t_mode);
        }
        backend = mode;
    }
};

struct PcmSink {
    JNIEnv *jni;
    jobject listener;
    jmethodID method;
    std::size_t samples = 0;

    static bool add(const float *data, uint32_t count, void *context) {
        if (!count) return true;
        auto &self = *static_cast<PcmSink *>(context);
        auto array = self.jni->NewFloatArray(static_cast<jsize>(count));
        if (!array) return false;
        self.jni->SetFloatArrayRegion(array, 0, static_cast<jsize>(count), data);
        const bool accepted = !self.jni->ExceptionCheck() && self.jni->CallBooleanMethod(self.listener, self.method, array);
        self.jni->DeleteLocalRef(array);
        if (!accepted || self.jni->ExceptionCheck()) return false;
        self.samples += count;
        return true;
    }
};

std::size_t text_budget(cosyvoice_context_t engine, cosyvoice_prompt_t prompt,
                        const AcousticPipeline *acoustic, float speed, float ratio) {
    cosyvoice_context_params_t params{};
    cosyvoice_get_context_params(engine, &params);
    const auto reserved = 3 + prompt->prompt_text.size() + prompt->llm_prompt_speech_tokens.second;
    if (params.n_max_seq <= reserved || !(ratio > 0.f)) return 0;
    // Use the upstream frontend's target segment size and reserve room for generated speech.
    auto budget = std::min<std::size_t>(80, (params.n_max_seq - reserved) / (1. + ratio));
    if (acoustic) {
        budget = std::min<std::size_t>(budget, acoustic->speech_token_budget(speed) / ratio);
    }
    return budget;
}

std::vector<std::string> split_text(cosyvoice_tokenizer_context_t tokenizer, const std::string &text,
                                    std::size_t budget, cosyvoice_tokenization_result_t tokens) {
    const auto count = [&](const std::string &part) {
        return cosyvoice_tokenize(tokenizer, part.c_str(), tokens, true);
    };
    if (!budget) throw std::runtime_error("CosyVoice reference leaves no room for synthesis");
    if (count(text) <= budget) return {text};

    std::vector<std::string> parts;
    std::string pending;
    // Break an oversized fragment at a UTF-8 boundary, preferring a nearby word boundary.
    const auto append = [&](const auto &self, const std::string &fragment) -> void {
        const auto joined = pending + fragment;
        if (count(joined) <= budget) {
            pending = joined;
            return;
        }
        if (!pending.empty()) {
            parts.push_back(std::move(pending));
            pending.clear();
            self(self, fragment);
            return;
        }
        auto middle = fragment.size() / 2;
        const auto space = fragment.rfind(' ', middle);
        if (space != std::string::npos && space > middle / 2) middle = space;
        while (middle > 0 && (static_cast<unsigned char>(fragment[middle]) & 0xC0) == 0x80) --middle;
        if (!middle) throw std::runtime_error("CosyVoice cannot fit a character in its synthesis budget");
        self(self, fragment.substr(0, middle));
        self(self, fragment.substr(middle));
    };
    std::size_t cursor = 0;
    std::size_t scanned = 0;
    const auto digit = [](char c) { return c >= '0' && c <= '9'; };
    for (const auto &fragment : cosyvoice_internal::split_into_fragments(text)) {
        // The upstream splitter trims fragments. Keep the original separators between them.
        const auto end = text.find(fragment, scanned) + fragment.size();
        scanned = end;
        const auto separator = text[end - 1];
        if ((separator == '.' || separator == ',') && end > 1 && end < text.size() &&
            digit(text[end - 2]) && digit(text[end])) continue;
        append(append, text.substr(cursor, end - cursor));
        cursor = end;
    }
    if (!pending.empty()) parts.push_back(std::move(pending));
    return parts;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_open(
    JNIEnv *jni, jclass, jstring models, jstring cache, jint threads, jint ort_threads) {
    try {
        auto session = std::make_unique<Synthesizer>(string_arg(jni, models), string_arg(jni, cache), threads, ort_threads);
        return reinterpret_cast<jlong>(session.release());
    } catch (const std::exception &error) {
        report_error(jni, error);
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_close(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<Synthesizer *>(handle);
}

extern "C" JNIEXPORT void JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_setVoice(
    JNIEnv *jni, jclass, jlong handle, jstring voice) {
    try {
        reinterpret_cast<Synthesizer *>(handle)->set_voice(string_arg(jni, voice));
    } catch (const std::exception &error) {
        report_error(jni, error);
    }
}

extern "C" JNIEXPORT void JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_extract(
    JNIEnv *jni, jclass, jstring models, jstring wav, jbyteArray text, jstring output) {
    try {
        const fs::path directory = string_arg(jni, models);
        const auto start = Clock::now();
        const auto voice = extract_reference_voice(directory / "speech_tokenizer_v3.onnx", directory / "campplus.onnx",
                                                   string_arg(jni, wav), utf8_arg(jni, text));
        if (!cosyvoice_prompt_speech_save_to_file(voice.get(), string_arg(jni, output).c_str())) {
            throw std::runtime_error("Cannot save CosyVoice reference features");
        }
        __android_log_print(ANDROID_LOG_INFO, tag, "voice_extract_ms=%.3f", elapsed_ms(start));
    } catch (const std::exception &error) {
        report_error(jni, error);
    }
}

extern "C" JNIEXPORT void JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_prepare(
    JNIEnv *jni, jclass, jlong handle, jstring mode, jstring decoder, jstring qnn_backend, jstring context_cache) {
    try {
        auto &session = *reinterpret_cast<Synthesizer *>(handle);
        session.set_mode(string_arg(jni, mode), decoder ? string_arg(jni, decoder) : std::string{},
                         qnn_backend ? string_arg(jni, qnn_backend) : std::string{},
                         context_cache ? string_arg(jni, context_cache) : std::string{});
    } catch (const std::exception &error) {
        report_error(jni, error);
    }
}

extern "C" JNIEXPORT jdouble JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_synthesize(
    JNIEnv *jni, jclass, jlong handle, jbyteArray bytes, jbyteArray instruction, jfloat speed, jint seed,
    jint top_k, jfloat top_p, jobject output) {
    try {
        auto &session = *reinterpret_cast<Synthesizer *>(handle);
        const auto &mode = session.backend;
        const auto text = utf8_arg(jni, bytes);
        const auto directive = utf8_arg(jni, instruction);
        if (text.empty()) throw std::invalid_argument("Synthesis requires UTF-8 text");
        const auto sink_class = jni->GetObjectClass(output);
        const auto method = jni->GetMethodID(sink_class, "push", "([F)Z");
        jni->DeleteLocalRef(sink_class);
        if (!method) throw std::runtime_error("Cannot initialize the PCM sink");

        const auto engine = session.engine.get();
        cosyvoice_generation_config_t config{};
        cosyvoice_get_default_generation_config(engine, &config);
        config.sampling.top_k = top_k;
        config.sampling.top_p = top_p;
        if (!cosyvoice_set_generation_config(engine, &config) || !cosyvoice_set_sampler_seed(engine, seed)) {
            throw std::invalid_argument("Invalid CosyVoice sampling settings");
        }
        const auto synthesis_started = Clock::now();
        PcmSink sink{jni, output, method};
        decltype(session.prompt) instructed(nullptr, cosyvoice_prompt_free);
        if (!directive.empty()) {
            const auto prefix = cosyvoice_get_instruction_prefix(engine);
            const auto prompt_text = prefix && *prefix ? std::string(prefix) + " " + directive : directive;
            instructed.reset(cosyvoice_prompt_set(engine, session.prompt.get(), COSYVOICE_INFERENCE_MODE_INSTRUCT,
                prompt_text.c_str(), prompt_text.size(), false));
        }
        const auto prompt = instructed ? instructed.get() : session.prompt.get();
        std::unique_ptr<cosyvoice_tokenization_result, decltype(&cosyvoice_tokenization_result_free)> ids(
            cosyvoice_tokenization_result_create(), cosyvoice_tokenization_result_free);
        const auto tokenizer = cosyvoice_get_tokenizer(engine);
        const auto parts = split_text(tokenizer, text, text_budget(engine, prompt, session.acoustic.get(),
            speed, config.max_token_text_ratio), ids.get());
        const double t_synth = vb::nowMs();
        int part_index = 0;
        for (const auto &part : parts) {
            const auto previous_samples = sink.samples;
            cosyvoice_llm_clear_accepted_tokens(engine);
            bool ok = true;
            const double t_part = vb::nowMs();
            if (mode == "stream-cpu") {
                const auto stream = session.stream.get();
                if (speed == 1.f) {
                    ok = directive.empty() ? cosyvoice_tts_zero_shot_stream(stream, part.c_str(), speed, PcmSink::add, &sink)
                        : cosyvoice_tts_instruct_stream(stream, part.c_str(), directive.c_str(), speed, PcmSink::add, &sink);
                } else {
                    cosyvoice_generated_speech speech{};
                    ok = directive.empty() ? cosyvoice_tts_zero_shot(stream, part.c_str(), speed, &speech)
                        : cosyvoice_tts_instruct(stream, part.c_str(), directive.c_str(), speed, &speech);
                    if (ok) ok = PcmSink::add(speech.data, speech.length, &sink);
                }
            } else {
                const auto count = parts.size() == 1 ? cosyvoice_tokenization_result_get_n_tokens(ids.get())
                    : cosyvoice_tokenize(tokenizer, part.c_str(), ids.get(), true);
                if (!count) throw std::runtime_error("No text tokens");
                const auto tokens = cosyvoice_tokenization_result_get_tokens(ids.get());
                if (mode == "stream-gpu") {
                    synthesize_stream(*session.acoustic, engine, prompt, {tokens, count}, PcmSink::add, &sink);
                } else {
                    const double t_llm = vb::nowMs();
                    ok = cosyvoice_llm_job(engine, tokens, count, prompt);
                    vb::info("LLM part=%d ok=%d tokens=%d ms=%.1f", part_index, ok ? 1 : 0,
                             static_cast<int>(cosyvoice_llm_get_n_accepted_tokens(engine)), vb::nowMs() - t_llm);
                    if (ok && cosyvoice_llm_get_n_accepted_tokens(engine)) {
                        const double t_acoustic = vb::nowMs();
                        auto result = session.acoustic->synthesize({cosyvoice_llm_get_accepted_tokens(engine),
                                                                    cosyvoice_llm_get_n_accepted_tokens(engine)}, speed);
                        vb::info("acoustic part=%d samples=%zu ms=%.1f", part_index, result.pcm.size(), vb::nowMs() - t_acoustic);
                        ok = PcmSink::add(result.pcm.data(), result.pcm.size(), &sink);
                    }
                }
            }
            vb::info("part=%d ms=%.1f samples=%zu", part_index, vb::nowMs() - t_part,
                     static_cast<size_t>(sink.samples - previous_samples));
            part_index++;
            if (!ok || sink.samples == previous_samples)
                throw std::runtime_error("CosyVoice synthesis interrupted or failed");
        }
        if (parts.empty()) throw std::runtime_error("No text tokens");
        const auto elapsed = elapsed_ms(synthesis_started);
        vb::info("synthesis mode=%s segments=%zu parts_ms=%.1f total_ms=%.1f samples=%zu", mode.c_str(), parts.size(),
                 vb::nowMs() - t_synth, elapsed, sink.samples);
        __android_log_print(ANDROID_LOG_INFO, tag,
            "mode=%s segments=%zu total_ms=%.3f samples=%zu rtf=%.5f",
            mode.c_str(), parts.size(), elapsed, sink.samples, elapsed * 24.0 / sink.samples);
        return elapsed / 1000.0;
    } catch (const std::exception &error) {
        report_error(jni, error);
        return 0;
    }
}
