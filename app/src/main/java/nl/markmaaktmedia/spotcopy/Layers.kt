package nl.markmaaktmedia.spotcopy

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * What a list page opens over everything, as the menus are: a whole page (adding songs, editing a playlist) above the
 * tabs and the mini player, and a sheet from the bottom (sort, removing a download). Drawn by [PageLayers] in the app.
 */
object Layer {
    sealed interface Page {
        /** Spotify's "Add to this playlist": search and suggestions with a plus; for Liked Songs the plus likes. */
        data class Add(val ref: Ref) : Page
        /** Spotify's "Edit playlist": the name, and the songs to take out or move. */
        data class Edit(val id: String) : Page
    }

    sealed interface Sheet {
        data class Sort(val ref: Ref) : Sheet
        data class RemoveDownload(val ref: Ref) : Sheet
    }

    var page by mutableStateOf<Page?>(null)
    var sheet by mutableStateOf<Sheet?>(null)
}

/** The pages and sheets of [Layer]. Back closes the sheet first, then the page. */
@Composable
fun BoxScope.PageLayers() {
    val page = Layer.page
    val sheet = Layer.sheet
    var lastPage by remember { mutableStateOf<Layer.Page?>(null) }
    var lastSheet by remember { mutableStateOf<Layer.Sheet?>(null) }
    if (page != null) lastPage = page
    if (sheet != null) lastSheet = sheet
    BackHandler(enabled = page != null || sheet != null) { if (Layer.sheet != null) Layer.sheet = null else Layer.page = null }

    AnimatedVisibility(page != null, enter = slideInHorizontally(Motion.enter) { it / 4 } + fadeIn(Motion.fadeIn), exit = slideOutHorizontally(Motion.exit) { it / 4 } + fadeOut(Motion.fadeOut)) {
        Box(Modifier.fillMaxSize().background(C.bg).tap()) {
            when (val p = lastPage) {
                is Layer.Page.Add -> AddSongsPage(p.ref) { Layer.page = null }
                is Layer.Page.Edit -> EditPlaylistPage(p.id) { Layer.page = null }
                null -> {}
            }
        }
    }
    AnimatedVisibility(sheet != null, enter = fadeIn(Motion.fadeIn), exit = fadeOut(Motion.fadeOut)) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)).tap { Layer.sheet = null })
    }
    AnimatedVisibility(sheet != null, modifier = Modifier.align(Alignment.BottomCenter), enter = slideInVertically(Motion.enter) { it }, exit = slideOutVertically(Motion.exit) { it }) {
        Sheet {
            when (val s = lastSheet) {
                is Layer.Sheet.Sort -> SortSheet(s.ref)
                is Layer.Sheet.RemoveDownload -> RemoveDownloadSheet(s.ref)
                null -> {}
            }
        }
    }
}

/** Spotify's "Sort by": the choice in green with a tick. Only how the page shows the list. */
@Composable
private fun SortSheet(ref: Ref) {
    val now = ListSorts.of(ref)
    Txt("Sort by", 18f, Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp), weight = Bold)
    ListSorts.choices(ref).forEach { s ->
        Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { ListSorts.set(ref, s); Layer.sheet = null }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(s.label, 16f, Modifier.weight(1f), color = if (s == now) C.green else C.text)
            if (s == now) Icon(G.Tick, 14.dp, C.green)
        }
    }
    Spacer(Modifier.height(8.dp))
}

/** Spotify's question before a download goes: the songs stay on the server, only the copies on this phone go. */
@Composable
private fun RemoveDownloadSheet(ref: Ref) {
    val busy = Downloads.busy(ref)
    val context = androidx.compose.ui.platform.LocalContext.current
    Txt(if (busy) "Stop downloading?" else "Remove from Downloads?", 20f, Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp), weight = Bold, lines = 2)
    Txt(
        if (busy) "What came in so far is removed from this phone too." else "You won't be able to play this offline. The songs stay on your Navidrome server.",
        14f, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = C.sub, lines = 3,
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
        OutlinePill("Cancel") { Layer.sheet = null }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier.height(32.dp).clip(CircleShape).background(C.green).press(0.95f) { Downloads.remove(context, ref); Layer.sheet = null }.padding(horizontal = 15.dp),
            contentAlignment = Alignment.Center,
        ) { Txt("Remove", 13f, color = Color.Black, weight = Bold) }
    }
}
