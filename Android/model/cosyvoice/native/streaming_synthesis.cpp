#include "streaming_synthesis.h"

#include <cosyvoice-lowlevel.h>

#include <algorithm>
#include <condition_variable>
#include <exception>
#include <mutex>
#include <optional>
#include <stdexcept>
#include <thread>

AcousticResult synthesize_stream(AcousticPipeline &acoustic, cosyvoice_context_t engine, cosyvoice_prompt_t prompt,
                                std::span<const int> text, cosyvoice_tts_audio_callback_t output, void *user_data) {
    constexpr unsigned base_hop = 25;
    constexpr unsigned lookahead = 3;
    constexpr unsigned mel_channels = 80;
    constexpr unsigned samples_per_mel = 480;
    // The full FP32 HiFT graph needs future Mel for F0, the input convolution and centered ISTFT.
    constexpr unsigned right_mel = 8;
    struct Chunk {
        std::vector<int> tokens;
        bool final;
    };
    std::mutex mutex;
    std::condition_variable ready;
    std::optional<Chunk> next;
    std::exception_ptr error;
    bool stopped = false;
    std::thread llm([&] {
        try {
            const auto prompt_pad = (base_hop - acoustic.prompt_token_count() % base_hop) % base_hop;
            std::size_t committed = 0;
            unsigned hop = base_hop;
            bool final = false;
            while (!final) {
                {
                    std::lock_guard lock(mutex);
                    if (stopped) return;
                }
                const auto target = committed + hop + (committed == 0 ? prompt_pad : 0) + lookahead;
                const auto current = cosyvoice_llm_get_n_accepted_tokens(engine);
                if (current < target && !cosyvoice_llm_job_ext(engine, text.data(), text.size(), prompt,
                                                              target - current, &final)) {
                    throw std::runtime_error("Streaming LLM failed");
                }
                const auto count = cosyvoice_llm_get_n_accepted_tokens(engine);
                if (!count || (!final && count != target)) {
                    throw std::runtime_error("Unexpected number of streaming tokens");
                }
                const auto ids = cosyvoice_llm_get_accepted_tokens(engine);
                std::unique_lock lock(mutex);
                ready.wait(lock, [&] { return !next || stopped; });
                if (stopped) {
                    return;
                }
                next.emplace(Chunk{{ids, ids + count}, final});
                ready.notify_all();
                committed = target - lookahead;
                hop = std::min(hop * 2, 4 * base_hop);
            }
        } catch (...) {
            std::lock_guard lock(mutex);
            error = std::current_exception();
            ready.notify_all();
        }
    });
    struct JoinProducer {
        std::thread &thread;
        std::mutex &mutex;
        std::condition_variable &ready;
        bool &stopped;
        ~JoinProducer() {
            {
                std::lock_guard lock(mutex);
                stopped = true;
            }
            ready.notify_all();
            thread.join();
        }
    } join{llm, mutex, ready, stopped};

    AcousticResult result{};
    std::size_t emitted = 0;
    while (true) {
        Chunk chunk;
        {
            std::unique_lock lock(mutex);
            ready.wait(lock, [&] { return next.has_value() || error; });
            if (error) {
                std::rethrow_exception(error);
            }
            chunk = std::move(*next);
            next.reset();
            ready.notify_all();
        }
        auto part = acoustic.infer_mel(chunk.tokens, chunk.final);
        const auto previous_frames = result.mel.size() / mel_channels;
        const auto frames = part.mel.size() / mel_channels;
        if (frames < previous_frames || (!chunk.final && frames <= right_mel)) {
            throw std::runtime_error("Unexpected streaming Mel length");
        }
        for (std::size_t band = 0; band < mel_channels && previous_frames; ++band) {
            std::copy_n(result.mel.data() + band * previous_frames, previous_frames, part.mel.data() + band * frames);
        }
        const auto available = (chunk.final ? frames : frames - right_mel) * samples_per_mel;
        if (available > emitted) {
            acoustic.render_pcm(part, emitted / samples_per_mel);
            if (!output(part.pcm.data(), available - emitted, user_data)) {
                throw std::runtime_error("Streaming PCM output interrupted");
            }
        }
        emitted = available;
        result.mel = std::move(part.mel);
        result.conditioner_ms += part.conditioner_ms;
        result.flow_resize_ms += part.flow_resize_ms;
        result.flow_ms += part.flow_ms;
        result.hift_prepare_ms += part.hift_prepare_ms;
        result.hift_ms += part.hift_ms;
        if (chunk.final) {
            return result;
        }
    }
}
