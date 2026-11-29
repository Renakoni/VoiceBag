package dev.renakoni.voicebox.model.voxcpm15

import dev.renakoni.voicebox.bridge.OptionControl

internal class VoxSynthesisOptions(values: Map<String, String>) {
    companion object {
        private val guidance = OptionControl("cfgValue", "voxcpm_cfg", "2.0", 1f, 3f, 20)
        private val steps = OptionControl("samplingSteps", "sampling_steps", "10", 4f, 30f, 26, integral = true)
        val controls = listOf(guidance, steps)
    }

    init {
        for (name in values.keys) {
            require(controls.any { it.name == name }) { "Unknown VoxCPM option: $name" }
        }
    }

    val cfgValue = (values[guidance.name] ?: guidance.defaultValue).toFloatOrNull()
        ?.takeIf { it in guidance.min..guidance.max }
        ?: throw IllegalArgumentException("cfgValue must be between 1.0 and 3.0")
    val samplingSteps = (values[steps.name] ?: steps.defaultValue).toIntOrNull()
        ?.takeIf { it in steps.min.toInt()..steps.max.toInt() }
        ?: throw IllegalArgumentException("samplingSteps must be an integer between 4 and 30")
}
