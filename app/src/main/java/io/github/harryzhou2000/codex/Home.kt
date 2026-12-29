package io.github.harryzhou2000.codex

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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

internal val laptop = ImageVector.Builder("Computer", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f) {
        moveTo(4f, 16f); verticalLineTo(6f); quadTo(4f, 4f, 6f, 4f); horizontalLineTo(18f)
        quadTo(20f, 4f, 20f, 6f); verticalLineTo(16f); close()
        moveTo(4f, 16f); lineTo(2f, 19f); lineTo(22f, 19f); lineTo(20f, 16f)
    }
}.build()
internal val folderIcon = ImageVector.Builder("Folder", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f) {
        moveTo(2f, 7f); quadTo(2f, 4f, 5f, 4f); horizontalLineTo(9f); lineTo(12f, 7f)
        horizontalLineTo(19f); quadTo(22f, 7f, 22f, 10f); verticalLineTo(17f)
        quadTo(22f, 20f, 19f, 20f); horizontalLineTo(5f); quadTo(2f, 20f, 2f, 17f)
        close(); moveTo(2f, 10f); horizontalLineTo(22f)
    }
}.build()
internal val composeIcon = ImageVector.Builder("Compose", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
        moveTo(12f, 4f); horizontalLineTo(6f); quadTo(3f, 4f, 3f, 7f); verticalLineTo(18f)
        quadTo(3f, 21f, 6f, 21f); horizontalLineTo(17f); quadTo(20f, 21f, 20f, 18f); verticalLineTo(12f)
        moveTo(9f, 15f); lineTo(10f, 11f); lineTo(18f, 3f)
        quadTo(19.5f, 1.5f, 21f, 3f); quadTo(22.5f, 4.5f, 21f, 6f); lineTo(13f, 14f); close()
    }
}.build()

@Composable internal fun RunningIndicator() {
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
    fun addRemote() { edit = Host(UUID.randomUUID().toString(), "", 22, "", "") }
    fun start(row: ThreadRow?) { initial = row; create = true }
    fun closeSearch() { searching = false; state?.search = "" }
    BackHandler(searching) { closeSearch() }
    Column(Modifier.fillMaxSize()) {
        Line(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp)) {
            Text("Codex", Modifier.weight(1f).semantics { heading() }, fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = (-.7).sp)
            if (state?.online == true) Glyph(IconSet.Refresh, "Refresh sessions", !state.busy) { state.refresh() }
            if (state != null) Glyph(if (searching) IconSet.Close else IconSet.Search,
                if (searching) "Close search" else "Search sessions") {
                if (searching) closeSearch() else searching = true
            }
            Box {
                Glyph(IconSet.MoreVert, "More options") { menu = true }
                PopupMenu(menu, { menu = false }) {
                    val enabled = !app.pending && app.transfer.isBlank()
                    MenuEntry("Add remote", IconSet.Add, enabled) { menu = false; addRemote() }
                    if (app.hosts.isNotEmpty()) MenuEntry("Manage remotes", laptop, enabled) { menu = false; manage = true }
                    if (state?.online == true) {
                        MenuRule()
                        MenuEntry("New session", composeIcon) { menu = false; start(null) }
                        MenuEntry("Files", folderIcon) { menu = false; files(null) }
                        MenuEntry(if (state.archived) "All sessions" else "Archived sessions", archiveIcon) {
                            menu = false; state.archived = !state.archived; state.refresh()
                        }
                    }
                    MenuRule()
                    MenuEntry("Options", IconSet.Settings) { menu = false; options() }
                    if (state != null) MenuEntry("Disconnect", unplugIcon, enabled, danger = true) {
                        menu = false; app.stopRemote()
                    }
                }
            }
        }
        RemoteStrip(app, state, ::connect) { manage = true }
        if (state == null) {
            val first = app.hosts.isEmpty()
            val pending = app.connecting
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState(), overscrollEffect = rememberEdge()).padding(28.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(68.dp).background(colors.primaryContainer, RoundedCornerShape(22.dp)),
                    contentAlignment = Alignment.Center) {
                    if (pending != null) CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 2.5.dp)
                    else Icon(laptop, null, Modifier.size(34.dp), colors.primary)
                }
                Spacer(Modifier.height(20.dp))
                Text(when { pending != null -> "Connecting to ${pending.title}"; first -> "Connect a computer"
                    else -> "Choose a remote" }, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Text(when {
                    pending != null -> "${pending.display}:${pending.port}"
                    first -> "Open your Codex sessions over SSH."
                    else -> "Tap a computer above to connect. Hold its name to edit it or open saved sessions offline."
                }, Modifier.widthIn(max = 300.dp).padding(vertical = 10.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = colors.onSurfaceVariant,
                    fontSize = 15.sp, lineHeight = 22.sp)
                Spacer(Modifier.height(8.dp))
                if (pending != null) OutlinedButton(app::disconnect) { Text("Cancel connection") }
                else {
                    if (first) Button(::addRemote, Modifier.heightIn(min = 48.dp)) {
                        Icon(IconSet.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Add your first remote")
                    }
                    TextButton(app::sample) { Text("Try the offline reader") }
                }
            }
        } else {
            AnimatedVisibility(searching) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Search(state.search, if (state.contentSearch) "Search message text" else "Search sessions",
                        Modifier.focusRequester(focus)) { state.search = it }
                    if (state.experimental) Line(Modifier.clickable { state.contentSearch = !state.contentSearch; state.refresh() }) {
                        Checkbox(state.contentSearch, null, Modifier.padding(12.dp))
                        Sub("Include message text")
                    }
                }
            }
            LaunchedEffect(state, state.search) {
                if (state.lastSearch == state.search.trim()) return@LaunchedEffect
                if (state.search.isNotBlank()) delay(320)
                state.refresh()
            }
            Line(Modifier.padding(start = 20.dp, end = 12.dp, top = 2.dp)) {
                Title(when { state.archived -> "Archived"; !state.online -> "Offline projects"; else -> "Projects" },
                    Modifier.weight(1f))
                var sort by remember { mutableStateOf(false) }
                Box {
                    TextButton({ sort = true }) {
                        Sub(state.order.label)
                        Icon(IconSet.ArrowDropDown, "Sort sessions", tint = colors.onSurfaceVariant)
                    }
                    PopupMenu(sort, { sort = false }) {
                        Order.entries.forEach { order ->
                            DropdownMenuItem({ Text(order.description) }, { state.order = order; sort = false; state.refresh() },
                                trailingIcon = { if (state.order == order) Icon(IconSet.Check, "Selected", tint = colors.primary) })
                        }
                    }
                }
            }
            Box(Modifier.height(2.dp)) {
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
            ProjectList(state, Modifier.weight(1f), files, ::start)
            if (state.online) Surface({ start(null) }, Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                shape = RoundedCornerShape(18.dp), color = colors.primary, contentColor = colors.onPrimary, enabled = !state.creating) {
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp), horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    if (state.creating) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.onPrimary)
                    else Icon(composeIcon, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(9.dp))
                    Text(if (state.creating) "Starting session…" else "New session", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
    if (create && state != null) NewSession(state, initial) { create = false }
    if (manage) ManageRemotes(app, close = { manage = false }, connect = ::connect,
        edit = { edit = it; manage = false }, remove = { remove = it })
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
    val now by sessionClock()
    val collapsed = state.collapsedProjects
    LazyColumn(modifier.fillMaxWidth(), state = state.projectScroll, overscrollEffect = rememberEdge(), contentPadding = PaddingValues(bottom = 18.dp)) {
        groups.forEach { (id, rows) ->
            val row = rows.first()
            item("project/$id") {
                Line(Modifier.animateItem().padding(horizontal = 12.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(15.dp)).background(colors.surfaceContainer)) {
                    Glyph(folderIcon, "Project files", state.online) { files(row) }
                    Line(Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                        stateDescription = if (collapsed[id] == true) "Collapsed" else "Expanded"
                    }.clickable { collapsed[id] = collapsed[id] != true }.padding(vertical = 8.dp)) {
                        Text(state.project(row), Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Sub(rows.size.toString(), Modifier.padding(horizontal = 6.dp))
                        val angle by animateFloatAsState(if (collapsed[id] == true) -90f else 0f,
                            tween(180), label = "Project disclosure")
                        Icon(IconSet.KeyboardArrowDown, "Toggle project", Modifier.size(20.dp).rotate(angle),
                            tint = colors.onSurfaceVariant)
                    }
                    if (state.online) Glyph(composeIcon, "New session in project") { start(row) } else Spacer(Modifier.width(14.dp))
                }
            }
            if (collapsed[id] == true) return@forEach
            items(rows.filter { it.kind == null }, key = { it.id }) { entry ->
                SessionLine(state, entry, now, modifier = Modifier.animateItem()) { state.enter(entry) }
            }
            for (kind in RelatedKind.entries) {
                val children = rows.filter { it.kind == kind }.sortedWith(byRecency)
                if (children.isEmpty()) continue
                item("group/$id/$kind") {
                    Sub(kind.label, Modifier.padding(start = 56.dp, top = 10.dp, bottom = 3.dp))
                }
                items(children, key = { it.id }) { entry ->
                    SessionLine(state, entry, now, modifier = Modifier.animateItem()) { state.enter(entry) }
                }
            }
        }
        if (!state.busy && groups.isEmpty()) item {
            Sub(when {
                state.search.isNotBlank() -> "No matching sessions. Try another search."
                state.archived -> "No archived sessions."
                !state.online -> "No saved sessions for this remote."
                else -> "No sessions yet. Start a new session below."
            }, Modifier.padding(24.dp))
        }
        if (state.next.isNotEmpty() && !state.busy) item {
            TextButton({ state.refresh(true) }, Modifier.fillMaxWidth()) { Text("Load more sessions") }
        }
    }
}

@Composable internal fun sessionClock(): State<Long> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(System.currentTimeMillis() / 1000, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = System.currentTimeMillis() / 1000
                delay(60_000)
            }
        }
    }
}

@Composable internal fun SessionLine(state: SessionState, entry: ThreadRow, now: Long, modifier: Modifier = Modifier, related: Boolean = false,
                                    open: () -> Unit) {
    val activity = when {
        !state.online -> null
        state.inbox.pending.any { it.thread == entry.id } -> "Needs review"
        entry.status == "active · approval" -> "Needs approval"
        entry.status == "active · input" -> "Needs input"
        state.running(entry) -> "Running"
        else -> null
    }
    Line(modifier.padding(horizontal = 12.dp).clip(RoundedCornerShape(13.dp)).clickable(onClick = open)
        .heightIn(min = 48.dp).padding(start = if (related) 8.dp else 22.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)) {
        Column(Modifier.weight(1f)) {
            Text(entry.title, maxLines = if (related) 2 else 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 21.sp)
            val detail = when {
                state.locks[entry.id] == true -> "Locked elsewhere"
                entry.restricted -> "Input restricted"
                else -> ""
            }
            val time = if (related && entry.recent in 1..253402300799L) android.text.format.DateUtils.getRelativeTimeSpanString(
                entry.recent * 1000L, now * 1000L, android.text.format.DateUtils.MINUTE_IN_MILLIS,
                android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE).toString() else ""
            val note = listOf(detail, time).filter { it.isNotEmpty() }.joinToString(" · ")
            if (note.isNotBlank()) Sub(note)
        }
        if (activity != null) {
            Spacer(Modifier.width(10.dp))
            if (activity == "Running") RunningIndicator()
            else Box(Modifier.size(7.dp).background(colors.primary, CircleShape))
            Sub(activity, Modifier.padding(start = 6.dp), color = colors.primary)
        } else if (!related && entry.recent > 0) {
            Sub(shortAge(entry.recent, now), Modifier.padding(start = 12.dp))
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
