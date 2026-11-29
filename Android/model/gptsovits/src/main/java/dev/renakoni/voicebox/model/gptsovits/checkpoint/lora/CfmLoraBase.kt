package dev.renakoni.voicebox.model.gptsovits.checkpoint.lora

import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.core.downloadModelFile
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.model.gptsovits.OfficialModelCatalog
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Both installers use the raw checkpoint pinned in the official catalog. */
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
    val legacyDirectory = if (architecture == "v4") "v4" else turboRevision
    val legacy = File(root, ".gpt-packages/lora-base/$legacyDirectory/${officialBase.name}")
    if (legacy.isFile && legacy.length() == source.bytes) return legacy

    val mirrors = if (architecture == "v5turbo") listOf(
        "https://modelscope.cn/api/v1/models/Kara251/kara-gsv-model/repo" +
            "?Revision=$turboRevision&FilePath=fabric%2Fextras%2Fgsv-v5%2Fs2Gv5turbo.pth"
    ) else emptyList()
    val partial = File(officialBase.parentFile, ".${officialBase.name}.download")
    try {
        progress(UiText("downloading_lora_base", 0), 0)
        downloadModelFile(source, partial, context::checkCancelled, mirrors + source.url + source.mirrors) { percent ->
            progress(UiText("downloading_lora_base", percent), percent)
        }
        context.checkCancelled()
        Files.move(partial.toPath(), officialBase.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return officialBase
    } finally { partial.delete() }
}
