package io.github.harryzhou2000.codex

import org.json.JSONArray
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

const val DEFAULT_CACHE_BYTES = 4L shl 30
private val hashRegex = Regex("[0-9a-f]{64}")
fun String.cleanName(): String = substringAfterLast('/').substringAfterLast('\\')
    .replace(Regex("[\\u0000-\\u001F<>:\"|?*]"), "_").takeLast(128).ifBlank { "attachment" }

fun mediaType(name: String, hint: String = ""): String =
    fileMediaType(name.substringBefore('?').substringBefore('#'), hint)

// After URL decoding, '#' can be part of an actual host filename.
fun fileMediaType(name: String, hint: String = ""): String =
    when (name.cleanName().substringAfterLast('.').lowercase()) {
        "png" -> "image/png"
        "bmp" -> "image/bmp"
        "heif" -> "image/heif"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "heic" -> "image/heic"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "pdf" -> "application/pdf"
        "svg" -> "image/svg+xml"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "html", "htm" -> "text/html"
        "md", "markdown" -> "text/markdown"
        "css" -> "text/css"
        else -> hint.substringBefore(';').ifBlank { "application/octet-stream" }
    }

data class Draft(val text: String = "", val files: List<Asset> = emptyList())

/** Store a private, profile-specific index separately from immutable file bytes. */
class Vault(private val root: File, initialBudget: Long = DEFAULT_CACHE_BYTES) {
    @Volatile var budget = initialBudget
        private set
    @Synchronized fun resize(bytes: Long) {
        require(bytes > 0)
        budget = bytes
        evict(0)
    }
    private val blobs = File(root, "content").apply { mkdirs() }
    private val index = File(root, "index").apply { mkdirs() }
    // The vault already partitions by profile, host key, account and Codex home.
    // A changed profile boundary must not inherit older extra folders.
    fun folders(host: Host): Set<String> = read(host.readable.grantKey)?.let { data ->
        JSONArray(data).strings().mapNotNull(RemotePath::grantable).toSet()
    }.orEmpty()
    fun saveFolders(host: Host, folders: Set<String>) {
        save(host.readable.grantKey, JSONArray(folders.toList()).toString())
    }

    private val draftFile = File(root, "drafts")
    private val drafts = if (draftFile.isFile) Json(draftFile.readText()) else Json()
    private val draftLock = Any()
    private val writer = Any()
    private var dirty = false
    fun draft(thread: String): Draft = synchronized(draftLock) {
        val saved = drafts.optJSONObject(thread) ?: return@synchronized Draft()
        Draft(saved.str("text"), saved.entries("files").map(Asset::from))
    }
    fun updateDraft(thread: String, value: Draft) = synchronized(draftLock) {
        if (value.text.isEmpty() && value.files.isEmpty()) drafts.remove(thread)
        else drafts.put(thread, obj("text" to value.text, "files" to JSONArray(value.files.map(Asset::json))))
        dirty = true
    }

    // Serialize writes so background saves can never overwrite a newer lifecycle flush.
    fun flushDrafts() = synchronized(writer) {
        val text = synchronized(draftLock) {
            if (!dirty) return
            dirty = false
            drafts.toString()
        }
        try { atomicText(draftFile, text) }
        catch (e: Exception) {
            synchronized(draftLock) { dirty = true }
            throw e
        }
    }

    private val leases = mutableMapOf<String, Int>()
    private val pinFile = File(root, "pins")
    private val pins = if (pinFile.exists()) pinFile.readLines().toMutableSet() else mutableSetOf()
    private val bundles = File(root, "bundles")
    private val saved = if (bundles.exists()) Json(bundles.readText()) else Json()
    private fun bundleKey(asset: Asset, base: String) = (asset.digest + "\u0000" + base).digest()
    @Synchronized fun pinnedPage(asset: Asset, base: String) = saved.has(bundleKey(asset, base))
    @Synchronized fun savePage(asset: Asset, base: String, dependencies: Collection<Asset>, keep: Boolean) {
        val key = bundleKey(asset, base)
        if (keep) saved.put(key, JSONArray((dependencies + asset).map { it.digest }.distinct()))
        else saved.remove(key)
        atomicText(bundles, saved.toString())
    }
    init {
        blobs.listFiles()?.filter { it.name.endsWith(".partial") }?.forEach { it.delete() }
    }
    private fun path(hash: String): File {
        require(hashRegex.matches(hash))
        return File(blobs, hash)
    }
    fun resolve(asset: Asset): File? = path(asset.digest).takeIf { it.isFile && it.length() == asset.size }
        ?.also { it.setLastModified(System.currentTimeMillis()) }
    fun bytes() = blobs.listFiles().orEmpty().sumOf { it.length() }
    @Synchronized fun hold(asset: Asset) { leases[asset.digest] = (leases[asset.digest] ?: 0) + 1 }
    @Synchronized fun release(asset: Asset) {
        val n = leases[asset.digest] ?: return
        if (n == 1) leases.remove(asset.digest) else leases[asset.digest] = n - 1
    }
    @Synchronized fun pin(asset: Asset, value: Boolean) {
        if (value) pins.add(asset.digest) else pins.remove(asset.digest)
        atomicText(pinFile, pins.joinToString("\n"))
    }
    @Synchronized fun pinned(asset: Asset) = asset.digest in pins

    @Synchronized private fun evict(needed: Long) {
        val protected = saved.keys().asSequence().flatMap { saved.getJSONArray(it).strings() }.toHashSet()
        synchronized(draftLock) {
            for (thread in drafts.keys()) drafts.getJSONObject(thread).entries("files").forEach { protected.add(it.str("digest")) }
        }
        val files = blobs.listFiles().orEmpty().filter { hashRegex.matches(it.name) }
        var used = files.sumOf { it.length() }
        for (file in files.sortedBy { it.lastModified() }) {
            if (used + needed <= budget) break
            if (file.name in pins || file.name in leases || file.name in protected) continue
            val old = file.length()
            if (file.delete()) used -= old
        }
        require(needed == 0L || used + needed <= budget) { "Cache full. Unpin unused files before retrying." }
    }

    fun ingest(input: InputStream, name: String, hint: String = "", expected: String? = null,
               length: Long? = null, progress: (Long) -> Unit = {}): Asset {
        val tmp = File.createTempFile("fetch", ".partial", blobs)
        try {
            val md = MessageDigest.getInstance("SHA-256")
            var size = 0L
            tmp.outputStream().buffered().use { out ->
                val buf = ByteArray(128 * 1024)
                var checkAt = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    size += n
                    require(size <= budget) { "File exceeds the cache budget" }
                    require(length == null || size <= length) { "File grew during download" }
                    if (size >= checkAt) {
                        require(root.usableSpace > 32L shl 20) { "Low device storage" }
                        progress(size)
                        checkAt = size + 1024 * 1024
                    }
                    md.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
            val digest = md.digest().hex()
            check((expected == null || expected == digest) && (length == null || size == length)) {
                "File changed or was truncated. Try again."
            }
            val target = path(digest)
            synchronized(this) {
                if (!target.exists() || target.length() != size) {
                    evict(size)
                    Files.move(tmp.toPath(), target.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
                }
                target.setLastModified(System.currentTimeMillis())
            }
            return Asset(digest, name.cleanName(), fileMediaType(name, hint), size)
        } finally { tmp.delete() }
    }

    fun document(text: String, name: String): Asset = text.byteInputStream().use { ingest(it, name) }
    fun bind(ref: String, asset: Asset) = save("ref/$ref", asset.json().toString())
    fun lookup(ref: String): Asset? = read("ref/$ref")?.let { Asset.from(Json(it)) }?.takeIf { resolve(it) != null }
    fun save(key: String, text: String) = atomicText(File(index, key.digest()), text)
    fun read(key: String) = File(index, key.digest()).takeIf { it.isFile }?.readText()
    fun persist(thread: String, messages: List<Message>) =
        save("history/$thread", JSONArray(messages.filterNot { it.role == "summary" }.takeLast(600).map(Message::json)).toString())
    fun history(thread: String) = read("history/$thread")?.let {
        // Pre-0.1.10 snapshots stored reasoning summaries as expandable actions.
        JSONArray(it).objects().filterNot { item -> item.str("role") == "summary" }.map(Message::from)
    }.orEmpty()

    private fun atomicText(file: File, value: String) {
        val tmp = File.createTempFile("index", ".new", file.parentFile)
        try {
            tmp.writeText(value)
            Files.move(tmp.toPath(), file.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
        } finally { tmp.delete() }
    }
}
