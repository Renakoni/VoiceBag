package dev.renakoni.voicebox.model.cosyvoice

import android.system.Os
import java.io.File

internal object CosyNative {
    private var loaded = false
    private var openClLoaded = false

    fun loadProbe(directory: File) {
        System.load(File(directory, "libcosyvoice_probe.so").absolutePath)
    }

    @Synchronized
    fun load(directory: File) {
        if (loaded) return
        loadProbe(directory)
        val kernels = if (hasInt8Kernels()) File(directory, "int8mm") else directory
        System.load(File(directory, "libMNN.so").absolutePath)
        System.load(File(kernels, "libvoicebox_cosyvoice.so").absolutePath)
        loaded = true
    }

    @Synchronized
    fun loadOpenCl(directory: File) {
        if (openClLoaded) return
        try {
            System.load(File(directory, "libMNN_CL.so").absolutePath)
        } catch (error: LinkageError) {
            throw IllegalStateException("Cannot load the MNN OpenCL backend", error)
        }
        openClLoaded = true
    }

    fun configureHtp(backend: File) {
        Os.setenv("ADSP_LIBRARY_PATH", "${backend.parent};/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp", true)
    }

    fun interface Sink { fun push(pcm: FloatArray): Boolean }

    @JvmStatic private external fun hasInt8Kernels(): Boolean
    @JvmStatic external fun hasOpenCl(): Boolean
    @JvmStatic external fun openClInfo(): String
    @JvmStatic external fun open(models: String, cache: String, threads: Int, ortThreads: Int): Long
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun setVoice(handle: Long, voice: String)
    @JvmStatic external fun extract(models: String, wav: String, transcript: ByteArray, output: String)
    @JvmStatic external fun prepare(handle: Long, mode: String, decoder: String?, qnnBackend: String?, contextCache: String?)
    @JvmStatic external fun synthesize(handle: Long, text: ByteArray, instruction: ByteArray, speed: Float,
        seed: Int, topK: Int, topP: Float, output: Sink): Double
}
