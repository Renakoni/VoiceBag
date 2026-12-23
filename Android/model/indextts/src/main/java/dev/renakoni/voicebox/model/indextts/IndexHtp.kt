package dev.renakoni.voicebox.model.indextts

import android.content.Context
import android.system.Os
import dev.renakoni.voicebox.core.DeviceFacts
import java.io.File

internal class IndexHtp(context: Context) {
    val arch = DeviceFacts.hexagonArch
    private val shared = File(context.filesDir, "QualcommRuntime")
    private val backend = File(shared, "libQnnHtp.so")
    private val libraries = listOf("libQnnSystem.so", "libQnnHtpV${arch}Stub.so", "libQnnHtpPrepare.so")
        .map { File(shared, it) } + backend
    val files = libraries + File(shared, "libQnnHtpV${arch}Skel.so")
    val available get() = arch > 0 && files.all { it.isFile && it.length() > 0 }

    fun load() {
        Os.setenv("ADSP_LIBRARY_PATH", "${shared.absolutePath};/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/dsp", true)
        Os.setenv("INDEXTTS_QNN_LIBRARY_PATH", backend.absolutePath, true)
        for (file in libraries) System.load(file.absolutePath)
    }
}
