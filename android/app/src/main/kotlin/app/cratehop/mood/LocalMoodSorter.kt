package app.cratehop.mood

import android.content.Context
import app.cratehop.contract.MoodGroup
import app.cratehop.contract.Track
import app.cratehop.engine.MoodSorter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Splits one playlist into a few that each feel like one mood, on the phone and without any request.
 * 1. Every song gets a place: style, language and energy, from its genres, its artists and its title.
 * 2. Songs in the same spot form a cell, and the closest cells are joined until 4 to 8 groups remain.
 * 3. Songs nothing is known about go where their neighbours in the playlist went.
 */
class LocalMoodSorter(load: () -> MoodTable) : MoodSorter {
    constructor(table: MoodTable) : this({ table })
    constructor(context: Context) : this({ MoodTable(context) })
    private val table by lazy(load)

    override suspend fun split(tracks: List<Track>): List<MoodGroup> = withContext(Dispatchers.Default) { sort(tracks) }

    /** What the sorter thinks of one song. known is false when nothing at all was found. */
    internal class Song(val index: Int, val style: Style?, val second: Style?, val lang: Lang?, val energy: Double?, val push: Double = .0, val sure: Boolean = false) {
        val known get() = style != null || lang != null
        lateinit var place: DoubleArray
    }

    // ---------- 1. songs ----------
    internal fun read(tracks: List<Track>): List<Song> {
        val clues = tracks.map { TitleClues(it) }
        val seen = HashMap<String, Vibe?>()
        fun artist(track: Track, i: Int) = track.artistIds.getOrNull(i)?.let { id -> seen.getOrPut(id) { table.byId(id) } } ?: track.artists.getOrNull(i)?.let { name -> seen.getOrPut("name:$name") { table.byName(name) } }
        val first = tracks.mapIndexed { i, track -> judge(i, track, clues[i], (0 until maxOf(track.artistIds.size, track.artists.size)).mapNotNull { artist(track, it) }) }

        // An artist the table does not know is judged by their other songs in this playlist.
        val company = HashMap<String, MutableList<Int>>()
        tracks.forEachIndexed { i, t -> if (first[i].known) for (a in t.artists) company.getOrPut(MoodTable.nameKey(a)) { mutableListOf() } += i }
        return first.mapIndexed { i, song ->
            if (song.style != null && song.lang != null) return@mapIndexed song
            val others = tracks[i].artists.flatMap { company[MoodTable.nameKey(it)].orEmpty() }.filter { it != i }.map { first[it] }
            val energies = others.mapNotNull { it.energy }
            Song(i, song.style ?: common(others.map { it.style }), song.second, song.lang ?: common(others.map { it.lang }), song.energy ?: if (energies.isEmpty()) null else energies.average(), song.push, song.sure)
        }
    }

    private fun <T : Comparable<T>> common(all: List<T?>): T? = all.filterNotNull().groupingBy { it }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<T, Int>> { it.value }.thenBy { it.key }).firstOrNull()?.key

    private fun judge(index: Int, track: Track, clues: TitleClues, artists: List<Vibe>): Song {
        val given = track.genres.mapNotNull { table.genre(it) }
        val styles = HashMap<Style, Double>()
        // Genres from the person's own file win. Otherwise the main artist counts most.
        if (given.isNotEmpty()) given.forEachIndexed { i, v -> v.style?.let { styles.merge(it, 1.0 / (1 + i * .3), Double::plus) } }
        else artists.forEachIndexed { i, v -> val w = if (i == 0) 1.0 else .4; v.style?.let { styles.merge(it, w, Double::plus) }; v.second?.let { styles.merge(it, w * .45, Double::plus) } }
        val ranked = styles.entries.sortedWith(compareByDescending<Map.Entry<Style, Double>> { it.value }.thenBy { it.key }).map { it.key }

        val fromGenres = common(given.map { Lang.of(it.lang) })
        val fromArtist = artists.firstNotNullOfOrNull { Lang.of(it.lang) }
        // Playback singers sing in many Indian languages, so there the title decides. Elsewhere a title is often just a borrowed phrase.
        val lang = fromGenres ?: if (fromArtist == null || clues.lang != null && fromArtist != Lang.PA && indian(clues.lang) && indian(fromArtist)) clues.lang ?: fromArtist else fromArtist

        val film = clues.film && lang != null && indian(lang)
        val style = clues.style ?: ranked.firstOrNull() ?: if (film) Style.FILM else null
        val usual = given.ifEmpty { artists.take(1) }.mapNotNull { it.energy }.let { if (it.isEmpty()) null else it.average() }
        val listed = if (track.energy == null) table.pace.of(track.title, track.artists, (lang ?: clues.lang)?.let(::indian) == true) else null
        val energy = track.energy?.let { ((it - .2) / .7).coerceIn(.0, 1.0) } ?: (listed ?: usual)?.let { (it + clues.push).coerceIn(.0, 1.0) }
        return Song(index, style, ranked.firstOrNull { it != style }, lang, energy, if (track.energy == null) clues.push else .0, track.energy != null || listed != null || abs(clues.push) > .2)
    }

    private fun indian(l: Lang) = l.region == Region.NORTH_INDIA || l.region == Region.SOUTH_INDIA

    /** Gives every song a point. What is not known is filled in with the average of songs in the same language. */
    private fun place(songs: List<Song>) {
        fun energyOf(list: List<Song>) = list.mapNotNull { it.energy }.let { if (it.isEmpty()) .5 else it.average() }
        val byLang = songs.groupBy { it.lang }
        val usualEnergy = byLang.mapValues { energyOf(it.value) }; val usualStyle = byLang.mapValues { (_, list) -> common(list.map { it.style }) }
        for (s in songs) {
            val point = DoubleArray(SIZE); val style = s.style ?: usualStyle[s.lang] ?: Style.POP
            val share = if (s.second == null) 1.0 else .72
            for (d in 0 until STYLE_SIZE) point[d] = style.place[d] * share + (s.second?.place?.get(d) ?: .0) * (1 - share)
            point[STYLE_SIZE] = ENERGY * (s.energy ?: (usualEnergy.getValue(s.lang) + s.push).coerceIn(.0, 1.0))
            // Songs without a known language are taken as English, the most common case for artists listed without one.
            val lang = s.lang ?: Lang.EN; val weight = if (style.wordless) .25 else 1.0
            point[STYLE_SIZE + 1 + lang.region.ordinal] = REGION * weight
            point[STYLE_SIZE + 1 + Region.entries.size + lang.ordinal] = LANGUAGE * weight
            s.place = point
        }
    }

    // ---------- 2. groups ----------
    private class Cluster(val songs: MutableList<Song>) {
        val sum = DoubleArray(SIZE).also { sum -> for (s in songs) for (d in 0 until SIZE) sum[d] += s.place[d] }
        fun distance(point: DoubleArray): Double { var t = .0; for (d in 0 until SIZE) { val x = sum[d] / songs.size - point[d]; t += x * x }; return t }
        fun distance(other: Cluster): Double { var t = .0; for (d in 0 until SIZE) { val x = sum[d] / songs.size - other.sum[d] / other.songs.size; t += x * x }; return t }
        fun take(other: Cluster) { songs += other.songs; for (d in 0 until SIZE) sum[d] += other.sum[d] }
    }

    /** Joins the two groups that lose the least by it (Ward's method), until few enough remain. Lets big groups form only from similar songs. */
    private fun join(from: List<Cluster>, down: Int): List<Cluster> {
        val list = from.toMutableList()
        fun cost(a: Cluster, b: Cluster) = a.distance(b) * a.songs.size * b.songs.size / (a.songs.size + b.songs.size)
        val costs = Array(list.size) { i -> DoubleArray(list.size) { j -> if (j < i) cost(list[i], list[j]) else .0 } }
        val gone = BooleanArray(list.size); var left = list.size
        while (left > down) {
            var a = -1; var b = -1; var best = Double.MAX_VALUE
            for (i in list.indices) if (!gone[i]) for (j in 0 until i) if (!gone[j] && costs[i][j] < best) { best = costs[i][j]; a = j; b = i }
            list[a].take(list[b]); gone[b] = true; left--
            for (k in list.indices) if (!gone[k] && k != a) { val c = cost(list[a], list[k]); if (k < a) costs[a][k] = c else costs[k][a] = c }
        }
        return list.filterIndexed { i, _ -> !gone[i] }
    }

    private fun cells(songs: List<Song>) = songs.groupBy { s ->
        val style = s.style ?: Style.POP; Triple(if (style.wordless) null else s.lang ?: Lang.EN, style, (s.place[STYLE_SIZE] / ENERGY * 6).toInt())
    }.values.map { Cluster(it.toMutableList()) }

    internal fun sort(all: List<Track>): List<MoodGroup> {
        val tracks = all.distinctBy { it.uri }
        if (tracks.isEmpty()) return emptyList()
        val songs = read(tracks); val (known, unknown) = songs.partition { it.known }
        val n = tracks.size
        val most = when { n < 24 -> 1; n < 100 -> (n / 20).coerceIn(1, 4); else -> (n / 30).coerceIn(4, 8) }
        val smallest = (n / 15).coerceIn(8, 25)
        if (known.size < smallest * 2) return listOf(MoodGroup("mixed", MoodNames.MIXED, tracks.map { it.uri }))
        place(known)

        var groups = join(cells(known), most).toMutableList()
        while (true) {
            while (groups.size > 1) {
                val tiny = groups.minBy { it.songs.size }; if (tiny.songs.size >= smallest) break
                groups -= tiny; groups.minBy { it.distance(tiny) }.take(tiny)
            }
            // One group must not swallow the playlist, so it may still be divided when the wanted number is reached.
            if (groups.size >= most && (n < 100 || groups.size >= 8 || groups.maxOf { it.songs.size } <= n * .4)) break
            // Room left: divide the largest group, but only where its halves really differ.
            val divided = groups.filter { it.songs.size > n / most }.sortedByDescending { it.songs.size }.firstNotNullOfOrNull { g -> halves(g, smallest)?.let { g to it } } ?: break
            groups = (groups - divided.first + divided.second).toMutableList()
        }

        repeat(3) { settle(groups, smallest) }
        for (round in 1..3) groups = relieve(groups, maxOf(100, n * 3 / 2 / groups.size), smallest) ?: break

        val home = IntArray(n) { -1 }
        groups.forEachIndexed { g, c -> for (s in c.songs) home[s.index] = g }
        val mixed = groups.size
        // With only a few unknown songs, their neighbours are a fair guess. With many, a separate group is more honest.
        val guess = unknown.size <= n * .4 || unknown.size < smallest
        val names = MoodNames.of(groups.map { it.songs }, if (guess) emptySet() else setOf(MoodNames.MIXED))
        val near = home.copyOf()
        for (s in unknown) home[s.index] = if (guess) neighbour(near, s.index, groups.map { it.songs.size }) else mixed
        val ids = ids(groups) + "mixed"
        return (0..mixed).map { g -> MoodGroup(ids[g], names.getOrNull(g) ?: MoodNames.MIXED, tracks.indices.filter { home[it] == g }.map { tracks[it].uri }) }
            .filter { it.trackUris.isNotEmpty() }.sortedWith(compareByDescending<MoodGroup> { it.trackUris.size }.thenBy { it.id })
    }

    /** Says what a group is, not where it came in the list, so that a later split of the grown playlist finds the same playlist again. */
    private fun ids(groups: List<Cluster>): List<String> {
        val kinds = groups.map { g ->
            val style = common(g.songs.map { it.style }) ?: Style.POP; val lang = common(g.songs.map { it.lang })
            if (style.wordless) style.name.lowercase() else "${lang?.code ?: "en"}-${style.name.lowercase()}"
        }
        val result = kinds.toMutableList()
        for ((kind, same) in groups.indices.groupBy { kinds[it] }) if (same.size > 1) same.sortedBy { groups[it].sum[STYLE_SIZE] / groups[it].songs.size }.forEachIndexed { i, g -> result[g] = "$kind-${i + 1}" }
        return result
    }

    /** Moves songs that ended up closer to another group, without emptying any. */
    private fun settle(groups: MutableList<Cluster>, smallest: Int) {
        val still = groups.map { Cluster(it.songs.toMutableList()) }; val size = IntArray(groups.size) { groups[it].songs.size }; val next = List(groups.size) { mutableListOf<Song>() }
        still.forEachIndexed { from, g -> for (s in g.songs) {
            val to = still.indices.minBy { still[it].distance(s.place) }
            if (to != from && size[from] > smallest && still[to].distance(s.place) < g.distance(s.place) * .8) { size[from]--; size[to]++; next[to] += s } else next[from] += s
        } }
        next.forEachIndexed { i, songs -> groups[i] = Cluster(songs) }
    }

    /** With all places taken, an oversized group can still be divided when two others are more alike than its halves are. */
    private fun relieve(groups: MutableList<Cluster>, limit: Int, smallest: Int): MutableList<Cluster>? {
        for (big in groups.filter { it.songs.size > limit }.sortedByDescending { it.songs.size }) {
            val parts = halves(big, smallest) ?: continue; val rest = groups - big
            if (groups.size < 8) return (rest + parts).toMutableList()
            val (a, b) = rest.indices.flatMap { i -> (i + 1 until rest.size).map { rest[i] to rest[it] } }.filter { (a, b) -> a.songs.size + b.songs.size < big.songs.size }.minByOrNull { (a, b) -> a.distance(b) } ?: continue
            if (a.distance(b) < parts[0].distance(parts[1])) return (rest - a - b + Cluster((a.songs + b.songs).toMutableList()) + parts).toMutableList()
        }
        return null
    }

    /** Puts songs that are new into groups that exist: next to the songs they resemble most. */
    override suspend fun place(groups: List<MoodGroup>, tracks: List<Track>, fresh: Set<String>): Map<String, String> = withContext(Dispatchers.Default) {
        val all = tracks.distinctBy { it.uri }; val songs = read(all); val known = songs.filter { it.known }; place(known)
        val at = HashMap<String, Int>(); groups.forEachIndexed { g, group -> for (u in group.trackUris) if (u !in fresh) at.putIfAbsent(u, g) }
        val home = IntArray(all.size) { at[all[it].uri] ?: -1 }
        val clusters = groups.indices.mapNotNull { g -> known.filter { home[it.index] == g }.takeIf { it.isNotEmpty() }?.let { g to Cluster(it.toMutableList()) } }
        val counts = groups.indices.map { g -> home.count { it == g } }; if (counts.all { it == 0 }) return@withContext emptyMap()
        songs.filter { all[it.index].uri in fresh }.associate { s ->
            val g = if (s.known && clusters.isNotEmpty()) clusters.minBy { it.second.distance(s.place) }.first else neighbour(home, s.index, counts)
            all[s.index].uri to groups[g].id
        }
    }

    private fun halves(g: Cluster, smallest: Int): List<Cluster>? {
        // An odd handful can hide a real division, so look a few steps deeper than two.
        val cells = cells(g.songs)
        for (parts in 2..5) {
            if (cells.size < parts) return null
            val split = join(cells(g.songs), parts).sortedByDescending { it.songs.size }
            if (split[1].songs.size < smallest) continue
            val (a, b) = split; for (rest in split.drop(2)) (if (a.distance(rest) <= b.distance(rest)) a else b).take(rest)
            return if (sqrt(a.distance(b)) >= REAL_DIFFERENCE) listOf(a, b) else null
        }
        return null
    }

    /** People add similar songs around the same time, so the songs next to it say something. */
    private fun neighbour(home: IntArray, index: Int, sizes: List<Int>): Int {
        val votes = DoubleArray(sizes.size)
        for (step in 1..6) for (i in intArrayOf(index - step, index + step)) if (i in home.indices && home[i] >= 0) votes[home[i]] += 1.0 / step
        val best = votes.indices.maxBy { votes[it] }
        return if (votes[best] > 0) best else sizes.indices.maxBy { sizes[it] }
    }

    private companion object {
        const val STYLE_SIZE = 8
        val SIZE = STYLE_SIZE + 1 + Region.entries.size + Lang.entries.size
        const val ENERGY = 1.3; const val REGION = .75; const val LANGUAGE = .5
        const val REAL_DIFFERENCE = .3
    }
}
