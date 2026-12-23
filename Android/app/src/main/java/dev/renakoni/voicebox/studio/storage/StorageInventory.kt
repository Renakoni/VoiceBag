package dev.renakoni.voicebox.studio.storage

import dev.renakoni.voicebox.MingModelPackage
import dev.renakoni.voicebox.QwenModelPackage
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.VoiceBoxApplication
import dev.renakoni.voicebox.VoiceBoxBackendService
import dev.renakoni.voicebox.bundledGptVoices
import dev.renakoni.voicebox.gptStorageCatalog
import dev.renakoni.voicebox.bridge.CharacterModel
import dev.renakoni.voicebox.bridge.ModelRef
import dev.renakoni.voicebox.bridge.OfficialVoice
import dev.renakoni.voicebox.core.fileStamp
import dev.renakoni.voicebox.currentModelName
import dev.renakoni.voicebox.studio.StudioVoice
import dev.renakoni.voicebox.studio.displayName
import dev.renakoni.voicebox.studio.formatStorageSize
import org.json.JSONObject
import java.io.File

internal enum class StorageGroup(val title: Int) {
    MODELS(R.string.storage_models),
    BRIDGES(R.string.storage_bridges),
    SHARED(R.string.storage_shared),
    VOICES(R.string.storage_voices),
    AUDIO(R.string.storage_audio),
    CLEANUP(R.string.storage_cleanup),
    INSTALL(R.string.storage_install),
}

internal sealed interface StorageAction {
    data class Pack(val backend: String, val part: String) : StorageAction
    data class Official(val voice: OfficialVoice) : StorageAction
    sealed interface FileRemoval : StorageAction
    data object Files : FileRemoval
    data object Downloads : FileRemoval
    data object OldBridge : FileRemoval
    data object ClearAll : FileRemoval
    data object NeedsBridge : StorageAction
    data object Voices : StorageAction
}

internal data class StorageItem(
    val group: StorageGroup, val name: String, val detail: String,
    val bytes: Long, val contents: List<ReviewedFile>, val action: StorageAction?,
    val dependents: List<String> = emptyList(),
) {
    val removalBytes = if (action is StorageAction.Pack || action is StorageAction.Official) contents.sumOf { it.target.bytes } else bytes
}

internal data class StorageSnapshot(val items: List<StorageItem>) {
    val total = items.sumOf { it.bytes }
    val cleanup = items.filter { it.group == StorageGroup.CLEANUP }
}

internal class StorageInventory(
    private val app: VoiceBoxApplication, models: List<CharacterModel>,
    private val catalog: List<OfficialVoice>, private val voices: List<StudioVoice>,
    private val usable: Set<String>,
) {
    private val external = app.getExternalFilesDir(null)?.canonicalFile
    private val privateRoot = app.noBackupFilesDir.canonicalFile
    private val filesRoot = app.filesDir.canonicalFile
    private val cache = app.cacheDir.canonicalFile
    private val codeCache = app.codeCacheDir.canonicalFile
    private val cosy = File(privateRoot, "cosyvoice")
    private val omniDirs = safeChildren(File(privateRoot, "omnivoice"))
    private val omniCatalog = if (omniDirs.isEmpty()) null else bridgeModelCatalog("omnivoice")
    private val modelNames = models.associate { it.ref to it.displayName }.toMutableMap()
    private val claimed = mutableSetOf<File>()
    private val items = mutableListOf<StorageItem>()
    private fun text(id: Int) = app.getString(id)

    fun scan(): StorageSnapshot {
        val omniWeights = omniDirectories("weights")
        rebuildableCache(external, cache, codeCache, cosy, omniReferenceFeatures(omniWeights)).forEach { (title, files) ->
            record(StorageGroup.CLEANUP, text(title), "", files, StorageAction.Files)
        }
        external?.let { root ->
            val modelCatalog = gptStorageCatalog(app)
            characterModels(root, modelCatalog)
            gptResources(root, modelCatalog)
            val lora = File(root, ".gpt-packages/lora-base")
            for (variant in safeChildren(lora)) {
                for (file in safeChildren(variant).filter { it.name in setOf("s2Gv4.pth", "s2Gv5turbo.pth") }) {
                    add(StorageGroup.INSTALL, file.name, listOf(file), text(R.string.storage_lora), StorageAction.Files)
                }
            }
            val audio = safeChildren(File(root, "GeneratedAudio")).filter { it.extension.equals("wav", true) }
                .mapNotNull { MeasuredFile.read(it) }.map { ReviewedFile(it) }
            record(StorageGroup.AUDIO, text(R.string.storage_audio), "", audio, StorageAction.Files)
            add(StorageGroup.INSTALL, text(R.string.storage_support), listOf(File(root, ".gpt-packages"), File(root, "RuntimeAssets")))
        }
        otherModels()
        cosyModels()
        omniModels(omniWeights)
        indexModels()
        bridgePackages()
        val mingBridge = app.bridgePackages.get("ming").active
        val sharedMing = if (mingBridge != null && !File(mingBridge.directory, "qnn").isDirectory) refs("ming") else emptySet()
        add(StorageGroup.SHARED, "Qualcomm QNN", listOf(File(filesRoot, "QualcommRuntime")),
            text(R.string.storage_qnn), models = refs("voxcpm15") + refs("gptsovits") + refs("cosyvoice") + refs("omnivoice") + refs("indextts") + sharedMing)
        val recordings = File(filesRoot, "studio_references")
        voices.filterNot { it.builtIn }.groupBy { it.audioPath }.forEach { (path, users) ->
            val file = File(path)
            if (file.parentFile == recordings) add(StorageGroup.VOICES, users.joinToString(", ") { it.name },
                listOf(file), text(R.string.storage_clone_voice))
        }
        add(StorageGroup.VOICES, text(R.string.storage_references), listOf(recordings))
        add(StorageGroup.VOICES, text(R.string.storage_avatars), listOf(File(filesRoot, "studio_avatars")))
        add(StorageGroup.VOICES, text(R.string.storage_community_refs), listOf(File(privateRoot, "community-references")))
        add(StorageGroup.INSTALL, text(R.string.storage_community_files), listOf(File(privateRoot, "community-downloads")),
            text(R.string.storage_community_detail), StorageAction.Downloads)
        add(StorageGroup.INSTALL, text(R.string.storage_staged), listOf(File(privateRoot, "community-import")))
        return StorageSnapshot(items.sortedByDescending { it.bytes })
    }

    private fun bridgePackages() {
        val imports = external?.resolve("VoiceBoxImports")
        val importFiles = measure(listOfNotNull(imports))
        val archiveCandidates = importFiles.filterKeys { it.parentFile == imports || it.parentFile?.parentFile == imports }
            .mapValues { it.value.target.bytes }
        for (archive in app.bridgePackages.packages) {
            val id = archive.spec.id
            val files = safeChildren(File(privateRoot, "model-runtimes/$id")).filterNot { it.name == ".lock" }
            val name = archive.spec.displayName.currentModelName()
            val downloadSize = archive.installedDownloadBytes?.let { app.getString(R.string.storage_download_size, formatStorageSize(it)) }
            add(StorageGroup.BRIDGES, name, files, downloadSize.orEmpty(), StorageAction.Pack(id, VoiceBoxBackendService.BRIDGE_PART), refs(id))
            for ((release, sources) in archive.offlineArchives(archiveCandidates)) {
                val archives = sources.map(importFiles::getValue)
                val replacement = release.replacement
                if (replacement != null) {
                    val proof = importFiles.getValue(replacement).target
                    val review = ReviewedBridge(archive, release)
                    val label = app.getString(R.string.storage_old_bridge_archive, name, release.number)
                    record(StorageGroup.CLEANUP, label, "", archives.map { it.copy(proofs = listOf(proof), bridge = review) }, StorageAction.OldBridge)
                } else {
                    val label = release.number?.let { app.getString(R.string.storage_bridge_archive, name, it) } ?: sources.first().name
                    record(StorageGroup.BRIDGES, label, text(R.string.storage_bridge_archive_detail), archives, StorageAction.Files)
                }
            }
        }
        record(StorageGroup.INSTALL, text(R.string.storage_offline), "", importFiles.values.toList(), null)
    }

    private fun refs(backend: String) = (modelNames.keys + voices.map { it.model }).filter { it.backendId == backend }.toSet()

    private fun characterModels(root: File, manifest: JSONObject) {
        val official = (bundledGptVoices(manifest) + catalog).associateBy { it.ref }
        for (variant in listOf("v2", "v2Pro", "v2ProPlus", "v4", "v5turbo")) {
            for (dir in modelDirectories(File(root, "CharacterModels/$variant"))) {
                val ref = ModelRef("gptsovits", variant, dir.name)
                val voice = official[ref]
                val weights = File(dir, "tts_models")
                val name = voice?.displayName(app.resources) ?: modelNames[ref] ?: voices.firstOrNull { it.model == ref }?.name
                    ?: dir.name
                if (attributes(weights)?.isDirectory == true) modelNames[ref] = name
                val action = if (voice != null) StorageAction.Official(voice) else StorageAction.Voices
                add(StorageGroup.MODELS, name, listOf(weights),
                    "GPT-SoVITS · $variant · " + text(if (voice != null) R.string.storage_official else R.string.storage_imported),
                    action, setOf(ref))
                add(StorageGroup.VOICES, name, safeChildren(dir).filter { it != weights }, text(R.string.storage_character_reference))
            }
        }
    }

    private fun gptResources(root: File, manifest: JSONObject) {
        val runtime = File(root, "RuntimeAssets")
        val work = File(root, ".gpt-packages")
        val outputs = app.assets.open("gpt-resources/official-runtime/resources.lock.json").bufferedReader()
            .use { JSONObject(it.readText()).getJSONObject("outputs").keys().asSequence().toList() }
        val common = manifest.getJSONArray("runtime").let { rows ->
            List(rows.length()) { File(runtime, rows.getJSONObject(it).getString("path")) }
        } + manifest.getJSONArray("languageFrontends").let { rows ->
            List(rows.length()) { rows.getJSONObject(it).getString("path") }.map { name ->
                if (name.startsWith("pos-")) File(runtime, "language_frontends/english/$name") else File(work, "languages/$name")
            }
        }
        val parts = mapOf("common" to R.string.pack_gpt_common, "v4-vocoder" to R.string.pack_gpt_v4_vocoder,
            "v5-vocoder" to R.string.pack_gpt_vocoder)
        for ((id, title) in parts) {
            val downloads = when (id) {
                "common" -> common
                "v4-vocoder" -> listOf(File(work, "v4-vocoder.pth"))
                else -> listOf(File(work, "vocoder.pth"))
            }
            val managed = downloads + outputs.filter { path ->
                val prefix = path.substringBefore('/')
                (if (prefix in parts) prefix else "common") == id
            }.map { File(runtime, it) }
            val extra = when (id) {
                "common" -> listOf(File(runtime, "chinese-hubert-base/chinese-hubert-base_weights.bin"),
                    File(runtime, "chinese-hubert-base/.chinese-hubert-base_weights.bin.tmp"),
                    File(work, "derived/RuntimeAssets/chinese-hubert-base/chinese-hubert-base_weights.bin.stamp"),
                    File(root, "ReferenceAudioCache"), File(work, "prepare/language_frontends/english/external"),
                    File(work, "prepare/language_frontends/japanese"))
                "v4-vocoder" -> listOf(File(work, id))
                else -> listOf(File(work, "vocoder"))
            }
            val files = managed + managed.map { File(work, "receipts/${it.relativeTo(root).path}.lock") } +
                downloads.map { File(it.parentFile, ".${it.name}.download") } + extra
            val affected = refs("gptsovits").filter { id == "common" || it.variant == if (id == "v4-vocoder") "v4" else "v5turbo" }.toSet()
            add(StorageGroup.SHARED, text(title), files, "GPT-SoVITS",
                if ("gptsovits" in usable) StorageAction.Pack("gptsovits", id) else StorageAction.NeedsBridge, affected)
        }
    }

    private fun otherModels() {
        val ming = app.mingModelPackage
        val ref = MingModelPackage.modelRef
        for (part in listOf(MingModelPackage.OFFICIAL) + ming.modelParts) {
            val official = part == MingModelPackage.OFFICIAL
            val extra = if (part == MingModelPackage.HTP) listOf(File(cache, "ming-htp")) else emptyList()
            add(if (official) StorageGroup.MODELS else StorageGroup.SHARED, text(MingModelPackage.partTitle(part)),
                ming.storageFiles(part) + extra, "Ming-TTS", StorageAction.Pack(ref.backendId, part), setOf(ref))
        }
        val qwen = "qwen3"
        for (dir in modelDirectories(File(privateRoot, "qwen3-voices"))) {
            val model = ModelRef(qwen, "Q4_K_M", dir.name)
            val name = modelNames[model] ?: voices.firstOrNull { it.model == model }?.name ?: dir.name
            if (attributes(File(dir, "talker.gguf"))?.isRegularFile == true) modelNames[model] = name
            add(StorageGroup.MODELS, name, listOf(dir), "Qwen3-TTS · " + text(R.string.storage_imported), StorageAction.Voices, setOf(model))
        }
        val talker = ModelRef(qwen, "Q4_K_M", "qwen3-tts-0.6b-base")
        add(StorageGroup.MODELS, "Qwen3-TTS 0.6B", app.qwenModelPackage.storageFiles(QwenModelPackage.TALKER),
            text(R.string.storage_official), StorageAction.Pack(qwen, QwenModelPackage.TALKER), setOf(talker))
        add(StorageGroup.SHARED, text(R.string.qwen_audio_codec), app.qwenModelPackage.storageFiles(QwenModelPackage.CODEC),
            "Qwen3-TTS", StorageAction.Pack(qwen, QwenModelPackage.CODEC), refs(qwen))
        val vox = "voxcpm15"
        val root = File(privateRoot, "voxcpm15-models")
        val model = ModelRef(vox, "Q8_0", "default")
        add(StorageGroup.MODELS, "VoxCPM 1.5", listOf(File(root, "official")), text(R.string.storage_official),
            catalog.find { it.ref == model }?.let { StorageAction.Official(it) } ?: StorageAction.NeedsBridge, setOf(model))
        add(StorageGroup.SHARED, text(R.string.voxcpm_basic_resources),
            listOf("basic", "htp", "qnn").map { File(root, it) } + File(codeCache, "voxcpm15"), "VoxCPM 1.5",
            if (vox in usable) StorageAction.Pack(vox, "basic") else StorageAction.NeedsBridge, refs(vox))
    }

    private fun bridgeModelCatalog(id: String): JSONObject? {
        val file = app.bridgePackages.get(id).active?.directory?.resolve("assets/models.json") ?: return null
        if (MeasuredFile.read(file) == null) return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    private fun omniPackName(part: String) = omniCatalog?.optJSONObject(part)?.optString("url")
        ?.substringAfterLast('/')?.removeSuffix(".zip")?.takeIf { it.isNotEmpty() }

    private fun omniDirectories(part: String): List<File> {
        val current = omniPackName(part)
        val versioned = Regex("omnivoice-$part-v[0-9]+")
        return omniDirs.filter { (it.name == current || versioned.matches(it.name)) && attributes(it)?.isDirectory == true }
    }

    private fun omniReferenceFeatures(weights: List<File>): List<ReviewedFile> {
        val current = omniPackName("weights")
        val members = omniCatalog?.optJSONObject("weights")?.optJSONObject("files")
        val featureName = Regex("[0-9a-f]{64}\\.bin")
        return weights.flatMap { dir ->
            val shipped = members.takeIf { dir.name == current }
            // The published v1 layout is known even after the bridge is uninstalled.
            if (shipped == null && dir.name != "omnivoice-weights-v1") return@flatMap emptyList()
            safeChildren(File(dir, "voices")).filter { featureName.matches(it.name) && shipped?.has("voices/${it.name}") != true }
                .mapNotNull(MeasuredFile::read).map(::ReviewedFile)
        }
    }

    private fun omniModels(weights: List<File>) {
        if (omniDirs.isEmpty()) return
        val id = "omnivoice"
        val model = ModelRef(id, "FP16", "default")
        fun addPart(part: String, dirs: List<File>, group: StorageGroup, name: String, detail: String, action: StorageAction?) {
            val current = omniPackName(part)
            val (installed, older) = dirs.partition { current == null || it.name == current }
            add(group, name, installed, detail,
                if (current != null && id in usable && action != null) action else StorageAction.NeedsBridge, setOf(model))
            add(group, app.getString(R.string.storage_other_versions, name), older, detail)
        }
        addPart("weights", weights, StorageGroup.MODELS, "OmniVoice", text(R.string.storage_official),
            catalog.find { it.ref == model }?.let { StorageAction.Official(it) })
        addPart("encoders", omniDirectories("encoders"), StorageGroup.SHARED, text(R.string.omnivoice_clone_encoders),
            "OmniVoice", StorageAction.Pack(id, "encoders"))
        add(StorageGroup.INSTALL, "OmniVoice", omniDirs.filter { it.name.startsWith(".resource-") }, text(R.string.storage_support))
    }

    private fun indexModels() {
        val id = "indextts"
        val versions = modelDirectories(File(privateRoot, id))
        if (versions.isEmpty()) return
        val version = bridgeModelCatalog(id)?.optString("version")
        val (current, older) = versions.partition { version == null || it.name == version }
        val installed = version != null && id in usable
        val name = "IndexTTS-2.5"
        val official = catalog.find { it.ref.backendId == id }
        val weights = current.flatMap { listOf(File(it, "weights"), File(it, "prompts")) }
        add(StorageGroup.MODELS, name, weights + File(cache, id), text(R.string.storage_official),
            official?.takeIf { installed }?.let { StorageAction.Official(it) } ?: StorageAction.NeedsBridge, refs(id))
        add(StorageGroup.SHARED, text(R.string.indextts_clone_encoders), current.map { File(it, "encoders") }, name,
            if (installed) StorageAction.Pack(id, "encoders") else StorageAction.NeedsBridge, refs(id))
        add(StorageGroup.MODELS, app.getString(R.string.storage_other_versions, name), older)
    }

    private fun cosyModels() {
        if (attributes(cosy)?.isDirectory != true) return
        val id = "cosyvoice"
        val packs = bridgeModelCatalog(id)?.optJSONObject("packs")
        // Without a bridge catalog the revision is unknown. Keep those files together for inspection.
        fun revisions(part: String): Pair<List<File>, List<File>> {
            val revision = packs?.optJSONObject(part)?.optString("revision")
            return safeChildren(File(cosy, part)).partition { packs == null || it.name == revision }
        }
        val (weights, oldWeights) = revisions("weights")
        val (reference, oldReference) = revisions("reference")
        val (encoders, oldEncoders) = revisions("encoders")
        val name = text(R.string.cosyvoice_official_voice)
        val encoderName = text(R.string.cosyvoice_clone_encoders)
        val officialLabel = text(R.string.storage_official)
        val models = refs(id)
        val official = catalog.find { it.ref.backendId == id }
        add(StorageGroup.MODELS, name, weights + reference + File(cosy, "htp"), officialLabel,
            official?.takeIf { packs != null }?.let { StorageAction.Official(it) } ?: StorageAction.NeedsBridge, models)
        add(StorageGroup.SHARED, encoderName, encoders, "CosyVoice3",
            if (packs != null && id in usable) StorageAction.Pack(id, "encoders") else StorageAction.NeedsBridge, models)
        add(StorageGroup.MODELS, app.getString(R.string.storage_other_versions, name), oldWeights + oldReference, officialLabel)
        add(StorageGroup.SHARED, app.getString(R.string.storage_other_versions, encoderName), oldEncoders, "CosyVoice3")
    }

    private fun add(group: StorageGroup, name: String, roots: List<File>, detail: String = "",
        action: StorageAction? = null, models: Set<ModelRef> = emptySet()) {
        val files = measure(roots, skipClaimed = group == StorageGroup.INSTALL)
        record(group, name, detail, files.values.toList(), action, models)
    }

    private fun measure(roots: List<File>, skipClaimed: Boolean = false): Map<File, ReviewedFile> {
        val files = mutableMapOf<File, ReviewedFile>()
        fun visit(file: File) {
            if (file in files || (skipClaimed && file in claimed)) return
            val attrs = attributes(file) ?: return
            if (attrs.isDirectory) safeChildren(file, attrs).forEach(::visit)
            else if (attrs.isRegularFile) files[file] = ReviewedFile(MeasuredFile(file, attrs.size(), attrs.fileStamp()))
        }
        roots.forEach(::visit)
        return files
    }

    private fun record(group: StorageGroup, name: String, detail: String, files: List<ReviewedFile>,
        action: StorageAction?, models: Set<ModelRef> = emptySet()) {
        val counted = files.filter { claimed.add(it.target.file) }
        val bytes = counted.sumOf { it.target.bytes }
        if (bytes == 0L) return
        val consumers = if (group == StorageGroup.MODELS) emptyList() else models.mapNotNull(modelNames::get)
        val affected = (consumers + voices.filter { it.model in models }.map { it.name }).distinct()
        // An engine uninstall also removes any rebuildable cache inside its own directories.
        val contents = if (action is StorageAction.Pack || action is StorageAction.Official) files else counted
        items += StorageItem(group, name, detail, bytes, contents, action, affected)
        if (group == StorageGroup.MODELS) for (ref in models) modelNames.putIfAbsent(ref, name)
    }
}
