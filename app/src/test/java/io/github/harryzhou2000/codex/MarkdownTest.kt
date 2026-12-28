package io.github.harryzhou2000.codex

import org.commonmark.ext.gfm.tables.TableCell
import org.junit.Assert.*
import org.junit.Test

class MarkdownTest {
    @Test fun structureAndInlineStylesSurvive() {
        val text = "## A **clear** title\n\nA _short_ ~~old~~ `run()`  \nnext line\n\n---\n\n> A **quote**"
        val result = Reader.blocks(text)
        val title = result.first() as Block.Rich
        assertEquals(2, title.heading)
        assertEquals("A clear title", title.text)
        assertEquals("clear", title.runs.single { it.bold }.text)
        val body = result[1] as Block.Rich
        assertEquals("A short old run()\nnext line", body.text)
        assertEquals("short", body.runs.single { it.italic }.text)
        assertEquals("old", body.runs.single { it.strike }.text)
        assertEquals("run()", body.runs.single { it.mono }.text)
        assertSame(Block.Rule, result[2])
        assertEquals("A quote", ((result[3] as Block.Quote).body.single() as Block.Rich).text)
    }

    @Test fun listsKeepTheirNumbersTasksAndWidgets() {
        val list = Reader.blocks("3. Choose a build\n   - [x] Debug\n   - [ ] Preview\n4. ![Play](test.mp4)")
            .single() as Block.Listing
        assertEquals(3, list.start)
        val children = list.entries.first().body.last() as Block.Listing
        assertEquals(listOf(true, false), children.entries.map { it.checked })
        assertEquals(Block.Media("test.mp4", "Play"), list.entries.last().body.single())
        val doc = Reader.page("- [x] Done\n- [ ] Later\n\n~~old~~", true).html
        assertTrue(doc.contains("☑") && doc.contains("☐") && doc.contains("<del>old</del>"))
        assertFalse(doc.contains("<input"))
    }

    @Test fun richTablesKeepLinksAndAlignment() {
        val result = Reader.blocks("| File | Total |\n| --- | ---: |\n| [**Clip**](video.mp4) | `24` |")
        val cells = (result.single() as Block.Table).rows.last()
        val link = (cells.first().body.single() as Block.Rich).runs.single()
        assertTrue(link.bold)
        assertEquals("video.mp4", link.link)
        assertEquals(TableCell.Alignment.RIGHT, cells.last().alignment)
        assertTrue((cells.last().body.single() as Block.Rich).runs.single().mono)
    }

    @Test fun inlineMediaDoesNotBreakNearbyStyles() {
        val result = Reader.blocks("**before ![Image](img.png) after**\n\n~~~Kotlin title\n  val x = 1  \n~~~")
        assertTrue((result[0] as Block.Rich).runs.first().bold)
        assertEquals(Block.Media("img.png", "Image"), result[1])
        assertTrue((result[2] as Block.Rich).runs.last().bold)
        assertEquals(Block.Code("Kotlin", "  val x = 1  "), result.last())
    }

    @Test fun childrenAreExclusiveAndSortedByRecency() {
        fun child(id: String, time: Long?, modified: Long, side: Boolean = false) = ThreadRow.from(obj(
            "id" to id, "parentThreadId" to "p", "attachedToThreadId" to "p",
            "threadSource" to if (side) "tui_side_chat" else null, "updatedAt" to modified, "recencyAt" to time))
        val data = listOf(child("one", 12, 90), child("two", 30, 20), child("three", null, 60, true),
            child("three", 10, 4, true), child("four", 32, 80, true),
            ThreadRow.from(obj("id" to "other", "attachedToThreadId" to "p")))
        val groups = data.relatedGroups("p")
        assertEquals(listOf("two", "one"), groups[RelatedKind.Agent]!!.map { it.id })
        assertEquals(listOf("three", "four"), groups[RelatedKind.Side]!!.map { it.id })
        assertEquals("other", groups[RelatedKind.Other]!!.single().id)
        assertTrue(data.relatedGroups("unrelated").isEmpty())
        assertEquals("recency_at", relatedQuery("parentThreadId", "p", "").str("sortKey"))
        assertEquals("desc", relatedQuery("attachedToThreadId", "p", "next").str("sortDirection"))
    }

    @Test fun highlightingDoesNotAlterTheCode() {
        val source = "val name = \"// text\"\nif (name != null) print(name)  // test\n"
        for (night in listOf(true, false)) {
            val marked = highlight(source, "kotlin", night)
            assertEquals(source, marked.text)
            assertTrue(marked.spanStyles.size >= 5)
            assertTrue(highlight(source, "text", night).spanStyles.isEmpty())
            assertTrue(highlight(source.repeat(600), "kotlin", night).spanStyles.isEmpty())
        }
    }
}
