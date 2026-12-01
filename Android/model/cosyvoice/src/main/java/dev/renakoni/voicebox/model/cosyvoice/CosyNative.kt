package dev.renakoni.voicebox.model.cosyvoice

import android.system.Os
import java.io.File

internal object CosyNative {
    private var loaded = false
    private val supportsI8mm by lazy {
        File("/proc/cpuinfo").useLines { lines ->
            lines.filter { it.substringBefore(':').trim() == "Features" }
                .any { "i8mm" in it.substringAfter(':').trim().split(Regex("\\s+")) }
        }
    }

    @Synchronized
    fun load(directory: File) {
        if (loaded) return
        check(supportsI8mm) { "This CosyVoice runtime requires ARM64 i8mm support" }
        Os.setenv("ADSP_LIBRARY_PATH", "${directory.absolutePath};/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp", true)
        Os.setenv("COSYVOICE_QNN_LIBRARY_PATH", File(directory, "libQnnHtp.so").absolutePath, true)
        for (name in listOf("libMNN.so", "libMNN_CL.so", "libvoicebox_cosyvoice.so")) {
            System.load(File(directory, name).absolutePath)
        }
        loaded = true
    }

    fun interface Sink { fun push(pcm: FloatArray): Boolean }

    @JvmStatic external fun hasOpenCl(): Boolean
    @JvmStatic external fun open(models: String, cache: String, threads: Int): Long
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun setVoice(handle: Long, voice: String)
    @JvmStatic external fun extract(models: String, wav: String, transcript: ByteArray, output: String)
    @JvmStatic external fun synthesize(handle: Long, text: ByteArray, instruction: ByteArray, mode: String, speed: Float,
        seed: Int, topK: Int, topP: Float, output: Sink): Double
}
