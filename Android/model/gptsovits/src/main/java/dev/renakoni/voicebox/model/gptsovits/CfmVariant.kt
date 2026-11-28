package dev.renakoni.voicebox.model.gptsovits

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment

/** Per-checkpoint CFM conventions. Both variants execute the same single-step GPU/HTP schedule. */
internal enum class CfmVariant(val prefix: String, val defaultSteps: Int, val noiseScale: Double) {
    V4("v4", 4, 1.0),
    V5_TURBO("v5", 4, 0.875);

    fun steps(options: SynthesisOptions) = if (this == V4) options.samplingSteps ?: defaultSteps else defaultSteps
    fun graph(role: String) = "$prefix-$role.onnx"
    val weights get() = "${prefix}_sovits_fp32.bin"
    val vocoder get() = graph("vocoder-subpixel")
    val splitGraphs get() = listOf(graph("dit-stem"), graph("dit-body"), graph("dit-head"))
    fun chunkFrames(reference: Int) = if (this == V4) 1000 - reference else minOf(1000 - reference, 640)
    fun bucket(frames: Int) = when {
        this == V4 -> 1000
        frames <= 512 -> 512
        frames <= 768 -> 768
        else -> 1000
    }

    fun <T> withStepSize(environment: OrtEnvironment, dt: Float, run: (Map<String, OnnxTensor>) -> T): T =
        if (this == V4) OnnxTensor.createTensor(environment, floatArrayOf(dt)).use { run(mapOf("dt" to it)) }
        else run(emptyMap())

    companion object {
        fun forModel(variant: String) = when (variant) {
            "v4" -> V4
            "v5turbo" -> V5_TURBO
            else -> null
        }
    }
}
