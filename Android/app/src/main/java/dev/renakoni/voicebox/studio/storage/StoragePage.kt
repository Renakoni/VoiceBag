package dev.renakoni.voicebox.studio.storage

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.VoiceBoxBackendService
import dev.renakoni.voicebox.studio.formatStorageSize
import dev.renakoni.voicebox.studio.StudioViewModel
import kotlinx.coroutines.CancellationException

@Composable
internal fun StoragePage(vm: StudioViewModel, back: () -> Unit, openVoices: () -> Unit) {
    var snapshot by remember { mutableStateOf<StorageSnapshot?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var measuring by remember { mutableStateOf(true) }
    var expanded by rememberSaveable { mutableStateOf<StorageGroup?>(null) }
    var review by remember { mutableStateOf<StorageItem?>(null) }
    val occupied = vm.busy || vm.fileBusy || vm.loading || vm.community.downloads.activeId != null
    LaunchedEffect(occupied, vm.connected, vm.storageRevision, retry) {
        if (!occupied || snapshot == null) {
            measuring = true
            failed = false
            try {
                snapshot = vm.measureStorage()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("Storage", "Could not measure managed files", error)
                failed = true
            } finally { measuring = false }
        }
    }
    val enabled = !occupied && vm.connected && !measuring && !failed
    val data = snapshot
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back_settings)) }
            Text(stringResource(R.string.storage_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        if (measuring) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed) {
            Text(stringResource(R.string.storage_scan_failed), Modifier.padding(horizontal = 20.dp))
            TextButton({ retry++ }, Modifier.padding(start = 12.dp)) { Text(stringResource(R.string.update_retry)) }
        }
        if (data != null) {
            val groups = remember(data) { data.items.groupBy { it.group } }
            val cacheBytes = data.cache.sumOf { it.bytes }
            val colors = MaterialTheme.colorScheme
            val accents = listOf(colors.primary, colors.tertiary, colors.secondary, colors.primaryContainer,
                colors.tertiaryContainer, colors.secondaryContainer, colors.outline)
            LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
                item {
                    Text(stringResource(R.string.storage_total), style = MaterialTheme.typography.labelLarge)
                    Text(formatStorageSize(data.total), style = MaterialTheme.typography.headlineMedium)
                    if (data.total > 0) Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(10.dp).clip(CircleShape)) {
                        StorageGroup.entries.forEach { group ->
                            val bytes = groups[group].orEmpty().sumOf { it.bytes }
                            if (bytes > 0) Spacer(Modifier.weight((bytes.toDouble() / data.total).toFloat())
                                .fillMaxHeight().background(accents[group.ordinal]))
                        }
                    }
                    val summary = data.items.firstOrNull { it.group == StorageGroup.MODELS || it.group == StorageGroup.SHARED ||
                        (it.group == StorageGroup.BRIDGES && it.action is StorageAction.Pack) }
                    if (summary != null) Text(stringResource(R.string.storage_largest, summary.name, formatStorageSize(summary.bytes)),
                        Modifier.clickable { expanded = summary.group }.padding(vertical = 6.dp),
                        style = MaterialTheme.typography.bodyMedium)
                    val clear = stringResource(R.string.storage_clear)
                    OutlinedButton(onClick = {
                        review = StorageItem(StorageGroup.CACHE, clear, "", cacheBytes, data.cache.flatMap { it.contents }, StorageAction.Files)
                    }, enabled = enabled && cacheBytes > 0, modifier = Modifier.padding(vertical = 8.dp)) {
                        Text(stringResource(R.string.storage_clear_size, formatStorageSize(cacheBytes)))
                    }
                }
                for (group in StorageGroup.entries) {
                    val rows = groups[group].orEmpty()
                    val audio = group == StorageGroup.AUDIO
                    val open = expanded == group && rows.isNotEmpty() && !audio
                    item(key = group.name) {
                        HorizontalDivider()
                        val state = stringResource(if (open) R.string.storage_expanded_state else R.string.storage_collapsed)
                        val action = if (rows.isEmpty()) Modifier else Modifier.clickable(role = Role.Button) {
                            if (audio) review = rows.single() else expanded = if (open) null else group
                        }.semantics { if (!audio) stateDescription = state }
                        Row(Modifier.fillMaxWidth().then(action).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Spacer(Modifier.size(9.dp).background(accents[group.ordinal], CircleShape))
                            Text(stringResource(group.title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Text(formatStorageSize(rows.sumOf { it.bytes }), style = MaterialTheme.typography.bodyMedium)
                            when {
                                rows.isEmpty() -> Spacer(Modifier.size(20.dp))
                                audio -> Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp))
                                else -> Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(20.dp).rotate(if (open) 180f else 0f))
                            }
                        }
                    }
                    if (open) items(rows) { row ->
                        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { review = row }
                            .heightIn(min = 52.dp).padding(start = 19.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(row.name, style = MaterialTheme.typography.bodyLarge)
                                if (group == StorageGroup.MODELS && row.detail.isNotEmpty()) Text(row.detail, style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant)
                            }
                            Text(formatStorageSize(row.bytes), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
    review?.let { row ->
        val fromCache = data?.cache.orEmpty().flatMap { it.contents }.map { it.target.file }.toHashSet()
        val cacheIncluded = if (row.group == StorageGroup.CACHE) 0L else row.contents.filter { it.target.file in fromCache }.sumOf { it.target.bytes }
        val direct = row.action == StorageAction.Files || row.action == StorageAction.Downloads
        val deleting = row.action != null && row.action != StorageAction.Voices
        AlertDialog(onDismissRequest = { review = null }, title = { Text(row.name) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (row.group == StorageGroup.AUDIO) Text(stringResource(R.string.storage_audio_detail, row.contents.size))
                else if (row.detail.isNotEmpty()) Text(row.detail)
                Text(if (deleting) stringResource(R.string.storage_reclaim, formatStorageSize(row.removalBytes))
                    else stringResource(R.string.storage_on_device, formatStorageSize(row.bytes)))
                if (cacheIncluded > 0) Text(stringResource(R.string.storage_includes_cache, formatStorageSize(cacheIncluded)))
                if (row.group == StorageGroup.MODELS) {
                    val breakdown = remember(row, data) {
                        row.contents.filterNot { it.target.file in fromCache }.groupBy {
                            when (it.target.file.extension.lowercase()) {
                                "bin", "gguf", "data", "f32", "safetensors" -> R.string.storage_weight_files
                                "onnx" -> R.string.storage_graphs
                                else -> R.string.storage_model_other
                            }
                        }.mapValues { (_, files) -> files.sumOf { it.target.bytes } }
                    }
                    for ((label, bytes) in breakdown.entries.sortedByDescending { it.value }) {
                        Text("${stringResource(label)} · ${formatStorageSize(bytes)}")
                    }
                }
                if (row.group == StorageGroup.CACHE) {
                    val included = row.contents.mapTo(hashSetOf()) { it.target.file }
                    data?.cache.orEmpty().forEach { kind ->
                        val bytes = kind.contents.filter { it.target.file in included }.sumOf { it.target.bytes }
                        if (bytes > 0 && kind.name != row.name) Text("${kind.name} · ${formatStorageSize(bytes)}")
                    }
                    Text(stringResource(R.string.storage_cache_effect))
                }
                if (!direct && row.group in setOf(StorageGroup.MODELS, StorageGroup.SHARED, StorageGroup.BRIDGES)) {
                    if (deleting) Text(stringResource(when ((row.action as? StorageAction.Pack)?.part) {
                        VoiceBoxBackendService.BRIDGE_PART -> R.string.storage_bridge_effect
                        "ming-htp" -> R.string.storage_accel_effect
                        "ming-clone" -> R.string.storage_clone_effect
                        else -> R.string.storage_model_effect
                    }))
                    else if (row.action == StorageAction.Voices) Text(stringResource(R.string.storage_manage_import))
                    else if (row.group != StorageGroup.SHARED || row.name != "Qualcomm QNN") Text(stringResource(R.string.storage_bridge_needed))
                    if (row.dependents.isNotEmpty()) {
                        var show by remember(row) { mutableStateOf(false) }
                        val state = stringResource(if (show) R.string.storage_expanded_state else R.string.storage_collapsed)
                        TextButton({ show = !show }, Modifier.semantics { stateDescription = state }) {
                            Text(stringResource(R.string.storage_show_dependents, row.dependents.size))
                            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp).rotate(if (show) 180f else 0f))
                        }
                        if (show) Text(row.dependents.joinToString("\n"))
                    }
                }
            }
        }, confirmButton = {
            when {
                deleting -> TextButton({ review = null; vm.removeStorage(row) }, enabled = enabled) {
                    Text(stringResource(when {
                        row.group == StorageGroup.CACHE -> R.string.storage_clear
                        row.group == StorageGroup.AUDIO -> R.string.storage_delete_audio
                        direct -> R.string.storage_remove
                        else -> R.string.model_remove_action
                    }))
                }
                row.action == StorageAction.Voices -> TextButton({ review = null; openVoices() }) { Text(stringResource(R.string.tab_voices)) }
                else -> TextButton({ review = null }) { Text(stringResource(android.R.string.ok)) }
            }
        }, dismissButton = {
            if (row.action != null) TextButton({ review = null }) { Text(stringResource(R.string.cancel)) }
        })
    }
}
