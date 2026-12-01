package dev.renakoni.voicebox.model.cosyvoice

import dev.renakoni.voicebox.bridge.OptionControl

internal class CosySynthesisOptions(values: Map<String, String>) {
    init {
        val unknown = values.keys.firstOrNull { it !in optionNames }
        require(unknown == null) { "Invalid CosyVoice option: $unknown" }
    }

    val speed = floatOption(values, speedControl)
    val seed = values["seed"]?.let {
        requireNotNull(it.toIntOrNull()?.takeIf { seed -> seed >= 0 }) { "Invalid CosyVoice option: seed" }
    } ?: 1986
    val topK = values[TOP_K]?.let {
        requireNotNull(it.toIntOrNull()?.takeIf { k -> k in MIN_TOP_K..MAX_TOP_K }) { "Invalid CosyVoice option: $TOP_K" }
    } ?: topKControl.defaultValue.toInt()
    val topP = floatOption(values, topPControl)
    val instruction = values["instruction"]?.let {
        require(it.length <= 1024 && '\u0000' !in it) { "Invalid CosyVoice option: instruction" }
        it.trim()
    }.orEmpty()

    companion object {
        private const val SPEED = "speed"
        private const val TOP_K = "topK"
        private const val TOP_P = "topP"
        private const val MIN_TOP_K = 5
        private const val MAX_TOP_K = 100
        private val optionNames = setOf(SPEED, "seed", TOP_K, TOP_P, "instruction")
        private val speedControl = OptionControl(SPEED, "speech_speed", "1.0", 0.5f, 2f, 15, unit = "×")
        private val topPControl = OptionControl(TOP_P, "top_p", "0.8", 0.5f, 1f, 50)
        private val topKControl = OptionControl(TOP_K, "top_k", "25", MIN_TOP_K.toFloat(),
            MAX_TOP_K.toFloat(), MAX_TOP_K - MIN_TOP_K, integral = true)
        val controls = listOf(speedControl, topKControl, topPControl)

        private fun floatOption(values: Map<String, String>, control: OptionControl) = values[control.name]?.let {
            requireNotNull(it.toFloatOrNull()?.takeIf { value -> value in control.min..control.max }) {
                "Invalid CosyVoice option: ${control.name}"
            }
        } ?: control.defaultValue.toFloat()
    }
}
