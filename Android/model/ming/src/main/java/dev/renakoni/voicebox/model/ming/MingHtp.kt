package dev.renakoni.voicebox.model.ming

import android.content.Context
import android.os.Build
import android.util.Log
import dev.renakoni.voicebox.bridge.AccelerationInfo
import dev.renakoni.voicebox.core.DeviceFacts
import dev.renakoni.voicebox.core.deleteFileTree
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object MingHtp {
    @JvmStatic private external fun probe(runtime: String, graph: String): Boolean
    @JvmStatic private external fun prepare(runtime: String, source: String, cache: String)

    fun runtimeDirectory(context: Context) = File(context.filesDir, "QualcommRuntime")

    private fun load(directory: File) {
        System.load(File(directory, "libming-ort.so").absolutePath)
        System.load(File(directory, "libming-htp.so").absolutePath)
    }

    fun detect(context: Context, directory: File): AccelerationInfo {
        val facts = DeviceFacts.read(context)
        val device = facts.soc.ifBlank { facts.model }
        if (facts.abi != "arm64-v8a") {
            return AccelerationInfo(device, detail = "npu_unavailable")
        }
        val available = runCatching {
            load(directory)
            probe(runtimeDirectory(context).absolutePath, File(directory, "provider-probe.onnx").absolutePath)
        }.onFailure { Log.w("MingWorker", "HTP probe failed", it) }.getOrDefault(false)
        return AccelerationInfo(device, available, if (available) "npu_available" else "npu_probe_failed")
    }

    fun contextGraph(context: Context, directory: File, graph: File, work: File): File {
        val source = File(graph, "flow.onnx")
        val weights = File(graph, "flow.data")
        val revision = directory.parentFile!!.name
        val runtime = runtimeDirectory(context)
        val arch = DeviceFacts.hexagonArch
        val libraries = listOf("libQnnHtp.so", "libQnnSystem.so", "libQnnHtpPrepare.so", "libonnxruntime-qnn.so",
            "libQnnHtpV${arch}Stub.so", "libQnnHtpV${arch}Skel.so").map { File(runtime, it) }
        val fileIdentity = (listOf(source, weights) + libraries).joinToString("-") { "${it.length()}-${it.lastModified()}" }
        val identity = "${Build.TIME}-${arch}-${fileIdentity}"
        val root = File(context.cacheDir, "ming-htp")
        val current = File(root, revision)
        val cache = File(current, "$identity.onnx")
        if (cache.length() > 0) return cache
        load(directory)
        val temporary = File(work, "flow.onnx")
        prepare(runtime.absolutePath, source.absolutePath, temporary.absolutePath)
        check(temporary.length() > 0) { "Ming HTP context was not written" }
        current.mkdirs()
        Files.move(temporary.toPath(), cache.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        root.listFiles().orEmpty().filter { it != current }.forEach(::deleteFileTree)
        current.listFiles().orEmpty().filter { it != cache }.forEach(::deleteFileTree)
        return cache
    }
}
