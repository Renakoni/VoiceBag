package dev.renakoni.voicebox.studio.creation

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.studio.SettingsSwitch

internal object IndexCreation : CreationModel by DefaultCreation {
    @Composable
    override fun Panels(settings: CreationSettings, enabled: Boolean) {
        val options = settings.options
        val controls = settings.optionControls
        val segment = controls.singleOrNull { it.name == "max_text_tokens_per_segment" } ?: return
        val manual = segment.name in options
        val sampling = options["do_sample"] == "true"
        val vector = settings.usesEmotionVector
        val multiple = (options["num_beams"]?.toIntOrNull() ?: 1) > 1
        val changed = numericOverrides(controls - segment, options) +
            listOf(manual, sampling, vector, options["use_random"] == "true", "seed" in options).count { it }
        val summary = if (changed > 0) stringResource(R.string.settings_adjusted, changed) else null

        AdvancedSettingsPanel(settings, summary, enabled, onReset = { settings.changeOptions(emptyMap()) }) {
            SheetSection(stringResource(R.string.settings_synthesis), stringResource(R.string.indextts_duration_hint)) {
                NumericSynthesisSettings(controls.filter { it.name in setOf("samplingSteps", "duration_factor", "inference_cfg_rate") },
                    options, settings::changeOptions)
            }
            SheetSection(stringResource(R.string.indextts_emotion), stringResource(R.string.indextts_emotion_hint)) {
                SettingsSwitch(stringResource(R.string.indextts_custom_emotion), vector,
                    onChange = { settings.changeOptions(options + ("use_emo_vector" to it.toString())) }, horizontalPadding = 0.dp)
                if (vector || settings.hasAuxiliaryReference()) {
                    NumericSynthesisSettings(controls.filter { it.name == "emo_alpha" || vector && it.name.startsWith("emo_") },
                        options, settings::changeOptions)
                }
                if (vector) {
                    SettingsSwitch(stringResource(R.string.indextts_random_emotion), options["use_random"] == "true",
                        onChange = { settings.changeOptions(options + ("use_random" to it.toString())) }, horizontalPadding = 0.dp)
                }
            }
            SheetSection(stringResource(R.string.indextts_segmentation), stringResource(R.string.indextts_segment_hint)) {
                SettingsSwitch(stringResource(R.string.indextts_manual_segment), manual,
                    onChange = { settings.changeOptions(if (it) options + (segment.name to segment.defaultValue) else options - segment.name) },
                    horizontalPadding = 0.dp)
                NumericSynthesisSettings(controls.filter { it.name == "interval_silence" || it.name == "max_mel_tokens" || manual && it == segment },
                    options, settings::changeOptions)
            }
            SheetSection(stringResource(R.string.indextts_decoding), stringResource(R.string.indextts_beams_hint)) {
                NumericSynthesisSettings(controls.filter {
                    it.name == "repetition_penalty" || it.name == "num_beams" || multiple && it.name == "length_penalty"
                }, options, settings::changeOptions)
                SettingsSwitch(stringResource(R.string.qwen_sampling), sampling,
                    onChange = { settings.changeOptions(options + ("do_sample" to it.toString())) }, horizontalPadding = 0.dp)
                if (sampling) {
                    NumericSynthesisSettings(controls.filter { it.name in setOf("temperature", "top_k", "top_p") },
                        options, settings::changeOptions)
                }
            }
            SeedSynthesisSettings(options, 42, settings::changeOptions)
        }
    }
}
