package app.cratehop.mood

import android.content.Context
import java.nio.ByteBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import java.text.Normalizer

/** What is known about an artist or a genre name. energy is 0 (calm) to 1 (wild), lang a short code or null. */
data class Vibe(val style: Style?, val second: Style?, val lang: String?, val energy: Double?)

/**
 * Artist to genre and language, made by tools/mood from Wikidata (CC0).
 * The file is one text line, then sorted 8-byte records for Spotify ids, then the same for artist names:
 * 40 bits hash, 5 style, 5 second style, 6 language, 4 energy, 4 unused. It is searched as it is, without building objects.
 */
class MoodTable(table: ByteArray, genresTsv: String, songsTsv: String = "") {
    constructor(context: Context) : this(context.assets.open("mood/artists.bin").use { it.readBytes() }, context.assets.open("mood/genres.tsv").use { it.readBytes().decodeToString() },
        context.assets.open("mood/songs.tsv").use { it.readBytes().decodeToString() })
    val pace = SongPace(songsTsv)

    private val styles: List<Style?>
    private val langs: List<String>
    private val ids: LongBuffer
    private val names: LongBuffer
    private val genres = HashMap<String, Vibe>()
    private val tongues = HashMap<String, String>()
    private var longestGenre = 1

    init {
        val lineEnd = table.indexOf('\n'.code.toByte())
        val (format, styleNames, langNames, idCount, nameCount) = String(table, 0, lineEnd).split('\t')
        require(format == "cratehop-mood-1") { "Unknown mood table" }
        styles = styleNames.split(',').map { n -> Style.entries.find { it.name == n } }; langs = langNames.split(',')
        ids = ByteBuffer.wrap(table, lineEnd + 1, idCount.toInt() * 8).slice().asLongBuffer()
        names = ByteBuffer.wrap(table, lineEnd + 1 + idCount.toInt() * 8, nameCount.toInt() * 8).slice().asLongBuffer()
        for (line in genresTsv.lineSequence()) if (line.isNotBlank() && !line.startsWith("#")) {
            val (style, energy, lang, words) = line.split('\t')
            if (style == "LANG") { for (word in words.split('|')) tongues[word] = lang; continue }
            for (word in words.split('|')) genres.getOrPut(genreKey(word)) { Vibe(Style.valueOf(style), null, lang.takeIf { it != "-" }, energy.toInt() / 9.0) }
        }
        longestGenre = genres.keys.maxOf { it.count { c -> c == ' ' } + 1 }
    }

    val size get() = ids.limit()
    fun byId(spotifyId: String) = find(ids, hash(spotifyId))
    fun byName(name: String) = nameKey(name).takeIf { it.isNotEmpty() }?.let { find(names, hash(it)) }

    /** The longest known phrase in a genre name: "modern bollywood" gives "bollywood", "punjabi hip hop" is not just "hip hop". */
    fun genre(name: String): Vibe? {
        val words = genreKey(name).split(' ')
        fun <T> longest(found: (String) -> T?): T? { for (length in minOf(words.size, longestGenre) downTo 1) for (start in words.size - length downTo 0) found(words.subList(start, start + length).joinToString(" "))?.let { return it }; return null }
        val vibe = longest { genres[it] }; if (vibe?.lang != null) return vibe
        val lang = longest { tongues[it] } ?: return vibe
        return vibe?.copy(lang = lang) ?: Vibe(null, null, lang, null)
    }

    private fun find(records: LongBuffer, hash: Long): Vibe? {
        var low = 0; var high = records.limit() - 1
        while (low <= high) {
            val mid = (low + high) ushr 1; val record = records.get(mid); val at = record ushr 24
            if (at < hash) low = mid + 1 else if (at > hash) high = mid - 1 else {
                val lang = langs[(record ushr 8 and 63).toInt()]; val style = styles[(record ushr 19 and 31).toInt()]
                return Vibe(style, styles[(record ushr 14 and 31).toInt()], lang.takeIf { it != "-" }, if (style == null) null else (record ushr 4 and 15) / 15.0)
            }
        }
        return null
    }

    companion object {
        private val marks = Regex("\\p{Mn}+"); private val other = Regex("[^\\p{L}\\p{Nd}]+")
        private val md5 = ThreadLocal.withInitial { MessageDigest.getInstance("MD5") }
        /** The same steps as name_key() in tools/mood/build.py. */
        fun nameKey(name: String) = other.replace(marks.replace(Normalizer.normalize(name, Normalizer.Form.NFKD), ""), "").lowercase(java.util.Locale.ROOT).ifEmpty { name.trim() }
        private fun genreKey(name: String) = name.lowercase(java.util.Locale.ROOT).replace('-', ' ').replace('_', ' ').trim().replace(Regex("\\s+"), " ")
        /** First 40 bits of MD5, used only to find a record. */
        internal fun hash(key: String): Long { val d = md5.get()!!.digest(key.toByteArray()); var h = 0L; for (i in 0 until 5) h = h shl 8 or (d[i].toLong() and 255); return h }
    }
}
