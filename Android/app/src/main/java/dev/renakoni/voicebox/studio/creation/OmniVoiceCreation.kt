package dev.renakoni.voicebox.studio.creation

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.studio.SettingsSwitch

internal object OmniVoiceCreation : CreationModel by DefaultCreation {
    @Composable
    override fun VoiceExtras(settings: CreationSettings, enabled: Boolean) {
        val options = settings.options
        val instruction = options["instruct"].orEmpty()
        val title = stringResource(R.string.omnivoice_voice_design)
        var open by rememberSaveable { mutableStateOf(false) }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))
        SettingsEntryRow(title, instruction.ifBlank { stringResource(R.string.settings_default) },
            highlighted = instruction.isNotBlank(), enabled = enabled) { open = true }
        LaunchedEffect(enabled) { if (!enabled) open = false }
        if (open && enabled) {
            SettingsSheet(title, canReset = instruction.isNotEmpty(), onReset = { settings.changeOptions(options - "instruct") },
                onDismiss = { open = false }) {
                SheetSection(stringResource(R.string.omnivoice_voice_attributes), stringResource(R.string.omnivoice_instruct_help)) {
                    SynthesisInstructionField(instruction, title, stringResource(R.string.omnivoice_instruct_example)) {
                        settings.changeOptions(if (it.isEmpty()) options - "instruct" else options + ("instruct" to it))
                    }
                    remember(settings, instruction) { settings.optionError("instruct", instruction) }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    @Composable
    override fun Panels(settings: CreationSettings, enabled: Boolean) {
        val options = settings.options
        val controls = settings.optionControls
        val duration = options["duration"].orEmpty()
        val trimSilence = options["postprocess_output"] != "false"
        val changed = numericOverrides(controls, options) + listOf(duration.isNotBlank(), !trimSilence).count { it }
        val summary = if (changed > 0) stringResource(R.string.settings_adjusted, changed) else null
        AdvancedSettingsPanel(settings, summary, enabled, onReset = {
            settings.changeOptions(options.filterKeys { it == "instruct" })
        }) {
            SheetSection(stringResource(R.string.settings_synthesis)) {
                val invalidDuration = remember(settings, duration) { settings.optionError("duration", duration) != null }
                OutlinedTextField(duration, { value ->
                    val seconds = value.replace(',', '.')
                    settings.changeOptions(if (seconds.isEmpty()) options - "duration" else options + ("duration" to seconds))
                }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.omnivoice_duration)) },
                    placeholder = { Text(stringResource(R.string.omnivoice_duration_auto)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = invalidDuration,
                    supportingText = { Text(stringResource(
                        if (invalidDuration) R.string.omnivoice_duration_positive else R.string.omnivoice_duration_hint)) })
                NumericSynthesisSettings(
                    controls.filterNot { it.name == "speed" && duration.isNotBlank() && !invalidDuration },
                    options, settings::changeOptions)
                SettingsSwitch(stringResource(R.string.omnivoice_trim_silence), trimSilence,
                    { settings.changeOptions(if (it) options - "postprocess_output" else options + ("postprocess_output" to "false")) },
                    horizontalPadding = 0.dp)
            }
        }
    }
}
