package io.github.harryzhou2000.codex

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

typealias Json = JSONObject

/** Only retain display fields and the existing cache partition hash in memory. */
class RemoteAccount private constructor(
    val scope: String, val provider: String, val email: String, val workspace: String, val plan: String
) {
    companion object {
        fun from(data: Json): RemoteAccount {
            val user = data.optJSONObject("account")
            val type = user?.str("type")
            val scope = listOf(data.str("userId"), type, user?.str("email"), user?.str("workspaceName"))
                .joinToString("\u0000").digest()
            val label = when (type) {
                "apiKey" -> "API key"
                "chatgpt" -> "ChatGPT"
                "amazonBedrock" -> "Amazon Bedrock"
                "gcp" -> "Google Cloud"
                null -> if (data.optBoolean("requiresOpenaiAuth")) "Signed out" else "No account reported"
                else -> "Other provider"
            }
            val profile = user?.takeIf { type == "chatgpt" }
            val plan = profile?.str("planType").orEmpty().takeUnless { it == "unknown" }.orEmpty()
                .split('_').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            return RemoteAccount(scope, label, profile?.str("email").orEmpty(), profile?.str("workspaceName").orEmpty(), plan)
        }
    }
}

fun obj(vararg fields: Pair<String, Any?>): Json = Json().also { o ->
    fields.forEach { (k, v) -> if (v != null) o.put(k, v) }
}
fun Json.str(k: String, fallback: String = "") = if (isNull(k)) fallback else optString(k, fallback)
fun Json.entries(k: String = "data"): List<Json> = optJSONArray(k)?.objects().orEmpty()
fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray.strings() = (0 until length()).mapNotNull { opt(it) as? String }
fun String.digest() = MessageDigest.getInstance("SHA-256").digest(toByteArray()).hex()
fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
fun ByteArray.base64(): String = Base64.getEncoder().encodeToString(this)

data class ReadLocations(val paths: List<String> = emptyList(), val defaults: Boolean = paths.isEmpty()) {
    val configured = paths.mapNotNull(RemotePath::location).distinctBy(RemotePath::key)

    // Preserve account-specific grants for unchanged single-folder profiles.
    val grantKey get() = when {
        defaults && paths.isEmpty() -> "folders/"
        !defaults && paths.size == 1 -> "folders/${paths.single()}"
        else -> "locations/$defaults/${JSONArray(paths)}"
    }

    companion object {
        fun from(o: Json): ReadLocations {
            val legacy = o.str("root")
            val paths = o.optJSONArray("roots")?.strings() ?: listOf(legacy).filter(String::isNotBlank)
            return ReadLocations(paths, o.optBoolean("includeDefaults", paths.isEmpty()))
        }
    }
}

data class Host(
    val id: String, val address: String, val port: Int, val user: String,
    val fingerprint: String, val readable: ReadLocations = ReadLocations(), val upload: String = "",
    val launcher: String = "codex", val imported: Boolean = false, val nickname: String = "",
    val legacyDeviceKey: Boolean = false
) {
    val title get() = nickname.ifBlank { address }
    val display get() = "$user@$address"
    fun json() = obj("id" to id, "address" to address, "port" to port, "user" to user,
        "pin" to fingerprint, "roots" to JSONArray(readable.paths), "includeDefaults" to readable.defaults,
        "upload" to upload, "launcher" to launcher, "imported" to imported,
        "nickname" to nickname, "legacyDeviceKey" to legacyDeviceKey)
    companion object {
        fun from(o: Json) = Host(o.getString("id"), o.getString("address"), o.getInt("port"),
            o.getString("user"), o.str("pin"), ReadLocations.from(o), o.str("upload"),
            o.str("launcher", "codex"), o.optBoolean("imported"), o.str("nickname"),
            o.optBoolean("legacyDeviceKey", !o.optBoolean("imported")))
    }
}

// Saved profiles stay in insertion order. A display preference can omit a
// newly added profile or still contain the ID of a removed one.
internal fun List<Host>.orderedByIds(ids: List<String>): List<Host> {
    if (ids.isEmpty()) return this
    val remaining = associateByTo(linkedMapOf()) { it.id }
    return ids.mapNotNull(remaining::remove) + remaining.values
}

internal fun List<Host>.withProfile(host: Host): List<Host> {
    val index = indexOfFirst { it.id == host.id }
    return if (index < 0) this + host else toMutableList().apply { this[index] = host }
}

enum class RelatedKind(val label: String) { Agent("Subagents"), Side("Side chats"), Other("Attached threads") }

val byRecency = compareByDescending<ThreadRow> { it.recent }
    .thenByDescending { it.updated }.thenByDescending { it.created }.thenByDescending { it.id }

// Spawn and attachment metadata can coexist. Route each child to a single list.
fun Collection<ThreadRow>.relatedGroups(owner: String): Map<RelatedKind, List<ThreadRow>> =
    filter { it.id != owner && (it.parent == owner || it.attached == owner) }
        .sortedWith(byRecency).distinctBy { it.id }.groupBy { it.kind ?: RelatedKind.Other }

data class ThreadRow(
    val id: String, val name: String, val preview: String, val cwd: String,
    val project: String, val updated: Long, val created: Long, val status: String,
    val model: String, val effort: String, val provider: String, val parent: String,
    val attached: String, val forked: String, val restricted: Boolean, val side: Boolean,
    val raw: Json
) {
    val title get() = name.ifBlank { preview.lineSequence().firstOrNull().orEmpty().take(100) }.ifBlank { "New session" }
    val active get() = status.startsWith("active")
    val recent get() = raw.optLong("recencyAt", updated)
    val kind get() = when {
        side -> RelatedKind.Side
        parent.isNotEmpty() || raw.optJSONObject("source")?.has("subAgent") == true -> RelatedKind.Agent
        attached.isNotEmpty() -> RelatedKind.Other
        else -> null
    }
    companion object {
        fun from(o: Json): ThreadRow {
            val state = o.optJSONObject("status")
            val flags = state?.optJSONArray("activeFlags")?.strings().orEmpty()
            val status = when {
                "waitingOnApproval" in flags -> "active · approval"
                "waitingOnUserInput" in flags -> "active · input"
                else -> state?.str("type") ?: "unknown"
            }
            val spawn = o.optJSONObject("source")?.optJSONObject("subAgent")?.optJSONObject("thread_spawn")
            val source = o.str("threadSource")
            val name = o.str("name").ifBlank { o.str("agentNickname", spawn?.str("agent_nickname").orEmpty()) }
            return ThreadRow(o.getString("id"), name, o.str("preview"),
                o.str("cwd"), o.str("projectId"), o.optLong("updatedAt", o.optLong("createdAt")),
                o.optLong("createdAt"), status, o.str("model"), o.str("reasoningEffort"),
                o.str("modelProvider"), o.str("parentThreadId", spawn?.str("parent_thread_id").orEmpty()), o.str("attachedToThreadId"),
                o.str("forkedFromId"), o.opt("canAcceptDirectInput") == false,
                source == "sideChat" || source == "side_chat" || source.endsWith("_side_chat"), Json().also { compact ->
                    o.keys().forEach { key -> if (key != "turns") compact.put(key, o.opt(key)) }
                })
        }
    }
}

data class Project(val id: String, val name: String, val roots: List<String>) {
    fun json() = obj("id" to id, "name" to name, "roots" to JSONArray(roots.map { obj("path" to it) }))
    companion object {
        fun from(data: Json) = Project(data.getString("id"), data.str("name").trim(),
            data.entries("roots").map { it.str("path") }.filter { it.isNotBlank() })
    }
}

/** Resolve server assignments first. Display names never become identity keys. */
class Projects(val all: List<Project> = emptyList()) {
    private fun normalized(path: String): String {
        val unix = path.replace('\\', '/').removePrefix("//?/").trimEnd('/').let {
            if (it.getOrNull(2) == ':') it.removePrefix("/") else it
        }
        return if (unix.getOrNull(1) == ':' || unix.startsWith("//")) unix.lowercase() else unix
    }
    private val byId = all.associateBy { it.id }
    private val roots = all.flatMap { p -> p.roots.map { normalized(it) to p } }
        .filter { it.first.isNotBlank() }.sortedByDescending { it.first.length }

    private fun lookup(row: ThreadRow): Project? {
        if (row.project.isNotBlank()) return byId[row.project]
        val cwd = normalized(row.cwd)
        val match = roots.firstOrNull { (root, _) -> RemotePath.within(root, cwd) } ?: return null
        if (roots.any { it.first == match.first && it.second.id != match.second.id }) return null
        return match.second
    }

    /** Prefer the most specific project root containing this checkout. */
    fun fileRoot(row: ThreadRow, allowed: String? = null): String? {
        val cwd = normalized(row.cwd)
        val candidates = lookup(row)?.roots.orEmpty().sortedByDescending {
            val root = normalized(it)
            if (RemotePath.within(root, cwd)) root.length else -1
        }
        return (candidates + row.cwd).firstNotNullOfOrNull { candidate ->
            val path = runCatching { RemotePath.absolute(candidate.replace('\\', '/').removePrefix("//?/")) }
                .getOrNull() ?: return@firstNotNullOfOrNull null
            if (allowed == null) return@firstNotNullOfOrNull RemotePath.grantable(path)
            val base = if (allowed.getOrNull(2) == ':' && path.startsWith(allowed, ignoreCase = true))
                allowed + path.drop(allowed.length) else path
            base.takeIf { RemotePath.within(allowed, it) }
        }
    }

    // Keep project assets available while SFTP is still discovering drives.
    // Restricted profiles never inherit these locations.
    fun defaultFolders(row: ThreadRow?, host: Host, home: String?): Set<String> = buildSet {
        if (!host.readable.defaults) return@buildSet
        RemotePath.grantable(host.upload)?.let(::add)
        if (row == null) return@buildSet
        fileRoot(row)?.let(::add)
        RemotePath.grantable(row.cwd)?.let(::add)
        home?.let { RemotePath.grantable(it) }?.let {
            add("$it/generated_images")
            if (host.upload.isBlank()) add("$it/$UPLOAD_FOLDER")
        }
    }

    fun key(row: ThreadRow): String {
        val assigned = row.project.ifBlank { lookup(row)?.id.orEmpty() }
        return if (assigned.isNotBlank()) "id/$assigned" else "cwd/${normalized(row.cwd)}"
    }
    fun title(row: ThreadRow): String = lookup(row)?.name?.takeIf { it.isNotBlank() }
        ?: row.raw.str("projectName").takeIf { it.isNotBlank() }
        ?: row.cwd.replace('\\', '/').trimEnd('/').substringAfterLast('/').ifBlank { "Unassigned" }
}

enum class Order(val label: String, val key: String, val dir: String) {
    Recent("Recent", "recency_at", "desc"), Updated("Updated", "updated_at", "desc"),
    Created("Newest", "created_at", "desc"), Oldest("Oldest", "created_at", "asc"),
    Name("Title", "updated_at", "desc");
    val description get() = when (this) {
        Recent -> "Recent activity"
        Updated -> "Last updated"
        Created -> "Newest first"
        Oldest -> "Oldest first"
        Name -> "Title A–Z"
    }
}

internal fun shortAge(seconds: Long, now: Long = System.currentTimeMillis() / 1000): String {
    if (seconds !in 1..253402300799L) return ""
    val elapsed = (now - seconds).coerceAtLeast(0)
    return when {
        elapsed < 60 -> "Now"
        elapsed < 3600 -> "${elapsed / 60}m"
        elapsed < 86400 -> "${elapsed / 3600}h"
        elapsed < 604800 -> "${elapsed / 86400}d"
        else -> java.time.Instant.ofEpochSecond(seconds).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern(if (elapsed < 31536000) "MMM d" else "MMM yy"))
    }
}

data class Usage(val used: Long, val window: Long, val total: Long) {
    val label: String get() = if (window <= 0) "$used tokens" else "${(used * 100.0 / window).toInt().coerceIn(0, 100)}% used"
    companion object {
        fun from(o: Json) = o.optJSONObject("last")?.let {
            Usage(it.optLong("totalTokens"), o.optLong("modelContextWindow"),
                o.optJSONObject("total")?.optLong("totalTokens") ?: 0)
        }
    }
}

data class Asset(val digest: String, val name: String, val mime: String, val size: Long) {
    fun json() = obj("digest" to digest, "name" to name, "mime" to mime, "size" to size)
    companion object {
        fun from(o: Json): Asset {
            val name = o.str("name")
            val stored = o.str("mime")
            val mime = if (stored == "application/octet-stream" || stored.isBlank()) fileMediaType(name) else stored
            return Asset(o.getString("digest"), name, mime, o.optLong("size"))
        }
    }
}
/** Document sets keep sibling filenames so relative links survive both upload and offline playback. */
fun List<Asset>.documentFolder(): String? {
    if (none { it.mime in setOf("text/html", "text/markdown") }) return null
    require(map { it.name.lowercase() }.distinct().size == size) { "Choose files with unique names for this document." }
    val reserved = Regex("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?")
    for (item in this) {
        val name = item.name
        require(name.isNotBlank() && name == name.cleanName() && !name.endsWith('.') &&
            name == name.trim() && !reserved.matches(name) && name.none { it in "[]" }) {
            "Rename $name before uploading with a document."
        }
    }
    return "docs-" + sortedBy { it.name }.joinToString("\u0000") { it.digest + it.name }.digest()
}

data class Part(val text: String = "", val ref: String = "", val type: String = "", val asset: Asset? = null) {
    fun json() = obj("text" to text, "ref" to ref, "type" to type, "asset" to asset?.json())
    companion object {
        fun from(o: Json) = Part(o.str("text"), o.str("ref"), o.str("type"), o.optJSONObject("asset")?.let(Asset::from))
    }
}
val Part.isPhoto get() = type == "image" || asset?.mime?.startsWith("image/") == true ||
    (ref.isNotBlank() && mediaType(ref).startsWith("image/"))

data class Message(
    val id: String, val role: String, val parts: List<Part>, val turn: String = "",
    val client: String = "", val delivery: String = "", val links: List<String> = emptyList(),
    val detail: String = "", val deferred: Boolean = false, val timeMs: Long? = null
) {
    val text get() = parts.joinToString("\n") { it.text }.trim()
    fun json() = obj("id" to id, "role" to role, "parts" to JSONArray(parts.map(Part::json)),
        "turn" to turn, "client" to client, "delivery" to delivery, "links" to JSONArray(links),
        "detail" to detail, "deferred" to deferred, "timeMs" to timeMs)
    companion object {
        fun from(o: Json) = Message(o.getString("id"), o.str("role"), o.entries("parts").map(Part::from),
            o.str("turn"), o.str("client"), o.str("delivery"), o.optJSONArray("links")?.strings().orEmpty(),
            o.str("detail"), o.optBoolean("deferred"), o.optLong("timeMs").validTime())
    }
}

private fun Long.validTime() = takeIf { it in 1L..253402300799999L }

internal fun Json.itemTime(entry: Json?): Long? =
    entry?.optLong("completedAtMs")?.validTime() ?: optLong("completedAtMs").validTime()
        ?: entry?.optLong("startedAtMs")?.validTime() ?: optLong("startedAtMs").validTime()

// Codex-generated turn IDs are UUIDv7. Only use their creation time as a
// visibly approximate fallback for old records without an item timestamp.
private val turnUuid = Regex("(?i)[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
internal fun Message.approximateTime(): Long? = turn.takeIf(turnUuid::matches)
    ?.take(13)?.replace("-", "")?.toLongOrNull(16)?.validTime()

val Message.timelineKey get() = if (client.isNotEmpty()) "client/$client" else "$turn/$id"
val Message.isAction get() = role != "user" && role != "assistant"

data class TimelineRow(val message: Message, val group: List<Message>? = null) {
    val key get() = if (group == null) message.timelineKey else "actions/${message.timelineKey}"
}

// Walk backwards so loading an older page does not change the key of a folded run.
// Expanded items remain separate lazy rows, including large diffs and media.
fun List<Message>.timeline(expanded: Set<String>): List<TimelineRow> = buildList {
    var end = this@timeline.size
    while (end > 0) {
        val newest = this@timeline[end - 1]
        var start = end - 1
        if (newest.isAction) while (start > 0) {
            val prev = this@timeline[start - 1]
            if (!prev.isAction || prev.turn != newest.turn) break
            start--
        }
        val run = this@timeline.subList(start, end)
        if (run.size >= 3) {
            val summary = TimelineRow(newest, run)
            if (run.any { it.timelineKey in expanded }) run.asReversed().forEach { add(TimelineRow(it)) }
            add(summary)
        } else run.asReversed().forEach { add(TimelineRow(it)) }
        end = start
    }
}

fun List<Message>.merge(next: Message): List<Message> {
    val index = indexOfFirst { (it.id == next.id && (it.turn == next.turn || it.turn.isBlank())) ||
        (next.client.isNotBlank() && next.client == it.client) }
    if (index < 0) return this + next
    val previous = get(index)
    val enriched = next.parts.map { part ->
        val local = previous.parts.firstOrNull { it.ref.isNotEmpty() && it.ref == part.ref }?.asset
        if (local == null || part.asset != null) part else part.copy(asset = local)
    }
    return toMutableList().also { it[index] = next.copy(parts = enriched, timeMs = next.timeMs ?: previous.timeMs) }
}

data class LocalUrl(val url: URI, val host: String, val port: Int) {
    fun forwarded(localPort: Int) = buildString {
        append(url.scheme.lowercase()).append("://127.0.0.1:").append(localPort)
        append(url.rawPath.ifEmpty { "/" })
        url.rawQuery?.let { append("?").append(it) }
        url.rawFragment?.let { append("#").append(it) }
    }
    companion object {
        fun parse(value: String): LocalUrl {
            val uri = URI(value.trim())
            require(uri.scheme?.lowercase() in setOf("http", "https") && uri.rawUserInfo == null)
            val host = when (uri.host?.lowercase()) {
                "localhost", "127.0.0.1" -> "127.0.0.1"
                "[::1]", "::1" -> "::1"
                else -> error("Only localhost, 127.0.0.1 or [::1] can be forwarded")
            }
            require(!uri.rawAuthority.endsWith(':'))
            val port = if (uri.port == -1) (if (uri.scheme.equals("https", true)) 443 else 80) else uri.port
            require(port in 1..65535)
            return LocalUrl(uri, host, port)
        }
    }
}
