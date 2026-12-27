package app.cratehop.mood

/** Well-known songs that are calmer or livelier than their artist usually is (assets/mood/songs.tsv). Keeps only a hash and the energy of each. */
class SongPace(tsv: String) {
    private val songs = tsv.lineSequence().filter { it.isNotBlank() && it[0] != '#' }.flatMap { line ->
        val (energy, artist, titles) = line.split('\t'); val who = if (artist[0] == '*') artist else MoodTable.nameKey(artist)
        titles.splitToSequence('|').map { MoodTable.hash(who + "|" + titleKey(it)) shl 4 or energy.toLong() }
    }.toList().toLongArray().apply { sort() }

    /** 0 to 1, or null when the song is not listed. */
    fun of(title: String, artists: List<String>, indian: Boolean): Double? {
        val key = titleKey(title); if (key.isEmpty() || songs.isEmpty()) return null
        return (artists.map { MoodTable.nameKey(it) } + (if (indian) "*in" else "*")).firstNotNullOfOrNull { find(MoodTable.hash("$it|$key")) }
    }
    private fun find(hash: Long): Double? { val at = songs.binarySearch(hash shl 4).let { if (it < 0) -it - 1 else it }; return songs.getOrNull(at)?.takeIf { it ushr 4 == hash }?.let { (it and 15) / 9.0 } }

    private companion object {
        val extra = Regex("\\s+-\\s.*$|\\s*[(\\[].*$|\\s+(feat|ft)\\b.*$", RegexOption.IGNORE_CASE)
        /** Without "(From ...)", "- Remastered" and the like. */
        fun titleKey(title: String) = MoodTable.nameKey(title.replace(extra, "").ifBlank { title })
    }
}
