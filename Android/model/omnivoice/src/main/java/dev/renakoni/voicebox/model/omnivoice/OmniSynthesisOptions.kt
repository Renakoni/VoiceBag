package dev.renakoni.voicebox.model.omnivoice

import dev.renakoni.voicebox.bridge.OptionControl

internal class OmniSynthesisOptions(values: Map<String, String>) {
    companion object {
        private val speedControl = OptionControl("speed", "speech_speed", "1.0", 0.5f, 1.5f, 20, unit = "×")
        private val stepControl = OptionControl("num_step", "sampling_steps", "32", 4f, 64f, 60, integral = true)
        private val guidanceControl = OptionControl("guidance_scale", "voxcpm_cfg", "2.0", 0f, 4f, 40)
        private val positionControl = OptionControl("position_temperature", "omnivoice_position_temperature", "5.0", 0f, 10f, 100)
        val controls = listOf(speedControl, stepControl, guidanceControl, positionControl)
    }

    init {
        for (key in values.keys) {
            require(controls.any { it.name == key } || key in setOf("duration", "postprocess_output", "instruct")) {
                "Unknown OmniVoice option: $key"
            }
        }
    }

    val speed = decimal(values, speedControl)
    val steps = (values[stepControl.name] ?: stepControl.defaultValue).toIntOrNull()
        ?.takeIf { it in stepControl.min.toInt()..stepControl.max.toInt() }
        ?: throw IllegalArgumentException("num_step must be an integer between 4 and 64")
    val guidanceScale = decimal(values, guidanceControl).toFloat()
    val positionTemperature = decimal(values, positionControl).toFloat()
    val duration = values["duration"]?.trim()?.takeIf(String::isNotEmpty)?.let { value ->
        value.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
            ?: throw IllegalArgumentException("duration must be a positive number of seconds or empty for automatic")
    }
    val postprocessOutput = values["postprocess_output"]?.let { value ->
        value.toBooleanStrictOrNull() ?: throw IllegalArgumentException("postprocess_output must be true or false")
    } ?: true
    val instruction = OmniInstruction(values["instruct"].orEmpty())

    private fun decimal(values: Map<String, String>, control: OptionControl): Double =
        (values[control.name] ?: control.defaultValue).toDoubleOrNull()
            ?.takeIf { it in control.min.toDouble()..control.max.toDouble() }
            ?: throw IllegalArgumentException("${control.name} must be between ${control.min} and ${control.max}")
}
