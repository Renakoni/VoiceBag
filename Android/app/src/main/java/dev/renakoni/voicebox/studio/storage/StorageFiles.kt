package dev.renakoni.voicebox.studio.storage

import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.core.BridgePackage
import dev.renakoni.voicebox.core.fileStamp
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

// Never follow a link in an imported model tree, including links in parent directories.
internal fun attributes(file: File): BasicFileAttributes? {
    if (file != file.canonicalFile) return null
    return try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) { null }
}

internal fun safeChildren(directory: File, attrs: BasicFileAttributes? = attributes(directory)): List<File> {
    if (attrs?.isDirectory != true) return emptyList()
    return Files.newDirectoryStream(directory.toPath()).use { paths -> paths.map { it.toFile() } }
}

internal fun modelDirectories(root: File) = safeChildren(root).filter { !it.name.startsWith('.') && attributes(it)?.isDirectory == true }

internal data class MeasuredFile(val file: File, val bytes: Long, val stamp: String) {
    fun isCurrent() = attributes(file)?.fileStamp() == stamp

    companion object {
        fun read(file: File): MeasuredFile? {
            val attrs = attributes(file)?.takeIf { it.isRegularFile } ?: return null
            return MeasuredFile(file, attrs.size(), attrs.fileStamp())
        }
    }
}

internal data class ReviewedBridge(val engine: BridgePackage, val release: BridgePackage.OfflineVersion)

internal data class ReviewedFile(val target: MeasuredFile, val proofs: List<MeasuredFile> = emptyList(),
    val bridge: ReviewedBridge? = null) {
    fun isCurrent() = target.isCurrent() && proofs.all { it.isCurrent() }
}

internal fun rebuildableCache(external: File?, cache: File, codeCache: File, cosy: File,
    omniFeatures: List<ReviewedFile>): Map<Int, List<ReviewedFile>> {
    val expanded = mutableListOf<ReviewedFile>()
    fun converted(root: File, directory: File, sourceName: String, outputName: String) {
        val source = MeasuredFile.read(File(directory, sourceName)) ?: return
        val output = MeasuredFile.read(File(directory, outputName)) ?: return
        if (source.bytes <= 0 || source.bytes % 2 != 0L || output.bytes != source.bytes * 2) return
        val receipt = MeasuredFile.read(File(root, ".gpt-packages/derived/${output.file.relativeTo(root).path}.stamp")) ?: return
        if (receipt.bytes !in 1..1024 || receipt.file.readText() != "${source.stamp}\n${output.stamp}") return
        expanded += ReviewedFile(output, listOf(source, receipt))
        // Keep the tiny stamp: the converter checks the output as well before reusing it.
    }
    if (external != null) {
        converted(external, File(external, "RuntimeAssets/chinese-hubert-base"),
            "chinese-hubert-base_weights_fp16.bin", "chinese-hubert-base_weights.bin")
        for (model in modelDirectories(File(external, "CharacterModels/v2"))) {
            for (name in listOf("vits", "t2s_shared")) {
                converted(external, File(model, "tts_models"), "${name}_fp16.bin", "${name}_fp32.bin")
            }
        }
    }
    fun entries(directory: File?, accepts: (File) -> Boolean): List<ReviewedFile> =
        directory?.let(::safeChildren).orEmpty().filter(accepts).mapNotNull(MeasuredFile::read).map(::ReviewedFile)
    val cosyCaches = safeChildren(File(cosy, "cache"))
    val features = entries(external?.resolve("ReferenceAudioCache")) { it.name.matches(Regex("[0-9a-f]{64}\\.bin")) } +
        entries(File(cache, "voxcpm15-voices")) { it.extension == "f32" } +
        cosyCaches.flatMap { dir -> entries(dir) { it.name.matches(Regex("[0-9a-f]{64}\\.gguf")) } } + omniFeatures
    val deviceKey = Regex("[0-9a-f]{64}")
    val mingGraphs = safeChildren(File(cache, "ming-htp")).flatMap { entry ->
        val attrs = attributes(entry)
        if (attrs?.isDirectory == true) safeChildren(entry, attrs) else listOf(entry)
    }.filter { it.extension == "onnx" }.mapNotNull(MeasuredFile::read).map(::ReviewedFile)
    val acceleration = mingGraphs +
        entries(File(cache, "indextts")) { it.extension == "onnx" || it.name == "flow-opencl.cache" || it.name == "identity" } +
        entries(File(codeCache, "voxcpm15")) { it.name == "velocity.onnx" || it.name == "device-build" } +
        cosyCaches.flatMap { dir -> entries(dir) { it.name == "flow-opencl.cache" } } +
        safeChildren(File(cache, "omnivoice-htp")).filter { deviceKey.matches(it.name) }.flatMap { dir ->
            entries(dir) { it.name.endsWith(".ctx.onnx") }
        } +
        safeChildren(File(cosy, "htp")).filter { it.name.matches(Regex("context-v[0-9]+")) }.flatMap { dir ->
            entries(dir) { it.name == "decoder.onnx" || it.name == "identity" }
        }
    return mapOf(R.string.storage_expanded to expanded, R.string.storage_features to features, R.string.storage_accel_cache to acceleration)
}

// Recheck targets, regeneration inputs and retained installers after acquiring the inference worker.
internal fun removeReviewedFiles(files: List<ReviewedFile>) {
    // Fail before the first deletion if the batch was already stale. Shared proofs only need one stat here.
    if (files.size > 1 || files.singleOrNull()?.bridge != null) {
        val checkedProofs = mutableSetOf<MeasuredFile>()
        check(files.all { entry ->
            entry.target.isCurrent() && entry.proofs.all { !checkedProofs.add(it) || it.isCurrent() }
        }) { "Storage changed since review" }
    }
    // A release can be replaced in place with a ZIP of the same length and timestamp.
    for ((engine, installers) in files.filter { it.bridge != null }.groupBy { requireNotNull(it.bridge).engine }) {
        val candidates = buildMap {
            for (installer in installers) {
                put(installer.target.file, installer.target.bytes)
                for (proof in installer.proofs) put(proof.file, proof.bytes)
            }
        }
        val releases = engine.offlineArchives(candidates)
        check(installers.all { it.target.file in releases[it.bridge?.release].orEmpty() }) { "Bridge changed since review" }
    }
    for (entry in files) {
        check(entry.isCurrent()) { "File changed since review" }
        Files.delete(entry.target.file.toPath())
    }
}
