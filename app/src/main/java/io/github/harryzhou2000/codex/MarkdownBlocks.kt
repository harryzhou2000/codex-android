package io.github.harryzhou2000.codex

import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.node.*

// Plain data keeps parsing off the UI thread. Styles survive nested emphasis and media boundaries.
data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false,
               val mono: Boolean = false, val strike: Boolean = false, val link: String? = null)

sealed interface Block {
    data class Rich(val runs: List<Run>, val heading: Int = 0) : Block {
        val text get() = runs.joinToString("") { it.text }
    }
    data class Code(val lang: String, val source: String) : Block
    data class Media(val ref: String, val title: String) : Block
    data class Quote(val body: List<Block>) : Block
    data object Rule : Block
    data class Entry(val body: List<Block>, val checked: Boolean?)
    data class Listing(val start: Int?, val tight: Boolean, val entries: List<Entry>) : Block
    data class Cell(val body: List<Block>, val alignment: TableCell.Alignment?)
    data class Table(val rows: List<List<Cell>>) : Block
}

private fun Node.children(): Sequence<Node> = generateSequence(firstChild) { it.next }

internal fun displayBlocks(parent: Node, depth: Int = 0): List<Block> = buildList {
    require(depth <= 24) { "Markdown nesting too deep" }
    for (node in parent.children()) when (node) {
        is Heading -> addAll(inlineBlocks(node, node.level))
        is Paragraph -> addAll(inlineBlocks(node))
        is ThematicBreak -> add(Block.Rule)
        is HtmlBlock -> add(Block.Rich(listOf(Run(node.literal.removeSuffix("\n")))))
        is BlockQuote -> add(Block.Quote(displayBlocks(node, depth + 1)))
        is ListBlock -> {
            val entries = node.children().filterIsInstance<ListItem>().map { item ->
                val check = item.firstChild as? TaskListItemMarker
                Block.Entry(displayBlocks(item, depth + 1), check?.isChecked)
            }.toList()
            add(Block.Listing((node as? OrderedList)?.markerStartNumber, node.isTight, entries))
        }
        is FencedCodeBlock -> add(Block.Code(node.info.orEmpty().trim().takeWhile { !it.isWhitespace() },
            node.literal.removeSuffix("\n")))
        is IndentedCodeBlock -> add(Block.Code("", node.literal.removeSuffix("\n")))
        is TableBlock -> {
            val rows = node.children().flatMap { it.children() }.map { row ->
                row.children().filterIsInstance<TableCell>().map { Block.Cell(inlineBlocks(it), it.alignment) }.toList()
            }.toList()
            if (rows.isNotEmpty()) add(Block.Table(rows))
        }
    }
}

private fun inlineBlocks(node: Node, heading: Int = 0): List<Block> {
    val result = mutableListOf<Block>()
    val runs = mutableListOf<Run>()
    fun flush() {
        if (runs.any { it.text.isNotBlank() }) result += Block.Rich(runs.toList(), heading)
        runs.clear()
    }
    fun visit(parent: Node, style: Run, depth: Int) {
        require(depth <= 100) { "Markdown inline nesting too deep" }
        for (child in parent.children()) when (child) {
            is Text -> runs += style.copy(text = child.literal)
            is HtmlInline -> runs += style.copy(text = child.literal)
            is HardLineBreak -> runs += style.copy(text = "\n")
            is SoftLineBreak -> runs += style.copy(text = " ")
            is Code -> runs += style.copy(text = child.literal, mono = true)
            is Image -> {
                flush()
                // Even inside a list, only explicit embeds produce widgets.
                val alt = buildString {
                    child.accept(object : AbstractVisitor() {
                        override fun visit(text: Text) { append(text.literal) }
                        override fun visit(code: Code) { append(code.literal) }
                    })
                }
                result += Block.Media(child.destination, alt)
            }
            is Link -> visit(child, style.copy(link = child.destination), depth + 1)
            is StrongEmphasis -> visit(child, style.copy(bold = true), depth + 1)
            is Emphasis -> visit(child, style.copy(italic = true), depth + 1)
            is Strikethrough -> visit(child, style.copy(strike = true), depth + 1)
            else -> visit(child, style, depth + 1)
        }
    }
    visit(node, Run(""), 0)
    flush()
    return result
}
