package dev.renakoni.voicebox.model.gptsovits

import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.FilePin
import dev.renakoni.voicebox.core.ModelDownloadFile
import dev.renakoni.voicebox.core.PinnedModelFiles
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.pin
import dev.renakoni.voicebox.model.gptsovits.checkpoint.DownloadedVocoder
import dev.renakoni.voicebox.model.gptsovits.checkpoint.CharacterVoiceEditor
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class GptSharedResources(private val root: File, private val catalog: OfficialModelCatalog,
    private val openAsset: (String) -> InputStream) {
    private val runtime = File(root, "RuntimeAssets")
    private val cache = File(root, ".gpt-packages")
    val files = PinnedModelFiles(root, File(cache, "receipts"))
    private val outputs = openAsset("official-runtime/resources.lock.json").bufferedReader()
        .use { JSONObject(it.readText()).getJSONObject("outputs") }.let { entries ->
        entries.keys().asSequence().associateWith { name ->
            val pins = entries.getJSONArray(name)
            List(pins.length()) { i -> pins.getJSONObject(i).let { FilePin(it.getLong("bytes"), it.getString("sha256")) } }
        }
    }
    private val language = "language_frontends"
    private val bundled = mapOf(RuntimeAssetRepository.HUBERT_MANIFEST to "official-runtime/hubert-manifest.json",
        "$language/english/names.tsv" to "english-g2p/names.tsv", "$language/english/dictionary.tsv" to "english-g2p/dictionary.tsv")
    private val languageSources = catalog.languageFiles.toMap()
    private val raw = catalog.runtime.map { (name, source) -> ModelDownloadFile(source, File(runtime, name)) } +
        catalog.languageFiles.filter { it.first.startsWith("pos-") }.map { (name, source) ->
            ModelDownloadFile(source, File(runtime, "$language/english/$name"))
        }
    private val managed = outputs.keys + raw.map { it.target.relativeTo(runtime).invariantSeparatorsPath }
    private fun archive(name: String) = ModelDownloadFile(languageSources.getValue(name), File(cache, "languages/$name"))
    private val english = archive("checkpoint20.npz")
    private val japanese = archive("open_jtalk_dic_utf_8-1.11.tar.gz")
    private val commonDownloads = raw + listOf(english, japanese)
    private val vocoders = mapOf(
        V4_VOCODER to ModelDownloadFile(catalog.v4Vocoder, File(cache, "v4-vocoder.pth")),
        VOCODER to ModelDownloadFile(catalog.vocoder, File(cache, "vocoder.pth")),
    )
    private val englishExternal = "$language/english/external"
    private val japaneseDir = "$language/japanese"
    private val englishOutputs = outputs.keys.filter { it.startsWith("$englishExternal/") }
    private val japaneseOutputs = outputs.keys.filter { it.startsWith("$japaneseDir/") }
    private val vocoderOutputs = vocoders.keys.associateWith { id ->
        val prefix = id.substringBefore('-')
        listOf("$id/$id-subpixel.onnx", "$id/${prefix}_vocoder_fp32.bin").also { names ->
            require(names.all(outputs::containsKey)) { "Missing runtime manifest entries for $id" }
        }
    }
    private fun vocoderWork(id: String) = File(cache, if (id == VOCODER) "vocoder" else id)
    private fun vocoderTitle(id: String) = if (id == V4_VOCODER) "pack_gpt_v4_vocoder" else "pack_gpt_vocoder"

    fun importRuntime(input: InputStream, cancel: () -> Unit) {
        recoverRuntime()
        ResourcePackageImporter(root, managed, files).importRuntime(input, cancel)
    }

    fun recoverRuntime() = recoverPacks(setOf(COMMON) + vocoders.keys)

    private fun recoverPacks(ids: Set<String>) {
        ResourcePackageImporter.recover(root)
        if (COMMON in ids) for (path in listOf(englishExternal, japaneseDir)) {
            CharacterVoiceEditor.recoverReplacement(File(cache, "prepare/$path"), File(runtime, path))
        }
        for (pack in ids - COMMON) {
            CharacterVoiceEditor.recoverReplacement(vocoderWork(pack), File(runtime, pack))
        }
    }

    private fun matchesRuntime(name: String, local: Map<String, FilePin>, cancel: () -> Unit,
        official: List<FilePin> = outputs.getValue(name)) =
        files.matches(File(runtime, name), local[name]?.let { official + it } ?: official, cancel)

    private fun recordOutput(name: String) {
        val file = File(runtime, name)
        files.record(file, outputs.getValue(name).first { it.bytes == file.length() })
    }

    private fun commonInstalled(local: Map<String, FilePin>, cancel: () -> Unit): Boolean {
        // Offline archives may contain self-contained English graphs instead of external weights.
        val graphs = if (File(runtime, englishExternal).isDirectory) englishOutputs else
            listOf("$language/english/encoder.onnx", "$language/english/decoder.onnx")
        return raw.all { file ->
            matchesRuntime(file.target.relativeTo(runtime).invariantSeparatorsPath, local, cancel, listOf(file.source.pin))
        } && bundled.keys.all { matchesRuntime(it, local, cancel) } && graphs.all { matchesRuntime(it, local, cancel) } &&
            japaneseOutputs.all { name ->
                (name == "$japaneseDir/COPYING" && name !in local && local.keys.any { it.startsWith("$japaneseDir/") }) ||
                    matchesRuntime(name, local, cancel)
            }
    }

    fun packs(cancel: () -> Unit): List<ResourcePack> {
        val local = ResourcePackageImporter.readPins(runtime)
        val commonReady = commonInstalled(local, cancel)
        val commonBytes = commonDownloads.sumOf { it.source.bytes }
        return listOf(
            ResourcePack(COMMON, "pack_gpt_common", commonBytes, if (commonReady) 0L else commonBytes, commonReady, emptySet()),
        ) + vocoders.map { (id, file) ->
            val ready = vocoderOutputs.getValue(id).all { matchesRuntime(it, local, cancel) }
            ResourcePack(id, vocoderTitle(id), file.source.bytes,
                if (ready) 0L else file.source.bytes, ready, setOf(if (id == V4_VOCODER) "v4" else "v5turbo"))
        }
    }

    private fun buildDirectory(path: String, names: List<String>, cancel: () -> Unit, build: (File) -> Unit) {
        val target = File(runtime, path)
        val work = File(cache, "prepare/$path")
        val stage = File(work, "output")
        if (stage.exists()) check(stage.deleteRecursively())
        check(stage.mkdirs())
        try {
            build(stage)
            cancel()
            target.parentFile!!.mkdirs()
            if (target.exists()) CharacterVoiceEditor.replaceDirectory(stage, target)
            else Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            names.forEach(::recordOutput)
        } finally { stage.deleteRecursively() }
    }

    fun forVoice(variant: String, cancel: () -> Unit, progress: (UiText, Int?) -> Unit) {
        val vocoder = CfmVariant.forModel(variant)?.let { "${it.prefix}-vocoder" }
        installPacks(setOfNotNull(COMMON, vocoder), cancel, progress)
    }

    fun install(id: String?, cancel: () -> Unit, progress: (UiText, Int?) -> Unit) =
        installPacks(if (id == null) setOf(COMMON) + vocoders.keys else packIds(id), cancel, progress)

    private fun installPacks(ids: Set<String>, cancel: () -> Unit, progress: (UiText, Int?) -> Unit) {
        cancel()
        recoverPacks(ids)
        val local = ResourcePackageImporter.readPins(runtime)
        for (id in ids) {
            val ready = if (id == COMMON) commonInstalled(local, cancel)
                else vocoderOutputs.getValue(id).all { matchesRuntime(it, local, cancel) }
            if (ready) continue
            cancel()
            clearPack(id)
            if (id == COMMON) installCommon(cancel, progress) else installVocoder(id, cancel, progress)
        }
    }

    fun remove(id: String) {
        val ids = packIds(id)
        recoverPacks(ids)
        ids.forEach(::clearPack)
        if (id == COMMON) deleteFileTree(RuntimeAssetRepository(root).referenceAudioCacheDirectory())
    }

    private fun packIds(id: String): Set<String> {
        require(id == COMMON || id == VOCODERS || id in vocoders)
        return if (id == VOCODERS) vocoders.keys else setOf(id)
    }

    private fun clearPack(id: String) {
        val common = id == COMMON
        val names = if (common) managed.filterNot { it.substringBefore('/') in vocoders }.toSet()
            else vocoderOutputs.getValue(id).toSet()
        val downloads = if (common) commonDownloads.map { it.target } else listOf(vocoders.getValue(id).target)
        val managedFiles = names.mapTo(mutableSetOf()) { File(runtime, it) } + downloads
        val expandedWeights = File(runtime, RuntimeAssetRepository.HUBERT_FP32)
        val targets = managedFiles.flatMap { listOf(it, files.receipt(it)) } +
            downloads.map { File(it.parentFile, ".${it.name}.download") } +
            if (common) listOf(expandedWeights, File(expandedWeights.parentFile, ".${expandedWeights.name}.tmp"),
                File(cache, "derived/${expandedWeights.relativeTo(root).path}.stamp")) else emptyList()
        val trees = if (common) listOf(File(cache, "prepare/$englishExternal"), File(cache, "prepare/$japaneseDir"))
            else listOf(vocoderWork(id))

        val parents = (targets + trees).asSequence().flatMap { target ->
            generateSequence(target.parentFile) { it.parentFile }.takeWhile { it != root }
        }.toSet()
        check(parents.none { Files.isSymbolicLink(it.toPath()) }) { "Resource directory is a symbolic link" }
        targets.forEach { Files.deleteIfExists(it.toPath()) }
        trees.forEach(::deleteFileTree)
        ResourcePackageImporter.removePins(runtime, names)
    }

    private fun installCommon(cancel: () -> Unit, progress: (UiText, Int?) -> Unit) {
        val download = UiText("downloading_gpt_common")
        progress(download, 0)
        files.downloadMissing(commonDownloads, cancel) { _, _, percent -> progress(download, percent) }
        progress(UiText("resources_importing"), null)
        for ((name, asset) in bundled) {
            cancel()
            val target = File(runtime, name)
            target.parentFile!!.mkdirs()
            val temp = File.createTempFile("asset-", ".tmp", target.parentFile)
            try {
                openAsset(asset).use { input -> temp.outputStream().use(input::copyTo) }
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                recordOutput(name)
            } finally { temp.delete() }
        }
        buildDirectory(englishExternal, englishOutputs, cancel) {
            OfficialLanguageAssets.buildEnglish(english.target, it, openAsset, cancel)
        }
        english.target.delete()
        buildDirectory(japaneseDir, japaneseOutputs, cancel) {
            OfficialLanguageAssets.buildJapanese(japanese.target, it, cancel)
        }
        japanese.target.delete()
    }

    private fun installVocoder(id: String, cancel: () -> Unit, progress: (UiText, Int?) -> Unit) {
        val vocoder = vocoders.getValue(id)
        val download = UiText(if (id == V4_VOCODER) "downloading_gpt_v4_vocoder" else "downloading_gpt_v5_vocoder")
        progress(download, 0)
        files.downloadMissing(listOf(vocoder), cancel) { _, _, percent -> progress(download, percent) }
        progress(UiText("vocoder_converting"), null)
        DownloadedVocoder(root, openAsset).install(vocoder.target, id, vocoderWork(id), cancel)
        vocoderOutputs.getValue(id).forEach(::recordOutput)
        vocoder.target.delete()
    }

    companion object {
        const val COMMON = "common"
        const val VOCODER = "v5-vocoder"
        const val V4_VOCODER = "v4-vocoder"
        const val VOCODERS = "v4-v5-vocoder"
    }
}
