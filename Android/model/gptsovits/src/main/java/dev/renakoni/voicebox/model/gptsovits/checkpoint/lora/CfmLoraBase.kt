package dev.renakoni.voicebox.model.gptsovits.checkpoint.lora

import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.core.downloadSizedFile
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.model.gptsovits.OfficialModelCatalog
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal fun prepareCfmLoraBase(root: File, architecture: String, catalog: OfficialModelCatalog,
    context: GenerationContext, progress: (UiText, Int?) -> Unit): File {
    val source = catalog.models.single { it.architecture == architecture }.sovits
    val turboRevision = "8a94ba4caec8574cda883886d4ddcba68dbf01ee"
    val (directoryName, filename, urls) = when (architecture) {
        "v4" -> Triple("v4", "s2Gv4.pth", listOf(source.url) + source.mirrors)
        "v5turbo" -> Triple(turboRevision, "s2Gv5turbo.pth", listOf(
            "https://modelscope.cn/api/v1/models/Kara251/kara-gsv-model/repo" +
                "?Revision=$turboRevision&FilePath=fabric%2Fextras%2Fgsv-v5%2Fs2Gv5turbo.pth",
            source.url) + source.mirrors)
        else -> error("Unsupported LoRA architecture: $architecture")
    }
    val directory = File(root, ".gpt-packages/lora-base/$directoryName")
    val target = File(directory, filename)
    context.checkCancelled()
    if (target.isFile && target.length() == source.bytes) return target
    val partial = File(directory, "$filename.part")
    try {
        for ((index, url) in urls.withIndex()) {
            try {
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
