package dev.renakoni.voicebox

import android.content.Context
import dev.renakoni.voicebox.bridge.ModelRef
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.ModelDownload
import dev.renakoni.voicebox.core.ModelDownloadFile
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.downloadModelFiles
import dev.renakoni.voicebox.core.regularFileAttributes
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

internal class MingModelPackage(context: Context) {
    private val context = context
    private val directory get() = context.getExternalFilesDir(null)?.resolve(MODEL_DIRECTORY)
    private val packs = context.assets.open("ming-models.json").bufferedReader().use {
        val catalog = JSONObject(it.readText())
        val baseUrl = catalog.getString("baseUrl")
        val groups = catalog.getJSONObject("packs")
        listOf(CLONE, HTP, OFFICIAL).associateWith { part ->
            val files = groups.getJSONObject(part)
            files.keys().asSequence().associateWith { path ->
                val file = files.getJSONObject(path)
                ModelDownload("$baseUrl/${file.getString("asset")}", file.getLong("bytes"), file.getString("sha256"))
            }
        }
    }

    val modelParts = listOf(CLONE, HTP)
    fun modelPacks() = modelParts.map(::pack)
    fun officialPack() = pack(OFFICIAL)

    fun storageFiles(part: String): List<File> {
        val root = context.getExternalFilesDir(null)?.canonicalFile?.resolve(MODEL_DIRECTORY) ?: return emptyList()
        return packs.getValue(part).keys.flatMap { name ->
            val file = File(root, name)
            listOf(file, File(file.parentFile, ".${file.name}.download"))
        }
    }

    private fun pack(part: String): ResourcePack {
        val files = packs.getValue(part)
        val target = directory
        val bytes = files.values.sumOf { it.bytes }
        val remaining = files.entries.sumOf { (path, source) ->
            if (target?.resolve(path)?.isInstalled(source) == true) 0L else source.bytes
        }
        return ResourcePack(part, "", bytes, remaining, remaining == 0L, emptySet())
    }

    private fun File.isInstalled(source: ModelDownload) = regularFileAttributes()?.size() == source.bytes

    fun install(part: String, checkCancelled: () -> Unit, progress: (Int) -> Unit) {
        val target = requireNotNull(directory).canonicalFile
        checkCancelled()
        val files = packs.getValue(part).map { (path, source) -> ModelDownloadFile(source, File(target, path)) }
        val missing = files.filterNot { it.target.isInstalled(it.source) }
        check(missing.map { it.target.parentFile!! }.distinct().all { it.canonicalFile == it })
        try {
            downloadModelFiles(missing, checkCancelled) { _, _, percent -> progress(percent) }
        } finally {
            missing.forEach { (_, file) -> File(file.parentFile, ".${file.name}.download").delete() }
        }
    }

    fun uninstall(part: String) {
        val files = storageFiles(part)
        if (files.isEmpty()) return
        check(files.map { it.parentFile!! }.distinct().all { it.canonicalFile == it.absoluteFile })
        files.forEach { Files.deleteIfExists(it.toPath()) }
        if (part == HTP) deleteFileTree(File(context.cacheDir, "ming-htp"))
    }

    companion object {
        private const val MODEL_DIRECTORY = "CharacterModels/ming/dense-0.5b"
        const val BACKEND = "ming"
        const val CLONE = "ming-clone"
        const val HTP = "ming-htp"
        const val OFFICIAL = "ming-official"
        val modelRef = ModelRef(BACKEND, "dense-0.5b", "ming-dense-0.5b")

        fun partTitle(part: String) = when (part) {
            CLONE -> R.string.ming_clone_resources
            HTP -> R.string.ming_htp_resources
            else -> R.string.ming_official_weights
        }
    }
}
