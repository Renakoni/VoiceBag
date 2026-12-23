package dev.renakoni.voicebox.model.indextts

import android.content.Context
import android.os.Build
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.ModelDownload
import dev.renakoni.voicebox.core.ModelDownloadFile
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.downloadModelFiles
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.modelImportDirectory
import dev.renakoni.voicebox.core.openBackendAsset
import dev.renakoni.voicebox.core.stageModelFile
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal class IndexResources(private val context: Context) {
    val htp = IndexHtp(context)
    private val compiled = File(context.cacheDir, "indextts")
    private val catalog = context.openBackendAsset("models.json").bufferedReader().use { JSONObject(it.readText()) }
    private val root = File(context.noBackupFilesDir, "indextts/${catalog.getString("version")}")
    val weights = File(root, "weights")
    val encoders = File(root, "encoders")
    val cache = File(root, "prompts")

    private fun files(group: String, directory: File): List<ModelDownloadFile> {
        val entries = catalog.getJSONObject("packs").getJSONObject(group)
        return entries.keys().asSequence().sorted().map { name ->
            val file = entries.getJSONObject(name)
            ModelDownloadFile(ModelDownload(file.getString("url"), file.getLong("bytes"), file.getString("sha256")),
                File(directory, name))
        }.toList()
    }

    private val voiceFiles = files("weights", weights) +
        if (htp.arch > 0) files("htp", weights) else emptyList()
    private val encoderFiles = files("encoders", encoders)
    private val allFiles = voiceFiles + encoderFiles
    private fun ModelDownloadFile.installed() = target.isFile && target.length() == source.bytes
    val hasEncoders get() = encoderFiles.all { it.installed() }
    fun missing() = allFiles.mapNotNull { if (it.installed()) null else it.target.name }

    private fun pack(id: String, title: String, files: List<ModelDownloadFile>): ResourcePack {
        val total = files.sumOf { it.source.bytes }
        val remaining = files.sumOf { if (it.installed()) 0L else it.source.bytes }
        return ResourcePack(id, title, total, remaining, remaining == 0L, emptySet())
    }

    fun voicePack() = pack("official", "indextts_voice", voiceFiles)
    fun encoderPack() = pack("encoders", "indextts_clone_encoders", encoderFiles)
    fun installVoice(cancel: () -> Unit, progress: (String, Int?) -> Unit) =
        install(voiceFiles, "indextts_voice", cancel, progress)
    fun installEncoders(cancel: () -> Unit, progress: (String, Int?) -> Unit) =
        install(encoderFiles, "indextts_clone_encoders", cancel, progress)

    private fun install(files: List<ModelDownloadFile>, titleKey: String, cancel: () -> Unit, progress: (String, Int?) -> Unit) {
        val pending = files.filterNot { it.installed() }
        if (pending.isEmpty()) return
        val imports = modelImportDirectory(context)
        val names = imports?.list()?.toSet().orEmpty()
        val (local, remote) = pending.partition { it.source.url.substringAfterLast('/') in names }
        val title = UiText(titleKey).resolve(context.resources)
        val total = pending.sumOf { it.source.bytes }
        var installed = 0L
        fun report(bytes: Long, percent: Int) = progress(title, ((installed * 100 + bytes * percent) / total).toInt())
        fun partial(file: File) = File(file.parentFile, ".${file.name}.download")
        try {
            for ((source, target) in local) {
                val temporary = partial(target)
                stageModelFile(source, temporary, imports, cancel) { report(source.bytes, it) }
                cancel()
                Files.move(temporary.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                installed += source.bytes
            }
            // Probe mirrors once for the whole batch and reuse the host's download queue.
            downloadModelFiles(remote, cancel) { _, _, percent -> report(total - installed, percent) }
        } catch (error: Exception) {
            pending.forEach { partial(it.target).delete() }
            throw error
        }
    }

    fun graphCache(bridge: File): File {
        val key = buildString {
            appendLine(Build.FINGERPRINT)
            appendLine(bridge.absolutePath)
            for (file in voiceFiles.map { it.target } + htp.files)
                appendLine("${file.absolutePath}:${file.length()}:${file.lastModified()}")
        }
        val identity = File(compiled, "identity")
        if (!identity.isFile || identity.readText() != key) {
            deleteFileTree(compiled)
            check(compiled.mkdirs() || compiled.isDirectory)
            identity.writeText(key)
        }
        return compiled
    }

    fun removeVoice() {
        deleteFileTree(compiled)
        deleteFileTree(weights)
        deleteFileTree(cache)
    }

    fun removeEncoders() = deleteFileTree(encoders)
}
