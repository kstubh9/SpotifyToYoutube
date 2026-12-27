package app.cratehop.spotify

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.cratehop.contract.SourceException
import app.cratehop.contract.SourceException.Kind
import app.cratehop.contract.SourceList
import app.cratehop.contract.SourceTracks
import app.cratehop.contract.Track
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Playlists from files made by Exportify: CSVs, or ZIPs of CSVs. The same rules and the same ids as src/source.js. */
class ExportifyFiles(private val context: Context) {
    /** Throws SourceException(UNREADABLE) with a message for the person. */
    suspend fun read(files: List<Uri>): List<SourceTracks> = withContext(Dispatchers.IO) {
        val reader = ExportifyReader()
        for (uri in files) {
            ensureActive()
            val stream = try { context.contentResolver.openInputStream(uri) } catch (e: FileNotFoundException) { null } catch (e: SecurityException) { null }
            (stream ?: throw unreadable("That file cannot be opened any more. Please pick it again.")).use { reader.add(nameOf(uri), it) }
        }
        reader.result()
    }

    private fun nameOf(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "playlist.csv"
}

private fun unreadable(message: String) = SourceException(Kind.UNREADABLE, message)

/** The limits apply to all files of one import together. A real export of 50,000 songs is about 30 MB unpacked. */
internal class ExportifyReader(private val maxPacked: Int = 32 shl 20, private val maxUnpacked: Long = 96L shl 20, private val maxEntries: Int = 5_000, private val maxSongs: Int = 150_000) {
    private var unpacked = 0L; private var entries = 0; private var songs = 0
    private val lists = ArrayList<SourceTracks>()
    private val seen = HashMap<String, Int>()

    fun add(name: String, raw: InputStream) {
        val input = BufferedInputStream(raw)
        input.mark(2); val zip = input.read() == 0x50 && input.read() == 0x4b; input.reset()
        try { if (zip) unzip(input) else if (!name.endsWith(".json", true)) csv(name, Counted(input)) }
        catch (e: IOException) { throw unreadable("This file is damaged or incomplete. Please export it again.") }
        catch (e: OutOfMemoryError) { throw tooLarge() }                    // text of 96 MB may not fit on a small phone
        catch (e: IllegalArgumentException) { throw unreadable("This ZIP file is damaged. Please export it again.") }
    }

    fun result(): List<SourceTracks> = lists.ifEmpty { throw unreadable("I found no playlists in that file. Pick the ZIP that Exportify saved (usually spotify_playlists.zip).") }

    private fun unzip(input: InputStream) {
        val bytes = input.readUpTo(maxPacked)
        // The index sits at the end, so a download that was cut off has none. ZipInputStream alone would not notice.
        var e = bytes.size - 22
        while (e >= 0 && !(bytes[e] == 0x50.toByte() && bytes[e + 1] == 0x4b.toByte() && bytes[e + 2] == 5.toByte() && bytes[e + 3] == 6.toByte())) e--
        if (e < 0) throw IOException("no index")
        val announced = (bytes[e + 10].toInt() and 255) or ((bytes[e + 11].toInt() and 255) shl 8); var found = 0
        val zip = ZipInputStream(ByteArrayInputStream(bytes)); val content = Counted(zip)
        while (true) {
            val entry = zip.nextEntry ?: break; found++
            if (++entries > maxEntries) throw tooLarge()
            val name = entry.name
            if (!entry.isDirectory && name.endsWith(".csv", true) && !Regex("(^|/)(\\._|__MACOSX)").containsMatchIn(name)) csv(name.substringAfterLast('/'), content)
            content.drain()                                  // counted too: a packed bomb costs time even when it is skipped
        }
        if (found < announced) throw IOException("entries missing")
    }

    /** One CSV = one playlist. The file name is the only place its name is stored. */
    private fun csv(file: String, input: InputStream) {
        val rows = CsvRows(input.reader())
        val head = rows.next()?.map { it.trim() } ?: return
        fun col(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE).let { re -> head.indexOfFirst(re::containsMatchIn) }
        val wide = head.size == 19 || col("^artist uri") >= 0           // exportify.app: headers may be translated, the order is fixed
        var uri = col("^(track|spotify) ?(uri|id)$"); var title = col("^(track name|title)$"); var artists = col("^artist name"); var album = col("^album name$")
        var ms = col("duration"); var isrc = col("^isrc$"); var explicit = col("^explicit$"); var added = col("^added at$"); var artistUris = col("^artist uri")
        if (title < 0 && wide) { uri = 0; title = 1; artistUris = 2; artists = 3; album = 5; ms = 12; explicit = 14; isrc = 16; added = 18 }
        if (title < 0 || artists < 0) return
        val genres = col("^(artist )?genres$"); val energy = col("^energy$")
        val tracks = ArrayList<Track>(); val skipped = ArrayList<String>()
        while (true) {
            val r = rows.next() ?: break
            fun at(i: Int) = r.getOrNull(i)?.trim().orEmpty()
            val name = at(title); val id = at(uri)
            if (id.startsWith("spotify:album:")) return                 // the list of saved albums, not a playlist
            if (++songs > maxSongs) throw tooLarge()
            if (name.isEmpty() || name == "undefined" || id.startsWith("spotify:episode:")) { skipped += name.takeIf { it.isNotEmpty() && it != "undefined" } ?: "(removed song)"; continue }
            val by = (if (wide) at(artists).split(COMMA).map { it.replace("\\,", ",") } else at(artists).split(";")).map { it.trim() }.filter { it.isNotEmpty() }
            tracks += Track(
                uri = when { BARE_ID.matches(id) -> "spotify:track:$id"; id.isNotEmpty() -> id; else -> "csv:" + hash(listOf(name, at(artists), at(album)).joinToString("\n")) },
                title = name, artists = by, album = at(album).ifEmpty { null }, durationMs = at(ms).toDoubleOrNull()?.takeIf { it > 0 && it < 1e9 }?.toLong(),
                isrc = at(isrc).ifEmpty { null }, explicit = at(explicit).equals("true", true), addedAt = at(added).ifEmpty { null },
                genres = at(genres).split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                energy = at(energy).toDoubleOrNull()?.takeIf { it in 0.0..1.0 },
                artistIds = ARTIST.findAll(at(artistUris)).map { it.groupValues[1] }.toList())
        }
        val base = file.replace(Regex("\\.csv$", RegexOption.IGNORE_CASE), ""); val liked = Regex("liked([_ ]songs)?", RegexOption.IGNORE_CASE).matches(base)
        if (lists.any { it.list.id == hash("csv:$base") && it.tracks == tracks }) return       // the same file picked twice
        val again = seen.merge(base, 1, Int::plus)!!
        lists += SourceTracks(SourceList(hash("csv:$base" + if (again > 1) ":$again" else ""), if (liked) "Liked Songs" else base.replace('_', ' ').replace(Regex("\\s+"), " ").trim(), tracks.size + skipped.size, liked), tracks, skipped)
    }

    private fun tooLarge() = unreadable("This file is too large to be an Exportify export. Pick the ZIP that Exportify saved.")

    private fun InputStream.readUpTo(max: Int): ByteArray { val out = java.io.ByteArrayOutputStream(); val b = ByteArray(1 shl 16)
        while (true) { val n = read(b); if (n < 0) return out.toByteArray(); if (out.size() + n > max) throw tooLarge(); out.write(b, 0, n) } }

    /** Counts everything unpacked against the shared limit. Closing it leaves the archive open. */
    private inner class Counted(input: InputStream) : FilterInputStream(input) {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int = `in`.read(b, off, len).also { if (it > 0) { unpacked += it; if (unpacked > maxUnpacked) throw tooLarge() } }
        override fun close() {}
        fun drain() { val b = ByteArray(1 shl 16); while (read(b, 0, b.size) >= 0) Unit }
    }

    companion object {
        private val COMMA = Regex("(?<!\\\\), "); private val BARE_ID = Regex("[0-9A-Za-z]{22}"); private val ARTIST = Regex("spotify:artist:([0-9A-Za-z]{22})")
        /** Same as hash() in src/source.js, so playlists made by the browser version are recognised by their marker. */
        fun hash(s: String): String {
            var a = 0x811c9dc5.toInt(); var b = 5381
            s.codePoints().forEach { a = (a xor it) * 0x01000193; b = b * 33 + it }
            return a.toUInt().toString(36) + "z" + b.toUInt().toString(36)
        }
    }
}

/** Reads row by row, so only the songs are kept in memory and not the text. Quoted cells may contain commas, quotes and line breaks. */
internal class CsvRows(private val input: Reader) {
    private val buffer = CharArray(1 shl 14); private var at = 0; private var size = 0; private var first = true
    private fun char(): Int { if (at == size) { size = input.read(buffer); at = 0; if (size <= 0) { size = 0; return -1 } }; return buffer[at++].code }
    private fun peek(): Int = char().also { if (it >= 0) at-- }

    fun next(): List<String>? {
        while (true) { val r = row() ?: return null; if (r.size > 1 || r[0].isNotEmpty()) return r }
    }
    private fun row(): List<String>? {
        val row = ArrayList<String>(); val cell = StringBuilder(); var quoted = false; var any = false
        while (true) {
            val c = char()
            if (first) { first = false; if (c == 0xfeff) continue }
            if (c < 0) { if (!any) return null; row += cell.toString(); return row }
            any = true
            when {
                quoted -> if (c != '"'.code) cell.append(c.toChar()) else if (peek() == '"'.code) { char(); cell.append('"') } else quoted = false
                c == '"'.code -> quoted = true
                c == ','.code -> { row += cell.toString(); cell.setLength(0) }
                c == '\n'.code -> { row += cell.toString().removeSuffix("\r"); return row }
                else -> cell.append(c.toChar())
            }
            if (cell.length > 100_000 || row.size > 500) throw IOException("not a playlist")
        }
    }
}
