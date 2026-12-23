package dev.renakoni.voicebox.model.indextts

import android.content.Context
import android.os.Bundle
import android.util.Log
import dev.renakoni.voicebox.bridge.*
import dev.renakoni.voicebox.core.LanguageTags
import dev.renakoni.voicebox.core.ReferenceLanguage
import java.io.File

class IndexEntry : BackendEntry {
    override fun open(context: Context, directory: File, work: File, settings: Bundle): BackendProvider =
        IndexProvider(context, directory, work, settings)
}

internal const val SAMPLE_RATE = 22050

internal fun indexLanguage(tag: String, text: String): String? {
    val language = LanguageTags.normalize(tag).ifBlank { "auto" }
    if (language == "auto" && text.any { it in '\u0600'..'\u06ff' }) return "ar"
    return when (ReferenceLanguage.resolve(language, text)) {
        "chinese" -> "zh"
        "english" -> "en"
        "japanese" -> "ja"
        "es", "spanish" -> "es"
        "ar", "arabic" -> "ar"
        else -> null
    }
}

private class IndexProvider(private val context: Context, private val directory: File, private val work: File,
    private val settings: Bundle) : BackendProvider, VoiceLibrary, SynthesisSettingsProvider,
    BufferedStreamingSynthesisProvider, OfficialVoicePackageProvider {
    override val id = "indextts"
    private val resources = IndexResources(context)
    private val model = CharacterModel(ModelRef(id, "2.5", "indextts-2.5"), "IndexTTS-2.5",
        resources.weights.relativeTo(context.noBackupFilesDir).path, maxAuxiliaryReferences = 1)
    private val gpu by lazy {
        runCatching {
            IndexNative.load(directory, openCl = true)
            IndexNative.hasOpenCl()
        }.onFailure { Log.w("IndexTTS", "OpenCL probe failed", it) }.getOrDefault(false)
    }

    override val capabilities = BackendCapabilities(listOf("auto", "zh", "en", "ja", "es", "ar"), emptySet())
    override val supportsWarmup = false
    override val streamSampleRate = SAMPLE_RATE
    override val streamPrebufferFragments = 2
    override val synthesisSettingsLayout = SynthesisSettingsLayout.INDEXTTS
    override val requiresOutputLanguage = false
    override fun languageError(language: String, text: String) =
        if (indexLanguage(language, text) == null) "indextts_language_unsupported" else null
    override fun referenceInput(model: CharacterModel) = ReferenceInput.AUDIO_ONLY
    override fun supportsAuxiliaryReferences(model: CharacterModel) = model.maxAuxiliaryReferences > 0
    override fun discoverCharacterModels() = listOf(model)
    override fun inspect(model: CharacterModel) = ModelInspectionResult(resources.missing())
    override fun findReferenceExample(model: CharacterModel): ReferenceExample? = null
    override fun executionModes() = if (gpu) ExecutionBackend.entries.toSet() else setOf(ExecutionBackend.CPU)
    override fun accelerationInfo() = with(resources.htp) { AccelerationInfo(if (arch > 0) "Hexagon v$arch" else "", available) }
    override fun createRuntime(execution: ExecutionBackend) = IndexRuntime(context, directory, work, resources,
        execution, settings.getBoolean("allowNpu"), settings.getInt("t2sThreads"), settings.getInt("vocoderThreads"))

    override val controls = IndexSynthesisOptions.controls
    override fun validateOptions(options: Map<String, String>): Map<String, String> {
        IndexSynthesisOptions(options)
        return options
    }
    override fun studioOptions(values: Map<String, String>) = validateOptions(values)
    override fun recoverInstallations() = Unit
    override fun officialVoices() = listOf(OfficialVoice(model.ref, model.displayName, ""))
    override fun officialVoicePack(ref: ModelRef) = if (ref == model.ref) resources.voicePack() else null
    override fun variantLabel(variant: String) = "indextts_voice"
    override fun resourceHint(variant: String) = null
    override fun resourcePacks(cancel: () -> Unit): List<ResourcePack> {
        cancel()
        return listOf(resources.encoderPack())
    }

    override fun perform(action: LibraryAction, arguments: Bundle, context: GenerationContext,
        progress: (String, Int?) -> Unit): Bundle {
        when (action) {
            LibraryAction.DOWNLOAD_VOICE -> {
                require(arguments.getString("model") == model.id && arguments.getString("variant") == model.ref.variant)
                resources.installVoice(context::checkCancelled, progress)
            }
            LibraryAction.INSTALL_RESOURCES -> when (arguments.getString("pack")) {
                "encoders", null -> resources.installEncoders(context::checkCancelled, progress)
                else -> error("Unknown IndexTTS resource pack")
            }
            LibraryAction.REMOVE_RESOURCES -> when (arguments.getString("pack")) {
                "official" -> resources.removeVoice()
                "encoders" -> resources.removeEncoders()
                else -> error("Unknown IndexTTS resource pack")
            }
            else -> error("Unsupported IndexTTS action: $action")
        }
        return Bundle()
    }
}
