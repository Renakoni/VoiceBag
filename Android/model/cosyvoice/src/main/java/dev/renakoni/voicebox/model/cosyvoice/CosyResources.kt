package dev.renakoni.voicebox.model.cosyvoice

import android.content.Context
import dev.renakoni.voicebox.bridge.ReferenceExample
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.ModelDownload
import dev.renakoni.voicebox.core.ModelDownloadFile
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.modelImportDirectory
import dev.renakoni.voicebox.core.openBackendAsset
import dev.renakoni.voicebox.core.stageModelFile
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal class CosyResources(private val context: Context, bridge: File) {
    private val root = File(context.noBackupFilesDir, "cosyvoice")
    private val catalog = context.openBackendAsset("models.json").bufferedReader().use { JSONObject(it.readText()) }
    private val packs = catalog.getJSONObject("packs")
    private fun directory(id: String) = File(root, "$id/${packs.getJSONObject(id).getString("revision")}")
    private val groups = listOf("weights", "reference", "encoders").associateWith { id ->
        val pack = packs.getJSONObject(id)
        val directory = directory(id)
        val members = pack.getJSONObject("files")
        members.keys().asSequence().sorted().map { path ->
            val file = members.getJSONObject(path)
            ModelDownloadFile(ModelDownload(file.getString("url"), file.getLong("bytes"), file.getString("sha256")),
                File(directory, path))
        }.toList()
    }
    val weights = directory("weights")
    val htp = CosyHtp(context, bridge, File(root, "htp"))
    val encoders = directory("encoders")
    private val voice = directory("reference")
    val cache = File(root, "cache/${weights.name}")
    val prompt get() = File(voice, "prompt.gguf")
    private val officialFiles = groups.getValue("weights") + groups.getValue("reference")
    private val encoderFiles = groups.getValue("encoders")
    val hasEncoders get() = encoderFiles.all { it.installed() }

    private fun ModelDownloadFile.installed() = target.isFile && target.length() == source.bytes

    fun missing(includeExample: Boolean): List<String> =
        (if (includeExample) officialFiles else groups.getValue("weights"))
            .filterNot { it.installed() }.map { it.target.name }

    fun example(): ReferenceExample? {
        if (!groups.getValue("reference").all { it.installed() }) return null
        return ReferenceExample(File(voice, "reference.wav"), File(voice, "reference.txt").readText().trim(), "zh")
    }

    private fun pack(id: String, title: String, files: List<ModelDownloadFile>): ResourcePack {
        val total = files.sumOf { it.source.bytes }
        val remaining = files.filterNot { it.installed() }.sumOf { it.source.bytes }
        return ResourcePack(id, title, total, remaining, remaining == 0L, emptySet())
    }

    fun officialPack() = pack("official", "cosyvoice_official_voice", officialFiles)
    fun encoderPack() = pack("encoders", "cosyvoice_clone_encoders", encoderFiles)

    fun installVoice(cancel: () -> Unit, progress: (String, Int?) -> Unit) =
        install(officialFiles, "cosyvoice_official_voice", cancel, progress)

    fun installEncoders(cancel: () -> Unit, progress: (String, Int?) -> Unit) =
        install(encoderFiles, "cosyvoice_clone_encoders", cancel, progress)

    private fun install(files: List<ModelDownloadFile>, titleKey: String, cancel: () -> Unit, progress: (String, Int?) -> Unit) {
        val imports = modelImportDirectory(context)
        val title = UiText(titleKey).resolve(context.resources)
        val missing = files.filterNot { it.installed() }
        val total = missing.sumOf { it.source.bytes }
        var installed = 0L
        for ((source, target) in missing) {
            cancel()
            val pending = File(target.parentFile, ".${target.name}.download")
            stageModelFile(source, pending, imports, cancel) { percent ->
                progress(title, ((installed * 100 + source.bytes * percent) / total).toInt())
            }
            cancel()
            Files.move(pending.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            installed += source.bytes
        }
    }

    fun removeVoice() {
        deleteFileTree(weights)
        deleteFileTree(voice)
    }

    fun removeEncoders() = deleteFileTree(encoders)
}
