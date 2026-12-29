package io.github.harryzhou2000.codex

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.tables.TableCell

private val bodyStyle = TextStyle(fontSize = 16.sp, lineHeight = 25.sp, letterSpacing = 0.sp,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
private val cellStyle = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = 0.sp)
private val headings = listOf(24 to 31, 21 to 28, 18 to 25, 17 to 24, 16 to 23, 15 to 22)

@Composable fun Markdown(chat: Chat, text: String) {
    // Finish the current parse during streaming, then jump to the newest snapshot.
    val input by rememberUpdatedState(text)
    val blocks by produceState<List<Block>?>(null, chat) {
        snapshotFlow { input }.conflate().collect { source ->
            value = withContext(Dispatchers.Default) {
                try { Reader.blocks(source) }
                catch (_: Exception) { listOf(Block.Rich(listOf(Run(source)))) }
            }
        }
    }
    val ready = blocks
    if (ready == null) Spacer(Modifier.height(22.dp))
    else SelectionContainer { BlockColumn(chat, ready) }
}

@Composable private fun BlockColumn(chat: Chat, blocks: List<Block>, depth: Int = 0, quote: Boolean = false,
                                   tableStyle: TextStyle? = null) {
    Column {
        var skip = 0
        blocks.forEachIndexed { index, block ->
            if (index < skip) return@forEachIndexed
            if (index > 0) Spacer(Modifier.height(when {
                block is Block.Rich && block.heading > 0 -> 19.dp
                (blocks[index - 1] as? Block.Rich)?.heading?.let { it > 0 } == true -> 7.dp
                block is Block.Rule || blocks[index - 1] is Block.Rule -> 16.dp
                depth > 0 || tableStyle != null -> 6.dp
                else -> 11.dp
            }))
            when (block) {
                is Block.Rich -> {
                    val header = headings.getOrNull(block.heading - 1)
                    val style = when {
                        header != null -> bodyStyle.copy(fontSize = header.first.sp, lineHeight = header.second.sp,
                            fontWeight = FontWeight.SemiBold, letterSpacing = (-.32).sp)
                        tableStyle != null -> tableStyle
                        quote -> bodyStyle.copy(color = colors.onSurfaceVariant)
                        else -> bodyStyle
                    }
                    InlineText(chat, block, style, when {
                        header != null -> Modifier.semantics { heading() }
                        tableStyle != null -> Modifier.fillMaxWidth()
                        else -> Modifier
                    })
                }
                Block.Rule -> HorizontalDivider(color = colors.outlineVariant)
                is Block.Quote -> {
                    val bar = colors.primary.copy(alpha = .6f)
                    Column(Modifier.drawWithCache {
                        val width = 3.dp.toPx()
                        val x = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - width
                        onDrawBehind {
                            drawRoundRect(bar, androidx.compose.ui.geometry.Offset(x, 0f),
                                androidx.compose.ui.geometry.Size(width, size.height),
                                androidx.compose.ui.geometry.CornerRadius(width / 2))
                        }
                    }.padding(start = 15.dp, top = 2.dp, bottom = 2.dp)) {
                        BlockColumn(chat, block.body, depth, quote = true)
                    }
                }
                is Block.Listing -> ListBlockView(chat, block, depth, quote)
                is Block.Media -> if (mediaType(block.ref).startsWith("image/")) {
                    var end = index + 1
                    while ((blocks.getOrNull(end) as? Block.Media)?.let { mediaType(it.ref).startsWith("image/") } == true) end++
                    skip = end
                    DisableSelection {
                        PhotoStrip {
                            for (i in index until end) {
                                val photo = blocks[i] as Block.Media
                                Embed(chat, Part(ref = photo.ref, type = "image"), photo.title)
                            }
                        }
                    }
                } else DisableSelection { Embed(chat, Part(ref = block.ref), block.title) }
                is Block.Table -> MarkdownTable(chat, block)
                is Block.Code -> CodePanel(chat, block)
            }
        }
    }
}

@Composable private fun InlineText(chat: Chat, block: Block.Rich, style: TextStyle, modifier: Modifier) {
    val accent = colors.primary
    val ink = colors.onSurface
    val text = remember(block, chat, accent) {
        val linkStyle = TextLinkStyles(style = SpanStyle(color = accent, textDecoration = TextDecoration.Underline),
            pressedStyle = SpanStyle(background = accent.copy(alpha = .14f)))
        buildAnnotatedString {
            for (run in block.runs) {
                val start = length
                append(run.text)
                if (start == length) continue
                if (run.bold) addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
                if (run.italic) addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
                if (run.strike) addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), start, length)
                if (run.mono) addStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = .90.em,
                    letterSpacing = 0.sp), start, length)
                run.link?.let { url ->
                    addLink(LinkAnnotation.Clickable(url, linkStyle) {
                        chat.state.link(url, chat.row.cwd, chat.id)
                    }, start, length)
                }
            }
        }
    }
    // Paint rounded inline code behind the actual glyph range without adding characters to copied text.
    val code = remember(text) { text.spanStyles.filter { it.item.fontFamily == FontFamily.Monospace } }
    if (code.isEmpty()) Text(text, modifier, style = style)
    else {
        var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
        Text(text, modifier.drawWithCache {
            val ranges = layout?.let { result -> code.map { result.getPathForRange(it.start, it.end) } }.orEmpty()
            val radius = 4.dp.toPx()
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = ink.copy(alpha = .085f).toArgb()
                this.style = android.graphics.Paint.Style.FILL_AND_STROKE
                strokeWidth = 2.dp.toPx()
                pathEffect = android.graphics.CornerPathEffect(radius)
            }
            onDrawBehind {
                drawIntoCanvas { canvas -> ranges.forEach { canvas.nativeCanvas.drawPath(it.asAndroidPath(), paint) } }
            }
        }, style = style, onTextLayout = { layout = it })
    }
}

@Composable private fun ListBlockView(chat: Chat, list: Block.Listing, depth: Int, quote: Boolean) {
    val last = (list.start ?: 0) + list.entries.lastIndex
    val gutter = if (list.start == null) 21.dp else (16 + last.toString().length * 9).dp
    Column(verticalArrangement = Arrangement.spacedBy(if (list.tight) 4.dp else 10.dp)) {
        list.entries.forEachIndexed { index, entry ->
            Row {
                DisableSelection {
                    Box(Modifier.width(gutter).height(with(LocalDensity.current) { 25.sp.toDp() })
                        .padding(end = 7.dp), contentAlignment = Alignment.Center) {
                        when {
                            entry.checked != null -> Box(Modifier.size(15.dp).clip(RoundedCornerShape(4.dp))
                                .background(if (entry.checked) colors.primary else Color.Transparent)
                                .border(1.dp, if (entry.checked) colors.primary else colors.outline, RoundedCornerShape(4.dp)),
                                contentAlignment = Alignment.Center) {
                                if (entry.checked) Icon(IconSet.Check, "Completed", Modifier.size(13.dp), tint = colors.onPrimary)
                                else Spacer(Modifier.size(12.dp).semantics { contentDescription = "Pending" })
                            }
                            list.start != null -> Text("${list.start + index}.", style = bodyStyle,
                                fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant, maxLines = 1)
                            else -> Box(Modifier.size(5.dp).border(1.dp, colors.onSurfaceVariant, CircleShape)
                                .background(if (depth % 2 == 0) colors.onSurfaceVariant else Color.Transparent, CircleShape))
                        }
                    }
                }
                BlockColumn(chat, entry.body, depth + 1, quote)
            }
        }
    }
}

@Composable private fun MarkdownTable(chat: Chat, table: Block.Table) {
    val border = colors.outlineVariant
    val bg = colors.surfaceContainerHigh
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
        .border(1.dp, border, RoundedCornerShape(13.dp))) {
        val widths = remember(maxWidth, table, density, measure) {
            val count = table.rows.maxOf { it.size }
            val natural = List(count) { col ->
                val widest = table.rows.take(30).maxOf { row ->
                    val content = row.getOrNull(col)?.body?.firstOrNull()
                    if (content is Block.Media) 160.dp else {
                        val sample = (content as? Block.Rich)?.text.orEmpty().take(64)
                        val px = measure.measure(sample, style = cellStyle.copy(fontWeight = FontWeight.Medium),
                            softWrap = false, maxLines = 1).size.width
                        with(density) { px.toDp() } + 26.dp
                    }
                }
                widest.coerceIn(66.dp, 210.dp)
            }
            val slack = (maxWidth - natural.fold(0.dp, Dp::plus)).coerceAtLeast(0.dp)
            natural.map { it + slack / count.coerceAtLeast(1) }
        }
        Column(Modifier.horizontalScroll(rememberScrollState(), overscrollEffect = rememberEdge(true))) {
            table.rows.forEachIndexed { i, cells ->
                if (i > 0) HorizontalDivider(Modifier.width(widths.fold(0.dp, Dp::plus)), color = border)
                Row(if (i == 0) Modifier.background(bg) else Modifier) {
                    widths.forEachIndexed { col, width ->
                        val cell = cells.getOrNull(col)
                        val align = when (cell?.alignment) {
                            TableCell.Alignment.RIGHT -> TextAlign.Right
                            TableCell.Alignment.CENTER -> TextAlign.Center
                            else -> TextAlign.Start
                        }
                        Box(Modifier.width(width).padding(horizontal = 11.dp, vertical = 9.dp)) {
                            BlockColumn(chat, cell?.body.orEmpty(), tableStyle = cellStyle.copy(textAlign = align,
                                fontWeight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal))
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun CodePanel(chat: Chat, block: Block.Code) {
    val state = chat.state
    val context = LocalContext.current
    val language = block.lang.lowercase()
    val dark = colors.surface.luminance() < .5f
    val source = remember(block.source, language, dark) { highlight(block.source, language, dark) }
    var copied by remember(block.source) { mutableStateOf(false) }
    if (copied) LaunchedEffect(Unit) { delay(1600); copied = false }
    val tone = colors.surfaceContainer
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(tone)) {
        DisableSelection {
            Line(Modifier.background(colors.surfaceContainerHigh).padding(start = 14.dp, end = 6.dp)) {
                Text(block.lang.ifBlank { "Code" }, Modifier.weight(1f), color = colors.onSurfaceVariant,
                    style = cellStyle, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (language in setOf("html", "md", "markdown")) TextButton({
                    state.job {
                        val asset = withContext(Dispatchers.IO) {
                            state.vault.document(block.source, if (language == "html") "preview.html" else "preview.md")
                        }
                        state.show(asset, chat.row.cwd + "/inline", link = null)
                    }
                }) { Text("Preview") }
                TextButton({ context.copyValue(block.source); copied = true }) {
                    Icon(if (copied) IconSet.Check else copyIcon, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (copied) "Copied" else "Copy", fontSize = 13.sp)
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Text(source, Modifier.horizontalScroll(rememberScrollState(), overscrollEffect = rememberEdge(true)).padding(14.dp),
            fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp, letterSpacing = 0.sp)
    }
}
