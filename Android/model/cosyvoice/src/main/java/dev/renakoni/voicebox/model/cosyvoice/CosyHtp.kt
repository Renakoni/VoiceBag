package dev.renakoni.voicebox.model.cosyvoice

import android.content.Context
import android.os.Build
import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.core.DeviceFacts
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.installSizedModelArchive
import dev.renakoni.voicebox.core.openBackendAsset
import org.json.JSONObject
import java.io.File

internal class CosyHtp(private val context: Context, private val bridge: File, private val root: File) {
    val arch get() = DeviceFacts.hexagonArch
    private val decoder = File(root, "decoder")
    private val shared = File(context.filesDir, "QualcommRuntime")
    private val graph by lazy {
        context.openBackendAsset("htp.json").bufferedReader().use { Archive(JSONObject(it.readText()), decoder) }
    }
    val bytes get() = graph.bytes
    val installed get() = graph.installed

    private fun backend(): File? {
        val names = listOf("libQnnHtp.so", "libQnnSystem.so", "libQnnHtpPrepare.so",
            "libQnnHtpV${arch}Stub.so", "libQnnHtpV${arch}Skel.so")
        return File(shared, "libQnnHtp.so").takeIf { names.all { name -> File(shared, name).isFile } }
    }

    data class Configuration(val source: File, val backend: File, val cache: File)

    fun available() = arch > 0 && installed && backend() != null

    fun configuration(): Configuration? {
        if (arch <= 0 || !installed) return null
        val backend = backend() ?: return null
        val source = File(decoder, "hift-decoder-448.onnx")
        val identities = listOf(source, backend, File(backend.parentFile, "libQnnHtpPrepare.so"),
            File(backend.parentFile, "libQnnSystem.so"), File(backend.parentFile, "libQnnHtpV${arch}Stub.so"),
            File(backend.parentFile, "libQnnHtpV${arch}Skel.so"))
        val key = buildString {
            appendLine(Build.FINGERPRINT)
            appendLine(bridge.parentFile!!.name)
            for (file in identities) appendLine("${file.absolutePath}:${file.length()}:${file.lastModified()}")
        }
        val cache = File(root, "context-v$arch")
        check(cache.mkdirs() || cache.isDirectory)
        val identity = File(cache, "identity")
        val compiled = File(cache, "decoder.onnx")
        if (!identity.isFile || identity.readText() != key) {
            if (compiled.exists()) check(compiled.delete())
            identity.writeText(key)
        }
        return Configuration(source, backend, compiled)
    }

    fun install(job: GenerationContext, progress: (Int) -> Unit) =
        installSizedModelArchive(context, graph.url, bytes, graph.files, decoder, job::checkCancelled, progress)

    fun remove() = deleteFileTree(root)

    private class Archive(data: JSONObject, val directory: File) {
        val url = data.getString("url")
        val bytes = data.getLong("bytes")
        val files = data.getJSONObject("files").let { names -> names.keys().asSequence().associateWith(names::getLong) }
        val installed get() = files.all { (name, bytes) ->
            File(directory, name).let { it.isFile && it.length() == bytes }
        }
    }
}
