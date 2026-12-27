package app.cratehop.mood

import app.cratehop.contract.Track
import java.io.File
import kotlin.random.Random
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val assets = File("src/main/assets/mood")
private val table by lazy { MoodTable(File(assets, "artists.bin").readBytes(), File(assets, "genres.tsv").readText(), File(assets, "songs.tsv").readText()) }
private val sorter by lazy { LocalMoodSorter(table) }

private class Known(val expected: String, val track: Track)
private fun known(genres: Boolean) = File("src/test/resources/mood/songs.tsv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.mapIndexed { i, line ->
    val p = line.split('\t') + List(5) { "" }
    Known(p[0], Track("spotify:track:$i", p[2], p[1].split(';'), p[3].ifEmpty { null }, genres = if (genres) p[4].split(", ").filter { it.isNotEmpty() } else emptyList()))
}

class MoodSorterTest {
    private fun split(tracks: List<Track>) = runBlocking { sorter.split(tracks) }
    /** A made-up library of the given size: the listed songs again and again, so sizes and repeats resemble a real one. */
    private fun library(n: Int, seed: Int, from: List<Known> = known(false)) = Random(seed).let { r -> List(n) { i -> from[r.nextInt(from.size)].track.copy(uri = "spotify:track:s$i") } }
    private fun whole(tracks: List<Track>) = split(tracks).also { groups ->
        assertEquals(tracks.map { it.uri }.distinct().sorted(), groups.flatMap { it.trackUris }.sorted())
        assertTrue(groups.all { it.trackUris.isNotEmpty() && it.name.isNotBlank() && it.name.length <= 40 })
        assertEquals(groups.size, groups.map { it.name }.toSet().size); assertEquals(groups.size, groups.map { it.id }.toSet().size)
    }

    @Test fun `every song is used exactly once, whatever the library`() { repeat(150) { seed -> whole(library(Random(seed).nextInt(0, 700), seed, known(false).shuffled(Random(seed)).take(1 + seed * 2))) } }

    @Test fun `the same playlist always gives the same groups`() {
        val tracks = library(525, 7); val first = split(tracks)
        repeat(3) { assertEquals(first, split(tracks.toList())) }
        assertEquals(first, runBlocking { LocalMoodSorter(MoodTable(File(assets, "artists.bin").readBytes(), File(assets, "genres.tsv").readText(), File(assets, "songs.tsv").readText())).split(tracks) })
    }

    @Test fun `group counts and sizes stay usable`() {
        for (seed in 1..5) {
            assertTrue(whole(library(30, seed)).size in 1..2)
            for (n in listOf(150, 525, 5000)) {
                val sizes = whole(library(n, seed)).map { it.trackUris.size }
                assertTrue("$n songs: $sizes", sizes.size in 4..8 && sizes.min() >= minOf(n / 25, 25) && sizes.max() <= n * (if (n < 200) .6 else .4))
            }
        }
    }

    /** Sync splits the grown playlist again and puts new songs into the group with the same id. */
    @Test fun `groups keep their ids when a few songs are added`() {
        var kept = 0; var total = 0; var same = 0
        for (seed in 1..20) {
            val tracks = library(545, seed); val before = split(tracks.take(525)); val after = split(tracks)
            val old = before.flatMap { g -> g.trackUris.map { it to g.id } }.toMap()
            for (g in after) for (u in g.trackUris) old[u]?.let { total++; if (it == g.id) same++ }
            kept += if (before.map { it.id }.toSet() == after.map { it.id }.toSet()) 1 else 0
        }
        println("MOOD after adding 20 of 545 songs: ${"%.1f".format(100.0 * same / total)}% of the old songs keep their group id, all ids kept in $kept of 20 libraries")
        assertTrue(same > total * .8)
    }

    @Test fun `empty, single and repeated songs`() {
        assertEquals(emptyList<Any>(), split(emptyList()))
        val one = Track("spotify:track:a", "Song", listOf("Nobody"))
        assertEquals(1, whole(listOf(one)).size); assertEquals(1, whole(listOf(one, one)).single().trackUris.size)
        whole(listOf(Track("x", "", emptyList()), Track("y", "???", listOf(""))))
    }

    @Test fun `artists nobody knows`() {
        val plain = List(300) { Track("u$it", "Zxqv $it", listOf("Qwzx Unknown ${it % 40}")) }
        assertEquals(1, whole(plain).size)
        // Titles alone still separate languages.
        val titles = List(300) { Track("u$it", if (it % 2 == 0) "Tere Bina Dil $it" else "The Night of Your Love $it", listOf("Qwzx Unknown ${it % 40 * 2 + it % 2}")) }
        assertTrue(whole(titles).size >= 2)
    }

    @Test fun `a few unknown songs join their neighbours`() {
        val songs = known(false).filter { it.expected in setOf("metal", "punjabi") }.sortedBy { it.expected }.map { it.track }
        val many = List(200) { i -> songs[i * songs.size / 200].copy(uri = "s$i") }.toMutableList(); many.add(50, Track("new", "Zxqv", listOf("Qwzx")))
        val group = whole(many).first { "new" in it.trackUris }; assertTrue("s49" in group.trackUris)
        assertTrue(split(many).none { it.name == "Mixed songs" })
    }

    @Test fun `5000 songs take well under two seconds`() {
        val tracks = library(5000, 3); split(tracks); val ms = measureTimeMillis { split(tracks) }
        println("MOOD 5000 songs: $ms ms"); assertTrue("$ms ms", ms < 2000)
    }

    @Test fun `ids are found, and win over names`() {
        val byId = Track("a", "Song", listOf("Metallica"), artistIds = listOf("06HL4z0CvFAxyc27GXpf02")) // Taylor Swift's id
        assertEquals(Style.POP, sorter.read(listOf(byId)).single().style); assertEquals(Style.METAL, sorter.read(listOf(byId.copy(artistIds = listOf("unknown")))).single().style)
        assertNotNull(table.byName("BTS")); assertEquals(null, table.byId("0000000000000000000000"))
        assertEquals(table.byName("Beyoncé"), table.byName("BEYONCE"))
    }

    @Test fun `genres from a file win over the table`() {
        val t = Track("a", "Song", listOf("Metallica"), genres = listOf("punjabi hip hop"))
        val song = sorter.read(listOf(t)).single(); assertEquals(Style.HIPHOP to Lang.PA, song.style to song.lang)
    }

    /** Prints the honest numbers. The limits only guard against getting worse. */
    @Test fun `known songs are understood`() {
        val empty = LocalMoodSorter(MoodTable("cratehop-mood-1\t-\t-\t0\t0\n".toByteArray(), File(assets, "genres.tsv").readText()))
        for ((name, by, genres, limit) in listOf(Quad("table only", sorter, false, .95), Quad("genres given", sorter, true, .95), Quad("titles only", empty, false, .14), Quad("genres, no table", empty, true, .95))) {
            val songs = known(genres); val read = songs.map { by.read(listOf(it.track)).single() }
            val wrong = songs.indices.filter { !fits(songs[it].expected, read[it]) }
            val right = 1 - wrong.size / songs.size.toDouble()
            println("MOOD $name: ${songs.size - wrong.size} of ${songs.size} understood (${"%.1f".format(right * 100)}%)")
            if (by === sorter) println(wrong.joinToString("\n") { "MOOD   ${songs[it].expected}: ${songs[it].track.artists[0]} - ${songs[it].track.title} -> ${read[it].style} ${read[it].lang} ${"%.2f".format(read[it].energy ?: -1.0)}" })
            assertTrue(right >= limit)
        }
    }
    private data class Quad(val name: String, val by: LocalMoodSorter, val genres: Boolean, val limit: Double)

    private val slowOrMid = 0.0..0.62
    private fun fits(expected: String, s: LocalMoodSorter.Song): Boolean {
        val style = s.style; val lang = s.lang; val e = s.energy ?: .5
        fun english(vararg ok: Style) = style in ok && (lang == null || lang.region in setOf(Region.ENGLISH, Region.EUROPE))
        return when (expected) {
            "hindi-slow" -> lang in setOf(Lang.HI, Lang.UR) && style !in setOf(Style.HIPHOP, Style.DANCE, Style.KIDS) && e in slowOrMid
            "hindi-party" -> lang in setOf(Lang.HI, Lang.PA) && e >= .5
            "desi-rap" -> lang in setOf(Lang.HI, Lang.PA) && style == Style.HIPHOP
            "punjabi" -> lang == Lang.PA
            "south" -> lang?.region == Region.SOUTH_INDIA
            "kpop" -> lang == Lang.KO; "jpop" -> lang == Lang.JA; "chinese" -> lang == Lang.ZH
            "latin" -> lang == Lang.ES; "brazil" -> lang == Lang.PT; "afro" -> style == Style.AFRO || lang == Lang.AF
            "reggae" -> style == Style.REGGAE; "hiphop" -> english(Style.HIPHOP); "rnb" -> english(Style.RNB, Style.DISCO)
            "pop" -> english(Style.POP, Style.RNB, Style.DISCO); "dance" -> english(Style.DANCE, Style.DISCO)
            "rock" -> style in setOf(Style.ROCK, Style.PUNK, Style.INDIE); "metal" -> style == Style.METAL
            "folk" -> english(Style.FOLK, Style.INDIE); "country" -> style == Style.COUNTRY; "jazz" -> style == Style.JAZZ
            "classical" -> style == Style.CLASSICAL; "soundtrack" -> style in setOf(Style.SCORE, Style.CLASSICAL)
            "chill" -> style in setOf(Style.CHILL, Style.CLASSICAL) || style == Style.DANCE && e < .4
            "arabic" -> lang == Lang.AR; "turkish" -> lang == Lang.TR; "persian" -> lang == Lang.FA; "french" -> lang == Lang.FR; "italian" -> lang == Lang.IT; "german" -> lang == Lang.DE; "russian" -> lang == Lang.RU
            "devotional" -> style == Style.DEVOTIONAL || style == Style.GHAZAL; "kids" -> style == Style.KIDS
            else -> error(expected)
        }
    }

    /** Libraries of a few tastes each. Purity: songs sitting in a group where most songs are of their own expected kind (or a kind that belongs with it). */
    @Test fun `mixed libraries come out as recognisable groups`() {
        val tastes = mapOf(
            "Desi and Western" to listOf("hindi-slow", "hindi-party", "desi-rap", "punjabi", "hiphop", "pop", "rnb"),
            "Western" to listOf("pop", "hiphop", "rnb", "rock", "metal", "folk", "dance"), "Latin" to listOf("latin", "brazil", "pop", "dance", "hiphop"),
            "East Asian" to listOf("kpop", "jpop", "chinese", "pop", "rnb"), "Quiet" to listOf("classical", "jazz", "chill", "soundtrack", "folk"),
            "World" to listOf("afro", "arabic", "reggae", "south", "devotional", "french"), "Everything" to known(false).map { it.expected }.distinct())
        for (genres in listOf(false, true)) for ((name, kinds) in tastes) {
            // Five times each, for the size of a real library.
            val songs = known(genres).filter { it.expected in kinds }.let { list -> List(5) { r -> list.map { Known(it.expected, it.track.copy(uri = "${it.track.uri}-$r")) } }.flatten() }; val groups = whole(songs.map { it.track }); val kind = songs.associate { it.track.uri to it.expected }
            val pure = groups.sumOf { g -> g.trackUris.groupingBy { kind[it] }.eachCount().values.max() } / songs.size.toDouble()
            println("MOOD $name${if (genres) " +genres" else ""}: ${songs.size} songs, purity ${"%.2f".format(pure)}")
            for (g in groups) println("MOOD     ${g.name} (${g.trackUris.size}): " + g.trackUris.groupingBy { kind[it]!! }.eachCount().entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}" })
        }
    }

    /** Songs whose pace differs from their artist's usual. "not listed" shows what titles and artists alone can do. */
    @Test fun `calm and lively songs are told apart`() {
        val songs = File("src/test/resources/mood/pace.tsv").readLines().filter { it.isNotBlank() && it[0] != '#' }.mapIndexed { i, l -> val p = l.split('\t'); (p[0] == "slow") to Track("p$i", p[2], p[1].split(';'), p.getOrNull(3)) }
        val without = LocalMoodSorter(MoodTable(File(assets, "artists.bin").readBytes(), File(assets, "genres.tsv").readText()))
        fun energy(by: LocalMoodSorter, t: Track) = by.read(listOf(t)).single().energy ?: .5
        fun right(by: LocalMoodSorter, list: List<Pair<Boolean, Track>>) = list.count { (slow, t) -> if (slow) energy(by, t) < .5 else energy(by, t) >= .5 }
        val (listed, other) = songs.partition { (_, t) -> table.pace.of(t.title, t.artists, true) != null || table.pace.of(t.title, t.artists, false) != null }
        println("MOOD pace: ${right(without, songs)} of ${songs.size} right without the list, ${right(sorter, songs)} with it; listed ${listed.size}, not listed ${right(sorter, other)} of ${other.size}")
        val first = known(false).map { it.track }; println("MOOD of the ${first.size} songs in songs.tsv, ${first.count { t -> table.pace.of(t.title, t.artists, false) != null || table.pace.of(t.title, t.artists, true) != null }} are in the pace list")
        for ((slow, t) in songs) if ((energy(sorter, t) < .5) != slow) println("MOOD   ${if (slow) "slow" else "party"}: ${t.artists[0]} - ${t.title} ${"%.2f".format(energy(sorter, t))}")
        assertTrue(right(sorter, songs) > songs.size * .85)
    }

    @Test fun `new songs join the saved group they resemble`() {
        val tracks = library(545, 5); val old = tracks.take(525); val fresh = tracks.drop(525).map { it.uri }.toSet(); val groups = split(old)
        val at = runBlocking { sorter.place(groups, tracks, fresh) }; assertEquals(fresh, at.keys); assertTrue(at.values.all { id -> groups.any { it.id == id } })
        var same = 0; var total = 0
        for (seed in 1..20) { val all = library(545, seed); val before = split(all.take(525)); val home = before.flatMap { g -> g.trackUris.map { it to g.id } }.toMap(); val twin = all.take(525).associateBy { it.title + it.artists }
            for ((uri, id) in runBlocking { sorter.place(before, all, all.drop(525).map { it.uri }.toSet()) }) { val t = all.first { it.uri == uri }; twin[t.title + t.artists]?.let { total++; if (home[it.uri] == id) same++ } } }
        println("MOOD placed like the same song already there: $same of $total"); assertTrue(same > total * .85)
        // A person may have renamed or emptied groups.
        assertEquals(emptyMap<String, String>(), runBlocking { sorter.place(groups.map { it.copy(trackUris = emptyList()) }, tracks, fresh) })
    }

    @Test fun `names tell groups apart`() {
        val pace = File("src/test/resources/mood/pace.tsv").readLines().filter { it.isNotBlank() && it[0] != '#' }.map { it.split('\t') }
        val tracks = List(300) { i -> val p = pace[i % pace.size]; Track("n$i", p[2], p[1].split(';')) }
        for (g in whole(tracks)) println("MOOD     ${g.name} (${g.trackUris.size}) ${g.id}")
    }
}
