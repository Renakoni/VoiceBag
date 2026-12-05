package dev.renakoni.voicebox.studio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.renakoni.voicebox.MingModelPackage
import dev.renakoni.voicebox.QwenModelPackage
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.VoiceBoxBackendService
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.BridgeInstallState
import dev.renakoni.voicebox.core.BridgePackage
import dev.renakoni.voicebox.core.DeviceFacts
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.currentModelName

private val Tabular = "tnum"
private val PartMarkSize = 28.dp
private val PartActionWidth = 40.dp
private enum class ModelPartState { MISSING, CURRENT, UPDATE }

private const val GPT_VOCODERS = "v4-v5-vocoder"

@Composable
internal fun ModelsPage(vm: StudioViewModel, visible: Boolean, modifier: Modifier) {
    LaunchedEffect(vm, visible) {
        if (visible) {
            vm.modelNotices.showCatalog()
            vm.checkBridgeOffers()
        }
    }
    Column(modifier.fillMaxHeight()) {
        PageHeader(stringResource(R.string.models))
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
            .padding(top = 4.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (vm.bridgeStates == null && !vm.loading && vm.connected) {
                StudioButton(vm::refreshResources, enabled = !vm.busy && !vm.fileBusy, style = StudioButtonStyle.Secondary,
                    modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.model_reload))
                }
            }
            vm.backendPackages.forEach { archive -> ModelFamily(vm, archive, visible, vm.bridgeOffersReady) }
        }
    }
}

@Composable
private fun ModelFamily(vm: StudioViewModel, archive: BridgePackage, visible: Boolean, offersReady: Boolean) {
    val spec = vm.bridgeOffers.getValue(archive.spec.id)
    val name = spec.displayName.currentModelName()
    val colors = MaterialTheme.colorScheme
    val states = vm.bridgeStates
    val resources = LocalResources.current
    val context = LocalContext.current
    val bridgeState = states?.get(spec.id)
    val bridgeReady = bridgeState == BridgeInstallState.CURRENT
    val canDownload = bridgeReady || archive.installable
    val bridgePart = when {
        bridgeState.hasUpdate -> ModelPartState.UPDATE
        bridgeReady || bridgeState == BridgeInstallState.INCOMPATIBLE -> ModelPartState.CURRENT
        else -> ModelPartState.MISSING
    }
    val ming = spec.id == MingModelPackage.BACKEND
    val qwen = spec.id == QwenModelPackage.BACKEND
    val unsupported = states != null && !vm.modelPreview && !canDownload
    val gpt = spec.id == "gptsovits"
    val individualPacks = vm.resourcePacks[spec.id] ?: spec.initialResourcePacks
    val packs = (if (gpt) groupGptVocoders(individualPacks) else individualPacks) +
        listOfNotNull(vm.qwenVoiceWeights?.takeIf { qwen && !bridgeReady && unsupported && it.installed })
    val packStates = packs.associate { pack -> pack.id to when {
        pack.installed -> ModelPartState.CURRENT
        pack.id == GPT_VOCODERS && vm.hasGptVocoderUpdate -> ModelPartState.UPDATE
        else -> ModelPartState.MISSING
    } }
    val partStates = listOf(bridgePart) + packStates.values
    val ready = partStates.count { it != ModelPartState.MISSING }
    val total = partStates.size
    val hasUpdate = ModelPartState.UPDATE in partStates
    val remaining = packs.sumOf { it.remainingBytes } + if (bridgeReady) 0L else spec.downloadBytes
    val download = vm.officialDownload.takeIf { it.packageId == spec.id }
    val enabled = !vm.modelPreview && !vm.loading && vm.connected && !vm.busy && !vm.fileBusy
    var expanded by rememberSaveable(spec.id) { mutableStateOf(false) }
    var acknowledgingExpansion by rememberSaveable(spec.id) { mutableStateOf(false) }
    var showingGuide by rememberSaveable(spec.id) { mutableStateOf(false) }
    val hasModelGuide = remember(spec.id) { hasGuide(context, GuideTopic.MODEL, spec.id) }
    val expansion = stringResource(if (expanded) R.string.expanded else R.string.collapsed)
    val unreadUpdates = vm.modelNotices.unreadUpdates(spec.id)
    val cardNotice = when {
        unreadUpdates.isNotEmpty() -> stringResource(R.string.model_unread_update)
        vm.modelNotices.isNew(spec.id) -> stringResource(R.string.model_unread_new)
        else -> null
    }
    val complete = ready == total
    val canExpand = !unsupported || ready > 0
    val detailsVisible = visible && expanded && canExpand && states != null
    LaunchedEffect(visible, detailsVisible, offersReady, acknowledgingExpansion) {
        if (!visible) {
            acknowledgingExpansion = false
        } else if (detailsVisible && offersReady && acknowledgingExpansion) {
            vm.modelNotices.acknowledgeUpdates(unreadUpdates)
            acknowledgingExpansion = false
        }
    }
    val status = when {
        unsupported || states == null || download?.running == true -> null
        hasUpdate -> stringResource(R.string.model_update_available)
        complete -> stringResource(R.string.backend_installed)
        expanded && remaining > 0 -> stringResource(R.string.model_remaining, formatStorageSize(remaining))
        else -> stringResource(R.string.model_parts_ready, ready, total)
    }
    val chevron by animateFloatAsState(if (expanded) 180f else 0f, tween(220), label = "chevron")
    StudioCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable(enabled = canExpand, role = Role.Button) {
            expanded = !expanded
            acknowledgingExpansion = expanded
        }.semantics { stateDescription = if (cardNotice != null) "$expansion · $cardNotice" else expansion }
            .heightIn(min = 72.dp).padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            GlyphTile {
                Icon(painterResource(R.drawable.ic_models), null, Modifier.size(20.dp))
                if (cardNotice != null) {
                    Badge(Modifier.align(Alignment.TopStart).padding(4.dp), containerColor = colors.tertiary)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (status != null) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (complete && !hasUpdate) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(colors.primary))
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = Tabular),
                        color = if (hasUpdate) colors.tertiary else colors.onSurfaceVariant)
                }
            }
            if (hasModelGuide || canExpand) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (hasModelGuide) {
                        IconButton(onClick = { showingGuide = true }, modifier = Modifier.size(40.dp)) {
                            Icon(painterResource(R.drawable.ic_book), stringResource(R.string.model_guide_for, name),
                                Modifier.size(19.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                    if (canExpand) Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(20.dp).rotate(chevron), tint = colors.onSurfaceVariant)
                }
            }
        }
        if (!unsupported && states != null && download?.running != true && total > 1) {
            val segmentColors = partStates.map { part -> when (part) {
                ModelPartState.MISSING -> colors.outlineVariant
                ModelPartState.CURRENT -> colors.primary
                ModelPartState.UPDATE -> colors.tertiary
            } }
            SegmentMeter(segmentColors, Modifier.padding(horizontal = 16.dp).padding(bottom = 14.dp))
        }
        if (download?.running == true) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 6.dp)) {
                val percent = download.percent
                val track = colors.outlineVariant.copy(alpha = .6f)
                if (percent == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(end = 8.dp).clip(CircleShape),
                    trackColor = track, gapSize = 0.dp)
                else LinearProgressIndicator(progress = { percent / 100f },
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp).clip(CircleShape),
                    trackColor = track, gapSize = 0.dp, drawStopIndicator = {})
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val message = download.label?.resolve(resources)?.let { label ->
                        listOfNotNull(label, percent?.let { "$it%" }).joinToString(" · ")
                    }.orEmpty()
                    Text(message, Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = Tabular),
                        color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    StudioButton(vm::cancelOfficialDownload, enabled = !download.cancelRequested, style = StudioButtonStyle.Quiet) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
        }
        if (states == null && vm.loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp).clip(CircleShape),
                trackColor = colors.outlineVariant.copy(alpha = .6f), gapSize = 0.dp)
        }
        download?.error?.let {
            Text(it.resolve(resources), Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
        AnimatedVisibility(expanded && canExpand && states != null,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(200)) + fadeOut(tween(120))) {
            Column {
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = .6f))
                Column(Modifier.padding(vertical = 4.dp)) {
                    if (!unsupported || bridgePart != ModelPartState.MISSING) ModelPart(stringResource(R.string.model_bridge),
                        spec.downloadBytes, bridgePart,
                        enabled && (bridgePart == ModelPartState.CURRENT || (offersReady && canDownload)),
                        remove = { vm.removeModelPart(spec.id, VoiceBoxBackendService.BRIDGE_PART) },
                        install = { vm.installModelParts(spec.id, VoiceBoxBackendService.BRIDGE_PART) })
                    packs.filter { !unsupported || it.installed }.forEach { pack ->
                        key(pack.id) {
                            val title = when {
                                ming -> stringResource(MingModelPackage.partTitle(pack.id))
                                pack.id == GPT_VOCODERS -> stringResource(R.string.pack_gpt_v45_vocoder)
                                else -> UiText(pack.titleKey).resolve(resources)
                            }
                            val state = packStates.getValue(pack.id)
                            val actionEnabled = if (state == ModelPartState.CURRENT) !gpt || bridgeState?.usable == true
                                else offersReady && canDownload
                            ModelPart(title, if (pack.installed) pack.downloadBytes else pack.remainingBytes,
                                state, enabled && actionEnabled,
                                remove = { vm.removeModelPart(spec.id, pack.id) },
                                install = { vm.installModelParts(spec.id, pack.id) })
                        }
                    }
                }
            }
        }
        val actionModifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp,
            top = if (expanded) 4.dp else 0.dp)
        if (unsupported) {
            val reason = when {
                DeviceFacts.read(context).abi != spec.abi -> stringResource(R.string.model_requires_abi, spec.abi)
                !archive.compatiblePlatform -> stringResource(R.string.model_requires_sdk, spec.minSdk, android.os.Build.VERSION.RELEASE)
                else -> stringResource(R.string.model_device_unsupported)
            }
            Text(reason, modifier = actionModifier,
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        } else if (states != null && !complete && (canDownload || vm.modelPreview) &&
            download?.running != true) {
            StudioButton({ vm.installModelParts(spec.id, null) },
                enabled = enabled && offersReady, style = StudioButtonStyle.Secondary,
                modifier = actionModifier) {
                Icon(painterResource(R.drawable.ic_model_download), null, Modifier.size(16.dp))
                Text(stringResource(R.string.model_download_all))
                if (remaining > 0) Text(formatStorageSize(remaining),
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = Tabular),
                    color = LocalContentColor.current.copy(alpha = .62f))
            }
        }
    }
    if (showingGuide) {
        GuideDialog(
            title = stringResource(R.string.model_guide),
            subtitle = name,
            topic = GuideTopic.MODEL,
            backendId = spec.id,
            backDescription = stringResource(R.string.back_models),
            onBack = { showingGuide = false },
        )
    }
}

private fun groupGptVocoders(packs: List<ResourcePack>): List<ResourcePack> {
    val vocoders = packs.filter { it.isGptVocoder }
    if (vocoders.size != 2) return packs
    return (packs - vocoders.toSet()) + ResourcePack(GPT_VOCODERS, "",
        vocoders.sumOf { it.downloadBytes }, vocoders.sumOf { it.remainingBytes },
        vocoders.all { it.installed }, vocoders.flatMap { it.variants }.toSet())
}

@Composable
private fun ModelPart(title: String, bytes: Long, state: ModelPartState, enabled: Boolean,
    remove: () -> Unit, install: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var confirmRemove by remember { mutableStateOf(false) }
    val update = state == ModelPartState.UPDATE
    val installed = state == ModelPartState.CURRENT
    val action = if (installed) Modifier else Modifier.clickable(enabled = enabled, role = Role.Button,
        onClickLabel = stringResource(if (update) R.string.model_update_part else R.string.model_install_part, title), onClick = install)
    val status = if (update) stringResource(R.string.model_update_available) else null
    val endPadding = 16.dp - (PartActionWidth - PartMarkSize) / 2
    Row(Modifier.fillMaxWidth().then(action).semantics { status?.let { stateDescription = it } }.heightIn(min = 56.dp)
        .padding(start = 16.dp, end = endPadding, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val muted = colors.onSurface.copy(alpha = .55f)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = if (state == ModelPartState.MISSING) muted else colors.onSurface)
            if (bytes > 0) Text(stringResource(R.string.storage_download_size, formatStorageSize(bytes)),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = Tabular),
                color = if (state == ModelPartState.MISSING) muted else colors.onSurfaceVariant)
        }
        if (!installed) {
            val tint = if (update) colors.tertiary else colors.onSurface
            val outline = if (update) tint else colors.outline
            Box(Modifier.width(PartActionWidth), contentAlignment = Alignment.Center) {
                Box(Modifier.size(PartMarkSize).border(1.dp, outline.copy(alpha = if (enabled) .55f else .25f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(painterResource(if (update) R.drawable.ic_model_update else R.drawable.ic_model_download),
                        null, Modifier.size(14.dp), tint = if (enabled) tint else tint.copy(alpha = .38f))
                }
            }
        } else {
            IconButton(onClick = { confirmRemove = true }, enabled = enabled, modifier = Modifier.size(PartActionWidth)) {
                val tint = if (enabled) colors.error else colors.error.copy(alpha = .38f)
                Box(Modifier.size(PartMarkSize).clip(CircleShape).background(tint.copy(alpha = .14f)),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Close, stringResource(R.string.model_remove_part, title), Modifier.size(15.dp), tint = tint)
                }
            }
        }
    }
    if (installed && confirmRemove) RemoveModelPartDialog(title, enabled, onDismiss = { confirmRemove = false },
        onConfirm = {
            confirmRemove = false
            remove()
        })
}

@Composable
internal fun RemoveModelPartDialog(title: String, enabled: Boolean, onDismiss: () -> Unit,
    confirmAction: Int = R.string.model_remove_action, onConfirm: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onDismiss) {
        StudioCard(Modifier.width(256.dp), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.model_remove_confirmation, title),
                    Modifier.weight(1f, fill = false).fillMaxWidth()
                        .verticalScroll(rememberScrollState()).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    StudioButton(onDismiss, style = StudioButtonStyle.Quiet) {
                        Text(stringResource(R.string.cancel))
                    }
                    StudioButton(onConfirm, enabled = enabled, style = StudioButtonStyle.Secondary) {
                        Text(stringResource(confirmAction),
                            color = if (enabled) colors.error else LocalContentColor.current)
                    }
                }
            }
        }
    }
}
