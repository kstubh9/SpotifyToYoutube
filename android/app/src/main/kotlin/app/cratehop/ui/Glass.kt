package app.cratehop.ui

import android.annotation.SuppressLint
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/* Glass, as in: what is behind it shows through, blurred, a little stronger in colour, and bent near the edge.
 * Android 13 and later do all of it, 12 blurs without bending, older ones get a nearly solid panel. */

/** What a glass panel can see. Everything drawn inside [backdrop] is kept, so a panel on top can draw it again, blurred. */
internal class Backdrop(val layer: GraphicsLayer) { var at by mutableStateOf(Offset.Zero) }
@Composable internal fun rememberBackdrop(): Backdrop { val layer = rememberGraphicsLayer(); return remember(layer) { Backdrop(layer) } }
internal fun Modifier.backdrop(b: Backdrop) = onGloballyPositioned { b.at = it.positionInRoot() }.drawWithContent { b.layer.record { this@drawWithContent.drawContent() }; drawLayer(b.layer) }

private const val LENS = """
uniform shader content; uniform float2 size; uniform float round; uniform float band; uniform float power;
half4 main(float2 p) {
  float2 h = size * .5; float2 c = p - h; float2 q = abs(c) - h + round; float o = length(max(q, float2(0.0)));
  float d = round - o - min(max(q.x, q.y), 0.0);
  float2 n = (q.x > 0.0 && q.y > 0.0) ? q / max(o, .001) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
  float k = d < band ? pow(1.0 - max(d, 0.0) / band, 2.0) : 0.0;
  half4 v = content.eval(clamp(p - power * k * n * sign(c), float2(1.0), size - 1.0));
  half g = dot(v.rgb, half3(.2126, .7152, .0722));
  return half4(clamp(mix(half3(g), v.rgb, half(1.7)), half3(0.0), half3(v.a)), v.a);
}"""

@RequiresApi(31) private fun effect(size: Size, round: Float, dp: Float, blur: Float): RenderEffect {
    val soft = RenderEffect.createBlurEffect(blur * dp, blur * dp, Shader.TileMode.CLAMP); if (Build.VERSION.SDK_INT < 33) return soft
    val lens = try { RuntimeShader(LENS) } catch (_: IllegalArgumentException) { return soft } // a graphics driver that does not take it: blur alone
    lens.apply { setFloatUniform("size", size.width, size.height); setFloatUniform("round", round); setFloatUniform("band", minOf(26 * dp, size.height / 2.4f)); setFloatUniform("power", 34 * dp) }
    return RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(lens, "content"), soft) }

/** A glass panel. [behind] null = only the blurred cover of the page is behind it, which needs no second blur. [tint] colours the glass, for the main button. */
@SuppressLint("NewApi") @Composable internal fun Modifier.glass(shape: Shape, behind: Backdrop? = null, tint: Color? = null, blur: Float = 14f): Modifier {
    val dark = LocalDark.current; val live = behind != null && Build.VERSION.SDK_INT >= 31; val fx = if (live) rememberGraphicsLayer() else null; var at by remember { mutableStateOf(Offset.Zero) }
    val made = remember { arrayOfNulls<Any>(2) } // the effect, and the size it was made for
    val fill = tint?.copy(alpha = if (live) .82f else 1f) ?: when { behind != null && !live -> MaterialTheme.colorScheme.surfaceContainer.copy(alpha = .96f); behind != null -> if (dark) Color(0x801E2122) else Color(0x94FFFFFF); else -> if (dark) Color(0x4D1E2122) else Color(0x59FFFFFF) }
    val rim = if (dark) .32f else .85f; val glow = if (dark) .10f else .42f
    return onGloballyPositioned { at = it.positionInRoot() }.drawWithContent {
        val outline = shape.createOutline(size, layoutDirection, this); val path = Path().apply { when (outline) { is Outline.Rounded -> addRoundRect(outline.roundRect); is Outline.Rectangle -> addRect(outline.rect); is Outline.Generic -> addPath(outline.path) } }
        val round = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
        if (fx != null && size.width >= 1 && size.height >= 1) {
            if (made[1] != size) { made[0] = effect(size, round, density, blur).asComposeRenderEffect(); made[1] = size }
            fx.renderEffect = made[0] as androidx.compose.ui.graphics.RenderEffect
            fx.record(size = IntSize(size.width.toInt() + 1, size.height.toInt() + 1)) { translate(behind!!.at.x - at.x, behind.at.y - at.y) { drawLayer(behind.layer) } }
            clipPath(path) { drawLayer(fx) }
        }
        drawOutline(outline, fill)
        // Light falls from above: a soft shine under the top edge and a bright rim that fades downwards.
        clipPath(path) { drawRect(Brush.verticalGradient(0f to Color.White.copy(alpha = glow), 1f to Color.Transparent, endY = minOf(14.dp.toPx(), size.height / 2))) }
        val w = 1.2.dp.toPx(); val inner = Rect(w / 2, w / 2, size.width - w / 2, size.height - w / 2)
        val edge = Path().apply { if (outline is Outline.Rounded) addRoundRect(RoundRect(inner, outline.roundRect.topLeftCornerRadius)) else addRect(inner) }
        drawPath(edge, Brush.verticalGradient(listOf(Color.White.copy(alpha = rim), Color.White.copy(alpha = rim * .45f))), style = Stroke(w))
        drawContent()
    }
}

/** One item of a list: a quiet see-through card. */
@Composable internal fun Modifier.slab(shape: Shape = MaterialTheme.shapes.medium): Modifier { val dark = LocalDark.current; val fill = if (dark) Color(0x24FFFFFF) else Color(0x73FFFFFF); val rim = if (dark) Color(0x1AFFFFFF) else Color(0x8CFFFFFF)
    return drawWithContent { val o = shape.createOutline(size, layoutDirection, this); drawOutline(o, fill); drawOutline(o, rim, style = Stroke(1.dp.toPx())); drawContent() } }

/** The picture whose colours fill the background. */
internal val LocalAmbient = staticCompositionLocalOf<ImageBitmap?> { null }

/** The cover behind everything, blurred until only its colours are left, under a veil that keeps text readable. The blur is done once, on a tiny copy. */
@Composable internal fun Ambient(modifier: Modifier = Modifier) { val dark = LocalDark.current; val ground = MaterialTheme.colorScheme.background; val given = LocalAmbient.current; val own = remember { smear(drawnCover("SongMover").asAndroid()) }
    Crossfade(given ?: own, modifier.fillMaxSize(), tween(700), label = "ambient") { picture -> Canvas(Modifier.fillMaxSize()) {
        drawRect(ground); val side = maxOf(size.width, size.height) * 1.12f
        drawImage(picture, dstOffset = IntOffset(((size.width - side) / 2).toInt(), ((size.height - side) / 2).toInt()), dstSize = IntSize(side.toInt(), side.toInt()), filterQuality = FilterQuality.High)
        drawRect(Brush.verticalGradient(if (dark) listOf(Color(0xB80B0D0C), Color(0xA60B0D0C), Color(0xCC0B0D0C)) else listOf(Color(0xB3FFFFFF), Color(0x99FFFFFF), Color(0xBFFFFFFF))))
    } } }
