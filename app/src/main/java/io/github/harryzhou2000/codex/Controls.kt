package io.github.harryzhou2000.codex

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.*
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun outlineIcon(name: String, block: PathBuilder.() -> Unit) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round, pathBuilder = block)
    }.build()

internal val terminalIcon = outlineIcon("Terminal") {
    moveTo(4f, 6f); lineTo(10f, 12f); lineTo(4f, 18f)
    moveTo(12f, 18f); horizontalLineTo(20f)
}
internal val fileIcon = outlineIcon("Document") {
    moveTo(13f, 3f); horizontalLineTo(6f); quadTo(4f, 3f, 4f, 5f); verticalLineTo(19f)
    quadTo(4f, 21f, 6f, 21f); horizontalLineTo(18f); quadTo(20f, 21f, 20f, 19f)
    verticalLineTo(10f); close()
    moveTo(13f, 3f); verticalLineTo(10f); horizontalLineTo(20f)
    moveTo(8f, 14f); horizontalLineTo(16f); moveTo(8f, 17f); horizontalLineTo(13f)
}
internal val branchIcon = outlineIcon("Branches") {
    moveTo(6f, 3f); verticalLineTo(16f); moveTo(6f, 14f)
    curveTo(6f, 10f, 18f, 14f, 18f, 8f)
    for ((x, y) in listOf(6f to 18.5f, 18f to 5.5f)) {
        moveTo(x + 2.5f, y); arcToRelative(2.5f, 2.5f, 0f, true, false, -5f, 0f)
        arcToRelative(2.5f, 2.5f, 0f, true, false, 5f, 0f)
    }
}
internal val goalIcon = outlineIcon("Goal") {
    moveTo(5f, 21f); verticalLineTo(4f); quadTo(9f, 1f, 13f, 4f); quadTo(17f, 6f, 20f, 4f)
    verticalLineTo(14f); quadTo(17f, 16f, 13f, 14f); quadTo(9f, 11f, 5f, 14f)
}
internal val queueIcon = outlineIcon("Queue") {
    for (y in listOf(6f, 12f, 18f)) {
        moveTo(4f, y); horizontalLineTo(5f); moveTo(9f, y); horizontalLineTo(if (y == 18f) 16f else 20f)
    }
}
internal val photoIcon = outlineIcon("Photo") {
    moveTo(6f, 3f); horizontalLineTo(18f); quadTo(21f, 3f, 21f, 6f); verticalLineTo(18f)
    quadTo(21f, 21f, 18f, 21f); horizontalLineTo(6f); quadTo(3f, 21f, 3f, 18f)
    verticalLineTo(6f); quadTo(3f, 3f, 6f, 3f); close()
    moveTo(3.5f, 17f); lineTo(9f, 11f); lineTo(14f, 16f); lineTo(17f, 13f); lineTo(21f, 17f)
    moveTo(15f, 8f); horizontalLineTo(15.5f)
}
internal val archiveIcon = outlineIcon("Archive") {
    moveTo(3f, 4f); horizontalLineTo(21f); verticalLineTo(8f); horizontalLineTo(3f); close()
    moveTo(5f, 8f); verticalLineTo(20f); horizontalLineTo(19f); verticalLineTo(8f)
    moveTo(10f, 12f); horizontalLineTo(14f)
}
internal val unplugIcon = outlineIcon("Disconnect") {
    moveTo(12f, 3f); verticalLineTo(11f)
    moveTo(6.5f, 6f); arcToRelative(8.5f, 8.5f, 0f, true, false, 11f, 0f)
}
internal val stopIcon = ImageVector.Builder("Stop", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(7f, 5f); horizontalLineTo(17f); quadTo(19f, 5f, 19f, 7f); verticalLineTo(17f)
        quadTo(19f, 19f, 17f, 19f); horizontalLineTo(7f); quadTo(5f, 19f, 5f, 17f)
        verticalLineTo(7f); quadTo(5f, 5f, 7f, 5f); close()
    }
}.build()

@Composable internal fun PopupMenu(visible: Boolean, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(visible, dismiss, modifier = Modifier.widthIn(min = 208.dp),
        shape = RoundedCornerShape(20.dp), containerColor = colors.surfaceContainerLow,
        tonalElevation = 0.dp, shadowElevation = 8.dp, border = BorderStroke(1.dp, colors.outlineVariant),
        content = content)
}

@Composable internal fun MenuEntry(title: String, icon: ImageVector, enabled: Boolean = true,
                                   danger: Boolean = false, hint: String? = null, click: () -> Unit) {
    val ink = when { !enabled -> colors.onSurfaceVariant.copy(alpha = .55f)
        danger -> colors.error; else -> colors.onSurface }
    DropdownMenuItem({
        Column(Modifier.padding(vertical = if (hint == null) 0.dp else 7.dp)) {
            Text(title, color = ink, fontSize = 15.sp, lineHeight = 21.sp)
            if (hint != null) Sub(hint)
        }
    }, click, enabled = enabled, leadingIcon = {
        Icon(icon, null, Modifier.size(19.dp), tint = if (!danger && enabled) colors.onSurfaceVariant else ink)
    })
}

@Composable internal fun MenuRule() = HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 5.dp))

@Composable internal fun OptionGroup(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = shape, color = colors.surfaceContainerLow,
        contentColor = colors.onSurface, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Line() {
                Icon(icon, null, Modifier.size(19.dp), tint = colors.primary)
                Spacer(Modifier.width(9.dp))
                Text(title, Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
            content()
        }
    }
}

@Composable internal fun Action(label: String, selected: Boolean = false, enabled: Boolean = true,
                                choice: Boolean = false, onClick: () -> Unit) {
    val fill by animateColorAsState(when {
        !enabled -> colors.surfaceContainer
        selected -> colors.primaryContainer
        else -> colors.surfaceContainerHigh
    }, tween(140), label = "Action color")
    Surface(onClick, enabled = enabled, shape = RoundedCornerShape(13.dp), color = fill,
        modifier = if (choice) Modifier.semantics { this.selected = selected } else Modifier,
        border = if (choice && selected) BorderStroke(1.dp, colors.primary.copy(alpha = .58f)) else null,
        contentColor = when { !enabled -> colors.onSurfaceVariant.copy(alpha = .65f)
            selected -> colors.onPrimaryContainer; else -> colors.onSurface }) {
        Box(Modifier.heightIn(min = 36.dp).padding(horizontal = 13.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center) {
            Text(label, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
        }
    }
}
