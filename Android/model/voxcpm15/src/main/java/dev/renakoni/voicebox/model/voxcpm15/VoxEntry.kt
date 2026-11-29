package dev.renakoni.voicebox.model.voxcpm15

import android.content.Context
import android.os.Bundle
import dev.renakoni.voicebox.bridge.*
import dev.renakoni.voicebox.core.DeviceFacts
import java.io.File

class VoxEntry : BackendEntry {
    override fun open(context: Context, directory: File, work: File, settings: Bundle): BackendProvider =
        VoxProvider(context, directory, work, settings.getBoolean("allowNpu"))
}

private class VoxProvider(private val context: Context, private val directory: File, private val work: File,
    private val allowNpu: Boolean) : BackendProvider, StreamingSynthesisProvider, SynthesisSettingsProvider {
    override val id = "voxcpm15"
    private val model = CharacterModel(ModelRef(id, "Q8_0", "default"), "VoxCPM 1.5", "models")
    private val modelFiles = listOf("q8-vae-f16.gguf", "decoder.bin", "audio.cl", "prompt.f32", "prompt_text.txt",
        "flow/velocity.onnx", "flow/time.f32", "flow/dt.f32")
    override val capabilities = BackendCapabilities(listOf("auto", "zh", "en"), emptySet())
    override val supportsWarmup = true
    override val requiresOutputLanguage = false
    override val synthesisSettingsLayout = null
    override fun referenceInput(model: CharacterModel) = ReferenceInput.NONE
    override fun discoverCharacterModels() = listOf(model)
    override fun inspect(model: CharacterModel) = ModelInspectionResult(
        modelFiles.filterNot { File(directory, "${model.relativeModelDirectory}/$it").isFile })
    override fun findReferenceExample(model: CharacterModel): ReferenceExample? = null
    override fun supportsAuxiliaryReferences(model: CharacterModel) = false
    override fun validateOptions(options: Map<String, String>): Map<String, String> {
        require(options.isEmpty()) { "VoxCPM 1.5 uses the default synthesis settings" }
        return options
    }

    override fun executionModes(): Set<ExecutionBackend> {
        VoxNative.load(directory)
        return if (VoxNative.hasAdreno()) ExecutionBackend.entries.toSet() else setOf(ExecutionBackend.CPU)
    }

    override fun accelerationInfo() = AccelerationInfo(available = DeviceFacts.hexagonArch == 75)
    override fun createRuntime(execution: ExecutionBackend): BackendRuntime =
        VoxRuntime(context, directory, work, execution, execution == ExecutionBackend.WEBGPU && allowNpu)
}
