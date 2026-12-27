package app.cratehop.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.cratehop.R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

internal enum class Tab(@param:StringRes val label: Int, @param:DrawableRes val icon: Int, @param:DrawableRes val full: Int) {
    HOME(R.string.tab_home, R.drawable.s_home, R.drawable.s_home_fill), LISTS(R.string.tab_lists, R.drawable.s_library_music, R.drawable.s_library_music_fill), ACTIVITY(R.string.tab_activity, R.drawable.s_history, R.drawable.s_history_fill) }

/** The three main screens side by side: swipe between them, or tap the glass bar that floats above them. */
@Composable internal fun Shell(pager: PagerState, page: @Composable (Tab) -> Unit) {
    val back = rememberBackdrop(); val scope = rememberCoroutineScope(); val low = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding(); val big = LocalDensity.current.fontScale >= 1.6f
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0; val tall = if (big) 60.dp else 58.dp; val wide = if (big) 72.dp else 98.dp
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().backdrop(back)) { Ambient()
            CompositionLocalProvider(LocalTabRoom provides low + tall + 26.dp) { HorizontalPager(pager, Modifier.fillMaxSize(), key = { Tab.entries[it].name }) { page(Tab.entries[it]) } } }
        if (!typing) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = low + 14.dp).glass(CircleShape, back, blur = 11f).padding(5.dp)) {
            // The marker follows the finger, and stretches like a drop on the way.
            Box(Modifier.width(wide).height(tall).graphicsLayer { val at = pager.currentPage + pager.currentPageOffsetFraction; val move = abs(at - at.roundToInt()) * 2; translationX = at * wide.toPx(); scaleX = 1f + move * .24f; scaleY = 1f - move * .12f }.glass(CircleShape))
            Row(Modifier.selectableGroup(), Arrangement.Start) { for (t in Tab.entries) { val on = pager.targetPage == t.ordinal; val touch = remember { MutableInteractionSource() }; val name = str(t.label); val color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                Column(Modifier.width(wide).height(tall).gives(touch).clip(CircleShape).selectable(on, touch, null, role = Role.Tab) { scope.launch { pager.animateScrollToPage(t.ordinal) } }, Arrangement.Center, Alignment.CenterHorizontally) {
                    Sym(if (on) t.full else t.icon, if (big) name else null, Modifier.size(24.dp), color); if (!big) Text(name, color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1) } } }
        }
    }
}
