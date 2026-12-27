package app.cratehop.mood

import app.cratehop.mood.LocalMoodSorter.Song

/** Short names that say what is in a group, made from what most of its songs have in common. */
internal object MoodNames {
    const val MIXED = "Mixed songs"

    fun of(groups: List<List<Song>>, taken: Set<String> = emptySet()): List<String> {
        val pace = groups.map { pace(it) }; val kinds = groups.map { kind(it) }
        // Groups of the same kind are told apart by their pace, compared with each other.
        val feels = groups.indices.map { i -> val same = groups.indices.filter { kinds[it] == kinds[i] }; val low = same.minOf { pace[it] }; val high = same.maxOf { pace[it] }
            if (high - low < .12) null else if (pace[i] == low) (if (low < .5) "Slow" else "Easy") else if (pace[i] == high) "Upbeat" else null }
        val options = groups.indices.map { options(groups[it], feels[it]) }; val used = HashSet(taken)
        return options.map { all -> (all.firstOrNull { it !in used } ?: generateSequence(2) { it + 1 }.map { "${all[0]} $it" }.first { it !in used }).also { used += it } }
    }

    private fun <T : Comparable<T>> shares(all: List<T?>): List<Pair<T, Double>> = all.filterNotNull().groupingBy { it }.eachCount().map { it.key to it.value.toDouble() / all.size }
        .sortedWith(compareByDescending<Pair<T, Double>> { it.second }.thenBy { it.first })

    private fun pace(songs: List<Song>) = songs.mapNotNull { it.energy }.let { if (it.isEmpty()) .5 else it.average() }
    private fun kind(songs: List<Song>) = tongue(songs) to (shares(songs.map { it.style }).firstOrNull()?.first.let { if (it == Style.FILM) Style.POP else it })

    /** Best name first, the others are used when a name is taken. */
    private fun options(songs: List<Song>, compared: String?): List<String> {
        val styles = shares(songs.map { it.style }); val energy = pace(songs)
        val sure = songs.count { it.sure } >= songs.size * .5
        fun share(vararg s: Style) = styles.filter { it.first in s }.sumOf { it.second }
        val feel = compared ?: if (energy < .37) "Slow" else if (energy > .66 && sure) "Upbeat" else null
        val tongue = tongue(songs)
        // Groups that a style describes whatever the language is.
        val plain = when {
            share(Style.KIDS) >= .65 -> "Kids' songs"
            share(Style.KIDS, Style.DEVOTIONAL) >= .6 && share(Style.KIDS) >= .2 -> "Devotional & kids"
            share(Style.CLASSICAL) >= .55 -> "Classical"
            share(Style.SCORE) >= .55 -> "Film & game scores"
            share(Style.CHILL) >= .55 -> "Calm & ambient"
            share(Style.CLASSICAL, Style.SCORE, Style.CHILL) >= .6 -> "Classical, scores & calm"
            share(Style.SPOKEN) >= .5 -> "Comedy & spoken word"
            share(Style.METAL) >= .6 -> "Metal"
            share(Style.JAZZ) >= .6 -> "Jazz & blues"
            share(Style.REGGAE) >= .6 -> "Reggae & dancehall"
            else -> null
        }
        if (plain != null) return listOfNotNull(plain, tongue?.let { "$it ${plain.lowercase()}" }, feel?.let { "$it ${plain.lowercase()}" })
        val sort = when {
            share(Style.DEVOTIONAL) >= .5 -> "devotional"
            share(Style.GHAZAL) >= .5 -> "ghazals & qawwali"
            share(Style.HIPHOP) >= .5 -> "rap"
            share(Style.ROCK, Style.PUNK, Style.METAL, Style.INDIE) >= .6 -> if (share(Style.INDIE) >= .4) "indie & rock" else if (share(Style.METAL, Style.PUNK) >= .35) "rock & metal" else "rock"
            share(Style.FOLK, Style.TRAD, Style.COUNTRY) >= .6 -> if (share(Style.COUNTRY) >= .4) "country & folk" else "folk & acoustic"
            else -> null
        }
        if (tongue != null) return local(tongue, songs, sort, energy, feel).let { best -> listOf(best) + listOfNotNull("$tongue ${mood(energy)}", "$tongue ${styles.firstOrNull()?.first?.label?.lowercase() ?: "songs"}", "$tongue mix").filter { it != best } }

        val world = shares(songs.map { it.lang?.region }).filter { it.first != Region.ENGLISH }.sumOf { it.second } > .5
        val top = styles.filter { it.second >= .18 }.take(2).map { it.first }
        val best = when {
            sort == "rap" -> "Rap & hip-hop"
            sort == "devotional" -> "Worship & devotional"
            sort != null -> sort.replaceFirstChar { it.uppercase() }.let { if (energy < .3 && "rock" in sort) "Soft rock & indie" else it }
            share(Style.DANCE, Style.DISCO) >= .55 -> "Party & dance"
            share(Style.RNB) >= .55 -> "R&B & soul"
            share(Style.POP, Style.FILM) >= .6 -> if (feel == "Slow") "Slow pop & ballads" else if (feel == "Easy") "Easy pop" else if (feel == "Upbeat" && (sure || compared != null)) "Upbeat pop" else "Pop hits"
            energy < .37 -> "Slow & late night"
            top.size == 2 -> pair(top[0], top[1])
            top.size == 1 -> top[0].label
            else -> MIXED
        }
        val named = if (world && best in setOf("Pop hits", "Upbeat pop", "Easy pop", MIXED)) "Around the world" else best
        return listOfNotNull(named, if (top.size == 2) pair(top[0], top[1]) else null, "${feel ?: "Easy"} ${named.replaceFirstChar { if (named.startsWith("R&B")) it else it.lowercaseChar() }}", if (energy > .6) "Party & dance" else null, MIXED).distinct()
    }

    private fun pair(a: Style, b: Style) = when {
        '&' in a.label || '&' in b.label -> "${a.label.substringBefore(" &")}, ${b.label.replaceFirstChar { if (b == Style.RNB || b == Style.AFRO) it else it.lowercaseChar() }}".replace("R, ", "R&B, ")
        else -> "${a.label} & ${if (b == Style.AFRO || b == Style.LATIN) b.label else b.label.lowercase()}"
    }

    /** The language or region most songs share, null for English or a mix of everything. */
    private fun tongue(songs: List<Song>): String? {
        val langs = shares(songs.map { it.lang }); val first = langs.firstOrNull() ?: return null; val second = langs.getOrNull(1)
        if (first.first != Lang.EN && first.second >= .62) return if (first.first == Lang.ES) "Latin" else first.first.adjective
        if (second != null && first.first != Lang.EN && second.first != Lang.EN && second.second >= .15 && first.second + second.second >= .7 && first.first.region == second.first.region)
            return if (first.first.region == Region.LATIN) "Latin" else if ('&' in first.first.adjective + second.first.adjective) first.first.region.label else "${first.first.adjective} & ${second.first.adjective}"
        return shares(songs.map { it.lang?.region }).firstOrNull()?.takeIf { it.first != Region.ENGLISH && it.second >= .6 }?.first?.label
    }

    private fun mood(energy: Double) = if (energy < .4) "slow songs" else if (energy > .64) "party & dance" else "hits"

    private fun local(tongue: String, songs: List<Song>, sort: String?, energy: Double, feel: String?): String {
        val langs = shares(songs.map { it.lang }).toMap(); val region = songs.firstNotNullOfOrNull { s -> s.lang?.region?.takeIf { it != Region.ENGLISH } }
        val punjabi = (langs[Lang.PA] ?: .0)
        val rap = songs.count { it.style == Style.HIPHOP } / songs.size.toDouble()
        return when {
            punjabi >= .15 && rap >= .2 && region == Region.NORTH_INDIA && energy > .45 -> "Desi rap & Punjabi"
            sort == "rap" -> if (region == Region.NORTH_INDIA) "Desi rap" else "$tongue rap"
            sort != null -> "$tongue $sort"
            tongue == "Korean" -> if (feel == "Slow" || feel == "Easy") "$feel K-pop" else "K-pop"
            tongue == "Japanese" -> "J-pop & anime"
            tongue == "Latin" -> if (energy > .6) "Latin party" else if (energy < .4) "Slow Latin" else "Latin hits"
            tongue == "African" -> "Afrobeats & African"
            region == Region.NORTH_INDIA && rap < .15 && songs.count { (it.energy ?: .5) < .5 } >= songs.size * .65 -> "$tongue love & heartbreak"
            else -> "$tongue ${mood(energy)}"
        }
    }
}
