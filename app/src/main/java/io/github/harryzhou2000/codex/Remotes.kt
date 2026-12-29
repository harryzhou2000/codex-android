package io.github.harryzhou2000.codex

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import kotlinx.coroutines.isActive

private val grip = outlineIcon("Reorder") {
    for (y in listOf(8f, 12f, 16f)) { moveTo(5f, y); horizontalLineTo(19f) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun RemoteStrip(app: Workspace, state: SessionState?, connect: (Host) -> Unit, manage: () -> Unit) {
    val remotes = app.orderedHosts
    val focus = app.connecting?.id ?: state?.host?.id
    val scroll = app.remoteScroll
    if (remotes.isEmpty()) return
    LaunchedEffect(focus, remotes) {
        val index = remotes.indexOfFirst { it.id == focus }
        if (index < 0 || scroll.isScrollInProgress) return@LaunchedEffect
        withFrameNanos { }
        val layout = scroll.layoutInfo
        val chip = layout.visibleItemsInfo.firstOrNull { it.key == focus }
        if (chip == null) scroll.scrollToItem(index)
        else if (chip.offset < 0) scroll.animateScrollBy(chip.offset.toFloat())
        else if (chip.offset + chip.size > layout.viewportEndOffset)
            scroll.animateScrollBy((chip.offset + chip.size - layout.viewportEndOffset).toFloat())
    }
    LazyRow(state = scroll, contentPadding = PaddingValues(horizontal = 14.dp),
        overscrollEffect = rememberEdge(true), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        items(remotes, key = Host::id) { host ->
            val selected = host.id == focus
            val connecting = app.connecting?.id == host.id
            val connected = state?.host?.id == host.id && state.online
            val background by animateColorAsState(if (selected) colors.primaryContainer else colors.surfaceContainer,
                tween(160), label = "Selected remote")
            val ink = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
            Box(Modifier.animateItem().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                Row(Modifier.widthIn(max = 212.dp).clip(CircleShape).background(background)
                    .semantics {
                        this.selected = selected
                        stateDescription = when { connecting -> "Connecting"; connected -> "Connected"; else -> "Offline" }
                    }.combinedClickable(enabled = !app.pending && app.transfer.isBlank(), role = Role.Tab,
                        onLongClickLabel = "Manage remotes", onLongClick = manage,
                        onClick = { if (connected) manage() else connect(host) })
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (connecting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Box {
                        Icon(laptop, null, Modifier.size(19.dp), tint = ink)
                        if (connected) Box(Modifier.align(Alignment.BottomEnd).offset(3.dp, 1.dp)
                            .size(9.dp).background(Color(0xff20ae77), CircleShape).border(1.5.dp, background, CircleShape))
                    }
                    Text(host.title, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = ink, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
                }
            }
        }
    }
}

@Composable internal fun ManageRemotes(app: Workspace, close: () -> Unit, connect: (Host) -> Unit,
                                      edit: (Host) -> Unit, remove: (Host) -> Unit) {
    val list = rememberLazyListState()
    val remotes = app.orderedHosts
    val haptic = LocalHapticFeedback.current
    var reorder by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<String?>(null) }
    var center by remember { mutableFloatStateOf(0f) }
    fun move(id: String, to: Int) {
        // Keep the viewport anchored by position when its first item moves.
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        app.moveRemote(id, to)
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    fun moveUnderPointer(id: String) {
        val target = list.layoutInfo.visibleItemsInfo.firstOrNull {
            center >= it.offset && center < it.offset + it.size
        } ?: return
        if (target.key != id && app.orderedHosts.getOrNull(target.index)?.id != id) move(id, target.index)
    }
    // Auto-scroll only while the handle is held at a scrollable edge.
    LaunchedEffect(dragging, center) {
        val id = dragging ?: return@LaunchedEffect
        while (isActive) {
            val layout = list.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.key == id } ?: break
            val edge = minOf(item.size * .6f, layout.viewportEndOffset / 2f)
            val speed = (center - center.coerceIn(edge, layout.viewportEndOffset - edge)) * .2f
            if (speed == 0f || speed < 0 && !list.canScrollBackward || speed > 0 && !list.canScrollForward) break
            withFrameNanos { }
            if (list.scrollBy(speed) == 0f) break
            moveUnderPointer(id)
        }
    }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(14.dp).widthIn(max = 540.dp).fillMaxWidth().heightIn(max = 680.dp).enterPage(),
            shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow, contentColor = colors.onSurface) {
            Column {
                Line(Modifier.background(colors.surfaceContainer).padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
                    Title(if (reorder) "Remote order" else "Manage remotes", Modifier.weight(1f))
                    if (remotes.size > 1) TextButton({ dragging = null; reorder = !reorder }) {
                        Text(if (reorder) "Done" else "Reorder")
                    }
                    Glyph(IconSet.Close, "Close", onClick = close)
                }
                if (reorder) Sub("Drag a handle or use the arrows. Changes save automatically.",
                    Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                LazyColumn(Modifier.weight(1f, fill = false), list, overscrollEffect = rememberEdge(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    itemsIndexed(remotes, key = { _, host -> host.id }) { index, host ->
                        val active = app.session?.host?.id == host.id && app.session?.online == true
                        val held = dragging == host.id
                        val offset = if (held) Modifier.zIndex(1f).graphicsLayer {
                            val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == host.id }
                            translationY = if (item == null) 0f else center - item.offset - item.size / 2f
                            shadowElevation = 5.dp.toPx()
                            shape = RoundedCornerShape(14.dp)
                        } else Modifier.animateItem(placementSpec = spring(stiffness = 550f))
                        Column(offset.clip(RoundedCornerShape(14.dp)).background(
                            if (held) colors.primaryContainer else colors.surfaceContainerLow).padding(vertical = 6.dp)) {
                            Line(Modifier.padding(start = if (reorder) 0.dp else 10.dp)) {
                                if (reorder) Box(Modifier.size(48.dp).pointerInput(host.id) {
                                    detectDragGestures(onDragStart = {
                                        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == host.id }
                                        if (row != null) {
                                            center = row.offset + row.size / 2f
                                            dragging = host.id
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        }
                                    }, onDragCancel = { dragging = null }, onDragEnd = { dragging = null }) { change, amount ->
                                        change.consume()
                                        center = (center + amount.y).coerceIn(0f, list.layoutInfo.viewportEndOffset.toFloat())
                                        moveUnderPointer(host.id)
                                    }
                                }, contentAlignment = Alignment.Center) { Icon(grip, "Drag ${host.title}", tint = colors.onSurfaceVariant) }
                                Column(Modifier.weight(1f)) {
                                    Text(host.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${host.display}:${host.port}", fontSize = 13.sp, lineHeight = 18.sp,
                                        color = colors.onSurfaceVariant, maxLines = if (reorder) 1 else 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (reorder) {
                                    Glyph(IconSet.KeyboardArrowUp, "Move ${host.title} up", index > 0) { move(host.id, index - 1) }
                                    Glyph(IconSet.KeyboardArrowDown, "Move ${host.title} down", index < remotes.lastIndex) { move(host.id, index + 1) }
                                } else {
                                    Glyph(IconSet.Edit, "Edit remote") { edit(host) }
                                    Glyph(IconSet.Delete, "Forget remote") { remove(host) }
                                }
                            }
                            if (!reorder) Row(Modifier.padding(start = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (active) Action("Connected", true, onClick = close)
                                else Action("Connect", true) { close(); connect(host) }
                                Action("Open offline") { close(); app.open(host, offline = true) }
                            }
                        }
                    }
                }
                HorizontalDivider()
                if (reorder) TextButton({ app.resetRemoteOrder(); list.requestScrollToItem(0) },
                    Modifier.fillMaxWidth(), enabled = app.customOrder) { Text("Reset to order added") }
                else TextButton({ close(); app.sample() }, Modifier.fillMaxWidth()) { Text("Try the offline reader") }
            }
        }
    }
}
