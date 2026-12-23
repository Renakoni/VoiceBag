package dev.renakoni.voicebox

import android.app.Application
import android.content.Context
import android.os.Bundle
import dev.renakoni.voicebox.bridge.CharacterModel
import dev.renakoni.voicebox.bridge.ModelRef
import dev.renakoni.voicebox.bridge.ReferenceInput
import dev.renakoni.voicebox.core.BackendRegistry
import dev.renakoni.voicebox.core.BridgePackages
import dev.renakoni.voicebox.core.InstalledBackend
import dev.renakoni.voicebox.core.i18n.UiLanguageContext
import java.io.File

internal val ModelRef.requiresPairedReference: Boolean get() = backendId == "voxcpm15" || backendId == "omnivoice"

internal fun String.currentModelName(): String = when (this) {
    "Fun-CosyVoice3-0.5B", "Fun-CosyVoice3-0.5B Q4" -> "CosyVoice3-0.5B"
    "Qwen3-TTS-0.6B Q4" -> "Qwen3-TTS-0.6B"
    else -> this
}

class VoiceBoxApplication : Application() {
    val bridgePackages by lazy { BridgePackages(this) }
    internal val sharedRuntime by lazy { SharedRuntimePackage(this) }
    internal val mingModelPackage by lazy { MingModelPackage(this) }
    internal val qwenModelPackage by lazy { QwenModelPackage(this) }
    val backends by lazy {
        val settings = AppSettingsRepository(this)
        BackendRegistry(bridgePackages.packages.map { archive ->
            val externalNpuRuntime = if (archive.spec.id in setOf("gptsovits", "voxcpm15", "cosyvoice", "ming", "omnivoice", "indextts")) File(filesDir, "QualcommRuntime") else null
            InstalledBackend(this, archive, externalNpuRuntime) {
                val accelerationMode = settings.accelerationMode
                Bundle().apply {
                    putInt("t2sThreads", settings.t2sCpuThreads)
                    putInt("vocoderThreads", settings.vocoderCpuThreads)
                    putBoolean("allowGpu", accelerationMode != AppSettingsRepository.AccelerationMode.OFF)
                    putBoolean("allowNpu", accelerationMode == AppSettingsRepository.AccelerationMode.GPU_NPU)
                }
            }
        })
    }

    // The app also requires references when an older OmniVoice bridge is installed.
    internal fun referenceInput(model: CharacterModel): ReferenceInput =
        if (model.ref.backendId == "omnivoice") ReferenceInput.REQUIRED else backends.provider(model).referenceInput(model)

    internal fun installedVoiceModels(providers: List<InstalledBackend>, mingWeightsInstalled: Boolean? = null,
        qwenWeightsInstalled: Boolean? = null): List<CharacterModel> =
        providers.flatMap { provider ->
            if (provider.id == MingModelPackage.BACKEND) {
                if (mingWeightsInstalled ?: mingModelPackage.officialPack().installed) provider.discoverCharacterModels()
                else emptyList()
            } else if (provider.id == QwenModelPackage.BACKEND) {
                val officialInstalled = qwenWeightsInstalled ?: qwenModelPackage.pack(QwenModelPackage.TALKER) {}.installed
                if (officialInstalled) provider.discoverCharacterModels() else {
                    val official = provider.officialVoices().singleOrNull()?.ref ?: return@flatMap emptyList()
                    provider.discoverCharacterModels().filterNot { it.ref == official }
                }
            } else provider.discoverCharacterModels().filter { provider.inspect(it).isComplete }
        }.map { model ->
            val name = model.displayName.currentModelName()
            if (name == model.displayName) model else model.copy(displayName = name)
        }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(UiLanguageContext(base))
}
