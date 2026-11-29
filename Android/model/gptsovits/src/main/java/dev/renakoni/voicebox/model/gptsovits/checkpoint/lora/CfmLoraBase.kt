package dev.renakoni.voicebox.model.gptsovits.checkpoint.lora

import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.core.downloadSizedFile
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.model.gptsovits.OfficialModelCatalog
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Only the official voice installer publishes files in this cache. */
internal fun officialCfmBaseCheckpoint(root: File, architecture: String): File? {
    val filename = when (architecture) {
        "v4" -> "s2Gv4.pth"
        "v5turbo" -> "s2Gv5turbo.pth"
        else -> return null
    }
    return File(root, ".gpt-packages/lora-base/official/$filename")
}

internal fun prepareCfmLoraBase(root: File, architecture: String, catalog: OfficialModelCatalog,
    context: GenerationContext, progress: (UiText, Int?) -> Unit): File {
    val source = catalog.models.single { it.architecture == architecture }.sovits
    val officialBase = requireNotNull(officialCfmBaseCheckpoint(root, architecture))
    context.checkCancelled()
    if (officialBase.isFile && officialBase.length() == source.bytes) return officialBase
    val turboRevision = "8a94ba4caec8574cda883886d4ddcba68dbf01ee"
    val (directoryName, urls) = when (architecture) {
        "v4" -> "v4" to (listOf(source.url) + source.mirrors)
        "v5turbo" -> turboRevision to (listOf(
            "https://modelscope.cn/api/v1/models/Kara251/kara-gsv-model/repo" +
                "?Revision=$turboRevision&FilePath=fabric%2Fextras%2Fgsv-v5%2Fs2Gv5turbo.pth",
            source.url) + source.mirrors)
        else -> error("Unsupported LoRA architecture: $architecture")
    }
    val directory = File(root, ".gpt-packages/lora-base/$directoryName")
    val target = File(directory, officialBase.name)
    if (target.isFile && target.length() == source.bytes) return target
    val partial = File(directory, "${target.name}.part")
    try {
        for ((index, url) in urls.withIndex()) {
            try {
                progress(UiText("downloading_lora_base", 0), 0)
                downloadSizedFile(url, source.bytes, partial, context) { percent ->
                    progress(UiText("downloading_lora_base", percent), percent)
                }
                break
            } catch (error: Exception) {
                context.checkCancelled()
                if (index == urls.lastIndex) throw error
            }
        }
        Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        return target
    } finally { partial.delete() }
}
