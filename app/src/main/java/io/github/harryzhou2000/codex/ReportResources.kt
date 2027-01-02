package io.github.harryzhou2000.codex

import kotlinx.coroutines.CancellationException

internal val Opened.directory: String get() =
    origin.substringBeforeLast('/', "").ifEmpty { if (origin.startsWith('/')) "/" else "" }

internal fun Opened.manifestKey(path: String) = "manifest/${asset.digest}/$directory/$path"

/** One sequential reader per open report. Link-only targets never enter this queue. */
internal class ReportResources(private val state: SessionState, private val opened: Opened) {
    private val dir = opened.directory
    private val vault = state.vault
    private var remaining = minOf(vault.budget, 256L shl 20)
    private val loaded = mutableMapOf<String, Asset?>()

    suspend fun read(ref: String): Asset? {
        if (dir.isBlank()) return null
        val path = runCatching { RemotePath.absolute(state.resolve(ref, dir)) }.getOrNull() ?: return null
        if (path in loaded) return loaded[path]
        val mime = fileMediaType(path)
        if (mime.substringBefore('/') !in setOf("image", "video", "audio") && mime != "text/css") return null
        val key = opened.manifestKey(path)
        val saved = vault.lookup(key)
        val cached = saved ?: if (state.canPreview(path, dir)) vault.lookup(path) else null
        val refresh = opened.revision != 0L
        val asset = if ((refresh || cached == null) && remaining > 0 && state.online && state.readable(path)) {
            try {
                state.fetch(ref, dir, "", refresh, remaining).also { remaining -= it.size }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                cached
            }
        } else cached
        if (asset != null && asset != saved) vault.bind(key, asset)
        loaded[path] = asset
        return asset
    }
}
