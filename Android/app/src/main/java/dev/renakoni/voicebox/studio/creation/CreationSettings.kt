package dev.renakoni.voicebox.studio.creation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.renakoni.voicebox.bridge.ModelRef
import dev.renakoni.voicebox.bridge.SynthesisVoicePreset
import dev.renakoni.voicebox.core.BackendRegistry
import dev.renakoni.voicebox.currentModelName
import dev.renakoni.voicebox.studio.StudioStore

/** Session choices and persisted settings for the currently selected model. */
internal class CreationSettings(
    private val store: StudioStore,
    private val backends: BackendRegistry,
    private val selectedModel: () -> ModelRef?,
    private val languagesFor: (ModelRef) -> List<String>,
    val hasAuxiliaryReference: () -> Boolean,
    private val canEdit: () -> Boolean,
    private val onChange: (clearError: Boolean) -> Unit,
) {
    private val provider get() = selectedModel()?.let { backends.provider(it.backendId) }
    val model get() = creationModel(provider)
    val backendId get() = selectedModel()?.backendId
    val backendDisplayName get() = provider?.displayName?.currentModelName()

    private var languagesByBackend by mutableStateOf(backends.providers.associate { it.id to store.outputLanguage(it.id) })
    private var optionsByBackend by mutableStateOf(backends.providers.associate { it.id to store.options(it.id) })
    private var presetsByModel by mutableStateOf(emptyMap<ModelRef, List<SynthesisVoicePreset>>())
    private var presetSelections by mutableStateOf(emptyMap<ModelRef, String?>())
    private var preferStreaming by mutableStateOf(false)

    val hasModel get() = selectedModel() != null
    val languages get() = selectedModel()?.let(languagesFor).orEmpty()
    private val automaticLanguage get() = model.automaticOutputLanguage
        ?: (if ("auto" in languages) "auto" else "").takeIf { provider?.requiresOutputLanguage == false }
    val outputLanguage: String get() {
        val ref = selectedModel() ?: return ""
        val automatic = automaticLanguage
        return languagesByBackend[ref.backendId]?.takeIf { it == automatic || it in languages }
            ?: automatic ?: languages.firstOrNull().orEmpty()
    }
    val usesOutputLanguage get() = provider?.usesOutputLanguage(options) ?: true
    val usesEmotionVector get() = model == IndexCreation && optionsByBackend[backendId]?.get("use_emo_vector") == "true"
    val sampleLanguage get() = if (usesOutputLanguage) outputLanguage.ifBlank { preset?.language.orEmpty() } else ""
    private val allControls get() = provider?.controls.orEmpty()
    private fun hiddenOptions(streaming: Boolean) = model.hiddenOptions(selectedModel()?.variant, allControls, streaming)
    private val hiddenOptions get() = hiddenOptions(streaming)
    val optionControls get() = hiddenOptions.let { hidden -> allControls.filterNot { it.name in hidden } }
    val presets get() = presetsFor(selectedModel())
    fun presetsFor(ref: ModelRef?) = presetsByModel[ref].orEmpty()
    val preset get() = presets.firstOrNull { it.id == presetSelections[selectedModel()] }
    val options get() = editableOptions(hiddenOptions)
    private fun editableOptions(hidden: Set<String>) =
        model.editableOptions(optionsByBackend[selectedModel()?.backendId].orEmpty() - hidden, preset)
    val supportsStreaming get() = provider?.supportsStreaming == true
    val streaming get() = supportsStreaming && preferStreaming
    val parameterGuideConditions: Set<String> get() = buildSet {
        if (optionControls.any { it.name == "samplingSteps" }) add("sampling_steps")
        if (preset == null) add("custom_voice") else add("official_preset")
        if (usesOutputLanguage) add("output_language")
        val duration = options["duration"].orEmpty()
        val fixedDuration = backendId == "omnivoice" && duration.isNotBlank() && optionError("duration", duration) == null
        if (optionControls.any { it.name == "speed" } && !fixedDuration) add("speed")
    }

    fun requestOptions() = provider?.studioOptions(optionValues()).orEmpty()

    fun optionError(name: String, value: String): String? = try {
        provider?.validateOptions(mapOf(name to value))
        null
    } catch (error: IllegalArgumentException) {
        error.message
    }

    fun defaultOptions(): Map<String, String> {
        val backend = provider ?: return emptyMap()
        val values = model.requestOptions(editableOptions(hiddenOptions(streaming = false)), preset)
        // UI defaults from model-specific controls are validated when the API submits a request.
        return if (backend.synthesisSettingsLayout != null) values else backend.studioOptions(values)
    }

    private fun optionValues() = model.requestOptions(options, preset)

    fun updatePresets(presets: Map<ModelRef, List<SynthesisVoicePreset>>) {
        presetsByModel = presets
        presetSelections = presets.keys.associateWith(store::voicePreset)
    }

    fun changePreset(id: String?) {
        val ref = selectedModel() ?: return
        if (!canEdit() || id != null && presets.none { it.id == id }) return
        if (savePreset(ref, id)) onChange(true)
    }

    fun selectReference(ref: ModelRef) { savePreset(ref, null) }

    private fun savePreset(ref: ModelRef, id: String?): Boolean {
        if (presetSelections[ref] == id) return false
        store.saveVoicePreset(ref, id)
        presetSelections = presetSelections + (ref to id)
        return true
    }

    fun changeLanguage(language: String) {
        val ref = selectedModel() ?: return
        if (!canEdit() || language == outputLanguage ||
            language !in languages && language != automaticLanguage) return
        saveLanguage(ref.backendId, language)
        onChange(true)
    }

    private fun saveLanguage(backendId: String, language: String) {
        store.saveLanguage(backendId, language)
        languagesByBackend = languagesByBackend + (backendId to language)
    }

    fun changeOptions(value: Map<String, String>) {
        if (!canEdit()) return
        if (saveOptions(value)) onChange(false)
    }

    fun resetOptionsAndLanguage() {
        val ref = selectedModel() ?: return
        val automatic = automaticLanguage ?: return
        if (!canEdit()) return
        if (outputLanguage != automatic) saveLanguage(ref.backendId, automatic)
        saveOptions(emptyMap())
        onChange(true)
    }

    private fun saveOptions(value: Map<String, String>): Boolean {
        val backend = provider ?: return false
        val previous = optionsByBackend[backend.id].orEmpty()
        val hidden = hiddenOptions
        val saved = model.saveOptions(previous - hidden, value - hidden, preset) + previous.filterKeys { it in hidden }
        if (saved == previous) return false
        store.saveOptions(backend.id, saved)
        optionsByBackend = optionsByBackend + (backend.id to saved)
        return true
    }

    fun changeStreaming(enabled: Boolean) {
        if (canEdit() && supportsStreaming) preferStreaming = enabled
    }
}
