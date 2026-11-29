@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.renakoni.voicebox.studio.community

import android.content.res.Resources
import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.core.community.CommunityVoice
import dev.renakoni.voicebox.studio.SectionLabel
import dev.renakoni.voicebox.studio.StudioButton
import dev.renakoni.voicebox.studio.StudioButtonStyle
import dev.renakoni.voicebox.studio.StudioCard
import dev.renakoni.voicebox.studio.StudioViewModel
import dev.renakoni.voicebox.studio.groupedShape
import dev.renakoni.voicebox.studio.languageName

private const val Tabular = "tnum"

@Composable
internal fun CommunityVoicesPage(vm: StudioViewModel, modifier: Modifier) {
    val browser = vm.community
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val selected = browser.selected
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var family by rememberSaveable { mutableStateOf("") }
    var language by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(query, category, family, language) { listState.scrollToItem(0) }

    val catalog = browser.catalog
    val voices = catalog?.voices.orEmpty()
    val filtered = remember(voices, query, category, family, language) {
        val terms = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        voices.filter { voice ->
            (category.isEmpty() || voice.category == category) &&
                (family.isEmpty() || voice.family == family) &&
                (language.isEmpty() || voice.language == language) &&
                terms.all(voice::matchesName)
        }
    }

    Column(modifier.fillMaxHeight().navigationBarsPadding().imePadding()) {
        Row(
            Modifier.fillMaxWidth().height(52.dp).padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            IconButton(
                onClick = {
                    focus.clearFocus()
                    keyboard?.hide()
                    browser.back()
                },
                enabled = !vm.fileBusy && !vm.importing,
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, resources.getString(R.string.community_back))
            }
            Text(
                resources.getString(R.string.community_voices),
                style = MaterialTheme.typography.titleLarge.copy(letterSpacing = (-0.2).sp),
                modifier = Modifier.weight(1f).semantics { heading() },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected == null && catalog != null) {
                Text(
                    resources.getQuantityString(R.plurals.community_results, filtered.size, filtered.size),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = Tabular),
                    color = colors.onSurfaceVariant,
                    softWrap = false,
                )
            }
        }

        AnimatedContent(
            targetState = selected,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentKey = { it?.id ?: "" },
            transitionSpec = {
                val direction = (targetState != null).compareTo(initialState != null)
                (fadeIn(tween(200)) + slideInHorizontally(tween(200)) { direction * it / 6 }) togetherWith
                    (fadeOut(tween(130)) + slideOutHorizontally(tween(200)) { -direction * it / 10 })
            },
            label = "community_navigation",
        ) { target ->
            if (target != null) {
                CommunityVoiceDetails(vm, target, Modifier.fillMaxSize())
            } else {
                CommunityVoiceList(
                    vm = vm,
                    listState = listState,
                    filtered = filtered,
                    categories = catalog?.categories.orEmpty(),
                    languages = remember(voices) { voices.map { it.language }.distinct() },
                    checkedAt = catalog?.checkedAt,
                    query = query,
                    category = category,
                    family = family,
                    language = language,
                    onQueryChange = { query = it },
                    onCategoryChange = { category = it },
                    onFamilyChange = { family = it },
                    onLanguageChange = { language = it },
                    onResetFilters = { category = ""; family = ""; language = "" },
                    onClearAll = { query = ""; category = ""; family = ""; language = "" },
                    onSelectVoice = { voice ->
                        focus.clearFocus()
                        keyboard?.hide()
                        browser.select(voice)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun CommunityVoiceList(
    vm: StudioViewModel,
    listState: LazyListState,
    filtered: List<CommunityVoice>,
    categories: List<String>,
    languages: List<String>,
    checkedAt: String?,
    query: String,
    category: String,
    family: String,
    language: String,
    onQueryChange: (String) -> Unit,
    onCategoryChange: (String) -> Unit,
    onFamilyChange: (String) -> Unit,
    onLanguageChange: (String) -> Unit,
    onResetFilters: () -> Unit,
    onClearAll: () -> Unit,
    onSelectVoice: (CommunityVoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    val browser = vm.community
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    val hasActiveFilters = category.isNotEmpty() || family.isNotEmpty() || language.isNotEmpty()
    val scrolled by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    val dividerAlpha by animateFloatAsState(if (scrolled) .45f else 0f, tween(180), label = "header divider")

    Column(modifier) {
        CommunitySearchBar(
            value = query,
            onChange = onQueryChange,
            placeholder = resources.getString(R.string.community_search_name),
            clearLabel = resources.getString(R.string.community_clear_search),
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 8.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CommunityFilterPill(
                title = resources.getString(R.string.community_category),
                value = category,
                values = categories,
                label = { communityCategoryName(resources, it) },
                onSelect = onCategoryChange,
            )
            CommunityFilterPill(
                title = resources.getString(R.string.community_model),
                value = family,
                values = listOf("V2", "V4", "V5"),
                label = { if (it == "V5") "V5 Turbo" else it },
                onSelect = onFamilyChange,
            )
            CommunityFilterPill(
                title = resources.getString(R.string.community_language),
                value = language,
                values = languages,
                label = { communityLanguageName(resources, it) },
                onSelect = onLanguageChange,
            )
            AnimatedVisibility(visible = hasActiveFilters, enter = fadeIn(tween(150)), exit = fadeOut(tween(120))) {
                Row(
                    Modifier.height(32.dp).clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onResetFilters)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Default.Close, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                    Text(
                        resources.getString(R.string.community_reset_filters),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        softWrap = false,
                    )
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = dividerAlpha))

        if (browser.loading) {
            LinearProgressIndicator(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(CircleShape),
                trackColor = colors.outlineVariant.copy(alpha = .6f),
                gapSize = 0.dp,
            )
        }
        browser.error?.let { error ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ErrorCallout(error.resolve(resources))
                StudioButton(onClick = browser::open, style = StudioButtonStyle.Secondary) {
                    Text(resources.getString(R.string.community_retry))
                }
            }
        }

        LazyColumn(
            Modifier.weight(1f).clipToBounds(),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
        ) {
            if (!browser.loading && browser.catalog != null && filtered.isEmpty()) {
                item(key = "empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            resources.getString(R.string.community_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (hasActiveFilters || query.isNotBlank()) {
                            StudioButton(onClick = onClearAll, style = StudioButtonStyle.Secondary) {
                                Text(resources.getString(R.string.community_clear_filters))
                            }
                        }
                    }
                }
            }
            itemsIndexed(filtered, key = { _, voice -> voice.id }) { index, voice ->
                CommunityVoiceRow(
                    voice = voice,
                    cache = browser.avatars,
                    shape = groupedShape(index, filtered.size),
                    enabled = !vm.busy && !vm.fileBusy,
                    onClick = { onSelectVoice(voice) },
                )
            }
            if (checkedAt != null && filtered.isNotEmpty()) {
                item(key = "snapshot") {
                    Text(
                        resources.getString(R.string.community_snapshot, checkedAt),
                        Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = Tabular),
                        color = colors.onSurfaceVariant.copy(alpha = .65f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun CommunitySearchBar(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    clearLabel: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        if (focused) colors.primary.copy(alpha = .65f) else colors.outlineVariant.copy(alpha = .45f),
        tween(150),
        label = "search border",
    )
    val style = MaterialTheme.typography.bodyMedium
    val shape = RoundedCornerShape(12.dp)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = placeholder },
        singleLine = true,
        textStyle = style.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        decorationBox = { input ->
            Row(
                Modifier.fillMaxWidth().height(40.dp).clip(shape)
                    .background(colors.surfaceContainer)
                    .border(1.dp, borderColor, shape)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Search, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            style = style,
                            color = colors.onSurfaceVariant.copy(alpha = .8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    input()
                }
                if (value.isNotEmpty()) {
                    Box(
                        Modifier.size(32.dp).clip(CircleShape)
                            .clickable(role = Role.Button, onClickLabel = clearLabel) { onChange("") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Close, clearLabel, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                    }
                }
            }
        },
    )
}

@Composable
private fun CommunityVoiceRow(
    voice: CommunityVoice,
    cache: CommunityAvatarCache,
    shape: androidx.compose.ui.graphics.Shape,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val resources = LocalResources.current
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val name = voice.displayName(resources.configuration.locales[0].language)
    val languageLabel = communityLanguageName(resources, voice.language)
    val subtitle = "${communityCategoryName(resources, voice.category)} · ${voice.modelLabel}"
    val sizeText = Formatter.formatShortFileSize(context, voice.bytes)

    Row(
        Modifier.fillMaxWidth().padding(bottom = 2.dp)
            .clip(shape)
            .background(colors.surfaceContainer)
            .border(0.75.dp, colors.outlineVariant.copy(alpha = .32f), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CommunityAvatar(voice, cache, name, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    name,
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = colors.onSurface,
                )
                Text(
                    languageLabel,
                    Modifier.clip(CircleShape).background(colors.surfaceContainerHigh)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    softWrap = false,
                )
            }
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                sizeText,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = Tabular),
                color = colors.onSurfaceVariant.copy(alpha = .85f),
                softWrap = false,
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                null,
                Modifier.size(18.dp),
                tint = colors.onSurfaceVariant.copy(alpha = .55f),
            )
        }
    }
}

@Composable
private fun CommunityVoiceDetails(vm: StudioViewModel, voice: CommunityVoice, modifier: Modifier) {
    val browser = vm.community
    val resources = LocalResources.current
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val name = voice.displayName(resources.configuration.locales[0].language)
    val contents = browser.archive
    val preset = voice.preset
    val usableReferences = contents?.references.orEmpty().filter { it.language in vm.communityReferenceLanguages }
    var pairIndex by rememberSaveable(voice.id, contents) { mutableIntStateOf(-1) }
    var referenceIndex by rememberSaveable(voice.id, contents) {
        mutableIntStateOf(if (usableReferences.singleOrNull()?.transcript?.isNotBlank() == true) 0 else -1)
    }
    val pair = contents?.pairs?.let { it.singleOrNull() ?: it.getOrNull(pairIndex) }
    val reference = usableReferences.getOrNull(referenceIndex)
    val enabled = !vm.busy && !vm.fileBusy && vm.canBrowseCommunity
    val importReady = vm.canImportCommunity(voice)
    val sizeText = Formatter.formatShortFileSize(context, voice.bytes)
    val needsV4Vocoder = importReady && voice.architecture == "v4" &&
        vm.resourcePacks["gptsovits"].orEmpty().any { "v4" in it.variants && !it.installed }

    Column(modifier) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "hero") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CommunityAvatar(voice, browser.avatars, name, size = 68.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            name,
                            style = MaterialTheme.typography.headlineSmall.copy(letterSpacing = (-0.3).sp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            DetailTag(communityCategoryName(resources, voice.category))
                            DetailTag(voice.modelLabel, accent = true)
                            DetailTag(communityLanguageName(resources, voice.language))
                        }
                    }
                }
            }

            item(key = "specs") {
                StudioCard(Modifier.fillMaxWidth()) {
                    DetailSpecRow(
                        label = resources.getString(R.string.community_source_label),
                        value = voice.repository,
                    )
                    InsetHairline()
                    DetailSpecRow(
                        label = resources.getString(R.string.community_size_label),
                        value = sizeText,
                        tabular = true,
                    )
                    if (preset == null && contents == null) {
                        InsetHairline()
                        val referencesValue = if (voice.audioCount == 0) {
                            resources.getString(R.string.community_reference_none)
                        } else {
                            resources.getQuantityString(R.plurals.community_reference_count, voice.audioCount, voice.audioCount)
                        }
                        DetailSpecRow(
                            label = resources.getString(R.string.community_references_label),
                            value = referencesValue,
                            tabular = true,
                        )
                    }
                }
            }

            if (preset != null && !browser.working && !vm.importing) {
                item(key = "preset") {
                    StudioCard(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                resources.getString(
                                    if (vm.communitySharedModel(voice) == null) R.string.community_shared_download
                                    else R.string.community_shared_reuse,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurface,
                            )
                            if (preset.transcript.isNotBlank()) {
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = .35f))
                                Text(
                                    preset.transcript,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (!importReady) {
                item(key = "update_required") {
                    NoticeCallout(resources.getString(R.string.community_backend_update_required))
                }
            }

            if (voice.language !in vm.communityReferenceLanguages) {
                item(key = "unsupported_language") {
                    NoticeCallout(resources.getString(R.string.community_reference_language_unsupported))
                }
            }

            if (preset == null && contents == null && voice.audioCount == 0) {
                item(key = "no_reference_hint") {
                    Text(
                        resources.getString(R.string.community_no_reference),
                        Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }

            if (needsV4Vocoder) {
                item(key = "v4_vocoder") {
                    Text(
                        resources.getString(R.string.community_v4_vocoder_required),
                        Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }

            if (contents != null) {
                item(key = "weights") {
                    Column {
                        SectionLabel(resources.getString(R.string.community_weights))
                        StudioCard(Modifier.fillMaxWidth()) {
                            if (contents.pairs.size == 1) {
                                Text(
                                    contents.pairs.single().label,
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurface,
                                )
                            } else {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(
                                        resources.getString(R.string.community_choose_pair),
                                        Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                    DetailChoiceRow(
                                        value = pair?.label ?: resources.getString(R.string.select_file),
                                        placeholder = pair == null,
                                        options = contents.pairs.map { it.label },
                                        selectedIndex = pairIndex,
                                        enabled = enabled,
                                        onSelect = { pairIndex = it },
                                    )
                                }
                            }
                        }
                    }
                }
                item(key = "references") {
                    Column {
                        SectionLabel(resources.getString(R.string.reference_audio))
                        StudioCard(Modifier.fillMaxWidth()) {
                            if (usableReferences.isEmpty()) {
                                Text(
                                    resources.getString(
                                        if (contents.references.isEmpty()) R.string.community_no_reference
                                        else R.string.community_add_reference_later,
                                    ),
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            } else {
                                DetailChoiceRow(
                                    value = reference?.path?.substringAfterLast('/')
                                        ?: resources.getString(R.string.community_add_reference_later),
                                    placeholder = reference == null,
                                    options = listOf(resources.getString(R.string.community_add_reference_later)) +
                                        usableReferences.map { it.path.substringAfterLast('/') },
                                    selectedIndex = referenceIndex + 1,
                                    enabled = enabled,
                                    onSelect = { referenceIndex = it - 1 },
                                )
                                reference?.transcript?.takeIf { it.isNotBlank() }?.let { transcript ->
                                    InsetHairline()
                                    Text(
                                        transcript,
                                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            browser.error?.let { error ->
                item(key = "error") {
                    ErrorCallout(error.resolve(resources))
                }
            }
        }

        Column(Modifier.fillMaxWidth().background(colors.background)) {
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = .35f))
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                when {
                    browser.working || vm.importing -> {
                        val progress = browser.progress
                        val track = colors.outlineVariant.copy(alpha = .6f)
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (progress == null) {
                                LinearProgressIndicator(
                                    Modifier.fillMaxWidth().clip(CircleShape),
                                    trackColor = track,
                                    gapSize = 0.dp,
                                )
                            } else {
                                LinearProgressIndicator(
                                    progress = { progress / 100f },
                                    modifier = Modifier.fillMaxWidth().clip(CircleShape),
                                    trackColor = track,
                                    gapSize = 0.dp,
                                    drawStopIndicator = {},
                                )
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (vm.importing) vm.importMessage?.resolve(resources).orEmpty()
                                    else if (progress != null) resources.getString(R.string.community_downloading, progress)
                                    else resources.getString(R.string.community_preparing),
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = Tabular),
                                    color = colors.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                StudioButton(
                                    onClick = { if (vm.importing) vm.cancelCommunityImport() else browser.cancel() },
                                    style = StudioButtonStyle.Quiet,
                                ) {
                                    Text(resources.getString(R.string.cancel))
                                }
                            }
                        }
                    }

                    preset != null -> {
                        StudioButton(
                            onClick = { vm.beginCommunityPreset(voice) },
                            enabled = enabled && importReady,
                            style = StudioButtonStyle.Primary,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(resources.getString(R.string.community_continue_import))
                        }
                    }

                    contents != null -> {
                        StudioButton(
                            onClick = { pair?.let { browser.prepare(it, reference, vm::beginCommunityImport) } },
                            enabled = enabled && importReady && pair != null,
                            style = StudioButtonStyle.Primary,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(resources.getString(R.string.community_continue_import))
                        }
                    }

                    else -> {
                        StudioButton(
                            onClick = browser::download,
                            enabled = enabled && importReady,
                            style = StudioButtonStyle.Primary,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_download), null, Modifier.size(17.dp))
                            Text(
                                resources.getString(R.string.community_download, sizeText),
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = Tabular,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailTag(text: String, accent: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val background = if (accent) colors.primary.copy(alpha = .13f).compositeOver(colors.surfaceContainer)
    else colors.surfaceContainerHigh
    val foreground = if (accent) colors.primary else colors.onSurfaceVariant
    Text(
        text,
        Modifier.clip(CircleShape).background(background).padding(horizontal = 10.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = if (accent) FontWeight.Medium else FontWeight.Normal,
        color = foreground,
        softWrap = false,
    )
}

@Composable
private fun DetailSpecRow(label: String, value: String, tabular: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            softWrap = false,
        )
        Text(
            value,
            Modifier.weight(1f),
            style = if (tabular) MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = Tabular)
            else MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun InsetHairline() {
    HorizontalDivider(
        Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f),
    )
}

@Composable
private fun NoticeCallout(text: String) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh)
            .border(1.dp, colors.outlineVariant.copy(alpha = .5f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = colors.onSurface)
    }
}

@Composable
private fun ErrorCallout(text: String) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.errorContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            color = colors.onErrorContainer,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun CommunityFilterPill(
    title: String,
    value: String,
    values: List<String>,
    label: (String) -> String = { it },
    onSelect: (String) -> Unit,
) {
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val all = resources.getString(R.string.community_all)
    val active = value.isNotEmpty()
    val display = if (active) label(value) else title
    val options = remember(all, values) { listOf(all) + values.map(label) }
    val selectedIndex = if (value.isEmpty()) 0 else values.indexOf(value).let { if (it >= 0) it + 1 else 0 }
    var expanded by remember { mutableStateOf(false) }

    val background by animateColorAsState(
        if (active) colors.primary.copy(alpha = .13f).compositeOver(colors.surfaceContainer) else colors.surfaceContainer,
        tween(150),
        label = "filter bg",
    )
    val border by animateColorAsState(
        if (active) colors.primary.copy(alpha = .45f) else colors.outlineVariant.copy(alpha = .55f),
        tween(150),
        label = "filter border",
    )
    val chevronRotation by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "filter chevron")
    val tint = if (active) colors.primary else colors.onSurfaceVariant

    Box {
        Row(
            Modifier.height(34.dp).clip(CircleShape)
                .background(background)
                .border(1.dp, border, CircleShape)
                .clickable(role = Role.Button) {
                    focus.clearFocus()
                    keyboard?.hide()
                    expanded = true
                }
                .semantics { contentDescription = "$title: ${if (active) display else all}" }
                .padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                display,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                color = if (active) colors.primary else colors.onSurface,
                maxLines = 1,
                softWrap = false,
            )
            Icon(
                Icons.Default.KeyboardArrowDown,
                null,
                Modifier.size(16.dp).rotate(chevronRotation),
                tint = tint,
            )
        }
        CommunityDropdownMenu(
            expanded = expanded,
            options = options,
            selectedIndex = selectedIndex,
            dividerAfterFirst = true,
            onDismiss = { expanded = false },
            onSelect = { index ->
                expanded = false
                onSelect(if (index == 0) "" else values[index - 1])
            },
        )
    }
}

@Composable
private fun DetailChoiceRow(
    value: String,
    placeholder: Boolean,
    options: List<String>,
    selectedIndex: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "choice chevron")
    Box {
        Row(
            Modifier.fillMaxWidth()
                .clickable(enabled = enabled, role = Role.Button) { expanded = true }
                .heightIn(min = 50.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                value,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = if (placeholder) colors.onSurfaceVariant else colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                Icons.Default.KeyboardArrowDown,
                null,
                Modifier.size(18.dp).rotate(chevronRotation),
                tint = colors.onSurfaceVariant,
            )
        }
        CommunityDropdownMenu(
            expanded = expanded,
            options = options,
            selectedIndex = selectedIndex,
            dividerAfterFirst = false,
            onDismiss = { expanded = false },
            onSelect = { index ->
                expanded = false
                onSelect(index)
            },
        )
    }
}

@Composable
private fun CommunityDropdownMenu(
    expanded: Boolean,
    options: List<String>,
    selectedIndex: Int,
    dividerAfterFirst: Boolean,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = 148.dp).heightIn(max = 360.dp),
        shape = RoundedCornerShape(14.dp),
        containerColor = colors.surfaceContainerHigh,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .7f)),
    ) {
        options.forEachIndexed { index, option ->
            val checked = index == selectedIndex
            if (dividerAfterFirst && index == 1) {
                HorizontalDivider(
                    Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    color = colors.outlineVariant.copy(alpha = .6f),
                )
            }
            DropdownMenuItem(
                text = {
                    Text(
                        option,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal,
                        color = if (checked) colors.primary else colors.onSurface,
                    )
                },
                onClick = { onSelect(index) },
                modifier = Modifier.semantics { selected = checked },
                trailingIcon = {
                    if (checked) {
                        Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = colors.primary)
                    }
                },
            )
        }
    }
}

private fun communityLanguageName(resources: Resources, value: String) =
    if (value == "yue") resources.getString(R.string.community_cantonese) else languageName(resources, value)

private fun communityCategoryName(resources: Resources, value: String): String {
    val resource = when (value) {
        "蔚蓝档案" -> R.string.community_game_blue_archive
        "原神" -> R.string.community_game_genshin_impact
        "妮姬" -> R.string.community_game_nikke
        "崩坏三" -> R.string.community_game_honkai_impact
        "明日方舟" -> R.string.community_game_arknights
        "星穹铁道" -> R.string.community_game_star_rail
        "碧蓝航线" -> R.string.community_game_azur_lane
        "绝区零" -> R.string.community_game_zenless_zone_zero
        "鸣潮" -> R.string.community_game_wuthering_waves
        else -> return value
    }
    return resources.getString(resource)
}
