package app.cratehop.ui

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.cratehop.R
import app.cratehop.contract.Need
import app.cratehop.contract.Phase
import app.cratehop.contract.Status

/** What a [Need] asks for. */
internal enum class Fix { SPOTIFY, YTM, SWITCH, RETRY, BACKGROUND }
internal data class Message(val title: String, val body: String?, val button: String? = null, val fix: Fix? = null, val tone: Tone = Tone.PLAIN)

internal val Status.active get() = phase == Phase.RUNNING || phase == Phase.WAITING || phase == Phase.PAUSED || phase == Phase.UNDOING
/** It stopped for a reason of its own: not a pause the person asked for, and nothing it can solve alone. */
internal val Status.stuck get() = phase == Phase.PAUSED && needs == null && headline.isNotBlank() && headline != "Paused"
internal val Status.part: Float? get() = if (total > 0) (if (phase == Phase.RUNNING && looked > 0) (maxOf(looked, done) + done) / 2f / total else done.toFloat() / total).coerceIn(0f, 1f) else null

@Composable internal fun needMessage(need: Need): Message = when (need) {
    Need.SIGN_IN_SPOTIFY -> Message(str(R.string.need_spotify), str(R.string.need_spotify_body), str(R.string.sign_in_spotify), Fix.SPOTIFY, Tone.ATTENTION)
    Need.SIGN_IN_YTM -> Message(str(R.string.need_ytm), str(R.string.need_ytm_body), str(R.string.sign_in_ytm), Fix.YTM, Tone.ATTENTION)
    Need.WRONG_ACCOUNT -> Message(str(R.string.need_account), str(R.string.need_account_body), str(R.string.switch_account), Fix.SWITCH, Tone.ATTENTION)
    Need.NETWORK -> Message(str(R.string.need_network), str(R.string.need_network_body), str(R.string.try_again), Fix.RETRY, Tone.ATTENTION)
    Need.ALLOW_BACKGROUND -> Message(str(R.string.need_background), str(R.string.need_background_body), str(R.string.show_me_how), Fix.BACKGROUND, Tone.ATTENTION)
    Need.NONE_WAITING_ON_YOUTUBE -> Message(str(R.string.need_waiting), str(R.string.need_waiting_body))
}

/** Title and explanation for every state a transfer can be in. */
@Composable internal fun statusMessage(s: Status): Message {
    val own = s.headline.ifBlank { null }
    s.needs?.let { n -> val m = needMessage(n); return when {
        n == Need.NONE_WAITING_ON_YOUTUBE -> Message(own ?: m.title, listOfNotNull(s.detail ?: m.body, s.resumesAt?.let { str(R.string.next_try, clock(it)) }).joinToString("\n"))
        n == Need.NETWORK && s.phase == Phase.PAUSED -> m.copy(body = str(R.string.need_network_read)) // reading does not start again by itself
        else -> m } }
    return when (s.phase) {
        Phase.IDLE, Phase.READY -> Message(str(R.string.state_starting), s.detail)
        Phase.READING -> Message(own ?: str(R.string.state_reading), s.detail)
        Phase.RUNNING -> Message(own ?: str(R.string.state_running), s.detail)
        Phase.WAITING -> Message(own ?: str(R.string.state_waiting), s.detail ?: s.resumesAt?.let { str(R.string.resumes_at, clock(it)) } ?: str(R.string.state_waiting_body))
        Phase.PAUSED -> if (s.stuck) Message(s.headline, s.detail, str(R.string.try_again), Fix.RETRY, Tone.ATTENTION) else Message(str(R.string.state_paused), s.detail ?: str(R.string.state_paused_body), str(R.string.resume), Fix.RETRY)
        Phase.UNDOING -> Message(own ?: str(R.string.state_undoing), s.detail ?: str(R.string.state_undoing_body))
        Phase.DONE -> Message(own ?: str(R.string.state_done), s.detail)
    }
}

@Composable internal fun MessagePanel(m: Message, onFix: (Fix) -> Unit, modifier: Modifier = Modifier) = Panel(m.title, m.body, m.tone, modifier,
    if (m.button != null && m.fix != null) { { Main(m.button, { onFix(m.fix) }) } } else null)

@Composable internal fun counted(s: Status) = if (s.total > 0) str(if (s.finding) R.string.count_looked else R.string.count_of, if (s.finding) s.looked else s.done, many(R.plurals.songs, s.total)) else null
@Composable internal fun timeLeft(s: Status) = if (s.minutesLeft != null && (s.needs == null || s.needs == Need.NONE_WAITING_ON_YOUTUBE)) str(R.string.time_left, time(s.minutesLeft)).replaceFirstChar { it.uppercase() } else null
internal val Status.moving get() = (phase == Phase.RUNNING || phase == Phase.UNDOING || phase == Phase.READING) && needs == null
/** Wave, count and time left. */
@Composable internal fun Progress(s: Status, big: Boolean, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
    val count = counted(s); val left = timeLeft(s)
    if (s.total > 0 || s.phase != Phase.PAUSED) Wave(s.part, count ?: str(R.string.working), moving = s.moving)
    if (count != null) FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, Arrangement.SpaceBetween) { Text(count, style = if (big) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall); if (left != null) Note(left) }
}

/** The matching scripts say why in short notes for programmers. The same in plain words, two at most. */
internal fun plainly(why: String): String = why.split("; ").map { plain(it.trim()) }.distinct().take(2).joinToString(", and ")
private fun plain(note: String): String { WHY[note.lowercase()]?.let { return it }
    Regex("length differs by (\\d+) s").matchEntire(note)?.let { return "the length differs by ${it.groupValues[1]} ${if (it.groupValues[1] == "1") "second" else "seconds"}" }
    Regex("unexplained title part: (.+)").matchEntire(note)?.let { return "the title also says “${it.groupValues[1]}”" }
    Regex("(.+) label on one side and length differs").matchEntire(note)?.let { return "only one is marked “${it.groupValues[1]}”, and the lengths differ" }
    return note }
private val WHY = mapOf("titles are in different scripts" to "the titles are written in different alphabets", "title only similar" to "the titles are only similar", "title spelled differently and length not exact" to "the title is spelled differently, and the length isn’t quite the same",
    "generic title without album match" to "many songs have this title, and the album isn’t the same", "clean edit of an explicit song" to "this is the clean version of an explicit song", "no artist on the spotify side" to "Spotify doesn’t say who the artist is", "artist name only similar" to "the artist names are only similar",
    "other singers credited" to "other singers are named", "result has a guest that spotify does not list" to "it has a guest artist that Spotify doesn’t name", "result credits an extra artist" to "it names one more artist", "guest artist missing in result" to "the guest artist isn’t named",
    "different film" to "it’s from a different film", "language named on one side only" to "only one of them names a language", "length unknown" to "its length isn’t known", "music video" to "it’s a music video", "user upload" to "somebody else uploaded it, not the artist",
    "another result with different singers fits equally well" to "a version by other singers fits just as well")
/** Why a playlist was paired, from the same scripts: "same name, 44 songs in common". */
internal fun plainPair(why: String) = why.replace("same name apart from decoration", "almost the same name").replace("nothing to compare yet", "the songs couldn’t be compared").replaceFirstChar { it.uppercase() }
