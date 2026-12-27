package app.cratehop.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A made-up record sleeve for a playlist: the same name always gives the same picture. Decoration: silent for TalkBack, and gone at very large text, where the words need the room. */
@Composable internal fun Sleeve(seed: String, size: Dp = 44.dp, modifier: Modifier = Modifier) {
    if (LocalDensity.current.fontScale < 1.6f) Canvas(modifier.size(size).clip(MaterialTheme.shapes.extraSmall)) { sleeve(seed, Offset.Zero, this.size.width) } }

private val pairs = listOf(Ink.petrol to Ink.sand, Ink.mustard to Ink.ink, Ink.brick to Ink.sand, Ink.ink to Ink.mustard, Ink.sage to Ink.ink, Ink.plum to Ink.sky, Ink.sand to Ink.brick, Ink.sky to Ink.petrol)

private fun DrawScope.sleeve(seed: String, at: Offset, s: Float) {
    val h = (seed.fold(17) { a, c -> a * 31 + c.code } * 0x5bd1e995) and Int.MAX_VALUE
    val (back, front) = pairs[h % pairs.size]
    drawRect(back, at, Size(s, s))
    fun p(x: Float, y: Float) = Offset(at.x + s * x, at.y + s * y)
    when (h / 11 % 5) {
        0 -> { drawCircle(front, s * .3f, p(.5f, .5f)); drawCircle(back, s * .09f, p(.5f, .5f)) }
        1 -> for (i in 0..3) drawRect(front, p(.14f + i * .2f, .16f + i * .14f), Size(s * .11f, s * (.68f - i * .14f)))
        2 -> { val path = Path().apply { moveTo(at.x, at.y + s); lineTo(at.x + s, at.y); lineTo(at.x + s, at.y + s); close() }; drawPath(path, front) }
        3 -> { drawArc(front, 180f, 180f, true, p(.12f, .3f), Size(s * .76f, s * .76f)); drawCircle(front, s * .07f, p(.76f, .2f)) }
        else -> for (i in 0..2) drawRect(front, p(.14f, .2f + i * .23f), Size(s * (.72f - (h / 7 + i) % 3 * .16f), s * .12f))
    }
}

/** The playlists copied so far, face out. Decoration; the same names are in History. */
@Composable internal fun Shelf(names: List<String>, modifier: Modifier = Modifier) { val line = MaterialTheme.colorScheme.outline
    Canvas(modifier.fillMaxWidth().height(67.dp).clearAndSetSemantics { }) { val s = 60.dp.toPx(); val gap = 6.dp.toPx()
        names.take(((size.width + gap) / (s + gap)).toInt()).forEachIndexed { i, n -> sleeve(n, Offset(i * (s + gap), 4.dp.toPx()), s) }
        drawRect(line, Offset(0f, size.height - 3.dp.toPx()), Size(size.width, 3.dp.toPx())) } }

/** Progress as a shelf of record spines that fill with colour, left to right. progress null = busy, length unknown. */
@Composable internal fun Spines(progress: Float?, label: String, modifier: Modifier = Modifier, height: Dp = 72.dp) {
    val empty = MaterialTheme.colorScheme.surfaceContainerHighest; val shelf = MaterialTheme.colorScheme.outline
    val filled by animateFloatAsState(progress ?: 0f, tween(600), label = "spines")
    val sweep = if (progress == null) rememberInfiniteTransition(label = "busy").animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "busy").value else 0f
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics { contentDescription = label; progressBarRangeInfo = if (progress == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f) }) {
        val gap = 2.dp.toPx(); val foot = 3.dp.toPx()
        val widths = List(((size.width / 11.dp.toPx()).toInt()).coerceIn(16, 48)) { 1f + (it * 7 % 5) * .22f }
        val unit = (size.width - gap * (widths.size - 1)) / widths.sum(); var x = 0f
        widths.forEachIndexed { i, w ->
            val top = size.height * ((i * 13 % 7) * .035f); val at = (i + .5f) / widths.size
            val on = if (progress == null) ((at - sweep + 1f) % 1f) < .28f else at <= filled
            val color = if (on) Ink.all[(i * 5 + i / 8) % Ink.all.size] else empty
            drawRect(color, Offset(x, top), Size(w * unit, size.height - top - foot))
            if (on && i % 3 == 0) drawRect(Color.White.copy(alpha = .55f), Offset(x + w * unit * .3f, top + size.height * .16f), Size(w * unit * .4f, size.height * .24f))
            x += w * unit + gap
        }
        drawRect(shelf, Offset(0f, size.height - foot), Size(size.width, foot))
    }
}

/** Two crates, and one record on its way from the first to the second. */
@Composable internal fun Crates(modifier: Modifier = Modifier, height: Dp = 170.dp) {
    val floor = MaterialTheme.colorScheme.outline
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics { }) {
        val w = minOf(size.width, size.height * 2.1f); val left = (size.width - w) / 2; val crate = w * .36f; val base = size.height - 3.dp.toPx(); val tall = crate * .56f
        fun crate(x: Float, sleeves: List<String>, wood: Color, slot: Color) {
            sleeves.forEachIndexed { i, s -> val side = crate * .74f; rotate((i - 1) * 3.5f, Offset(x + crate / 2, base)) { sleeve(s, Offset(x + crate * (.05f + i * .08f), base - side - crate * (.26f - i * .07f)), side) } }
            drawRect(wood, Offset(x, base - tall), Size(crate, tall * .46f)); drawRect(wood, Offset(x, base - tall * .5f), Size(crate, tall * .5f))
            drawRoundRect(slot, Offset(x + crate * .34f, base - tall * .86f), Size(crate * .32f, tall * .16f), CornerRadius(tall * .08f))
        }
        drawArc(floor, 205f, 130f, false, Offset(left + crate * .5f, size.height * .1f), Size(w - crate, size.height * 1.1f), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx()))))
        crate(left, listOf("Gym", "Slow Sunday", "Kitchen"), Ink.mustard, Ink.ink); crate(left + w - crate, listOf("Focus", "b"), Ink.petrol, Ink.ink)
        val s = crate * .52f; val c = Offset(left + w / 2, size.height * .3f)
        rotate(12f, c) { drawCircle(Ink.ink, s * .46f, c + Offset(s * .3f, 0f)); drawCircle(Ink.brick, s * .15f, c + Offset(s * .3f, 0f)); sleeve("Late night drive", c - Offset(s / 2, s / 2), s) }
        drawRect(floor, Offset(left - w * .03f, base), Size(w * 1.06f, 3.dp.toPx()))
    }
}
