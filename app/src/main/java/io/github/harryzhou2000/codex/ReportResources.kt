package io.github.harryzhou2000.codex

import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

internal val Opened.directory: String get() =
    origin.replace('\\', '/').substringBeforeLast('/', "").ifEmpty { if (origin.startsWith('/')) "/" else "" }

internal fun Opened.manifestKey(path: String) = "manifest/${asset.digest}/$directory/$path"

internal class ReportFile(val asset: Asset, val stylesheet: ByteArray? = null)

/** One sequential reader per open report. Link-only targets never enter this queue. */
internal class ReportResources(private val state: SessionState, private val opened: Opened,
                               private val retain: (Asset) -> Unit = {}) {
    private val dir = opened.directory
    private val vault = state.vault
    private var remaining = minOf(vault.budget, 256L shl 20)
    private val loaded = mutableMapOf<String, Asset?>()
    private val prepared = mutableMapOf<String, ReportFile?>()
    private val urls = mutableMapOf<String, String>()
    private var cssBudget = 2L shl 20
    var missing = 0
        private set
    // Only this table is read from WebView worker threads. A parent stylesheet
    // is published after its child assets have been resolved.
    val nested = ConcurrentHashMap<String, ReportFile>()

    private fun resolve(ref: String, base: String): String? {
        if (base.isBlank() || !Reader.localRef(ref)) return null
        return runCatching { RemotePath.absolute(state.resolve(ref, base)) }.getOrNull()
    }

    suspend fun read(ref: String): Asset? = resolve(ref, dir)?.let { readPath(it) }

    private suspend fun readPath(path: String): Asset? {
        if (path in loaded) return loaded[path]
        if (loaded.size >= Reader.MAX_REFS) return null
        val mime = fileMediaType(path)
        if (mime.substringBefore('/') !in setOf("image", "video", "audio", "font") && mime != "text/css") return null
        val key = opened.manifestKey(path)
        val saved = vault.lookup(key)
        val cached = saved ?: if (state.canPreview(path, dir)) vault.lookup(path) else null
        val refresh = opened.revision != 0L && !opened.resourcesLoaded
        val asset = if ((refresh || cached == null) && remaining > 0 && state.online && state.readable(path)) {
            try {
                val limit = if (mime == "text/css") minOf(cssBudget, remaining) else remaining
                state.fetch(android.net.Uri.encode(path, "/:"), dir, "", refresh, limit).also { remaining -= it.size }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                cached
            }
        } else cached
        if (asset != null && asset != saved) vault.bind(key, asset)
        if (asset != null) retain(asset)
        loaded[path] = asset
        return asset
    }

    suspend fun prepare(ref: String): ReportFile? = resolve(ref, dir)?.let { preparePath(it, 0) }

    private suspend fun preparePath(path: String, depth: Int): ReportFile? {
        if (path in prepared) return prepared[path]
        if (prepared.size >= Reader.MAX_REFS) return null
        prepared[path] = null // Stop recursive imports, including aliases with dot segments.
        val asset = readPath(path) ?: return null
        if (asset.mime != "text/css") return ReportFile(asset).also { prepared[path] = it }
        if (asset.size > cssBudget || depth >= 8) return null
        cssBudget -= asset.size
        val css = vault.resolve(asset)?.readText() ?: return null
        val base = RemotePath.parent(path)
        val children = linkedMapOf<String, String>()
        val rewritten = Reader.rewriteCss(css) { ref ->
            val child = resolve(ref, base) ?: return@rewriteCss null
            if (child in prepared && prepared[child] == null) return@rewriteCss null
            val url = urls.getOrPut(child) {
                if (urls.size >= Reader.MAX_REFS) return@rewriteCss null
                "/asset/css-${urls.size}"
            }
            children[url] = child
            Reader.ORIGIN + url
        }
        for ((url, child) in children) {
            if (nested.containsKey(url)) continue
            val file = preparePath(child, depth + 1)
            if (file == null) missing++ else nested[url] = file
        }
        return ReportFile(asset, rewritten.toByteArray()).also { prepared[path] = it }
    }
}
