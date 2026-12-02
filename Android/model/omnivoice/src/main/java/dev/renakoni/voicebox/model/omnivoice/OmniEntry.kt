package dev.renakoni.voicebox.model.omnivoice

import android.content.Context
import android.os.Bundle
import dev.renakoni.voicebox.bridge.*
import dev.renakoni.voicebox.core.DeviceFacts
import dev.renakoni.voicebox.core.i18n.UiText
import java.io.File

class OmniEntry : BackendEntry {
    override fun open(context: Context, directory: File, work: File, settings: Bundle): BackendProvider =
        OmniProvider(context, directory, work, settings.getBoolean("allowNpu"))
}

private class OmniProvider(private val context: Context, private val directory: File, private val work: File,
    private val allowNpu: Boolean) : BackendProvider, VoiceLibrary, OfficialVoicePackageProvider, SynthesisSettingsProvider {
    override val id = "omnivoice"
    private val resources = OmniResources(context)
    private val model = CharacterModel(ModelRef(id, "FP16", "default"), "OmniVoice", "omnivoice",
        executionModes = setOf(ExecutionBackend.WEBGPU))
    override val capabilities = BackendCapabilities(listOf("auto", "zh", "en", "ja", "ko", "de", "es", "fr", "it", "ru"), emptySet())
    override val supportsWarmup = false
    override val synthesisSettingsLayout = SynthesisSettingsLayout.entries.firstOrNull { it.name == "OMNIVOICE" }
    override fun referenceInput(model: CharacterModel) = ReferenceInput.OPTIONAL
    override fun discoverCharacterModels() = listOf(model)
    override fun inspect(model: CharacterModel) = ModelInspectionResult(resources.weights.missing)
    override fun findReferenceExample(model: CharacterModel): ReferenceExample? = null
    override fun supportsAuxiliaryReferences(model: CharacterModel) = false
    override fun executionModes(): Set<ExecutionBackend> = try {
        System.load(File(directory, "libQnnGpu.so").absolutePath)
        model.executionModes
    } catch (_: UnsatisfiedLinkError) {
        emptySet()
    }
    override fun accelerationInfo() = AccelerationInfo(device = "Hexagon v75", available =
        DeviceFacts.hexagonArch == 75 && File(resources.shared, "libQnnHtpV75Skel.so").isFile)
    override fun createRuntime(execution: ExecutionBackend): BackendRuntime {
        check(execution == ExecutionBackend.WEBGPU) { "OmniVoice requires QNN GPU acceleration" }
        return OmniRuntime(context, directory, work, resources, allowNpu)
    }

    override fun recoverInstallations() = Unit
    override fun officialVoices() = listOf(OfficialVoice(model.ref, model.displayName, ""))
    override fun officialVoicePack(ref: ModelRef) = if (ref == model.ref) resources.weights.status() else null
    override fun resourcePacks(cancel: () -> Unit): List<ResourcePack> {
        cancel()
        return listOf(resources.encoders.status())
    }
    override fun variantLabel(variant: String) = ""
    override fun resourceHint(variant: String): String? = null
    override val controls: List<OptionControl> by lazy {
        val resources = context.resources
        val host = resources.getResourcePackageName(dev.renakoni.voicebox.core.R.string.voicebox_message_package)
        OmniSynthesisOptions.controls.filter { resources.getIdentifier(it.label, "string", host) != 0 }
    }
    override fun studioOptions(values: Map<String, String>) = validateOptions(values)
    override fun validateOptions(options: Map<String, String>): Map<String, String> {
        OmniSynthesisOptions(options)
        return options
    }

    override fun perform(action: LibraryAction, arguments: Bundle, context: GenerationContext,
        progress: (String, Int?) -> Unit): Bundle {
        val pack = when (action) {
            LibraryAction.DOWNLOAD_VOICE -> {
                require(arguments.getString("model") == model.id && arguments.getString("variant") == model.ref.variant)
                resources.weights
            }
            LibraryAction.INSTALL_RESOURCES -> {
                require(arguments.getString("pack") in setOf(null, "encoders"))
                resources.encoders
            }
            LibraryAction.REMOVE_RESOURCES -> {
                when (arguments.getString("pack")) {
                    "official" -> resources.weights.remove()
                    "encoders" -> resources.encoders.remove()
                    else -> error("Unknown OmniVoice package")
                }
                return Bundle()
            }
            else -> error("Unsupported OmniVoice library action: $action")
        }
        val title = UiText(pack.title).resolve(this.context.resources)
        pack.install(context) { progress(title, it) }
        return Bundle()
    }
}
