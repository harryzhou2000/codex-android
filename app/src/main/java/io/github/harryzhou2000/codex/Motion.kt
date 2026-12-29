package io.github.harryzhou2000.codex

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.*
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import kotlin.math.abs
import kotlin.math.sign

@Composable internal fun Modifier.enterPage(): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(180, easing = LinearOutSlowInEasing)) }
    return graphicsLayer {
        translationY = 7.dp.toPx() * (1 - progress.value)
        alpha = .7f + .3f * progress.value
    }
}

@Composable internal fun rememberEdge(horizontal: Boolean = false): OverscrollEffect? {
    val limit = with(LocalDensity.current) { (if (horizontal) 28.dp else 52.dp).toPx() }
    if (!ValueAnimator.areAnimatorsEnabled()) return null
    return remember(horizontal, limit) { ElasticEdge(horizontal, limit) }
}

// The scrollable owns gesture arbitration and fling cancellation. Only use the
// distance it couldn't consume, so paging, reverse lists and nested scroll work.
internal class ElasticEdge(private val horizontal: Boolean, private val limit: Float) : OverscrollEffect {
    private var pull by mutableFloatStateOf(0f)
    private fun axis(value: Float) = if (horizontal) Offset(value, 0f) else Offset(0f, value)
    private val Offset.main get() = if (horizontal) x else y
    override val isInProgress get() = pull != 0f
    override fun applyToScroll(delta: Offset, source: NestedScrollSource, performScroll: (Offset) -> Offset): Offset {
        if (source != NestedScrollSource.UserInput) return performScroll(delta)
        val relax = if (delta.main * pull < 0) delta.main.sign * minOf(abs(delta.main), abs(pull)) else 0f
        pull += relax
        val consumed = axis(relax) + performScroll(delta - axis(relax))
        val excess = (delta - consumed).main
        if (abs(excess) <= .5f) return consumed
        val resistance = (1f - abs(pull) / limit).coerceIn(0f, 1f)
        pull = (pull + excess * .45f * resistance * resistance).coerceIn(-limit, limit)
        return consumed + axis(excess)
    }

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        val remaining = velocity - performFling(velocity)
        val speed = if (horizontal) remaining.x else remaining.y
        if (pull == 0f && abs(speed) < 10f) return
        animate(pull, 0f, (speed * .25f).coerceIn(-limit * 15, limit * 15),
            spring(dampingRatio = .82f, stiffness = 380f)) { value, _ -> pull = value.coerceIn(-limit, limit) }
        pull = 0f
    }

    override val node: DelegatableNode = object : Modifier.Node(), LayoutModifierNode {
        override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
            val content = measurable.measure(constraints)
            return layout(content.width, content.height) {
                content.placeWithLayer(0, 0) {
                    translationX = if (horizontal) pull else 0f
                    translationY = if (horizontal) 0f else pull
                }
            }
        }
    }
}
