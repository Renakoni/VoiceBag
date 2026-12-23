package dev.renakoni.voicebox.model.indextts

import dev.renakoni.voicebox.bridge.OptionControl

internal class IndexSynthesisOptions(private val values: Map<String, String>) {
    companion object {
        private val steps = OptionControl("samplingSteps", "sampling_steps", "25", 25f, 40f, 15, integral = true)
        private val duration = OptionControl("duration_factor", "indextts_duration", "1.0", 0.5f, 2f, 150)
        private val guidance = OptionControl("inference_cfg_rate", "indextts_guidance", "0.7", 0f, 2f, 40)
        private val pause = OptionControl("interval_silence", "indextts_pause", "200", 0f, 2000f, 100, integral = true, unit = " ms")
        private val segment = OptionControl("max_text_tokens_per_segment", "indextts_segment", "120", 20f, 600f, 290, integral = true)
        private val limit = OptionControl("max_mel_tokens", "indextts_mel_limit", "1500", 50f, 1815f, 353, integral = true)
        private val penalty = OptionControl("repetition_penalty", "repetition_penalty", "10.0", 0.1f, 20f, 199)
        private val beams = OptionControl("num_beams", "indextts_beams", "1", 1f, 3f, 2, integral = true)
        private val length = OptionControl("length_penalty", "indextts_length_penalty", "0.0", -2f, 2f, 40)
        private val temp = OptionControl("temperature", "temperature", "0.8", 0.1f, 2f, 19)
        private val k = OptionControl("top_k", "top_k", "30", 0f, 100f, 100, integral = true)
        private val p = OptionControl("top_p", "top_p", "0.8", 0f, 1f, 100)
        private val alpha = OptionControl("emo_alpha", "indextts_emotion_weight", "0.65", 0f, 1f, 100)
        private val emotions = listOf("happy", "angry", "sad", "afraid", "disgusted", "melancholic", "surprised", "calm")
            .map { OptionControl("emo_$it", "indextts_emo_$it", "0", 0f, 1f, 20) }
        val controls = listOf(steps, duration, guidance, pause, segment, limit, penalty, beams, length, temp, k, p, alpha) + emotions
        private val names = controls.map { it.name }.toSet() + setOf("seed", "do_sample", "use_emo_vector", "use_random")
    }

    init {
        for (name in values.keys) require(name in names) { "Unknown IndexTTS option: $name" }
    }

    private fun enabled(name: String) = (values[name] ?: "false").toBooleanStrictOrNull()
        ?: throw IllegalArgumentException("$name must be true or false")

    private fun integer(control: OptionControl): Int {
        val value = (values[control.name] ?: control.defaultValue).toIntOrNull()
        require(value != null && value in control.min.toInt()..control.max.toInt()) { "Invalid IndexTTS ${control.name}" }
        return value
    }

    private fun number(control: OptionControl): Float {
        val value = (values[control.name] ?: control.defaultValue).toFloatOrNull()
        require(value != null && value in control.min..control.max) { "Invalid IndexTTS ${control.name}" }
        return value
    }

    val samplingSteps = integer(steps)
    val durationFactor = number(duration)
    val cfgRate = number(guidance)
    val intervalSilence = integer(pause)
    val segmentTokens = if (segment.name in values) integer(segment) else 0
    val maxMelTokens = integer(limit)
    val repetitionPenalty = number(penalty)
    val numBeams = integer(beams)
    val lengthPenalty = number(length)
    val doSample = enabled("do_sample")
    val temperature = number(temp)
    val topK = integer(k)
    val topP = number(p)
    val seed = (values["seed"] ?: "42").toIntOrNull()?.takeIf { it >= 0 }
        ?: throw IllegalArgumentException("Invalid IndexTTS seed")
    val emotionWeight = number(alpha)
    val randomEmotion = enabled("use_random")
    val emotionVector = emotions.map(::number).takeIf { enabled("use_emo_vector") }?.toFloatArray()
}
