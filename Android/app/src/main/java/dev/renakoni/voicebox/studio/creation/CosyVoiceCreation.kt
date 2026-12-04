package dev.renakoni.voicebox.studio.creation

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.bridge.OptionControl

internal object CosyVoiceCreation : CreationModel {
    override fun hiddenOptions(variant: String?, controls: List<OptionControl>, streaming: Boolean) = when {
        controls.isEmpty() -> setOf("speed", "seed", "topK", "topP", "instruction")
        streaming -> setOf("speed")
        else -> emptySet()
    }

    @Composable
    override fun Toolbar(settings: CreationSettings, enabled: Boolean) = StreamingToolbarMenu(settings, enabled)

    @Composable
    override fun Panels(settings: CreationSettings, enabled: Boolean) {
        val controls = settings.optionControls
        if (controls.isEmpty()) return
        val options = settings.options
        val instruction = options["instruction"].orEmpty()
        val resources = LocalResources.current
        val defaultSeed = 1986
        val seedChanged = options["seed"]?.toIntOrNull()?.let { it != defaultSeed } == true
        val changed = numericOverrides(controls, options) + listOf(seedChanged, instruction.isNotBlank()).count { it }
        val summary = if (changed > 0) resources.getString(R.string.settings_adjusted, changed) else null
        AdvancedSettingsPanel(settings, summary, enabled, onReset = { settings.changeOptions(emptyMap()) }) {
            SheetSection(resources.getString(R.string.settings_synthesis)) {
                NumericSynthesisSettings(controls, options, settings::changeOptions)
            }
            SeedSynthesisSettings(options, defaultSeed, settings::changeOptions)
            val title = resources.getString(R.string.cosyvoice_instruction)
            SheetSection(title) {
                SynthesisInstructionField(instruction, title, resources.getString(R.string.cosyvoice_instruction_hint)) {
                    settings.changeOptions(if (it.isEmpty()) options - "instruction" else options + ("instruction" to it))
                }
            }
        }
    }
}
