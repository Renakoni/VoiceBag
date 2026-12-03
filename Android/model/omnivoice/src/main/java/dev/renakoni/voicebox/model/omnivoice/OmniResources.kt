package dev.renakoni.voicebox.model.omnivoice

import android.content.Context
import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.installSizedModelArchive
import dev.renakoni.voicebox.core.openBackendAsset
import org.json.JSONObject
import java.io.File

internal class OmniResources(private val context: Context) {
    private val catalog = context.openBackendAsset("models.json").bufferedReader().use { JSONObject(it.readText()) }
    private val root = File(context.noBackupFilesDir, "omnivoice")
    val shared = File(context.filesDir, "QualcommRuntime")
    val weights = Pack("official", "ming_official_weights", catalog.getJSONObject("weights"))
    val encoders = Pack("encoders", "omnivoice_clone_encoders", catalog.getJSONObject("encoders"))
    fun htp() = OmniHtp.find(shared, File(context.cacheDir, "omnivoice-htp"), weights.directory)

    internal inner class Pack(val id: String, val title: String, spec: JSONObject) {
        private val url = spec.getString("url")
        val directory = File(root, url.substringAfterLast('/').removeSuffix(".zip"))
        private val bytes = spec.getLong("bytes")
        private val files = spec.getJSONObject("files").let { names -> names.keys().asSequence().associateWith(names::getLong) }
        val missing get() = files.filter { (name, size) ->
            val file = File(directory, name)
            !file.isFile || file.length() != size
        }.keys.toList()

        fun status(): ResourcePack {
            val ready = missing.isEmpty()
            return ResourcePack(id, title, bytes, if (ready) 0L else bytes, ready, emptySet())
        }

        fun install(job: GenerationContext, progress: (Int) -> Unit) {
            if (missing.isEmpty()) return
            installSizedModelArchive(context, url, bytes, files, directory, job::checkCancelled, progress)
        }

        fun remove() = deleteFileTree(directory)
    }
}
