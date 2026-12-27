package app.cratehop.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cratehop.R
import kotlin.math.PI
import kotlin.math.sin

/** The cover of a playlist in a list. Gone at very large text, where the words need the room. */
@Composable internal fun Sleeve(name: String, size: Dp = 56.dp, modifier: Modifier = Modifier, url: String? = null) {
    if (LocalDensity.current.fontScale < 1.6f) Cover(name, url ?: Covers.of(name), modifier.size(size), MaterialTheme.shapes.small) }

/** Progress as a wave that lies flat when nothing moves. progress null = busy, length unknown. */
@Composable internal fun Wave(progress: Float?, label: String, modifier: Modifier = Modifier, moving: Boolean = true) {
    val color = MaterialTheme.colorScheme.primary; val rest = MaterialTheme.colorScheme.onSurface.copy(alpha = .16f)
    val filled = animateFloatAsState(progress ?: 1f, tween(900), label = "filled"); val height = animateFloatAsState(if (moving) 1f else 0f, tween(500), label = "height"); val turn = rememberInfiniteTransition(label = "wave")
    val phase = if (moving) turn.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "phase") else null; val sweep = if (progress == null) turn.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "sweep") else null
    val path = androidx.compose.runtime.remember { Path() }
    Canvas(modifier.fillMaxWidth().height(18.dp).clearAndSetSemantics { contentDescription = label; progressBarRangeInfo = if (progress == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f) }) {
        val w = 4.dp.toPx(); val from0 = w; val to0 = size.width - w; val long = to0 - from0; val mid = size.height / 2
        val from: Float; val to: Float; if (sweep != null) { val c = sweep.value * 1.5f - .25f; from = from0 + long * (c - .22f).coerceIn(0f, 1f); to = from0 + long * (c + .22f).coerceIn(0f, 1f) } else { from = from0; to = from0 + long * filled.value.coerceIn(.012f, 1f) }
        if (sweep != null) drawLine(rest, Offset(from0, mid), Offset(to0, mid), w, StrokeCap.Round) else if (to + w * 2.5f < to0) drawLine(rest, Offset(to + w * 2.5f, mid), Offset(to0, mid), w, StrokeCap.Round)
        val step = 2.dp.toPx(); val length = 42.dp.toPx(); val amp = 3.2.dp.toPx() * height.value; val shift = (phase?.value ?: 0f) * 2 * PI.toFloat(); path.rewind(); var x = from
        while (x <= to) { val y = mid + amp * sin(x / length * 2 * PI.toFloat() - shift); if (x == from) path.moveTo(x, y) else path.lineTo(x, y); x += step }
        drawPath(path, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Two covers, and a glass button between them: from there to here. */
@Composable internal fun Move(modifier: Modifier = Modifier, side: Dp = 148.dp) { val b = rememberBackdrop()
    Box(modifier.fillMaxWidth().clearAndSetSemantics { }, Alignment.Center) {
        Row(Modifier.backdrop(b), Arrangement.spacedBy((-14).dp)) { Cover("Road trip", null, Modifier.offset(y = 8.dp).graphicsLayer { rotationZ = -5f }.size(side), MaterialTheme.shapes.extraLarge); Cover("Slow Sunday", null, Modifier.graphicsLayer { rotationZ = 5f }.size(side), MaterialTheme.shapes.extraLarge) }
        Box(Modifier.size(side * .46f).glass(CircleShape, b, blur = 9f), Alignment.Center) { Sym(R.drawable.s_arrow_forward, null, Modifier.size(side * .2f), MaterialTheme.colorScheme.onSurface) } } }
