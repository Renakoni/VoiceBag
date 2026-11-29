package dev.renakoni.voicebox.core.community

import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.core.downloadSizedFile
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

data class CommunityPresetFiles(val gpt: File?, val sovits: File?, val audio: File)

fun prepareCommunityPreset(voice: CommunityVoice, cache: File, stage: File, needsWeights: Boolean,
    context: GenerationContext, progress: (Int) -> Unit): CommunityPresetFiles {
    val model = requireNotNull(voice.preset).model
    val directory = File(cache, "azurlane/${voice.revision}").apply { check(isDirectory || mkdirs()) }
    val required = if (needsWeights) listOf(model.gpt, model.sovits, model.references) else listOf(model.references)
    fun target(resource: CommunityFile) = File(directory, resource.path.substringAfterLast('/'))
    val missing = required.filter { !target(it).isFile || target(it).length() != it.bytes }
    val bytes = missing.sumOf { it.bytes }
    requireUi(directory.usableSpace >= bytes) { UiText("download_storage_full") }
    var completed = 0L
    for (resource in missing) {
        context.checkCancelled()
        val destination = target(resource)
        val partial = File.createTempFile(destination.name, ".part", directory)
        try {
            downloadSizedFile(huggingFaceUrl(voice.repository, voice.revision, resource.path), resource.bytes,
                partial, context) { percent -> progress(((completed * 100 + resource.bytes * percent) / bytes).toInt()) }
            Files.move(partial.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            completed += resource.bytes
        } finally { partial.delete() }
    }
    context.checkCancelled()
    check(stage.isDirectory || stage.mkdirs())
    val audio = File(stage, "reference.flac")
    ZipFile(target(model.references)).use { zip ->
        val entry = zip.getEntry(voice.path)
        requireUi(entry != null && !entry.isDirectory && entry.size in 1..32L * 1024 * 1024) { UiText("community_archive_invalid") }
        val expected = requireNotNull(entry).size
        requireUi(stage.usableSpace >= expected) { UiText("download_storage_full") }
        zip.getInputStream(entry).use { input -> audio.outputStream().buffered().use { output ->
            val buffer = ByteArray(64 * 1024)
            var copied = 0L
            while (true) {
                context.checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                copied += count
                requireUi(copied <= expected) { UiText("community_archive_invalid") }
                output.write(buffer, 0, count)
            }
            requireUi(copied == expected) { UiText("community_archive_invalid") }
        } }
    }
    return CommunityPresetFiles(target(model.gpt).takeIf { needsWeights }, target(model.sovits).takeIf { needsWeights }, audio)
}
