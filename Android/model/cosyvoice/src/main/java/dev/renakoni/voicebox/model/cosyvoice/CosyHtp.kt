package dev.renakoni.voicebox.model.cosyvoice

import android.content.Context
import android.os.Build
import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.DeviceFacts
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.i18n.UiText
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

    private fun backend(): File? {
        val names = listOf("libQnnHtp.so", "libQnnSystem.so", "libQnnHtpPrepare.so",
            "libQnnHtpV${arch}Stub.so", "libQnnHtpV${arch}Skel.so")
        return File(shared, "libQnnHtp.so").takeIf { names.all { name -> File(shared, name).isFile } }
    }

    data class Configuration(val source: File, val backend: File, val cache: File)

    fun available() = arch > 0 && graph.installed && backend() != null

    fun configuration(): Configuration? {
        if (arch <= 0 || !graph.installed) return null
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

    fun pack(): ResourcePack? {
        if (arch <= 0) return null
        val installed = graph.installed
        if (!installed && backend() == null) return null
        return ResourcePack("htp", "cosyvoice_npu_resources", graph.bytes,
            if (installed) 0L else graph.bytes, installed, emptySet())
    }

    fun install(context: GenerationContext, progress: (String, Int?) -> Unit) {
        require(arch > 0)
        if (graph.installed) return
        require(backend() != null) { "CosyVoice NPU runtime is unavailable" }
        val label = UiText("cosyvoice_npu_resources").resolve(this.context.resources)
        installSizedModelArchive(this.context, graph.url, graph.bytes, graph.files, graph.directory,
            context::checkCancelled) { percent -> progress(label, percent) }
    }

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
