package dev.renakoni.voicebox.studio

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.BridgeInstallState

internal val BridgeInstallState?.hasUpdate: Boolean
    get() = this == BridgeInstallState.UPDATE_AVAILABLE || this == BridgeInstallState.UPDATE_REQUIRED

internal val ResourcePack.isGptVocoder get() = id == "v4-vocoder" || id == "v5-vocoder"

internal fun List<ResourcePack>.gptVocoderUpdate(): ResourcePack? {
    val vocoders = filter { it.isGptVocoder }
    if (vocoders.size != 2 || vocoders.none { it.installed }) return null
    return vocoders.firstOrNull { !it.installed }
}

/** Persists acknowledgments separately from the highlights shown during a Models visit. */
internal class ModelNotices(context: Context, modelIds: Set<String>) {
    private val preferences = context.getSharedPreferences("model_notices", Context.MODE_PRIVATE)
    private val knownModels = preferences.getStringSet(KNOWN_MODELS, null)?.toSet()
        ?: modelIds.also { save(KNOWN_MODELS, it) }
    private var unseenModels by mutableStateOf(modelIds - knownModels)
    private var highlightedModels by mutableStateOf(emptySet<String>())
    private var seenUpdates by mutableStateOf(preferences.getStringSet(SEEN_UPDATES, null).orEmpty().toSet())
    private var availableUpdates by mutableStateOf(emptyMap<String, Set<String>>())

    val showTabDot get() = unseenModels.isNotEmpty() || highlightedModels.isNotEmpty() ||
        availableUpdates.values.any { updates -> updates.any { it !in seenUpdates } }

    fun isNew(modelId: String) = modelId in unseenModels || modelId in highlightedModels

    fun unreadUpdates(modelId: String) = availableUpdates[modelId].orEmpty() - seenUpdates

    fun replaceAvailableUpdates(updates: Map<String, Set<String>>) {
        availableUpdates = updates
    }

    fun showCatalog() {
        if (unseenModels.isEmpty() || save(KNOWN_MODELS, unseenModels) == null) return
        highlightedModels = unseenModels
        unseenModels = emptySet()
    }

    fun leaveCatalog() {
        highlightedModels = emptySet()
    }

    fun acknowledgeUpdates(updates: Set<String>) {
        if (updates.any { it !in seenUpdates }) {
            save(SEEN_UPDATES, updates)?.let { seenUpdates = it }
        }
    }

    private fun save(key: String, values: Set<String>): Set<String>? {
        val previous = preferences.getStringSet(key, null)
        val saved = previous.orEmpty() + values
        if (saved == previous || preferences.edit().putStringSet(key, saved).commit()) return saved
        preferences.edit { putStringSet(key, previous) }
        return null
    }

    private companion object {
        const val KNOWN_MODELS = "known_models"
        const val SEEN_UPDATES = "seen_updates"
    }
}
