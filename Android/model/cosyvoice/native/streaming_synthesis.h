#pragma once

#include "acoustic_pipeline.h"

AcousticResult synthesize_stream(AcousticPipeline &acoustic, cosyvoice_context_t engine, cosyvoice_prompt_t prompt,
                                std::span<const int> text, cosyvoice_tts_audio_callback_t output, void *user_data);
