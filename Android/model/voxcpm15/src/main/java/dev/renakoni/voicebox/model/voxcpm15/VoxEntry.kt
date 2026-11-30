package dev.renakoni.voicebox.model.voxcpm15

import android.content.Context
import android.os.Bundle
import dev.renakoni.voicebox.bridge.*
import java.io.File

class VoxEntry : BackendEntry {
    override fun open(context: Context, directory: File, work: File, settings: Bundle): BackendProvider =
        VoxProvider(context, directory, work, settings.getBoolean("allowNpu"))
}

private class VoxProvider(private val context: Context, private val directory: File, private val work: File,
    private val allowNpu: Boolean) : BackendProvider, StreamingSynthesisProvider, SynthesisSettingsProvider, VoiceLibrary {
    override val id = "voxcpm15"
    private val resources = VoxResources(context)
    private val model = CharacterModel(ModelRef(id, "Q8_0", "default"), "VoxCPM 1.5", "voxcpm15-models/official")
    override val capabilities = BackendCapabilities(listOf("auto", "zh", "en"), emptySet())
    override val supportsWarmup = true
    override val requiresOutputLanguage = false
    override val synthesisSettingsLayout = null
    override fun usesOutputLanguage(options: Map<String, String>) = false
    override fun referenceInput(model: CharacterModel) = ReferenceInput.OPTIONAL
    override fun discoverCharacterModels() = listOf(model)
    override fun inspect(model: CharacterModel) = ModelInspectionResult(resources.missingOfficialFiles)
    override fun findReferenceExample(model: CharacterModel): ReferenceExample? = null
    override fun supportsAuxiliaryReferences(model: CharacterModel) = false
    override fun validateOptions(options: Map<String, String>): Map<String, String> {
        VoxSynthesisOptions(options)
        return options
    }

    override fun executionModes(): Set<ExecutionBackend> {
        val kernel = resources.decoderKernel ?: return setOf(ExecutionBackend.CPU)
        VoxNative.load(directory)
        return if (VoxNative.probeGpu(kernel.readText())) ExecutionBackend.entries.toSet() else setOf(ExecutionBackend.CPU)
    }

    override fun accelerationInfo(): AccelerationInfo {
        val qnn = resources.qnn ?: return AccelerationInfo(available = false)
        VoxNative.load(directory)
        return AccelerationInfo(available = VoxNative.probeHtp(qnn.absolutePath, File(directory, "provider-probe.onnx").absolutePath))
    }
    override fun createRuntime(execution: ExecutionBackend): BackendRuntime =
        VoxRuntime(context, directory, work, resources, execution, execution == ExecutionBackend.WEBGPU && allowNpu)

    override fun officialVoices() = listOf(OfficialVoice(model.ref, model.displayName, ""))
    override fun recoverInstallations() = resources.recoverInstallations()
    override fun resourcePacks(cancel: () -> Unit) = resources.packs()
    override fun variantLabel(variant: String) = ""
    override fun resourceHint(variant: String): String? = null
    override val controls: List<OptionControl> by lazy {
        val resources = context.resources
        val app = resources.getResourcePackageName(dev.renakoni.voicebox.core.R.string.voicebox_message_package)
        // The previous test APK can receive bridge updates before it has the CFG label.
        VoxSynthesisOptions.controls.takeIf { resources.getIdentifier("voxcpm_cfg", "string", app) != 0 }.orEmpty()
    }
    override fun studioOptions(values: Map<String, String>) = values

    override fun perform(action: LibraryAction, arguments: Bundle, context: GenerationContext,
        progress: (String, Int?) -> Unit): Bundle {
        when (action) {
            LibraryAction.INSTALL_RESOURCES -> {
                require(arguments.getString("pack") in setOf(null, "basic"))
                resources.installBasic(context, progress)
            }
            LibraryAction.REMOVE_RESOURCES -> resources.remove(requireNotNull(arguments.getString("pack")))
            LibraryAction.DOWNLOAD_VOICE -> {
                require(arguments.getString("model") == model.id && arguments.getString("variant") == model.ref.variant)
                resources.installOfficial(context, progress)
            }
            else -> error("Unsupported VoxCPM library action: $action")
        }
        return Bundle()
    }
}
