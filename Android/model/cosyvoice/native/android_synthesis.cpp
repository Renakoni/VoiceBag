#include "acoustic_pipeline.h"
#include "reference_voice.h"
#include "streaming_synthesis.h"

#include <android/log.h>
#include <cosyvoice-lowlevel.h>
#include <dlfcn.h>
#include <ggml-backend.h>
#include <ggml-cpu.h>
#include <jni.h>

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

    Synthesizer(fs::path models, fs::path flow_cache, int threads)
        : directory(std::move(models)), cache(std::move(flow_cache)) {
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
        engine.reset(cosyvoice_load_from_file_ext((directory / "model.gguf").c_str(), &params, cpu, threads));
        if (!engine || cosyvoice_get_sample_rate(engine.get()) != 24000) {
            throw std::runtime_error("Expected a 24 kHz CosyVoice3 model");
        }
        // Reuse the CPU workers across autoregressive decode graphs and streaming chunks.
        auto pool_params = ggml_threadpool_params_default(threads);
        pool.reset(ggml_threadpool_new(&pool_params));
        if (!pool) throw std::runtime_error("Cannot create the CosyVoice CPU thread pool");
        ggml_backend_cpu_set_threadpool(cpu, pool.get());
        __android_log_print(ANDROID_LOG_INFO, tag, "llm_threads=%d", threads);
    }

    void set_voice(const fs::path &path) {
        decltype(voice) next_voice(cosyvoice_prompt_speech_load_from_file(path.c_str()), cosyvoice_prompt_speech_free);
        if (!next_voice) throw std::runtime_error("Cannot load the CosyVoice reference features");
        decltype(prompt) next_prompt(cosyvoice_prompt_init_from_prompt_speech(engine.get(), next_voice.get()),
                                     cosyvoice_prompt_free);
        if (!next_prompt) throw std::runtime_error("Cannot initialize the CosyVoice prompt");
        acoustic.reset();
        stream.reset();
        backend.clear();
        prompt = std::move(next_prompt);
        voice = std::move(next_voice);
    }

    void set_mode(const std::string &mode) {
        if (backend == mode) return;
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
            acoustic = std::make_unique<AcousticPipeline>(directory / "acoustic", voice.get(),
                mode == "htp" ? "htp" : "cpu", cache, mode == "stream-gpu");
        }
        backend = mode;
    }
};

struct PcmSink {
    JNIEnv *jni;
    jobject listener;
    jmethodID method;
    Clock::time_point start;
    std::size_t samples = 0;
    unsigned int chunks = 0;

    static bool add(const float *data, uint32_t count, void *context) {
        if (!count) return true;
        auto &self = *static_cast<PcmSink *>(context);
        auto array = self.jni->NewFloatArray(static_cast<jsize>(count));
        if (!array) return false;
        self.jni->SetFloatArrayRegion(array, 0, static_cast<jsize>(count), data);
        const auto ready = elapsed_ms(self.start);
        const bool accepted = !self.jni->ExceptionCheck() && self.jni->CallBooleanMethod(self.listener, self.method, array);
        self.jni->DeleteLocalRef(array);
        if (!accepted || self.jni->ExceptionCheck()) return false;
        self.samples += count;
        __android_log_print(ANDROID_LOG_INFO, tag, "pcm_chunk=%u samples=%u ready_ms=%.3f",
                            ++self.chunks, count, ready);
        return true;
    }
};
}  // namespace

extern "C" JNIEXPORT jboolean JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_hasOpenCl(JNIEnv *, jclass) {
    auto library = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) return false;
    using GetPlatforms = int (*)(unsigned, void **, unsigned *);
    using GetDevices = int (*)(void *, uint64_t, unsigned, void **, unsigned *);
    const auto platforms = reinterpret_cast<GetPlatforms>(dlsym(library, "clGetPlatformIDs"));
    const auto devices = reinterpret_cast<GetDevices>(dlsym(library, "clGetDeviceIDs"));
    unsigned count = 0;
    bool available = false;
    if (platforms && devices && platforms(0, nullptr, &count) == 0 && count <= 256 && count > 0) {
        std::vector<void *> ids(count);
        if (platforms(count, ids.data(), nullptr) == 0) {
            for (const auto platform : ids) {
                unsigned gpu = 0;
                if (devices(platform, 1ull << 2, 0, nullptr, &gpu) == 0 && gpu > 0) {
                    available = true;
                    break;
                }
            }
        }
    }
    dlclose(library);
    return available;
}

extern "C" JNIEXPORT jlong JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_open(
    JNIEnv *jni, jclass, jstring models, jstring cache, jint threads) {
    try {
        auto session = std::make_unique<Synthesizer>(string_arg(jni, models), string_arg(jni, cache), threads);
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
    JNIEnv *jni, jclass, jstring models, jstring wav, jstring text, jstring output) {
    try {
        const fs::path directory = string_arg(jni, models);
        const auto start = Clock::now();
        const auto voice = extract_reference_voice(directory / "speech_tokenizer_v3.onnx", directory / "campplus.onnx",
                                                   string_arg(jni, wav), string_arg(jni, text));
        if (!cosyvoice_prompt_speech_save_to_file(voice.prompt.get(), string_arg(jni, output).c_str())) {
            throw std::runtime_error("Cannot save CosyVoice reference features");
        }
        __android_log_print(ANDROID_LOG_INFO, tag, "voice_extract_ms=%.3f samples=%u rate=%u",
                            elapsed_ms(start), voice.samples, voice.sample_rate);
    } catch (const std::exception &error) {
        report_error(jni, error);
    }
}

extern "C" JNIEXPORT jdouble JNICALL Java_dev_renakoni_voicebox_model_cosyvoice_CosyNative_synthesize(
    JNIEnv *jni, jclass, jlong handle, jbyteArray bytes, jbyteArray instruction, jstring requested, jfloat speed, jint seed,
    jint top_k, jfloat top_p, jobject output) {
    try {
        auto &session = *reinterpret_cast<Synthesizer *>(handle);
        const auto mode = string_arg(jni, requested);
        const auto setup = Clock::now();
        session.set_mode(mode);
        const auto setup_ms = elapsed_ms(setup);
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
        cosyvoice_llm_clear_accepted_tokens(engine);
        std::unique_ptr<cosyvoice_tokenization_result, decltype(&cosyvoice_tokenization_result_free)> ids(
            cosyvoice_tokenization_result_create(), cosyvoice_tokenization_result_free);
        const auto count = cosyvoice_tokenize(cosyvoice_get_tokenizer(engine), text.c_str(), ids.get(), true);
        if (!count) throw std::runtime_error("No text tokens");
        const auto tokens = cosyvoice_tokenization_result_get_tokens(ids.get());
        PcmSink sink{jni, output, method, Clock::now()};
        bool ok = true;
        if (mode == "stream-cpu") {
            const auto stream = session.stream.get();
            if (speed == 1.f) {
                ok = directive.empty() ? cosyvoice_tts_zero_shot_stream(stream, text.c_str(), speed, PcmSink::add, &sink)
                    : cosyvoice_tts_instruct_stream(stream, text.c_str(), directive.c_str(), speed, PcmSink::add, &sink);
            } else {
                cosyvoice_generated_speech speech{};
                ok = directive.empty() ? cosyvoice_tts_zero_shot(stream, text.c_str(), speed, &speech)
                    : cosyvoice_tts_instruct(stream, text.c_str(), directive.c_str(), speed, &speech);
                if (ok) ok = PcmSink::add(speech.data, speech.length, &sink);
            }
        } else {
            decltype(session.prompt) instructed(nullptr, cosyvoice_prompt_free);
            if (!directive.empty()) {
                const auto prefix = cosyvoice_get_instruction_prefix(engine);
                const auto prompt_text = prefix && *prefix ? std::string(prefix) + " " + directive : directive;
                // Keep the cached zero-shot prompt for requests with no instruction.
                instructed.reset(cosyvoice_prompt_set(engine, session.prompt.get(), COSYVOICE_INFERENCE_MODE_INSTRUCT,
                    prompt_text.c_str(), prompt_text.size(), false));
            }
            const auto prompt = instructed ? instructed.get() : session.prompt.get();
            if (mode == "stream-gpu") {
                const auto result = synthesize_stream(*session.acoustic, engine, prompt, {tokens, count},
                                                      PcmSink::add, &sink);
                __android_log_print(ANDROID_LOG_INFO, tag, "conditioner_ms=%.3f flow_prepare_ms=%.3f flow_ms=%.3f hift_ms=%.3f",
                    result.conditioner_ms, result.flow_resize_ms, result.flow_ms, result.hift_ms);
            } else {
                ok = cosyvoice_llm_job(engine, tokens, count, prompt);
                const auto llm_ms = elapsed_ms(sink.start);
                if (ok && cosyvoice_llm_get_n_accepted_tokens(engine)) {
                    auto result = session.acoustic->synthesize({cosyvoice_llm_get_accepted_tokens(engine),
                                                                cosyvoice_llm_get_n_accepted_tokens(engine)}, speed);
                    ok = PcmSink::add(result.pcm.data(), result.pcm.size(), &sink);
                    __android_log_print(ANDROID_LOG_INFO, tag,
                        "llm_ms=%.3f conditioner_ms=%.3f flow_prepare_ms=%.3f flow_ms=%.3f hift_prepare_ms=%.3f hift_ms=%.3f",
                        llm_ms, result.conditioner_ms, result.flow_resize_ms, result.flow_ms, result.hift_prepare_ms, result.hift_ms);
                }
            }
        }
        if (!ok || !sink.samples) throw std::runtime_error("CosyVoice synthesis interrupted or failed");
        const auto elapsed = elapsed_ms(sink.start);
        __android_log_print(ANDROID_LOG_INFO, tag,
            "mode=%s total_ms=%.3f samples=%zu rtf=%.5f setup_ms=%.3f",
            mode.c_str(), elapsed, sink.samples, elapsed * 24.0 / sink.samples, setup_ms);
        return elapsed / 1000.0;
    } catch (const std::exception &error) {
        report_error(jni, error);
        return 0;
    }
}
