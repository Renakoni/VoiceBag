package dev.renakoni.voicebox.studio

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import java.io.IOException

internal enum class GuideTopic(val directory: String) {
    MODEL("models"),
    PARAMS("params"),
}

private fun guideCandidates(context: Context, topic: GuideTopic, backendId: String): List<String> {
    val language = context.resources.configuration.locales[0]?.language
    val primary = if (language == "zh") "zh" else "en"
    val fallback = if (primary == "zh") "en" else "zh"
    return listOf(
        "guides/$primary/${topic.directory}/$backendId.md",
        "guides/$fallback/${topic.directory}/$backendId.md",
    )
}

internal fun hasGuide(context: Context, topic: GuideTopic, backendId: String): Boolean {
    return guideCandidates(context, topic, backendId).any { path ->
        try {
            context.assets.open(path).close()
            true
        } catch (_: IOException) {
            false
        }
    }
}

internal fun loadGuideMarkdown(context: Context, topic: GuideTopic, backendId: String): String? {
    for (path in guideCandidates(context, topic, backendId)) {
        try {
            return context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: IOException) {
            // Try fallback locale.
        }
    }
    return null
}

/**
 * Full-screen reading dialog for in-app model and parameter guides.
 * Using its own Dialog window guarantees that opening a parameter guide from inside a
 * ModalBottomSheet returns cleanly to that sheet on both back button and system back gesture.
 */
@Composable
internal fun GuideDialog(
    title: String,
    subtitle: String?,
    topic: GuideTopic,
    backendId: String,
    backDescription: String,
    activeConditions: Set<String> = emptySet(),
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val colors = MaterialTheme.colorScheme
    val markdown = remember(backendId, topic, configuration) {
        loadGuideMarkdown(context, topic, backendId).orEmpty()
    }
    val blocks = remember(markdown, activeConditions) {
        parseMarkdown(filterConditionalBlocks(markdown, activeConditions))
    }

    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        val light = colors.background.luminance() > .5f
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window
            if (window != null) WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        Box(
            Modifier.fillMaxSize().background(colors.background).safeDrawingPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp)
                        .padding(start = 8.dp, end = 20.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, backDescription)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            title,
                            Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleLarge.copy(letterSpacing = (-0.2).sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = .45f))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp).padding(top = 16.dp, bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    blocks.forEachIndexed { index, block ->
                        MarkdownBlockView(block, isFirst = index == 0)
                    }
                }
            }
        }
    }
}

private sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class BulletList(val items: List<String>) : MarkdownBlock
    data class OrderedList(val items: List<Pair<String, String>>) : MarkdownBlock
    data class Callout(val lines: List<String>) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data object Divider : MarkdownBlock
}

private val OrderedItemPattern = Regex("""^(\d+)\.\s+(.*)$""")
private val TableDividerPattern = Regex("""^\|?(\s*:?-{3,}:?\s*\|)+\s*:?-{3,}:?\s*\|?$""")
private val ConditionStartPattern = Regex("""^<!--\s*when:([a-z0-9_]+)\s*-->$""")
private val ConditionEndPattern = Regex("""^<!--\s*/when\s*-->$""")

private fun filterConditionalBlocks(source: String, activeConditions: Set<String>): String {
    val stack = ArrayDeque<Boolean>()
    val kept = mutableListOf<String>()
    for (line in source.replace("\r\n", "\n").lines()) {
        val trimmed = line.trim()
        val start = ConditionStartPattern.matchEntire(trimmed)
        when {
            start != null -> stack.addLast(start.groupValues[1] in activeConditions)
            ConditionEndPattern.matches(trimmed) -> if (stack.isNotEmpty()) stack.removeLast()
            stack.all { it } -> kept += line
        }
    }
    return kept.joinToString("\n")
}

private fun parseMarkdown(source: String): List<MarkdownBlock> {
    val lines = source.replace("\r\n", "\n").lines()
    val blocks = mutableListOf<MarkdownBlock>()
    var index = 0

    while (index < lines.size) {
        val raw = lines[index]
        val trimmed = raw.trim()

        if (trimmed.isEmpty()) {
            index++
            continue
        }

        if (trimmed == "---" || trimmed == "***") {
            blocks += MarkdownBlock.Divider
            index++
            continue
        }

        if (trimmed.startsWith("#")) {
            val level = trimmed.takeWhile { it == '#' }.length
            val text = trimmed.drop(level).trim()
            if (level in 1..3 && text.isNotEmpty()) {
                blocks += MarkdownBlock.Heading(level, text)
                index++
                continue
            }
        }

        if (trimmed.startsWith(">")) {
            val quoteLines = mutableListOf<String>()
            while (index < lines.size && lines[index].trim().startsWith(">")) {
                quoteLines += lines[index].trim().removePrefix(">").trim()
                index++
            }
            blocks += MarkdownBlock.Callout(quoteLines.filter { it.isNotEmpty() })
            continue
        }

        if (trimmed.startsWith("|") && index + 1 < lines.size && TableDividerPattern.matches(lines[index + 1].trim())) {
            val headers = splitTableRow(trimmed)
            index += 2
            val rows = mutableListOf<List<String>>()
            while (index < lines.size && lines[index].trim().startsWith("|")) {
                rows += splitTableRow(lines[index].trim())
                index++
            }
            blocks += MarkdownBlock.Table(headers, rows)
            continue
        }

        if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
            val items = mutableListOf<String>()
            while (index < lines.size) {
                val candidate = lines[index].trim()
                when {
                    candidate.startsWith("- ") || candidate.startsWith("* ") -> {
                        items += candidate.drop(2).trim()
                        index++
                    }
                    candidate.isNotEmpty() && lines[index].startsWith("  ") && items.isNotEmpty() -> {
                        items[items.lastIndex] = "${items.last()} $candidate"
                        index++
                    }
                    else -> break
                }
            }
            blocks += MarkdownBlock.BulletList(items)
            continue
        }

        val firstOrdered = OrderedItemPattern.matchEntire(trimmed)
        if (firstOrdered != null) {
            val items = mutableListOf<Pair<String, String>>()
            while (index < lines.size) {
                val candidate = lines[index].trim()
                val match = OrderedItemPattern.matchEntire(candidate)
                when {
                    match != null -> {
                        items += match.groupValues[1] to match.groupValues[2].trim()
                        index++
                    }
                    candidate.isNotEmpty() && lines[index].startsWith("  ") && items.isNotEmpty() -> {
                        val (number, existing) = items.last()
                        items[items.lastIndex] = number to "$existing $candidate"
                        index++
                    }
                    else -> break
                }
            }
            blocks += MarkdownBlock.OrderedList(items)
            continue
        }

        val paragraphLines = mutableListOf<String>()
        while (index < lines.size) {
            val line = lines[index].trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(">") ||
                line.startsWith("- ") || line.startsWith("* ") ||
                line == "---" || line == "***" ||
                OrderedItemPattern.matches(line) ||
                (line.startsWith("|") && index + 1 < lines.size && TableDividerPattern.matches(lines[index + 1].trim()))
            ) {
                break
            }
            paragraphLines += line
            index++
        }
        if (paragraphLines.isNotEmpty()) {
            blocks += MarkdownBlock.Paragraph(paragraphLines.joinToString("\n"))
        } else {
            index++
        }
    }

    return blocks
}

private fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

@Composable
private fun MarkdownBlockView(block: MarkdownBlock, isFirst: Boolean) {
    val colors = MaterialTheme.colorScheme
    when (block) {
        is MarkdownBlock.Heading -> {
            val topPadding = when {
                isFirst -> 0.dp
                block.level <= 2 -> 12.dp
                else -> 6.dp
            }
            val style = when (block.level) {
                1 -> MaterialTheme.typography.headlineSmall
                2 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                else -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            }
            val color = if (block.level == 3) colors.primary else colors.onSurface
            Text(
                inlineMarkdown(block.text),
                Modifier.padding(top = topPadding).semantics { heading() },
                style = style,
                color = color,
            )
        }

        is MarkdownBlock.Paragraph -> {
            Text(
                inlineMarkdown(block.text),
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 23.sp),
                color = colors.onSurface.copy(alpha = .92f),
            )
        }

        is MarkdownBlock.BulletList -> {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                block.items.forEach { item ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                        Box(
                            Modifier.padding(top = 9.dp).size(5.dp)
                                .clip(CircleShape).background(colors.primary.copy(alpha = .75f)),
                        )
                        Text(
                            inlineMarkdown(item),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 23.sp),
                            color = colors.onSurface.copy(alpha = .92f),
                        )
                    }
                }
            }
        }

        is MarkdownBlock.OrderedList -> {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                block.items.forEach { (number, item) ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                        Text(
                            "$number.",
                            Modifier.widthIn(min = 20.dp),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                                lineHeight = 23.sp,
                            ),
                            color = colors.primary,
                        )
                        Text(
                            inlineMarkdown(item),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 23.sp),
                            color = colors.onSurface.copy(alpha = .92f),
                        )
                    }
                }
            }
        }

        is MarkdownBlock.Callout -> {
            StudioCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.width(3.dp).fillMaxHeight()
                            .clip(CircleShape).background(colors.primary.copy(alpha = .65f)),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        block.lines.forEach { line ->
                            Text(
                                inlineMarkdown(line),
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        is MarkdownBlock.Table -> {
            val columnCount = maxOf(block.headers.size, block.rows.maxOfOrNull { it.size } ?: 0)
            if (columnCount == 0) return
            StudioCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                Row(
                    Modifier.fillMaxWidth().background(colors.surfaceContainerHigh)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    for (col in 0 until columnCount) {
                        Text(
                            inlineMarkdown(block.headers.getOrElse(col) { "" }),
                            Modifier.weight(if (col == 0 && columnCount >= 3) 1.15f else 1f),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                block.rows.forEach { row ->
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = .45f))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        for (col in 0 until columnCount) {
                            Text(
                                inlineMarkdown(row.getOrElse(col) { "" }),
                                Modifier.weight(if (col == 0 && columnCount >= 3) 1.15f else 1f),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    lineHeight = 19.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = if (col == 0) colors.onSurface else colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        MarkdownBlock.Divider -> {
            HorizontalDivider(
                Modifier.padding(vertical = 4.dp),
                color = colors.outlineVariant.copy(alpha = .5f),
            )
        }
    }
}

@Composable
private fun inlineMarkdown(text: String): AnnotatedString {
    val colors = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    return remember(text, colors, uriHandler) {
        buildAnnotatedString {
            var index = 0
            while (index < text.length) {
                when {
                    text.startsWith("**", index) -> {
                        val end = text.indexOf("**", index + 2)
                        if (end > index + 2) {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.onSurface)) {
                                append(text.substring(index + 2, end))
                            }
                            index = end + 2
                        } else {
                            append("**")
                            index += 2
                        }
                    }
                    text[index] == '`' -> {
                        val end = text.indexOf('`', index + 1)
                        if (end > index + 1) {
                            withStyle(
                                SpanStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    background = colors.surfaceContainerHigh,
                                    color = colors.onSurface,
                                ),
                            ) {
                                append(" ${text.substring(index + 1, end)} ")
                            }
                            index = end + 1
                        } else {
                            append('`')
                            index++
                        }
                    }
                    text[index] == '[' -> {
                        val labelEnd = text.indexOf("](", index + 1)
                        val urlEnd = if (labelEnd > index + 1) text.indexOf(')', labelEnd + 2) else -1
                        val url = if (urlEnd > labelEnd + 2) text.substring(labelEnd + 2, urlEnd).trim() else ""
                        if (url.startsWith("https://") || url.startsWith("http://")) {
                            withLink(
                                LinkAnnotation.Url(
                                    url = url,
                                    styles = TextLinkStyles(
                                        style = SpanStyle(
                                            color = colors.primary,
                                            fontWeight = FontWeight.Medium,
                                            textDecoration = TextDecoration.Underline,
                                        ),
                                    ),
                                    linkInteractionListener = { runCatching { uriHandler.openUri(url) } },
                                ),
                            ) {
                                append(text.substring(index + 1, labelEnd))
                            }
                            index = urlEnd + 1
                        } else {
                            append('[')
                            index++
                        }
                    }
                    else -> {
                        val nextBold = text.indexOf("**", index).takeIf { it >= 0 } ?: text.length
                        val nextCode = text.indexOf('`', index).takeIf { it >= 0 } ?: text.length
                        val nextLink = text.indexOf('[', index).takeIf { it >= 0 } ?: text.length
                        val next = minOf(nextBold, nextCode, nextLink)
                        if (next == index) {
                            append(text[index])
                            index++
                        } else {
                            append(text.substring(index, next))
                            index = next
                        }
                    }
                }
            }
        }
    }
}
