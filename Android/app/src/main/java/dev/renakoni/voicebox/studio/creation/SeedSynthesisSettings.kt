package dev.renakoni.voicebox.studio.creation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.studio.StudioButton
import dev.renakoni.voicebox.studio.StudioButtonStyle
import kotlin.random.Random

private val SeedFieldShape = RoundedCornerShape(12.dp)

@Composable
internal fun SeedSynthesisSettings(options: Map<String, String>, defaultSeed: Int,
    onChange: (Map<String, String>) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val seed = options["seed"] ?: defaultSeed.toString()
    val seedLabel = stringResource(R.string.ming_seed)
    val seedError = stringResource(R.string.ming_seed_range)
    var seedDraft by remember { mutableStateOf<TextFieldValue?>(null) }
    var seedFocused by remember { mutableStateOf(false) }
    var invalidSeed by remember { mutableStateOf(false) }
    val edge by animateColorAsState(when {
        invalidSeed -> colors.error
        seedFocused -> colors.primary
        else -> colors.outlineVariant.copy(alpha = 0f)
    }, tween(160), label = "seed edge")

    SheetSection(seedLabel, stringResource(R.string.ming_seed_hint)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicTextField(
                value = seedDraft ?: TextFieldValue(seed),
                onValueChange = { edited ->
                    val value = edited.text
                    val number = value.toIntOrNull()
                    invalidSeed = value.isNotEmpty() && (number == null || value.any { it !in '0'..'9' })
                    if (!invalidSeed) {
                        seedDraft = edited
                        val next = if (number == null || number == defaultSeed) options - "seed"
                            else options + ("seed" to number.toString())
                        onChange(next)
                    }
                },
                modifier = Modifier.weight(1f).height(48.dp)
                    .onFocusChanged {
                        val focused = it.isFocused
                        if (focused && !seedFocused) seedDraft = TextFieldValue(seed, selection = TextRange(0, seed.length))
                        seedFocused = focused
                        if (!focused) {
                            seedDraft = null
                            invalidSeed = false
                        }
                    }
                    .semantics {
                        contentDescription = seedLabel
                        if (invalidSeed) error(seedError)
                    },
                singleLine = true,
                textStyle = MaterialTheme.typography.titleMedium.copy(
                    color = colors.onSurface,
                    fontFeatureSettings = "tnum", letterSpacing = .5.sp),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                decorationBox = { input ->
                    Box(Modifier.fillMaxSize().clip(SeedFieldShape).background(colors.surfaceContainerHigh)
                        .border(1.dp, edge, SeedFieldShape).padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart) { input() }
                },
            )
            StudioButton(onClick = {
                focus.clearFocus()
                val next = Random.nextInt(0, 100_000)
                onChange(if (next == defaultSeed) options - "seed" else options + ("seed" to next.toString()))
            }, style = StudioButtonStyle.Secondary, modifier = Modifier.height(48.dp)) {
                Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                Text(stringResource(R.string.ming_seed_shuffle))
            }
        }
        if (invalidSeed) Text(seedError, style = MaterialTheme.typography.bodySmall, color = colors.error)
    }
}
