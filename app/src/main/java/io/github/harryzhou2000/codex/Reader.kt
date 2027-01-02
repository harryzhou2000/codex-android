package io.github.harryzhou2000.codex

import java.util.Base64
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.safety.Safelist

object Reader {
    private val extensions = listOf(TablesExtension.create(), AutolinkExtension.create(),
        StrikethroughExtension.create(), TaskListItemsExtension.create())
    private val parser = Parser.builder().extensions(extensions).build()
    // File previews pass the rendered HTML through the same sanitizer as HTML reports.
    private val renderer = HtmlRenderer.builder().extensions(extensions).build()

    fun blocks(text: String): List<Block> = displayBlocks(parser.parse(text))

    private val markdownCss = """
        :root{color-scheme:light dark;--ink:#202124;--paper:#fff;--quiet:#596169;--rule:#dfE2e6;--soft:#f4f5f7;--link:#2264ab}
        @media(prefers-color-scheme:dark){:root{--ink:#efefef;--paper:#090909;--quiet:#c0c2c6;--rule:#343538;--soft:#1c1d20;--link:#92beff}}
        body{font:16px/1.63 system-ui,sans-serif;color:var(--ink);background:var(--paper);
          margin:auto;max-width:44rem;padding:18px 19px 48px;overflow-wrap:anywhere}
        body>:first-child{margin-top:0}
        h1,h2,h3,h4,h5,h6{line-height:1.32;margin:1.2em 0 .45em;letter-spacing:-.018em;font-weight:600}
        h1{font-size:1.55rem}h2{font-size:1.34rem}h3{font-size:1.15rem}h4,h5,h6{font-size:1rem}
        p,ul,ol,pre,blockquote,table{margin:0 0 .85rem}li{margin:.25rem 0}
        ul,ol{padding-inline-start:1.55em}li>ul,li>ol,li>p,blockquote>:last-child{margin-bottom:0}
        a{color:var(--link);text-underline-offset:.18em}hr{border:0;border-top:1px solid var(--rule);margin:1.4rem 0}
        blockquote{color:var(--quiet);padding-inline-start:.9rem;border-inline-start:3px solid var(--link)}
        pre,code{font: .9em/1.55 monospace;letter-spacing:normal;background:var(--soft);border-radius:.35rem;padding:.1em .3em}
        pre{display:block;overflow:auto;padding:.85rem;border-radius:.8rem}pre code{font-size:1em;padding:0}
        table{display:block;overflow:auto;border-spacing:0;border:1px solid var(--rule);border-radius:.75rem}
        th,td{padding:.5em .8em;font-size:.9em;vertical-align:top;min-width:4em;max-width:19em}
        th{background:var(--soft);font-weight:600}td{border-top:1px solid var(--rule)}
        img,video,audio{max-width:100%;border-radius:.75rem;height:auto}audio{height:48px}
    """.trimIndent()

    const val ORIGIN = "https://appassets.androidplatform.net"
    internal const val MAX_REFS = 2048
    private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val drive = Regex("""^[A-Za-z]:[/\\]""")
    internal fun localRef(ref: String): Boolean = ref.isNotBlank() && ref.length <= 4096 &&
        ref.none { it.code < 32 } && !ref.replace('\\', '/').startsWith("//") &&
        (!scheme.containsMatchIn(ref) || drive.containsMatchIn(ref) || ref.startsWith("file:///", true))

    // Rewrite local stylesheet dependencies to opaque asset URLs before a
    // stylesheet reaches the WebView. Never grant network or file access.
    private val cssUrl = Regex("""(?i)url\(\s*(?:"([^"]*)"|'([^']*)'|([^\s'")]+))\s*\)|@import\s+(?:"([^"]*)"|'([^']*)')""")
    internal fun rewriteCss(css: String, register: (String) -> String?): String = cssUrl.replace(css) { match ->
        val ref = match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (ref.startsWith('#')) return@replace match.value
        val url = if (localRef(ref)) register(ref) else null
        val prefix = if (match.value.startsWith('@')) "@import " else ""
        """${prefix}url("${url.orEmpty()}")"""
    }
    data class Page(val html: String, val refs: Map<String, String>, val resources: Set<String>, val omitted: Int)
    fun page(source: String, markdown: Boolean): Page {
        require(source.length <= 4_194_304) { "Document is too large for preview" }
        val raw = if (markdown) {
            val rendered = Jsoup.parseBodyFragment(renderer.render(parser.parse(source)))
            // Render task state as text before sanitization. No interactive form controls survive.
            rendered.select("input[type=checkbox]").forEach {
                it.replaceWith(org.jsoup.nodes.TextNode(if (it.hasAttr("checked")) "☑ " else "☐ "))
            }
            rendered.select("img[src]").forEach { image ->
                val kind = mediaType(image.attr("src")).substringBefore('/')
                if (kind == "video" || kind == "audio") image.tagName(kind).attr("controls", "controls")
            }
            rendered.body().html()
        } else source
        val allow = Safelist.relaxed().addTags("del", "hr", "section", "article", "main", "details", "summary",
            "figure", "figcaption", "header", "footer", "nav", "video", "audio", "source")
            .addAttributes(":all", "id", "class", "style")
            .addAttributes("video", "src", "controls", "poster")
            .addAttributes("audio", "src", "controls").addAttributes("source", "src", "type")
            .removeProtocols("img", "src", "http", "https")
            .removeProtocols("a", "href", "http", "https", "ftp", "mailto")
        val original = Jsoup.parse(raw)
        // Frames and plugins must never run. Keep their local targets available
        // as explicit file links, including reports with embedded PDF viewers.
        original.select("iframe[src], embed[src], object[data]").forEach { el ->
            val ref = el.attr(if (el.tagName() == "object") "data" else "src").trim()
            if (localRef(ref)) {
                el.replaceWith(org.jsoup.nodes.Element("a").attr("href", ref)
                    .text(el.attr("title").ifBlank { "Open ${ref.cleanName()}" }))
            } else el.remove()
        }
        original.select("img").forEach { image ->
            if (image.attr("src").isBlank()) {
                val candidates = image.attr("srcset").ifBlank {
                    image.closest("picture")?.selectFirst("source[srcset]")?.attr("srcset").orEmpty()
                }
                val source = image.attr("data-src").ifBlank { candidates.substringBefore(',').trim().substringBefore(' ') }
                if (source.isNotBlank()) image.attr("src", source)
            }
            val ref = image.attr("src")
            when (mediaType(ref)) {
                "application/pdf", "text/html", "text/markdown" -> if (image.closest("a") == null) {
                    image.replaceWith(org.jsoup.nodes.Element("a").attr("href", ref)
                        .text(image.attr("alt").ifBlank { "Open ${ref.cleanName()}" }))
                }
            }
        }
        val doc = Jsoup.parseBodyFragment(Jsoup.clean(original.body().html(), allow))
        val refs = linkedMapOf<String, String>()
        val keys = mutableMapOf<String, String>()
        val resources = linkedSetOf<String>()
        var omitted = 0
        fun register(ref: String, resource: Boolean): String? {
            if (ref.isBlank() || ref.length > 4096 || ref.any { it.code < 32 } ||
                ref.replace('\\', '/').startsWith("//")) return null
            // Web links may be opened explicitly through the app's confirmation
            // dialog. They are never eligible for an automatic resource read.
            if (!localRef(ref) && (resource ||
                    !(ref.startsWith("https://", true) || ref.startsWith("http://", true)))) return null
            val key = keys.getOrPut(ref) {
                if (refs.size >= MAX_REFS) { omitted++; return null }
                "/asset/${refs.size}".also { refs[it] = ref }
            }
            if (resource) resources.add(key)
            return ORIGIN + key
        }
        // Keep local report typography and layout. External URLs, forms, scripts
        // and remote imports never reach the WebView network stack.
        fun style(value: String) = rewriteCss(value.takeIf { it.length <= 262144 && '<' !in it }.orEmpty()) {
            register(it, true)
        }
        val styles = style(original.select("style").joinToString("\n") { it.data() })
        doc.select("[style]").forEach { el -> el.attr("style", style(el.attr("style"))) }
        val sheets = StringBuilder()
        original.select("link[rel=stylesheet]").take(8).forEach { el ->
            val ref = el.attr("href").trim()
            if (mediaType(ref) == "text/css") {
                register(ref, true)?.let { sheets.append("""<link rel="stylesheet" href="$it">""") }
            }
        }
        doc.select("[src], [poster], a[href]").forEach { el ->
            for (attr in listOf("src", "poster", "href")) {
                if (!el.hasAttr(attr)) continue
                val ref = el.attr(attr).trim()
                if (attr == "href" && ref.startsWith("#")) continue
                val url = register(ref, attr != "href")
                if (url == null) el.removeAttr(attr) else el.attr(attr, url)
            }
        }
        // Unlinked media also needs a way into the native viewer. Preserve
        // existing anchors, including gallery thumbnails linking to originals.
        doc.select("img[src]:not(a img)").forEach { image ->
            image.wrap("""<a href="${image.attr("src")}"></a>""")
        }
        doc.select("audio,video").forEach { media ->
            val src = media.attr("src").ifBlank { media.selectFirst("source[src]")?.attr("src").orEmpty() }
            if (src.isNotEmpty() && media.closest("a") == null)
                media.after("""<a href="$src">Open ${media.tagName()}</a>""")
        }
        doc.select("audio,video").attr("controls", "controls").attr("preload", "metadata")
        val policy = "default-src 'none'; img-src 'self'; media-src 'self'; font-src 'self'; style-src 'self' 'unsafe-inline'; base-uri 'none'; form-action 'none'"
        val css = if (markdown) markdownCss else "body{font:16px/1.6 sans-serif;margin:18px;overflow-wrap:anywhere}img,video,audio{max-width:100%}" +
            "pre,table{display:block;overflow:auto}pre,code{background:#8882;border-radius:6px;padding:3px}td,th{padding:5px;border:1px solid #8886}"
        val head = """<meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="Content-Security-Policy" content="$policy"><meta name="color-scheme" content="light dark"><style>$css</style>"""
        return Page("<!DOCTYPE html><html><head>$head$sheets<style>$styles</style></head>${doc.body().outerHtml()}</html>",
            refs, resources, omitted)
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

    fun parse(item: Json, turn: String, entry: Json? = null): Message? {
        val id = item.str("id")
        if (id.isBlank()) return null
        val kind = item.str("type")
        fun msg(role: String, text: String, links: List<String> = emptyList()) =
            Message(id, role, listOf(Part(text)), turn, links = links)
        return when (kind) {
            "userMessage" -> Message(id, "user", item.entries("content").mapNotNull(::content), turn, item.str("clientId"))
            "agentMessage", "plan" -> msg("assistant", item.str("text")).copy(timeMs = item.itemTime(entry))
            "commandExecution" -> msg("command", item.str("command").lineSequence().first().take(120)).copy(
                delivery = item.str("status"), detail = listOf(item.str("cwd"), item.str("command"),
                    item.str("aggregatedOutput"), item.opt("exitCode")?.let { "Exit $it" })
                    .filterNotNull().joinToString("\n").take(256_000))
            "fileChange" -> {
                val changes = item.entries("changes")
                msg("changes", if (changes.size == 1) "Edited 1 file" else "Edited ${changes.size} files", changes.map { it.str("path") }).copy(
                    delivery = item.str("status"), detail = changes.joinToString("\n\n") {
                        val kind = it.optJSONObject("kind")
                        "${kind?.str("type").orEmpty()} ${it.str("path")} ${kind?.str("move_path").orEmpty()}\n${it.str("diff")}"
                    }.take(256_000))
            }
            "imageView" -> Message(id, "image", listOfNotNull(content(item)), turn, detail = item.str("path"))
            "webSearch" -> msg("search", item.str("query")).copy(detail = item.toString(2))
            "reasoning" -> null // Summary text belongs only to the live activity line.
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
