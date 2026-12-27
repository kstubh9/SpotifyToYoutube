package app.cratehop.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.cratehop.contract.Plan
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Pictures of playlists and songs. They come from Spotify's and YouTube's picture servers only, without any sign-in, and stay in the app's cache. */
internal object Covers {
    private val hosts = Regex("https://(i\\.ytimg\\.com|[a-z0-9.-]+\\.scdn\\.co|[a-z0-9.-]+\\.spotifycdn\\.com)/.*"); private const val KEEP = 40L * 1024 * 1024
    private val memory = object : LruCache<String, Bitmap>(24 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024 + 1 }
    private val io = Dispatchers.IO.limitedParallelism(4)
    /** Off in tests, which must not depend on a connection. */ var online = true
    private fun dir(c: Context) = File(c.cacheDir, "covers")
    fun ready(url: String?): ImageBitmap? = url?.let { memory.get(it) }?.asImageBitmap()

    /** Null when there is none, or no connection. Never throws. */
    suspend fun load(context: Context, url: String): ImageBitmap? { memory.get(url)?.let { return it.asImageBitmap() }; if (!hosts.matches(url)) return null
        return withContext(io) { try {
            val file = File(dir(context), MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }.take(32))
            if (!file.exists()) { if (!online) return@withContext null; fetch(url, file) }
            val got = BitmapFactory.decodeFile(file.path); if (got == null) { file.delete(); return@withContext null }
            // YouTube puts a square cover in the middle of a wide picture with black bars above and below.
            val side = if ("ytimg" in url) minOf(got.width, got.height * 3 / 4) else minOf(got.width, got.height)
            val cut = Bitmap.createBitmap(got, (got.width - side) / 2, (got.height - side) / 2, side, side); val out = if (side > 640) Bitmap.createScaledBitmap(cut, 640, 640, true) else cut
            memory.put(url, out); out.asImageBitmap() } catch (_: java.io.IOException) { null } catch (_: OutOfMemoryError) { null } catch (_: RuntimeException) { null } } }
    private fun fetch(url: String, file: File) { val c = URL(url).openConnection() as HttpURLConnection; c.connectTimeout = 10_000; c.readTimeout = 15_000; c.instanceFollowRedirects = false
        try { if (c.responseCode != 200) throw java.io.IOException("no picture"); file.parentFile!!.mkdirs(); val part = File.createTempFile("new", null, file.parentFile)
            c.inputStream.use { i -> part.outputStream().use { o -> i.copyTo(o) } }; if (!part.renameTo(file)) part.delete()
            var sum = 0L; file.parentFile!!.listFiles()?.sortedByDescending { it.lastModified() }?.forEach { sum += it.length(); if (sum > KEEP) it.delete() } } finally { c.disconnect() } }

    // Which picture belongs to which playlist name, remembered for the history, which knows only names.
    private val book = mutableStateMapOf<String, String>(); private var opened = false
    private fun prefs(c: Context) = c.getSharedPreferences("covers", Context.MODE_PRIVATE)
    fun open(c: Context) { if (!opened) { opened = true; prefs(c).all.forEach { (k, v) -> if (v is String) book[k] = v } } }
    fun learn(c: Context, plan: Plan) { open(c); val new = plan.rows.flatMap { r -> r.source.cover?.let { u -> listOfNotNull(r.source.name, r.target?.name).map { it to u } }.orEmpty() }.filter { book[it.first] != it.second }
        if (new.isNotEmpty()) { book.putAll(new); prefs(c).edit().also { e -> new.forEach { (k, v) -> e.putString(k, v) } }.apply() } }
    fun of(name: String?): String? = name?.let { book[it] }
    fun clear(c: Context) { book.clear(); prefs(c).edit().clear().apply(); memory.evictAll(); dir(c).deleteRecursively() }
}

/** The cover of a playlist or song. Without one, a drawn picture that is always the same for the same name. Decoration: silent for TalkBack. */
@Composable internal fun Cover(name: String, url: String?, modifier: Modifier = Modifier, shape: Shape? = null) { val context = LocalContext.current
    val got by produceState(Covers.ready(url), url) { value = Covers.ready(url); if (value == null && url != null) value = Covers.load(context, url) }
    val drawn = remember(name) { drawnCover(name) }; val seen by animateFloatAsState(if (got != null) 1f else 0f, tween(350), label = "cover")
    Box(if (shape != null) modifier.clip(shape) else modifier) { Image(drawn, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        got?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = seen }, contentScale = ContentScale.Crop) } } }

/** The colours of a cover without its shapes: shrunk, then softened. Drawn large it looks like a strong blur. */
internal fun smear(b: Bitmap): ImageBitmap { val n = 24; val s = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(b, 96, 96, true), n, n, true); val p = IntArray(n * n); s.getPixels(p, 0, n, 0, 0, n, n)
    repeat(3) { for (down in listOf(false, true)) { val q = p.copyOf(); for (y in 0 until n) for (x in 0 until n) { var r = 0; var g = 0; var l = 0
        for (d in -2..2) { val c = if (down) q[(y + d).coerceIn(0, n - 1) * n + x] else q[y * n + (x + d).coerceIn(0, n - 1)]; r += c shr 16 and 255; g += c shr 8 and 255; l += c and 255 }
        p[y * n + x] = (255 shl 24) or (r / 5 shl 16) or (g / 5 shl 8) or l / 5 } } }
    for (i in p.indices) { val r = p[i] shr 16 and 255; val g = p[i] shr 8 and 255; val l = p[i] and 255; val m = (r * 2 + g * 5 + l) / 8; val up = { v: Int -> (m + (v - m) * 3 / 2).coerceIn(0, 255) }; p[i] = (255 shl 24) or (up(r) shl 16) or (up(g) shl 8) or up(l) } // blurring dulls
    return Bitmap.createScaledBitmap(Bitmap.createBitmap(p, n, n, Bitmap.Config.ARGB_8888), 192, 192, true).asImageBitmap() }
internal fun ImageBitmap.asAndroid(): Bitmap = asAndroidBitmap()

// ---------- drawn covers ----------
private class Look(val sky: Long, val low: Long, val far: Long, val near: Long, val sun: Long)
private val looks = listOf(Look(0xFFE9C9A8, 0xFFC98F7D, 0xFFA87870, 0xFF3E5E67, 0xFFFBEEDB), Look(0xFFCFD9D3, 0xFF93AAA0, 0xFF7B968A, 0xFF2F473C, 0xFFF1F3EA), Look(0xFFE7DDD0, 0xFFCDBBA6, 0xFFB96F52, 0xFF5B332B, 0xFFD99A5B),
    Look(0xFF4A587A, 0xFF1F2842, 0xFF7F6D86, 0xFF1A2238, 0xFFE3B7A6), Look(0xFFD7DCE6, 0xFFAAB6C9, 0xFF6D7FA3, 0xFF2C3A59, 0xFFF4F1EA), Look(0xFFECD9D6, 0xFFD8AEB0, 0xFF8F4C5C, 0xFF4B2533, 0xFFECC28A))
private val drawnOnes = LruCache<String, ImageBitmap>(64)
internal fun drawnCover(name: String): ImageBitmap = drawnOnes.get(name) ?: ImageBitmap(256, 256).also { b -> CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(b), Size(256f, 256f)) { scene(name) }; drawnOnes.put(name, b) }

private fun DrawScope.scene(name: String) {
    val s = size.width; fun p(x: Float, y: Float) = Offset(s * x, s * y)
    if (Regex("liked (songs|music).*", RegexOption.IGNORE_CASE).matches(name)) { // the heart everybody knows this list by
        drawRect(Brush.linearGradient(listOf(Color(0xFF6B6A9C), Color(0xFFA9A7C4), Color(0xFFD7C6CF)), p(0f, 0f), p(1f, 1f)))
        drawPath(Path().apply { moveTo(s * .5f, s * .74f); cubicTo(s * .1f, s * .48f, s * .24f, s * .22f, s * .5f, s * .38f); cubicTo(s * .76f, s * .22f, s * .9f, s * .48f, s * .5f, s * .74f); close() }, Color(0xFFFAF7F6)); return }
    val h = (name.fold(17) { a, c -> a * 31 + c.code } * 0x5bd1e995) and Int.MAX_VALUE; val l = looks[h % looks.size]; val far = Color(l.far); val near = Color(l.near); val sun = Color(l.sun)
    drawRect(Brush.verticalGradient(listOf(Color(l.sky), Color(l.low))))
    fun hill(a: Float, b: Float, c: Float, color: Color) = drawPath(Path().apply { moveTo(0f, s * a); cubicTo(s * .3f, s * (a - .16f), s * .45f, s * (b + .12f), s * .62f, s * b); cubicTo(s * .78f, s * (b - .08f), s * .9f, s * (c + .02f), s, s * c); lineTo(s, s); lineTo(0f, s); close() }, color)
    when (h / 11 % 5) {
        0 -> { drawCircle(sun, s * .115f, p(.66f, .37f)); hill(.54f, .52f, .47f, far); hill(.62f, .6f, .56f, near) }
        1 -> { drawPath(Path().apply { moveTo(0f, s * .52f); lineTo(s * .28f, s * .27f); lineTo(s * .47f, s * .45f); lineTo(s * .65f, s * .23f); lineTo(s, s * .55f); lineTo(s, s); lineTo(0f, s); close() }, far); hill(.72f, .66f, .6f, near) }
        2 -> { fun arch(half: Float, top: Float, color: Color) = drawPath(Path().apply { moveTo(s * (.5f - half), s); lineTo(s * (.5f - half), s * (top + half)); arcTo(androidx.compose.ui.geometry.Rect(s * (.5f - half), s * top, s * (.5f + half), s * (top + half * 2)), 180f, 180f, false); lineTo(s * (.5f + half), s); close() }, color)
            arch(.24f, .28f, far); arch(.13f, .41f, near); drawCircle(sun, s * .065f, p(.8f, .2f)) }
        3 -> { drawCircle(sun, s * .29f, p(.5f, .5f)); drawRect(near.copy(alpha = .5f), p(0f, .5f), Size(s, s * .5f)); for ((i, w) in listOf(.7f, .54f, .36f).withIndex()) drawLine(sun, p(.5f - w / 2, .6f + i * .07f), p(.5f + w / 2, .6f + i * .07f), s * .013f, StrokeCap.Round) }
        else -> { hill(.78f, .5f, .24f, far); hill(.94f, .72f, .56f, near) }
    }
}
