package io.github.harryzhou2000.codex

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable internal fun ChatHeader(chat: Chat, back: () -> Unit, browse: () -> Unit, options: () -> Unit,
                                   show: (String) -> Unit) {
    val state = chat.state
    var menu by remember { mutableStateOf(false) }
    Line(Modifier.padding(horizontal = 5.dp, vertical = 3.dp)) {
        Glyph(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClick = back)
        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = "Session details") { show("Details") }.padding(horizontal = 5.dp, vertical = 6.dp)) {
            Text(chat.row.title, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (state.demo) "Offline reader" else "${state.host.title}  /  ${state.project(chat.row)}",
                fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
        }
        if (!state.demo) Glyph(branchIcon, "Related chats") { show("Related chats") }
        Box {
            Glyph(IconSet.MoreVert, "Thread menu") { menu = true }
            PopupMenu(menu, { menu = false }) {
                fun select(value: String) { menu = false; show(value) }
                MenuEntry("Session details", IconSet.Info) { select("Details") }
                if (!state.demo) {
                    if (state.online) MenuEntry("Files", folderIcon) { menu = false; browse() }
                    MenuEntry("Model & permissions", IconSet.Lock) { select("Model & permissions") }
                    MenuEntry("Manage goal", goalIcon) { select("Goal") }
                    MenuEntry("Message queue", queueIcon) { select("Queue") }
                    if (state.online) {
                        MenuRule()
                        MenuEntry("Refresh", IconSet.Refresh) { menu = false; chat.refresh() }
                        MenuEntry("Rename", IconSet.Edit) { select("Rename") }
                        MenuEntry("Fork session", branchIcon) { select("Fork") }
                        val action = if (state.archived) "Restore" else "Archive"
                        MenuEntry(action, archiveIcon) { select(action) }
                    }
                    MenuRule()
                }
                MenuEntry("Options", IconSet.Settings) { menu = false; options() }
                if (chat.joined && !state.demo && state.online)
                    MenuEntry("Switch to view only", unplugIcon) { menu = false; chat.detach() }
                if (chat.writable && !state.demo && chat.active.isNotBlank())
                    MenuEntry("Stop turn", stopIcon, danger = true) { select("Interrupt") }
            }
        }
    }
    if (!state.demo) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState(), overscrollEffect = rememberEdge(true))
            .padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val usage = chat.usage
            val ratio = if (usage != null && usage.window > 0) (usage.used.toFloat() / usage.window).coerceIn(0f, 1f) else null
            ChatShortcut(if (ratio != null) "Context ${(ratio * 100).toInt()}%" else "Context", null, ratio = ratio) {
                show("Details")
            }
            ChatShortcut("Goal", goalIcon, active = chat.goal?.str("status") == "active") { show("Goal") }
            ChatShortcut("Queue · ${chat.queue.size}", queueIcon, active = chat.queue.isNotEmpty()) { show("Queue") }
            ChatShortcut("ID · ${chat.id.takeLast(6)}", null) { show("Details") }
        }
    }
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        HorizontalDivider()
        if (chat.loading && !chat.following) LinearProgressIndicator(Modifier.fillMaxSize())
    }
}

@Composable private fun ChatShortcut(label: String, icon: ImageVector?, active: Boolean = false,
                                     ratio: Float? = null, click: () -> Unit) {
    val ink = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.clip(RoundedCornerShape(12.dp)).background(if (active) colors.primaryContainer else colors.surfaceContainer)
            .clickable(role = Role.Button, onClick = click).padding(horizontal = 9.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (icon != null) Icon(icon, null, Modifier.size(15.dp), tint = ink)
            if (ratio != null) CircularProgressIndicator(progress = { ratio }, modifier = Modifier.size(14.dp),
                color = if (ratio >= .9f) colors.error else colors.primary, strokeWidth = 2.dp, trackColor = colors.outlineVariant)
            Text(label, color = ink, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
        }
    }
}
