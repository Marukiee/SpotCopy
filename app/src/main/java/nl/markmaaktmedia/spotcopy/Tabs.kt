package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Tapping the tab you are already on (with no page open): that tab's list goes back to the top, as on Spotify. */
object TabTaps {
    var count by mutableIntStateOf(0)
        private set
    var tab = -1
        private set

    fun tap(t: Int) { tab = t; count++ }
}

/** Scrolls [list] to the top when its [tab] is tapped again; not when the screen first shows. */
@Composable
fun ScrollsToTop(tab: Int, list: LazyListState) {
    val seen = remember { TabTaps.count }
    val count = TabTaps.count
    LaunchedEffect(count) { if (count != seen && TabTaps.tab == tab) list.animateScrollToItem(0) }
}
