package dev.renakoni.voicebox.studio.creation.ming

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.studio.creation.ChoiceChips
import dev.renakoni.voicebox.studio.creation.ControlLabel
import dev.renakoni.voicebox.studio.creation.SeedSynthesisSettings
import dev.renakoni.voicebox.studio.creation.SegmentedChoice
import dev.renakoni.voicebox.studio.creation.SheetSection
import dev.renakoni.voicebox.studio.creation.SynthesisInstructionField
import dev.renakoni.voicebox.studio.languageName

private const val DefaultMingSeed = 1234
private val FieldShape = RoundedCornerShape(12.dp)

@Composable
internal fun MingSynthesisSettings(options: Map<String, String>, presetActive: Boolean, outputLanguage: String,
    languages: List<String>, onLanguageChange: (String) -> Unit, onChange: (Map<String, String>) -> Unit) {
    val resources = LocalResources.current
    val speed = options["speed"]
    val pitch = options["pitch"]
    val volume = options["volume"]
    val emotion = options["emotion"]
    val dialect = options["dialect"]
    val instruction = options["instruction"]
    val basic = setOf("speed", "pitch", "volume")
    val instructionFields = setOf("instruction", "use_reference")
    val controlFields = basic + instructionFields + setOf("emotion", "dialect")
    val hasBasic = basic.any { it in options }

    fun labels(vararg choices: Pair<String, Int>) = choices.map { (key, label) -> key to resources.getString(label) }

    // Speed, pitch and volume combine; emotion, dialect and instruction each replace every other control.
    fun select(key: String, value: String?) {
        val group = if (key in basic) basic else setOf(key)
        onChange(if (value != null) (options - (controlFields - group)) + (key to value) else options - key)
    }
    // Tapping the active choice again clears it back to "unspecified".
    fun toggle(key: String, current: String?) = { chosen: String -> select(key, chosen.takeUnless { it == current }) }

    SeedSynthesisSettings(options, DefaultMingSeed, onChange)

    if (!presetActive) {
        SheetSection(stringResource(R.string.ming_voice_shaping), stringResource(R.string.ming_controls_exclusive)) {
            val levels = labels("low" to R.string.ming_pitch_low, "medium" to R.string.ming_pitch_medium, "high" to R.string.ming_pitch_high)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ControlLabel(stringResource(R.string.speech_speed))
                SegmentedChoice(labels("slow" to R.string.ming_speed_slow, "normal" to R.string.ming_speed_normal,
                    "fast" to R.string.ming_speed_fast), speed, onSelect = toggle("speed", speed))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ControlLabel(stringResource(R.string.ming_pitch))
                SegmentedChoice(levels, pitch, onSelect = toggle("pitch", pitch))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ControlLabel(stringResource(R.string.ming_volume))
                SegmentedChoice(levels, volume, onSelect = toggle("volume", volume))
            }
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ControlLabel(stringResource(R.string.ming_emotion))
                ChoiceChips(labels("neutral" to R.string.ming_emotion_neutral, "happy" to R.string.ming_emotion_happy,
                    "sad" to R.string.ming_emotion_sad, "angry" to R.string.ming_emotion_angry,
                    "fearful" to R.string.ming_emotion_fearful, "disgusted" to R.string.ming_emotion_disgusted,
                    "surprised" to R.string.ming_emotion_surprised), emotion, onSelect = toggle("emotion", emotion))
            }
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ControlLabel(stringResource(R.string.ming_dialect))
                ChoiceChips(labels("cantonese" to R.string.ming_dialect_cantonese, "chuanyu dialect" to R.string.ming_dialect_chuanyu),
                    dialect, onSelect = toggle("dialect", dialect))
            }
        }
        val replaced = when {
            hasBasic -> R.string.ming_basic_controls
            emotion != null -> R.string.ming_emotion
            dialect != null -> R.string.ming_dialect
            else -> null
        }
        InstructionSection(instruction, options["use_reference"] == "true", replaced) { text, withVoice ->
            var next = options - instructionFields
            if (text.isNotBlank()) {
                next = (options - controlFields) + ("instruction" to text)
                if (withVoice) next = next + ("use_reference" to "true")
            }
            onChange(next)
        }
    }

    if (languages.isNotEmpty()) {
        SheetSection(stringResource(R.string.output_language)) {
            val choices = labels("" to R.string.ming_language_from_text) + languages.map { it to languageName(resources, it) }
            SegmentedChoice(choices, outputLanguage, onSelect = onLanguageChange)
        }
    }
}

@Composable
private fun InstructionSection(value: String?, useReference: Boolean, replacesControl: Int?,
    onChange: (String, Boolean) -> Unit) {
    val title = stringResource(R.string.ming_instruction)
    val colors = MaterialTheme.colorScheme
    val caption = if (replacesControl != null) stringResource(R.string.ming_instruction_conflict, stringResource(replacesControl))
        else null
    SheetSection(title, caption) {
        SynthesisInstructionField(value.orEmpty(), title, stringResource(R.string.ming_instruction_hint)) {
            onChange(it, useReference)
        }
        val toggleEnabled = value != null
        Row(Modifier.fillMaxWidth().clip(FieldShape)
            .toggleable(useReference, toggleEnabled, Role.Switch) { onChange(value.orEmpty(), it) }
            .heightIn(min = 56.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.ming_use_reference), style = MaterialTheme.typography.bodyMedium,
                    color = if (toggleEnabled) colors.onSurface else colors.onSurfaceVariant)
                Text(stringResource(R.string.ming_use_reference_hint), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            Switch(useReference, onCheckedChange = null, enabled = toggleEnabled)
        }
    }
}
