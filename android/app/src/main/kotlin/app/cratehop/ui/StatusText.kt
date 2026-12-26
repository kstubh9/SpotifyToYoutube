package app.cratehop.ui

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
internal val Status.part: Float? get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null

@Composable internal fun needMessage(need: Need, resumesAt: Long? = null): Message = when (need) {
    Need.SIGN_IN_SPOTIFY -> Message(str(R.string.need_spotify), str(R.string.need_spotify_body), str(R.string.sign_in_spotify), Fix.SPOTIFY, Tone.ATTENTION)
    Need.SIGN_IN_YTM -> Message(str(R.string.need_ytm), str(R.string.need_ytm_body), str(R.string.sign_in_ytm), Fix.YTM, Tone.ATTENTION)
    Need.WRONG_ACCOUNT -> Message(str(R.string.need_account), str(R.string.need_account_body), str(R.string.switch_account), Fix.SWITCH, Tone.ATTENTION)
    Need.NETWORK -> Message(str(R.string.need_network), str(R.string.need_network_body), str(R.string.try_again), Fix.RETRY, Tone.ATTENTION)
    Need.ALLOW_BACKGROUND -> Message(str(R.string.need_background), str(R.string.need_background_body), str(R.string.show_me_how), Fix.BACKGROUND, Tone.ATTENTION)
    Need.NONE_WAITING_ON_YOUTUBE -> Message(str(R.string.need_waiting), if (resumesAt != null) str(R.string.need_waiting_until, clock(resumesAt)) else str(R.string.need_waiting_body))
}

/** Title and explanation for every state a transfer can be in. */
@Composable internal fun statusMessage(s: Status): Message {
    s.needs?.let { return needMessage(it, s.resumesAt) }
    val own = s.headline.ifBlank { null }
    return when (s.phase) {
        Phase.IDLE, Phase.READY -> Message(str(R.string.state_starting), s.detail)
        Phase.READING -> Message(own ?: str(R.string.state_reading), s.detail)
        Phase.RUNNING -> Message(own ?: str(R.string.state_running), s.detail)
        Phase.WAITING -> Message(own ?: str(R.string.state_waiting), s.detail ?: s.resumesAt?.let { str(R.string.resumes_at, clock(it)) } ?: str(R.string.state_waiting_body))
        Phase.PAUSED -> Message(str(R.string.state_paused), s.detail ?: str(R.string.state_paused_body), str(R.string.resume), Fix.RETRY)
        Phase.UNDOING -> Message(own ?: str(R.string.state_undoing), s.detail ?: str(R.string.state_undoing_body))
        Phase.DONE -> Message(own ?: str(R.string.state_done), s.detail)
    }
}

@Composable internal fun MessagePanel(m: Message, onFix: (Fix) -> Unit, modifier: Modifier = Modifier) = Panel(m.title, m.body, m.tone, modifier,
    if (m.button != null && m.fix != null) { { Main(m.button, { onFix(m.fix) }) } } else null)

/** Spines, count and time left: used by the progress screen, and small on Home. */
@Composable internal fun Progress(s: Status, big: Boolean, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
    val count = if (s.total > 0) str(R.string.count_of, s.done, many(R.plurals.songs, s.total)) else null
    Spines(s.part, count ?: str(R.string.working), height = if (big) 104.dp else 44.dp)
    if (count != null) Column(Modifier.semantics(mergeDescendants = true) { }) {
        Text(count, style = if (big) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleSmall)
        if (s.minutesLeft != null && (s.needs == null || s.needs == Need.NONE_WAITING_ON_YOUTUBE)) Note(str(R.string.time_left, time(s.minutesLeft)).replaceFirstChar { it.uppercase() }) }
}
