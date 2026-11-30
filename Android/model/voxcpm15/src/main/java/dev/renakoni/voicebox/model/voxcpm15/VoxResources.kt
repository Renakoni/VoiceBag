package dev.renakoni.voicebox.model.voxcpm15

import android.content.Context
import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.DeviceFacts
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.installSizedModelArchive
import dev.renakoni.voicebox.core.openBackendAsset
import org.json.JSONObject
import java.io.File

internal class VoxResources(private val app: Context) {
    val root = File(app.noBackupFilesDir, "voxcpm15-models")
    private val sharedQnn = File(app.filesDir, "QualcommRuntime")
    private val catalog = app.openBackendAsset("models.json").bufferedReader().use { JSONObject(it.readText()) }
    private val basic = archive("basic")
    private val htp = archive("htp")
    private val qnnRuntime = archive("qnn")
    private val official = archive("official")
    val voiceDirectory get() = official.directory
    val missingOfficialFiles get() = official.missing
    val hasAdrenoDecoder get() = basic.installed
    val qnnLibraries = qnnRuntime.files.filterKeys { it.endsWith(".so") }
    private val hasSharedQnn get() = qnnLibraries.all { (name, size) -> File(sharedQnn, name).length() == size }
    val qnn get() = if (hasSharedQnn) sharedQnn else qnnRuntime.directory
    val hasHtp get() = supportsHtp && htp.installed && (hasSharedQnn || qnnRuntime.installed)
    private val supportsHtp get() = DeviceFacts.hexagonArch == 75
    private val basicArchives get() = when {
        !supportsHtp -> listOf(basic)
        hasSharedQnn -> listOf(basic, htp)
        else -> listOf(basic, htp, qnnRuntime)
    }

    fun packs(): List<ResourcePack> {
        val archives = basicArchives
        val remaining = archives.filterNot { it.installed }.sumOf { it.bytes }
        return listOf(ResourcePack("basic", "voxcpm_basic_resources", archives.sumOf { it.bytes },
            remaining, remaining == 0L, emptySet()))
    }

    fun installBasic(context: GenerationContext, progress: (String, Int?) -> Unit) {
        val title = UiText("voxcpm_basic_resources").resolve(app.resources)
        val pending = basicArchives.filterNot { it.installed }
        val total = pending.sumOf { it.bytes }
        var completed = 0L
        pending.forEach { archive ->
            archive.install(context) { percent -> progress(title, ((completed * 100 + archive.bytes * percent) / total).toInt()) }
            completed += archive.bytes
        }
    }

    fun installOfficial(context: GenerationContext, progress: (String, Int?) -> Unit) {
        if (!official.installed) official.install(context) { progress("VoxCPM 1.5", it) }
    }

    fun recoverInstallations() {
        root.listFiles { file -> file.name.startsWith(".resource-") }.orEmpty().forEach(::deleteFileTree)
    }

    fun remove(pack: String) {
        when (pack) {
            "basic" -> {
                deleteFileTree(basic.directory)
                deleteFileTree(htp.directory)
                deleteFileTree(qnnRuntime.directory)
                deleteFileTree(File(app.codeCacheDir, "voxcpm15"))
            }
            "official" -> deleteFileTree(official.directory)
            else -> error("Unknown VoxCPM resource: $pack")
        }
    }

    private fun archive(id: String) = Archive(File(root, id), catalog.getJSONObject(id))

    private inner class Archive(val directory: File, data: JSONObject) {
        private val url = data.getString("url")
        val bytes = data.getLong("bytes")
        val files = data.getJSONObject("files").let { values ->
            values.keys().asSequence().associateWith { values.getLong(it) }
        }
        val missing get() = files.filter { (name, bytes) ->
            val file = File(directory, name)
            !file.isFile || file.length() != bytes
        }.keys.toList()
        val installed get() = missing.isEmpty()

        fun install(context: GenerationContext, progress: (Int) -> Unit) {
            installSizedModelArchive(app, url, bytes, files, directory, context::checkCancelled, progress)
        }
    }
}
