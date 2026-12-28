package io.github.harryzhou2000.codex

import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.node.*
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.safety.Safelist
import java.util.Base64

sealed interface Block {
    data class Rich(val html: String) : Block
    data class Code(val lang: String, val source: String) : Block
    data class Media(val ref: String, val title: String) : Block
    data class Table(val rows: List<List<String>>) : Block
}

object Reader {
    private val extensions = listOf(TablesExtension.create(), AutolinkExtension.create())
    private val parser = Parser.builder().extensions(extensions).build()
    private val renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).build()
    private val media = setOf("text/html", "text/markdown")
    private fun isMedia(ref: String) = mediaType(ref).let {
        it in media || it.startsWith("image/") || it.startsWith("video/") || it.startsWith("audio/")
    }

    // Build one list of display blocks and keep image loading out of the Markdown parser.
    fun blocks(text: String): List<Block> = buildList {
        var node = parser.parse(text).firstChild
        while (node != null) {
            when (val current = node) {
                is FencedCodeBlock -> add(Block.Code(current.info.orEmpty(), current.literal.trimEnd()))
                is IndentedCodeBlock -> add(Block.Code("", current.literal.trimEnd()))
                is org.commonmark.ext.gfm.tables.TableBlock -> {
                    val dom = Jsoup.parseBodyFragment(renderer.render(current))
                    add(Block.Table(dom.select("tr").map { row -> row.children().map { it.text() } }))
                }
                else -> {
                    val dom = Jsoup.parseBodyFragment(renderer.render(current))
                    val elements = dom.select("img, a[href]").filter {
                        it.tagName() == "img" || (isMedia(it.attr("href")) && it.selectFirst("img") == null)
                    }
                    val markers = mutableListOf<Block.Media>()
                    // An unpredictable separator keeps user text from becoming a reference.
                    val token = java.util.UUID.randomUUID().toString()
                    for (el in elements) {
                        val image = el.tagName() == "img"
                        val path = el.attr(if (image) "src" else "href")
                        val title = if (image) el.attr("alt") else el.text()
                        markers += Block.Media(path, title)
                        el.replaceWith(org.jsoup.nodes.TextNode(token))
                    }
                    dom.body().html().split(token).forEachIndexed { i, fragment ->
                        if (Jsoup.parseBodyFragment(fragment).text().isNotBlank()) add(Block.Rich(fragment))
                        markers.getOrNull(i)?.let { add(it) }
                    }
                }
            }
            node = node.next
        }
    }

    const val ORIGIN = "https://appassets.androidplatform.net"
    data class Page(val html: String, val refs: Map<String, String>)
    fun page(source: String, markdown: Boolean): Page {
        require(source.length <= 4_194_304) { "Document is too large for preview" }
        val raw = if (markdown) renderer.render(parser.parse(source)) else source
        val allow = Safelist.relaxed().addTags("section", "article", "main", "details", "summary",
            "figure", "figcaption", "header", "footer", "video", "audio", "source")
            .addAttributes(":all", "id", "class", "style")
            .addAttributes("video", "src", "controls", "poster")
            .addAttributes("audio", "src", "controls").addAttributes("source", "src", "type")
            .removeProtocols("img", "src", "http", "https")
            .removeProtocols("a", "href", "http", "https", "ftp", "mailto")
        val doc = Jsoup.parse(Jsoup.clean(raw, allow))
        val original = Jsoup.parse(raw)
        val refs = linkedMapOf<String, String>()
        // Keep local report typography and layout. External URLs, forms, scripts
        // and remote imports never reach the WebView network stack.
        val styles = original.select("style").joinToString("\n") { it.data() }
            .takeIf { it.length <= 262144 && '<' !in it && !it.contains("@import", true) }.orEmpty()
        val sheets = StringBuilder()
        original.select("link[rel=stylesheet]").take(8).forEach { el ->
            val ref = el.attr("href")
            if (ref.isNotBlank() && !ref.contains(':') && !ref.startsWith('/') && mediaType(ref) == "text/css") {
                val key = "/asset/${refs.size}"
                refs[key] = ref
                sheets.append("""<link rel="stylesheet" href="$ORIGIN$key">""")
            }
        }
        doc.select("[src], [poster], a[href]").forEach { el ->
            for (attr in listOf("src", "poster", "href")) {
                if (!el.hasAttr(attr)) continue
                val rawRef = el.attr(attr)
                // A file URL is interpreted only as a host path, never as Android file access.
                val ref = if (rawRef.startsWith("file:///", true)) rawRef.drop(7) else rawRef
                if (attr == "href" && ref.startsWith("#")) continue
                if (ref.isBlank() || refs.size >= 80 || ref.length > 4096 || ref.contains("://") ||
                    ref.startsWith("//") || ref.startsWith("data:") || ref.startsWith("javascript:", true)) {
                    el.removeAttr(attr)
                } else {
                    val key = "/asset/${refs.size}"
                    refs[key] = ref
                    el.attr(attr, ORIGIN + key)
                }
            }
        }
        doc.select("audio,video").attr("controls", "controls").attr("preload", "metadata")
        val policy = "default-src 'none'; img-src 'self'; media-src 'self'; style-src 'self' 'unsafe-inline'; base-uri 'none'; form-action 'none'"
        val css = "body{font:16px/1.6 sans-serif;margin:18px;overflow-wrap:anywhere}img,video,audio{max-width:100%}" +
            "pre,table{display:block;overflow:auto}pre,code{background:#8882;border-radius:6px;padding:3px}td,th{padding:5px;border:1px solid #8886}"
        val head = """<meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="Content-Security-Policy" content="$policy"><meta name="color-scheme" content="light dark"><style>$css</style>"""
        return Page("<!DOCTYPE html><html><head>$head$sheets<style>$styles</style></head>${doc.body().outerHtml()}</html>", refs)
    }
}

class HistoryParser(private val vault: Vault) {
    fun media(ref: String, hint: String): Part {
        if (ref.isBlank()) return Part("Unavailable $hint")
        if (!ref.startsWith("data:")) return Part(ref = ref, type = hint, asset = vault.lookup(ref))
        return runCatching {
            val header = ref.substringBefore(',')
            require(header.endsWith(";base64") && ref.length < 32 * 1024 * 1024)
            val mime = header.substringAfter("data:").substringBefore(';')
            val asset = Base64.getDecoder().wrap(ref.substringAfter(',').byteInputStream()).use {
                vault.ingest(it, "Embedded $hint", mime)
            }
            Part(type = hint, asset = asset)
        }.getOrElse { Part("Invalid or oversized $hint") }
    }

    fun content(item: Json): Part? = item.optJSONObject("imageRef")?.let {
        Part(ref = "image-ref:" + it.toString(), type = "image")
    } ?: when (item.str("type")) {
        "text", "inputText", "outputText" -> Part(item.str("text"))
        "image", "inputImage", "audio", "inputAudio" -> {
            val audio = item.str("type").contains("audio", true)
            val label = if (audio) "audio" else "image"
            val url = if (item.has("data") && item.str("mimeType").startsWith("$label/"))
                "data:${item.str("mimeType")};base64,${item.str("data")}"
            else item.str("url", item.str("${label}Url", item.str("${label}_url")))
            media(url, label)
        }
        "localImage", "imageView" -> media(item.str("path"), "image")
        "localAudio" -> media(item.str("path"), "audio")
        "imageGeneration" -> if (item.str("savedPath").isNotBlank()) media(item.str("savedPath"), "image")
            else item.str("result").takeIf { it.isNotEmpty() }?.let { media("data:image/png;base64,$it", "image") }
        else -> null
    }

    fun parse(item: Json, turn: String): Message? {
        val id = item.str("id")
        if (id.isBlank()) return null
        val kind = item.str("type")
        fun msg(role: String, text: String, links: List<String> = emptyList()) =
            Message(id, role, listOf(Part(text)), turn, links = links)
        return when (kind) {
            "userMessage" -> Message(id, "user", item.entries("content").mapNotNull(::content), turn, item.str("clientId"))
            "agentMessage", "plan" -> msg("assistant", item.str("text"))
            "commandExecution" -> msg("command", item.str("command").lineSequence().first().take(120)).copy(
                delivery = item.str("status"), detail = listOf(item.str("cwd"), item.str("command"),
                    item.str("aggregatedOutput"), item.opt("exitCode")?.let { "Exit $it" })
                    .filterNotNull().joinToString("\n").take(256_000))
            "fileChange" -> {
                val changes = item.entries("changes")
                msg("changes", "Edited ${changes.size} file(s)", changes.map { it.str("path") }).copy(
                    delivery = item.str("status"), detail = changes.joinToString("\n\n") {
                        val kind = it.optJSONObject("kind")
                        "${kind?.str("type").orEmpty()} ${it.str("path")} ${kind?.str("move_path").orEmpty()}\n${it.str("diff")}"
                    }.take(256_000))
            }
            "imageView" -> Message(id, "image", listOfNotNull(content(item)), turn, detail = item.str("path"))
            "webSearch" -> msg("search", item.str("query")).copy(detail = item.toString(2))
            "reasoning" -> item.optJSONArray("summary")?.strings()?.takeIf { it.isNotEmpty() }?.let {
                msg("summary", "Reasoning summary").copy(detail = it.joinToString("\n"))
            }
            "collabAgentToolCall" -> msg("agents", item.str("tool"), item.optJSONArray("receiverThreadIds")?.strings().orEmpty())
            "subAgentActivity" -> msg("agents", item.str("kind"), listOf(item.str("agentThreadId")))
            "contextCompaction" -> msg("status", "Context compacted")
            "dynamicToolCall", "functionCallOutput", "mcpToolCall" -> {
                val parts = (item.entries("contentItems") + item.entries("output") +
                    item.optJSONObject("result")?.entries("content").orEmpty()).mapNotNull(::content)
                val summary = listOf(item.str("server"), item.str("tool", item.str("name", kind)))
                    .filter(String::isNotEmpty).joinToString(" · ")
                val detail = listOf(item.str("arguments"), item.str("error"),
                    if (item.opt("output") is String) item.str("output") else "",
                    parts.joinToString("\n") { it.text }).filter(String::isNotBlank).joinToString("\n")
                Message(id, "tool", listOf(Part(summary)) + parts.filter { it.asset != null || it.ref.isNotEmpty() },
                    turn, delivery = item.str("status"), detail = detail.take(256_000))
            }
            else -> content(item)?.let { Message(id, "tool", listOf(it), turn) }
        }
    }
}
