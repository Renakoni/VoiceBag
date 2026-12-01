package dev.renakoni.voicebox.model.cosyvoice

import dev.renakoni.voicebox.bridge.OptionControl

internal class CosySynthesisOptions(values: Map<String, String>) {
    val speed = values[SPEED]?.toFloatOrNull() ?: 1f
    val seed = values["seed"]?.toIntOrNull() ?: 1986
    val topK = values[TOP_K]?.toIntOrNull() ?: 25
    val topP = values[TOP_P]?.toFloatOrNull() ?: 0.8f
    val instruction = values["instruction"]?.trim().orEmpty()

    init {
        for ((name, value) in values) {
            require(when (name) {
                SPEED -> value.toFloatOrNull()?.let { it in speedControl.min..speedControl.max } == true
                "seed" -> value.toIntOrNull()?.let { it >= 0 } == true
                TOP_K -> value.toIntOrNull()?.let { it in MIN_TOP_K..MAX_TOP_K } == true
                TOP_P -> value.toFloatOrNull()?.let { it in topPControl.min..topPControl.max } == true
                "instruction" -> value.length <= 1024 && '\u0000' !in value
                else -> false
            }) { "Invalid CosyVoice option: $name" }
        }
    }

    companion object {
        private const val SPEED = "speed"
        private const val TOP_K = "topK"
        private const val TOP_P = "topP"
        private const val MIN_TOP_K = 5
        private const val MAX_TOP_K = 100
        private val speedControl = OptionControl(SPEED, "speech_speed", "1.0", 0.5f, 2f, 15, unit = "×")
        private val topPControl = OptionControl(TOP_P, "top_p", "0.8", 0.5f, 1f, 50)
        val controls = listOf(speedControl, OptionControl(TOP_K, "top_k", "25", MIN_TOP_K.toFloat(),
            MAX_TOP_K.toFloat(), MAX_TOP_K - MIN_TOP_K, integral = true), topPControl)
    }
}
