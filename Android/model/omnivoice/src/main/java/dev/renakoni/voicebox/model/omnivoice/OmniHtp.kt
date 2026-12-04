package dev.renakoni.voicebox.model.omnivoice

import android.os.Build
import android.system.Os
import dev.renakoni.voicebox.core.DeviceFacts
import java.io.File
import java.security.MessageDigest

internal class OmniHtp private constructor(val backend: File, private val libraries: List<File>,
    private val cacheRoot: File, private val graphs: File, private val arch: Int) {
    val cache: File by lazy {
        try {
            Os.setenv("ADSP_LIBRARY_PATH", "${backend.parent};/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp", true)
            // The skeleton is loaded on the DSP through ADSP_LIBRARY_PATH.
            for (library in libraries) System.load(library.absolutePath)
            val identity = buildString {
                appendLine(Build.FINGERPRINT)
                appendLine(arch)
                for (file in libraries + listOf(File(backend.parentFile, "libonnxruntime-qnn.so"),
                    File(backend.parentFile, "libQnnHtpV${arch}Skel.so"), graphs)) {
                    appendLine("${file.absolutePath}:${file.length()}:${file.lastModified()}")
                }
            }
            val key = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).toHexString()
            File(cacheRoot, key).also { check(it.mkdirs() || it.isDirectory) { "Cannot open OmniVoice HTP cache" } }
        } catch (error: LinkageError) {
            throw Synth.HtpFailure(error.message.orEmpty()).also { it.initCause(error) }
        } catch (error: Exception) {
            throw Synth.HtpFailure(error.message.orEmpty()).also { it.initCause(error) }
        }
    }

    companion object {
        fun find(shared: File, cache: File, weights: File): OmniHtp? {
            val arch = DeviceFacts.hexagonArch
            if (arch <= 0) return null
            val backend = File(shared, "libQnnHtp.so")
            val libraries = listOf("libQnnSystem.so", "libQnnHtpV${arch}Stub.so", "libQnnHtpPrepare.so")
                .map { File(shared, it) } + backend
            val skeleton = File(shared, "libQnnHtpV${arch}Skel.so")
            if (!(libraries + skeleton).all { it.isFile && it.length() > 0 }) return null
            return OmniHtp(backend, libraries, cache, File(weights, "graphs"), arch)
        }
    }
}
