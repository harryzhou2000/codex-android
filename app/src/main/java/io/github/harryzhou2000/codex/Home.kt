package io.github.harryzhou2000.codex

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.util.UUID
import kotlinx.coroutines.delay

private val laptop = ImageVector.Builder("Computer", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f) {
        moveTo(4f, 16f); verticalLineTo(6f); quadTo(4f, 4f, 6f, 4f); horizontalLineTo(18f)
        quadTo(20f, 4f, 20f, 6f); verticalLineTo(16f); close()
        moveTo(4f, 16f); lineTo(2f, 19f); lineTo(22f, 19f); lineTo(20f, 16f)
    }
}.build()
private val folderIcon = ImageVector.Builder("Folder", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f) {
        moveTo(2f, 7f); quadTo(2f, 4f, 5f, 4f); horizontalLineTo(9f); lineTo(12f, 7f)
        horizontalLineTo(19f); quadTo(22f, 7f, 22f, 10f); verticalLineTo(17f)
        quadTo(22f, 20f, 19f, 20f); horizontalLineTo(5f); quadTo(2f, 20f, 2f, 17f)
        close(); moveTo(2f, 10f); horizontalLineTo(22f)
    }
}.build()
private val composeIcon = ImageVector.Builder("Compose", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
        moveTo(12f, 4f); horizontalLineTo(6f); quadTo(3f, 4f, 3f, 7f); verticalLineTo(18f)
        quadTo(3f, 21f, 6f, 21f); horizontalLineTo(17f); quadTo(20f, 21f, 20f, 18f); verticalLineTo(12f)
        moveTo(9f, 15f); lineTo(10f, 11f); lineTo(18f, 3f)
        quadTo(19.5f, 1.5f, 21f, 3f); quadTo(22.5f, 4.5f, 21f, 6f); lineTo(13f, 14f); close()
    }
}.build()

@Composable private fun RunningIndicator() {
    val tint = colors.primary
    val angle = rememberInfiniteTransition(label = "Session activity").animateFloat(
        0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "Activity angle")
    Canvas(Modifier.size(13.dp)) {
        drawArc(tint, angle.value, 264f, false, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable fun SessionHome(app: Workspace, state: SessionState?, options: () -> Unit,
                            files: (ThreadRow?) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<Host?>(null) }
    var remove by remember { mutableStateOf<Host?>(null) }
    var password by remember { mutableStateOf<Host?>(null) }
    var searching by rememberSaveable { mutableStateOf(!state?.search.isNullOrEmpty()) }
    var create by remember { mutableStateOf(false) }
    var initial by remember { mutableStateOf<ThreadRow?>(null) }
    fun connect(host: Host) {
        if (app.pending || app.transfer.isNotBlank()) return
        if (host.imported) password = host else app.open(host)
    }
    fun start(row: ThreadRow?) { initial = row; create = true }
    fun closeSearch() { searching = false; state?.search = "" }
    BackHandler(searching) { closeSearch() }
    Column(Modifier.fillMaxSize()) {
        Line(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Codex", Modifier.weight(1f), fontSize = 24.sp, fontWeight = FontWeight.SemiBold,
                letterSpacing = (-.7).sp)
            Row(Modifier.clip(CircleShape).background(colors.surfaceContainer).padding(horizontal = 4.dp)) {
                if (state?.online == true) Glyph(IconSet.Refresh, "Refresh sessions") { state.refresh() }
                if (state != null) Glyph(IconSet.Search, "Search sessions") {
                    if (searching) closeSearch() else searching = true
                }
                Box {
                    Glyph(IconSet.MoreVert, "More options") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Add remote") }, {
                            menu = false
                            edit = Host(UUID.randomUUID().toString(), "", 22, "", "")
                        }, enabled = !app.pending && app.transfer.isBlank())
                        if (app.hosts.isNotEmpty()) DropdownMenuItem({ Text("Manage remotes") },
                            { menu = false; manage = true }, enabled = !app.pending && app.transfer.isBlank())
                        if (state?.online == true) {
                            DropdownMenuItem({ Text("New session") }, { menu = false; start(null) })
                            DropdownMenuItem({ Text("Files") }, { menu = false; files(null) })
                            DropdownMenuItem({ Text(if (state.archived) "Active sessions" else "Archived sessions") }, {
                                menu = false; state.archived = !state.archived; state.refresh()
                            })
                        }
                        DropdownMenuItem({ Text("Options") }, { menu = false; options() })
                        if (state != null) DropdownMenuItem({ Text("Disconnect") }, {
                            menu = false; app.stopRemote()
                        }, enabled = app.transfer.isBlank())
                    }
                }
            }
        }
        if (app.hosts.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(app.hosts, key = { it.id }) { host ->
                val current = state?.host?.id == host.id
                Surface({ if (!current || state?.online != true) connect(host) }, shape = CircleShape,
                    enabled = !app.pending && app.transfer.isBlank(),
                    contentColor = if (current) colors.onSurface else colors.onSurfaceVariant,
                    color = if (current) colors.surfaceContainerHigh else Color.Transparent) {
                    Row(Modifier.padding(horizontal = 13.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Box(Modifier.size(7.dp).background(if (current && state?.online == true)
                            Color(0xff4db774) else colors.outline, CircleShape))
                        Icon(laptop, null, Modifier.size(20.dp))
                        Text(host.title, fontSize = 16.sp, fontWeight = if (current) FontWeight.Medium else FontWeight.Normal)
                    }
                }
            }
        }
        if (app.pending) TextButton(app::disconnect, Modifier.align(Alignment.CenterHorizontally)) { Text("Cancel connection") }
        if (state == null) {
            Column(Modifier.weight(1f).padding(24.dp), verticalArrangement = Arrangement.Center) {
                Title(if (app.hosts.isEmpty()) "Your projects" else "Choose a remote")
                Spacer(Modifier.height(8.dp))
                Sub(if (app.hosts.isEmpty()) "Use ⋮ → Add remote to connect to your Codex sessions over SSH."
                    else "Select a computer above. Offline history is available in Manage remotes.")
                if (!app.pending) TextButton(app::sample) { Text("Try the offline reader") }
            }
        } else {
            AnimatedVisibility(searching) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Search(state.search, if (state.contentSearch) "Search messages" else "Search sessions") { state.search = it }
                    if (state.experimental) Line {
                        Checkbox(state.contentSearch, { state.contentSearch = it; state.refresh() })
                        Sub("Search full text")
                    }
                }
            }
            LaunchedEffect(state.search) {
                if (state.search.isNotBlank()) delay(320)
                state.refresh()
            }
            Line(Modifier.padding(start = 20.dp, end = 12.dp, top = 10.dp)) {
                Title(when { state.archived -> "Archived"; !state.online -> "Offline projects"; else -> "Projects" },
                    Modifier.weight(1f))
                var sort by remember { mutableStateOf(false) }
                Box {
                    TextButton({ sort = true }) {
                        Sub(state.order.label)
                        Icon(IconSet.ArrowDropDown, "Sort sessions", tint = colors.onSurfaceVariant)
                    }
                    DropdownMenu(sort, { sort = false }) {
                        Order.entries.forEach { order ->
                            DropdownMenuItem({ Text(order.label) }, { state.order = order; sort = false; state.refresh() })
                        }
                    }
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            ProjectList(state, Modifier.weight(1f), files, ::start)
            if (state.online) Surface({ start(null) }, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                shape = CircleShape, color = colors.surfaceContainer, enabled = !state.creating) {
                Line(Modifier.height(54.dp).padding(horizontal = 16.dp)) {
                    Icon(IconSet.Add, "New session")
                    Text(if (state.creating) "Starting session…" else "Ask Codex", Modifier.weight(1f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = colors.onSurfaceVariant)
                    Icon(composeIcon, null, Modifier.size(19.dp), tint = colors.onSurfaceVariant)
                }
            }
        }
    }
    if (create && state != null) NewSession(state, initial) { create = false }
    if (manage) Panel("Manage remotes", { manage = false }) {
        app.hosts.forEach { host ->
            Line {
                Column(Modifier.weight(1f)) { Title(host.title); Sub("${host.display}:${host.port}") }
                Glyph(IconSet.Edit, "Edit remote") { edit = host; manage = false }
                Glyph(IconSet.Delete, "Forget remote") { remove = host }
            }
            Strip {
                Action("Connect", true) { manage = false; connect(host) }
                Action("Offline") { manage = false; app.open(host, offline = true) }
            }
            HorizontalDivider()
        }
        TextButton({ manage = false; app.sample() }) { Text("Try the offline reader") }
    }
    edit?.let { h -> HostForm(app, h) { edit = null } }
    remove?.let { h -> Confirm("Forget ${h.title}?", "Remove this profile, its imported key, offline files and history. The shared device key stays on this device. Revoke access on this host separately.", "Forget", { remove = null }) {
        app.forget(h); remove = null; manage = false
    } }
    password?.let { h ->
        var secret by remember { mutableStateOf("") }
        Panel("Unlock imported key", { password = null }, secure = true) {
            Field(secret, "Passphrase", secret = true) { secret = it }
            Button({ app.open(h, secret.toByteArray()); secret = ""; password = null }) { Text("Connect") }
        }
    }
}

@Composable private fun ProjectList(state: SessionState, modifier: Modifier, files: (ThreadRow?) -> Unit,
                                    start: (ThreadRow) -> Unit) {
    val groups = remember(state.rows, state.projects, state.order) {
        val ordered = when (state.order) {
            Order.Name -> state.rows.sortedBy { it.title.lowercase() }
            Order.Recent -> state.rows.sortedWith(byRecency)
            Order.Updated -> state.rows.sortedByDescending { it.updated }
            Order.Oldest -> state.rows.sortedBy { it.created }
            Order.Created -> state.rows.sortedByDescending { it.created }
        }
        ordered.groupBy(state.projects::key)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, lifecycle, state.online) {
        if (state.online && state.experimental) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(10_000)
                if (state.projectScroll.isScrollInProgress) continue
                val keys = state.projectScroll.layoutInfo.visibleItemsInfo.map { it.key }.toSet()
                state.refreshVisible(state.rows.filter { it.id in keys }.map { it.id }.toSet())
            }
        }
    }
    val collapsed = state.collapsedProjects
    LazyColumn(modifier.fillMaxWidth(), state = state.projectScroll, contentPadding = PaddingValues(bottom = 18.dp)) {
        groups.forEach { (id, rows) ->
            val row = rows.first()
            item("project/$id") {
                Line(Modifier.padding(start = 7.dp, end = 10.dp, top = 4.dp)) {
                    Glyph(folderIcon, "Project files", state.online) { files(row) }
                    Line(Modifier.weight(1f).clickable { collapsed[id] = collapsed[id] != true }.padding(vertical = 12.dp)) {
                        Text(state.project(row), Modifier.weight(1f), fontWeight = FontWeight.Medium,
                            fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val angle by animateFloatAsState(if (collapsed[id] == true) -90f else 0f,
                            tween(180), label = "Project disclosure")
                        Icon(IconSet.KeyboardArrowDown, "Toggle project", Modifier.size(20.dp).rotate(angle),
                            tint = colors.onSurfaceVariant)
                    }
                    if (state.online) Glyph(composeIcon, "New session in project") { start(row) }
                }
            }
            if (collapsed[id] == true) return@forEach
            items(rows.filter { it.kind == null }, key = { it.id }) { entry ->
                SessionLine(state, entry) { state.enter(entry) }
            }
            for (kind in RelatedKind.entries) {
                val children = rows.filter { it.kind == kind }.sortedWith(byRecency)
                if (children.isEmpty()) continue
                item("group/$id/$kind") {
                    Sub(kind.label, Modifier.padding(start = 56.dp, top = 10.dp, bottom = 3.dp))
                }
                items(children, key = { it.id }) { entry ->
                    SessionLine(state, entry) { state.enter(entry) }
                }
            }
        }
        if (!state.busy && groups.isEmpty()) item { Sub("No sessions here", Modifier.padding(24.dp)) }
        if (state.next.isNotEmpty() && !state.busy) item {
            TextButton({ state.refresh(true) }, Modifier.fillMaxWidth()) { Text("Load more sessions") }
        }
    }
}

@Composable internal fun SessionLine(state: SessionState, entry: ThreadRow, related: Boolean = false,
                                    open: () -> Unit) {
    val activity = when {
        !state.online -> null
        state.inbox.pending.any { it.thread == entry.id } -> "Needs review"
        entry.status == "active · approval" -> "Needs approval"
        entry.status == "active · input" -> "Needs input"
        state.running(entry) -> "Running"
        else -> null
    }
    Line(Modifier.clickable(onClick = open).heightIn(min = 48.dp)
        .padding(start = if (related) 20.dp else 56.dp, end = 20.dp, top = 8.dp, bottom = 8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(entry.title, maxLines = if (related) 2 else 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
            val detail = when {
                state.locks[entry.id] == true -> "Locked elsewhere"
                entry.restricted -> "Input restricted"
                else -> ""
            }
            val time = if (related && entry.recent > 0) android.text.format.DateUtils.getRelativeTimeSpanString(
                entry.recent * 1000L, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
                android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE).toString() else ""
            val note = listOf(detail, time).filter { it.isNotEmpty() }.joinToString(" · ")
            if (note.isNotBlank()) Sub(note)
        }
        if (activity != null) {
            Spacer(Modifier.width(10.dp))
            if (activity == "Running") RunningIndicator()
            else Box(Modifier.size(7.dp).background(colors.primary, CircleShape))
            Sub(activity, Modifier.padding(start = 6.dp), color = colors.primary)
        }
    }
}

@Composable private fun NewSession(state: SessionState, row: ThreadRow?, close: () -> Unit) {
    val assigned = row?.let { state.projects.key(it).removePrefix("id/") }
    var project by remember { mutableStateOf(state.projects.all.find { it.id == assigned }) }
    var cwd by remember { mutableStateOf(row?.cwd ?: "") }
    var selecting by remember { mutableStateOf(false) }
    Panel("New session", close) {
        Sub(state.host.display)
        if (state.projects.all.isNotEmpty()) Box {
            OutlinedButton({ selecting = true }) {
                Text(project?.name ?: "Choose project")
                Icon(IconSet.ArrowDropDown, null)
            }
            DropdownMenu(selecting, { selecting = false }, Modifier.heightIn(max = 350.dp)) {
                DropdownMenuItem({ Text("No project") }, { project = null; cwd = ""; selecting = false })
                state.projects.all.forEach { entry ->
                    DropdownMenuItem({ Text(entry.name) }, {
                        project = entry; cwd = entry.roots.firstOrNull().orEmpty(); selecting = false
                    })
                }
            }
        }
        if ((project?.roots?.size ?: 0) > 1) Strip {
            project?.roots?.forEach { path -> Action(path, path == cwd) { cwd = path } }
        }
        Field(cwd, "Working directory (optional)") { cwd = it }
        Button({ state.create(cwd.trim(), project?.id.orEmpty()); close() },
            enabled = state.online && !state.creating) { Text("Start session") }
    }
}
