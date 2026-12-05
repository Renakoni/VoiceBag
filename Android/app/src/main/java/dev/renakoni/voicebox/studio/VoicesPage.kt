package dev.renakoni.voicebox.studio

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.renakoni.voicebox.MingModelPackage
import dev.renakoni.voicebox.QwenModelPackage
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.bridge.ModelRef
import dev.renakoni.voicebox.bridge.OfficialVoice
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.OfficialDownloadState
import dev.renakoni.voicebox.studio.creation.EmptyStudio
import dev.renakoni.voicebox.studio.creation.ming.MingPresetBrowser

private val previewOfficialVoices = listOf(
    OfficialVoice(ModelRef("gptsovits", "v2ProPlus", "official-v2proplus"), "V2 ProPlus", "model_v2_pro_plus"),
    OfficialVoice(ModelRef("gptsovits", "v5turbo", "official-v5turbo"), "V5 Turbo", "model_v5_turbo"),
    OfficialVoice(ModelRef("gptsovits", "v4", "official-v4"), "V4", "model_v4"),
    OfficialVoice(ModelRef("qwen3", "Q4_K_M", "qwen3-tts-0.6b-base"), "Qwen3-TTS-0.6B", ""),
)

@Composable
internal fun VoicesPage(vm: StudioViewModel, modifier: Modifier) {
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    var browsingMing by rememberSaveable { mutableStateOf(false) }
    var deletingVoiceId by rememberSaveable { mutableStateOf<String?>(null) }
    Column(modifier.fillMaxHeight()) {
        if (vm.needsModel && !vm.modelPreview) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                if (!vm.loading) EmptyStudio(R.string.install_first_model, R.string.go_models) { vm.tab = StudioTab.MODELS }
            }
            return@Column
        }
        if (vm.canBrowseCommunity) {
            PageHeader(resources.getString(R.string.my_voices)) {
                IconButton(onClick = vm::openCommunity, enabled = !vm.busy && !vm.fileBusy) {
                    Icon(painterResource(R.drawable.ic_storefront), resources.getString(R.string.community_voices))
                }
            }
        } else PageHeader(resources.getString(R.string.my_voices))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 8.dp).height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StudioButton(onClick = { vm.beginVoice() }, enabled = vm.cloneModels.isNotEmpty() && !vm.loading && !vm.busy && !vm.fileBusy,
                style = StudioButtonStyle.Primary, modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 44.dp)) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Text(resources.getString(R.string.clone_voice))
            }
            val formats = vm.checkpointFormats
            if (vm.modelPreview || formats.isNotEmpty()) {
                StudioButton(onClick = vm::beginCheckpointImport, enabled = formats.isNotEmpty() && vm.connected && !vm.busy && !vm.fileBusy,
                    style = StudioButtonStyle.Secondary, modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 44.dp)) {
                    Icon(painterResource(R.drawable.ic_download), null, Modifier.size(17.dp))
                    Text(resources.getString(R.string.import_voice))
                }
            }
        }
        val officialModels = if (vm.modelPreview) previewOfficialVoices else vm.officialModels
        val mingWeights = vm.mingVoiceWeights
        val mingVoice = vm.voices.firstOrNull {
            it.builtIn && it.model == MingModelPackage.modelRef && vm.creationSettings.presetsFor(it.model).isNotEmpty()
        }
        val officialCount = officialModels.size + if (mingWeights == null) 0 else 1
        if (mingVoice != null && browsingMing && !vm.busy && !vm.fileBusy) {
            MingPresetBrowser(vm.creationSettings.presetsFor(mingVoice.model),
                vm.creationSettings.preset.takeIf { vm.selectedId == mingVoice.id }, onBack = { browsingMing = false }) { id ->
                browsingMing = false
                vm.select(mingVoice)
                vm.creationSettings.changePreset(id)
                vm.tab = StudioTab.CREATE
            }
        }
        val otherVoices = vm.voices.filterNot { voice -> voice.builtIn && vm.isOfficial(voice.model) }
        val officialExpanded = vm.officialVoicesExpanded ?: (otherVoices.size <= 1)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)) {
            if (officialCount > 0) item(key = "label:official") {
                val state = resources.getString(if (officialExpanded) R.string.expanded else R.string.collapsed)
                val rotation by animateFloatAsState(if (officialExpanded) 180f else 0f, tween(220), label = "official voices")
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { vm.officialVoicesExpanded = !officialExpanded }
                    .semantics { stateDescription = state }.heightIn(min = 48.dp).padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel(resources.getString(R.string.voices_official), Modifier.weight(1f))
                    Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(20.dp).rotate(rotation), tint = colors.onSurfaceVariant)
                }
            }
            if (officialExpanded) {
                itemsIndexed(officialModels, key = { _, official -> "official:" + official.ref }) { index, official ->
                    OfficialVoiceRow(vm, official, groupedShape(index, officialCount))
                }
                if (mingWeights != null) item(key = "official:ming") {
                    MingOfficialVoiceRow(vm, mingWeights, mingVoice, groupedShape(officialCount - 1, officialCount)) {
                        browsingMing = true
                    }
                }
            }
            if (otherVoices.isNotEmpty()) item(key = "label:custom") {
                SectionLabel(resources.getString(R.string.voices_custom),
                    Modifier.padding(top = if (officialCount > 0 && officialExpanded) 14.dp else 0.dp))
            }
            itemsIndexed(otherVoices, key = { _, voice -> voice.id }) { index, voice ->
                val available = vm.modelFor(voice) != null
                val selected = vm.selectedId == voice.id
                VoiceTile(groupedShape(index, otherVoices.size), selected, enabled = !vm.busy && !vm.fileBusy && available,
                    onClick = { vm.select(voice); vm.tab = StudioTab.CREATE },
                    avatar = { RingedAvatar(voice.name, voice.avatarPath, selected, dim = !available) },
                    trailing = {
                        val enabled = !vm.busy && !vm.fileBusy && !vm.loading
                        var expanded by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { expanded = true }, enabled = enabled,
                                colors = IconButtonDefaults.iconButtonColors(contentColor = colors.onSurfaceVariant)) {
                                Icon(Icons.Default.MoreVert, resources.getString(R.string.named_voice_actions, voice.name),
                                    Modifier.size(20.dp))
                            }
                            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                                DropdownMenuItem(text = { Text(resources.getString(R.string.edit_voice)) },
                                    leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                    enabled = enabled && (!voice.builtIn || vm.acceptsReference(voice.model)),
                                    onClick = { expanded = false; vm.beginEditVoice(voice) })
                                DropdownMenuItem(text = { Text(resources.getString(R.string.change_voice_model)) },
                                    leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                                    enabled = enabled && vm.canChangeVoiceModel(voice),
                                    onClick = { expanded = false; vm.beginVoiceModelSwitch(voice) })
                                DropdownMenuItem(text = {
                                    Text(resources.getString(R.string.delete_voice),
                                        color = if (enabled) colors.error else LocalContentColor.current)
                                }, leadingIcon = {
                                    Icon(Icons.Outlined.Delete, null, tint = if (enabled) colors.error else LocalContentColor.current)
                                }, enabled = enabled,
                                    onClick = { expanded = false; deletingVoiceId = voice.id })
                            }
                        }
                    }) {
                    Text(voice.name, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    val detail = listOfNotNull(vm.variantLabel(voice.model).resolve(resources),
                        when {
                            !available -> resources.getString(R.string.model_unavailable)
                            voice.model.backendId == QwenModelPackage.BACKEND && !vm.resourcesReady(voice.model) ->
                                resources.getString(R.string.install_missing_model_parts, resources.getString(R.string.qwen_audio_codec))
                            else -> null
                        }).joinToString(" · ")
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (selected) Text(resources.getString(R.string.selected), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        otherVoices.firstOrNull { it.id == deletingVoiceId }?.let { voice ->
            DeleteVoiceDialog(voice.name, enabled = !vm.busy && !vm.fileBusy && !vm.loading,
                onDismiss = { deletingVoiceId = null }, onDelete = {
                    deletingVoiceId = null
                    vm.deleteVoice(voice)
                })
        }
    }
}

@Composable
internal fun DeleteVoiceDialog(name: String, enabled: Boolean, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val resources = LocalResources.current
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(resources.getString(R.string.delete_voice_confirmation, name)) },
        confirmButton = {
            TextButton(onClick = onDelete, enabled = enabled) {
                Text(resources.getString(R.string.delete), color = if (enabled) MaterialTheme.colorScheme.error else LocalContentColor.current)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(resources.getString(R.string.keep)) } })
}

@Composable
private fun MingOfficialVoiceRow(vm: StudioViewModel, pack: ResourcePack, voice: StudioVoice?, shape: Shape,
    browse: () -> Unit) {
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    val title = vm.mingName
    val weightTitle = resources.getString(R.string.ming_official_weights)
    val status = vm.officialDownload.takeIf { it.voice == MingModelPackage.modelRef }
    val downloading = status?.running == true
    val enabled = !vm.modelPreview && vm.connected && !vm.loading && !vm.busy && !vm.fileBusy
    val installed = pack.installed || vm.modelPreview
    val selected = voice != null && vm.selectedId == voice.id && vm.creationSettings.preset != null
    VoiceTile(shape, selected, enabled = enabled && installed,
        onClick = { if (voice == null) vm.tab = StudioTab.MODELS else browse() },
        avatar = { RingedAvatar(title, voice?.avatarPath.orEmpty(), selected, dim = !installed) },
        trailing = {
            OfficialWeightAction(weightTitle, installed, enabled, status, vm::downloadMingVoices, vm::cancelOfficialDownload) {
                vm.removeModelPart(MingModelPackage.BACKEND, MingModelPackage.OFFICIAL)
            }
        }) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = if (installed) colors.onSurface else colors.onSurfaceVariant)
        val error = status?.error
        val detail = when {
            downloading -> weightTitle + (status.percent?.let { " · $it%" } ?: "")
            !installed && error != null -> error.resolve(resources)
            !installed -> resources.getString(R.string.ming_official_weights_download,
                formatStorageSize(pack.remainingBytes))
            voice == null && !vm.modelPreview -> resources.getString(R.string.shared_resources_missing)
            selected -> resources.getString(R.string.selected)
            else -> null
        }
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall,
            color = if (!installed && error != null) colors.error else colors.onSurfaceVariant)
    }
}

/** One row of a grouped voice list: tonal tile, avatar, text block, a trailing action. */
@Composable
internal fun VoiceTile(shape: Shape, selected: Boolean, enabled: Boolean, onClick: () -> Unit,
    avatar: @Composable () -> Unit, trailing: @Composable () -> Unit,
    onLongClick: (() -> Unit)? = null, onLongClickLabel: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (selected) colors.primary.copy(alpha = .10f).compositeOver(colors.surfaceContainer) else colors.surfaceContainer,
        tween(200), label = "voice tile")
    val action = if (onLongClick == null) Modifier.clickable(enabled = enabled, onClick = onClick)
        else Modifier.combinedClickable(enabled = enabled, onClick = onClick,
            onLongClick = onLongClick, onLongClickLabel = onLongClickLabel)
    Row(Modifier.fillMaxWidth().padding(bottom = 2.dp).clip(shape).background(background),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).then(action).heightIn(min = 76.dp)
            .padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            avatar()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
        }
        trailing()
        Spacer(Modifier.width(6.dp))
    }
}

/** Avatar with a thin clay ring when it is the voice in use. */
@Composable
internal fun RingedAvatar(name: String, path: String, selected: Boolean, dim: Boolean = false) {
    val ring by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, tween(200), label = "avatar ring")
    Box(Modifier.size(50.dp).border(1.5.dp, ring, CircleShape).padding(4.dp)) {
        VoiceAvatar(name, path, Modifier.fillMaxSize().alpha(if (dim) .5f else 1f))
    }
}

@Composable
private fun OfficialVoiceRow(vm: StudioViewModel, model: OfficialVoice, shape: Shape) {
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    val qwen = model.ref.backendId == QwenModelPackage.BACKEND
    val weightPack = if (qwen) vm.qwenVoiceWeights else vm.officialVoiceWeights[model.ref]
    val base = vm.modelFor(model)
    val installed = (weightPack?.installed ?: (base != null)) || vm.modelPreview
    val ready = vm.resourcesReady(model.ref) || vm.modelPreview
    val voice = vm.voiceFor(model)
    val canClone = base != null && vm.acceptsReference(model.ref)
    val opensClone = canClone && (voice == null || model.ref.backendId == "gptsovits")
    val status = vm.officialDownload.takeIf { it.voice == model.ref }
    val error = status?.error
    val downloading = status?.running == true
    val selected = voice != null && voice.id == vm.selectedId
    val name = model.displayName(resources)
    val enabled = !vm.modelPreview && vm.connected && !vm.loading && !vm.busy && !vm.fileBusy
    VoiceTile(shape, selected, enabled = installed && enabled && (!ready || opensClone || voice != null),
        onClick = {
            when {
                !ready -> vm.tab = StudioTab.MODELS
                opensClone -> vm.beginVoice(baseRef = model.ref)
                voice != null -> vm.chooseVoice(voice)
            }
        },
        onLongClick = if (ready && voice != null && canClone) ({ vm.editOfficial(model) }) else null,
        onLongClickLabel = resources.getString(R.string.edit_named_voice, name),
        avatar = { RingedAvatar(name, voice?.avatarPath.orEmpty(), selected, dim = !installed) },
        trailing = {
            OfficialWeightAction(name, installed, enabled, status, { vm.downloadOfficial(model) }, vm::cancelOfficialDownload) {
                vm.removeOfficialWeights(model)
            }
        }) {
        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (installed) colors.onSurface else colors.onSurfaceVariant)
        val detail = when {
            downloading -> status.label?.resolve(resources).orEmpty() + (status.percent?.let { " $it%" } ?: "")
            !ready && error != null -> error.resolve(resources)
            !installed && weightPack != null ->
                resources.getString(R.string.ming_official_weights_download, formatStorageSize(weightPack.remainingBytes))
            !installed -> resources.getString(R.string.not_downloaded)
            !ready && qwen -> resources.getString(R.string.install_missing_model_parts, resources.getString(R.string.qwen_audio_codec))
            !ready -> resources.getString(R.string.shared_resources_missing)
            else -> null
        }
        detail?.let { Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = if (!downloading && !ready && error != null) colors.error else colors.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis) }
        if (selected) Text(resources.getString(R.string.selected), style = MaterialTheme.typography.labelMedium,
            color = colors.primary)
    }
}

@Composable
private fun OfficialWeightAction(name: String, installed: Boolean, enabled: Boolean, status: OfficialDownloadState?,
    download: () -> Unit, cancel: () -> Unit, remove: () -> Unit) {
    val resources = LocalResources.current
    var removing by remember { mutableStateOf(false) }
    if (installed && status?.running != true) {
        IconButton(onClick = { removing = true }, enabled = enabled,
            colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
            Icon(Icons.Outlined.Delete, resources.getString(R.string.model_remove_part, name), Modifier.size(20.dp))
        }
    } else {
        VoiceDownloadAction(name, enabled, status?.running == true, status?.percent, download, cancel,
            canCancel = status?.cancelRequested != true)
    }
    if (removing) RemoveModelPartDialog(name, enabled, onDismiss = { removing = false },
        confirmAction = R.string.remove_local_voice_weights, onConfirm = {
            removing = false
            remove()
        })
}

@Composable
internal fun VoiceDownloadAction(name: String, enabled: Boolean, downloading: Boolean, percent: Int?,
    download: () -> Unit, cancel: () -> Unit, canCancel: Boolean = true) {
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    if (downloading) {
        IconButton(onClick = cancel, enabled = canCancel) {
            Box(contentAlignment = Alignment.Center) {
                if (percent == null) CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 2.dp,
                    trackColor = colors.outlineVariant)
                else CircularProgressIndicator(progress = { percent / 100f }, modifier = Modifier.size(30.dp),
                    strokeWidth = 2.dp, trackColor = colors.outlineVariant, gapSize = 0.dp)
                Icon(Icons.Default.Close, resources.getString(R.string.cancel_download), Modifier.size(14.dp))
            }
        }
    } else {
        IconButton(onClick = download, enabled = enabled) {
            Box(Modifier.size(32.dp).border(1.dp, colors.outline.copy(alpha = .55f), CircleShape),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_download), resources.getString(R.string.download_named_model, name),
                    Modifier.size(16.dp), tint = colors.onSurface)
            }
        }
    }
}
