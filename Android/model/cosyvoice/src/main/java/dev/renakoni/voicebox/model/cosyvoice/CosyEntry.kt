package dev.renakoni.voicebox.model.cosyvoice

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import dev.renakoni.voicebox.bridge.*
import dev.renakoni.voicebox.core.i18n.UiText
import java.io.File

class CosyEntry : BackendEntry {
    override fun open(context: Context, directory: File, work: File, settings: Bundle): BackendProvider =
        CosyProvider(context, directory, work, settings.getBoolean("allowNpu"), settings.getInt("t2sThreads"))
}

private class CosyProvider(private val context: Context, private val directory: File, private val work: File,
    private val allowNpu: Boolean, private val cpuThreads: Int) : BackendProvider, VoiceLibrary, SynthesisSettingsProvider,
    BufferedStreamingSynthesisProvider, OfficialVoicePackageProvider {
    override val id = "cosyvoice"
    private val resources = CosyResources(context)
    private val base = CharacterModel(ModelRef(id, "Q4", "cosyvoice3-0.5b-base"),
        "Fun-CosyVoice3-0.5B Q4", "cosyvoice/weights")
    private val example = CharacterModel(ModelRef(id, "reference", "cosyvoice3-reference"),
        UiText("cosyvoice_official_voice").resolve(context.resources), "cosyvoice/reference")
    private val official = OfficialVoice(example.ref, example.displayName, "")
    private val gpu by lazy {
        runCatching {
            CosyNative.load(directory)
            CosyNative.hasOpenCl()
        }.onFailure { Log.w("CosyVoiceWorker", "OpenCL probe failed", it) }.getOrDefault(false)
    }
    private val htp get() = Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL.equals("SM8650", ignoreCase = true)

    override val capabilities = BackendCapabilities(listOf("auto", "zh", "en", "ja", "ko", "de", "es", "fr", "it", "ru"), emptySet())
    override val supportsWarmup = false
    override val requiresOutputLanguage = false
    override val synthesisSettingsLayout: SynthesisSettingsLayout? = null
    override val streamSampleRate = 24000
    override val streamPrebufferFragments = 2
    override fun usesOutputLanguage(options: Map<String, String>) = false
    override fun referenceInput(model: CharacterModel) = if (model.ref == example.ref) ReferenceInput.NONE else ReferenceInput.REQUIRED
    override fun discoverCharacterModels() = listOf(base, example)
    override fun inspect(model: CharacterModel) = ModelInspectionResult(resources.missing(model.ref == example.ref))
    override fun findReferenceExample(model: CharacterModel) = if (model.ref == example.ref) resources.example() else null
    override fun supportsAuxiliaryReferences(model: CharacterModel) = false
    override fun executionModes() = if (gpu) ExecutionBackend.entries.toSet() else setOf(ExecutionBackend.CPU)
    override fun accelerationInfo() = AccelerationInfo(device = "Hexagon v75", available = gpu && htp)
    override fun createRuntime(execution: ExecutionBackend) =
        CosyRuntime(context, directory, work, resources, example.ref, execution, allowNpu && htp, cpuThreads)

    override fun validateOptions(options: Map<String, String>): Map<String, String> {
        require(options.isEmpty()) { "CosyVoice does not accept synthesis options" }
        return options
    }

    override fun recoverInstallations() = Unit
    override fun officialVoices() = listOf(official)
    override fun officialVoicePack(ref: ModelRef) = if (ref == official.ref) resources.officialPack() else null
    override fun variantLabel(variant: String) = "cosyvoice_q4"
    override fun resourcePacks(cancel: () -> Unit): List<ResourcePack> {
        cancel()
        return listOf(resources.encoderPack())
    }
    override fun resourceHint(variant: String) = null
    override val controls: List<OptionControl> = emptyList()
    override fun studioOptions(values: Map<String, String>) = validateOptions(values)

    override fun perform(action: LibraryAction, arguments: Bundle, context: GenerationContext,
        progress: (String, Int?) -> Unit): Bundle {
        when (action) {
            LibraryAction.DOWNLOAD_VOICE -> {
                require(arguments.getString("model") == official.id && arguments.getString("variant") == official.ref.variant)
                resources.installVoice(context::checkCancelled, progress)
            }
            LibraryAction.INSTALL_RESOURCES -> arguments.getString("pack")?.let { pack ->
                require(pack == "encoders")
                resources.installEncoders(context::checkCancelled, progress)
            }
            LibraryAction.REMOVE_RESOURCES -> when (arguments.getString("pack")) {
                "official" -> resources.removeVoice()
                "encoders" -> resources.removeEncoders()
                else -> error("Unknown CosyVoice resource pack")
            }
            else -> error("Unsupported CosyVoice library action: $action")
        }
        return Bundle()
    }
}
