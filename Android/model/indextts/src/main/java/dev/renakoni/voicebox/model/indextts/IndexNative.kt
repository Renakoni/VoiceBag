package dev.renakoni.voicebox.model.indextts

import java.io.File

internal object IndexNative {
    fun interface CompileProgress {
        fun onProgress(done: Int, total: Int)
    }

    private var loaded = false
    private var openClLoaded = false

    @Synchronized
    fun load(directory: File, openCl: Boolean) {
        if (!loaded) {
            System.load(File(directory, "libindextts_features.so").absolutePath)
            val kernels = if (hasFp16()) File(directory, "fp16") else directory
            for (name in listOf("libMNN.so", "libsoxr.so", "libonnxruntime.so")) {
                System.load(File(directory, name).absolutePath)
            }
            System.load(File(kernels, "libvoicebox_indextts.so").absolutePath)
            loaded = true
        }
        if (openCl && !openClLoaded) {
            System.load(File(directory, "libMNN_CL.so").absolutePath)
            openClLoaded = true
        }
    }

    @JvmStatic private external fun hasFp16(): Boolean
    @JvmStatic external fun hasOpenCl(): Boolean
    @JvmStatic external fun extract(weights: String, encoders: String, audio: String, output: String, threads: Int)
    @JvmStatic external fun open(weights: String, graphCache: String, threads: Int, vocoderThreads: Int, gpu: Boolean, npu: Boolean): Long
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun synthesize(handle: Long, prompt: String, text: ByteArray, language: String,
        steps: Int, durationFactor: Float, cfgRate: Float, intervalSilence: Int, segmentTokens: Int,
        maxMelTokens: Int, repetitionPenalty: Float, numBeams: Int, lengthPenalty: Float, doSample: Boolean,
        temperature: Float, topK: Int, topP: Float, seed: Int, emotionPrompt: String,
        emotionWeight: Float, emotionVector: FloatArray?, randomEmotion: Boolean,
        output: String, stream: String, progress: CompileProgress): String
}
