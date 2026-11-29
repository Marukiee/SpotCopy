package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

/**
 * Room at the bottom of a list for [bottom] plus the keyboard (or the navigation bar when there is no keyboard). The
 * keyboard's height is read while laying out, not composing, so its slide doesn't redo the whole page each frame.
 */
@Composable
fun keyboardPadding(bottom: Dp, top: Dp = 0.dp): PaddingValues {
    val ime = WindowInsets.ime.asPaddingValues()
    val nav = WindowInsets.navigationBars.asPaddingValues()
    return remember(ime, nav, bottom, top) {
        object : PaddingValues {
            override fun calculateTopPadding() = top
            override fun calculateBottomPadding() = bottom + maxOf(ime.calculateBottomPadding(), nav.calculateBottomPadding())
            override fun calculateLeftPadding(layoutDirection: LayoutDirection) = 0.dp
            override fun calculateRightPadding(layoutDirection: LayoutDirection) = 0.dp
        }
    }
}

/** The bar at the top of a page over a list: a cross on the left, the title in the middle, and maybe a word on the right. */
@Composable
private fun PageBar(title: String, onClose: () -> Unit, action: String? = null, onAction: () -> Unit = {}) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(Modifier.fillMaxWidth().padding(top = top).height(56.dp)) {
        Box(Modifier.align(Alignment.CenterStart).padding(start = 6.dp).size(44.dp).label("Close").press(0.9f, onClose), contentAlignment = Alignment.Center) {
            Icon(G.Close, 17.dp)
        }
        Txt(title, 16f, Modifier.align(Alignment.Center).padding(horizontal = 72.dp), weight = Bold, align = TextAlign.Center)
        if (action != null) Txt(action, 15f, Modifier.align(Alignment.CenterEnd).padding(end = 16.dp).press(0.95f, onAction), weight = Bold)
    }
}

/** A search field as Spotify draws it on its pages: grey, rounded, the glass on the left, a cross once there is text. */
@Composable
fun FindField(query: String, onQuery: (String) -> Unit, hint: String, modifier: Modifier = Modifier, focus: FocusRequester? = null) {
    Row(
        modifier.height(40.dp).clip(RoundedCornerShape(6.dp)).background(C.tile).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(G.SearchField, 17.dp, C.sub)
        Box(Modifier.weight(1f).padding(start = 10.dp), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Txt(hint, 15f, color = C.sub)
            BasicTextField(
                query, onQuery, Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
                singleLine = true,
                textStyle = TextStyle(color = C.text, fontSize = 15.sp, fontFamily = Sans, textGeometricTransform = narrow),
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
        }
        if (query.isNotEmpty()) Box(Modifier.size(36.dp).label("Clear").press(0.9f) { onQuery("") }, contentAlignment = Alignment.Center) { Icon(G.Close, 13.dp, C.sub) }
    }
}

/**
 * Spotify's "Add to this playlist": a search over everything, and while nothing is typed songs that fit (by the artists
 * already in it, then what you play most). The plus adds the song (for Liked Songs it likes it) and turns into the tick.
 */
@Composable
fun AddSongsPage(ref: Ref, onClose: () -> Unit) {
    val c = Lib.open(ref)
    val liked = ref == Ref.Liked
    val id = (ref as? Ref.Playlist)?.id
    var query by remember { mutableStateOf("") }
    val has = remember(c.items) { c.items.map { it.key }.toSet() }
    fun inIt(item: Item) = if (liked) Lib.isLiked(item) else Lib.here(item).key in has || Lib.onServer(item)?.key in has
    // Worked out per search, not per added song: what you just added stays in the list with its tick.
    val found = remember(query, Lib.albums) { if (query.isBlank()) suggestions(c) else searchSongs(query) }
    Column(Modifier.fillMaxSize().background(C.bg)) {
        PageBar("Add to this playlist", onClose)
        FindField(query, { query = it }, "Search", Modifier.padding(horizontal = 16.dp).fillMaxWidth())
        LazyColumn(contentPadding = keyboardPadding(24.dp, top = 12.dp)) {
            item { Txt(if (query.isBlank()) "Suggested" else "Songs", 18f, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), weight = Bold) }
            if (found.isEmpty()) item { Txt(if (query.isBlank()) "Nothing to suggest yet." else "Nothing found for “$query”", 14f, Modifier.padding(16.dp), color = C.sub, lines = 2) }
            items(found, key = { it.key }) { item ->
                val on = inIt(item)
                Row(Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(item.album.cover, 48.dp, 2.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Txt(item.track.title, 16f)
                        Txt(item.track.artistLine(), 14f, color = C.sub)
                    }
                    Box(
                        Modifier.size(48.dp).label(if (on) "Added" else "Add").press(0.9f) {
                            if (on) return@press
                            if (liked) Lists.like(item, true) else if (id != null) Lists.add(id, listOf(item))
                        },
                        contentAlignment = Alignment.Center,
                    ) { if (on) Icon(G.Check, 22.5.dp, C.green) else Icon(G.AddCircle, 22.5.dp, C.sub) }
                }
            }
        }
    }
}

/** Songs that fit a list: by its artists but not in it yet, then what you play most, then what came in last. */
private fun suggestions(c: Collection): List<Item> {
    val has = c.items.map { it.key }.toSet()
    val artists = c.items.map { it.album.artist }.distinct()
    val byThem = artists.flatMap { Lib.albumsBy(it) }.flatMap(Lib::items).sortedByDescending { playsOf(it) }
    val played = Store.songPlays.entries.sortedByDescending { it.value }.mapNotNull { Lib.item(it.key) }
    val newest = Lib.albums.sortedByDescending { it.added }.take(6).flatMap(Lib::items)
    return (byThem + played + newest).map(Lib::here).distinctBy { it.key }
        .filter { it.key !in has && Lib.onServer(it)?.key !in has && (c.ref != Ref.Liked || !Lib.isLiked(it)) }.take(30)
}

/** Songs whose title, artist or album has the words, those that start with them first. */
private fun searchSongs(query: String): List<Item> {
    val q = plainText(query.trim())
    if (q.isEmpty()) return emptyList()
    return Lib.albums.flatMap(Lib::items).asSequence()
        .filter { plainText(it.track.title).contains(q) || plainText(it.track.artist).contains(q) || plainText(it.album.title).contains(q) }
        .sortedWith(compareBy<Item>({ !plainText(it.track.title).startsWith(q) }, { -playsOf(it) }))
        .take(60).toList()
}

/** One song in the edit page: its place in the stored list (to keep songs this phone can't find where they are). */
private class EditRow(val slot: Int, val key: String, val item: Item)

/**
 * Spotify's "Edit playlist": the name at the top, and the songs, each with a minus to take it out and a handle to move
 * it. Nothing changes until Save, and then once: the name, and the songs in their new order.
 */
@Composable
fun EditPlaylistPage(id: String, onClose: () -> Unit) {
    val stored = remember(id) { Lists.keys(id) }
    val start = remember(id) { Lists.yours().firstOrNull { it.first == id }?.second ?: Lib.open(Ref.Playlist(id)).title }
    var name by remember(id) { mutableStateOf(start) }
    val rows = remember(id) { mutableStateListOf<EditRow>().apply { stored.forEachIndexed { i, k -> Lib.item(k)?.let { add(EditRow(i, k, Lib.here(it))) } } } }
    val density = LocalDensity.current
    val rowPx = with(density) { 64.dp.toPx() }
    var dragged by remember { mutableStateOf<Int?>(null) }
    var dy by remember { mutableFloatStateOf(0f) }

    fun save() {
        val slots = rows.map { it.slot }
        val result = if (slots == slots.sorted()) {
            // Only taken out: exactly those go, everything else keeps its place.
            val kept = slots.toSet()
            stored.filterIndexed { i, k -> i in kept || Lib.item(k) == null }
        } else {
            // Moved: the songs this phone shows fill their places in the new order; songs it can't find stay where they were.
            val out = mutableListOf<String>()
            var o = 0
            stored.forEach { k -> if (Lib.item(k) == null) out += k else if (o < rows.size) out += rows[o++].key }
            out
        }
        Lists.saveEdit(id, name.trim().takeIf { it.isNotEmpty() && it != start }, result.takeIf { it != stored }, stored)
        onClose()
    }

    Column(Modifier.fillMaxSize().background(C.bg)) {
        PageBar("Edit playlist", onClose, "Save", ::save)
        LazyColumn(Modifier.weight(1f), contentPadding = keyboardPadding(24.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ArtView(Lib.open(Ref.Playlist(id)).art, 140.dp)
                    Spacer(Modifier.height(20.dp))
                    BasicTextField(
                        name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                        textStyle = TextStyle(color = C.text, fontSize = 24.sp, fontFamily = Sans, fontWeight = Bold, textGeometricTransform = narrow),
                        cursorBrush = SolidColor(Color.White),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                    Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(1.dp).background(C.sub))
                }
            }
            items(rows, key = { it.slot }) { e ->
                val moving = dragged == e.slot
                Row(
                    Modifier.zIndex(if (moving) 1f else 0f).graphicsLayer { translationY = if (moving) dy else 0f }
                        .fillMaxWidth().height(64.dp).background(if (moving) C.lift else C.bg).padding(start = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(48.dp).label("Remove ${e.item.track.title}").press(0.9f) { rows.remove(e) }, contentAlignment = Alignment.Center) { MinusRound(22.dp) }
                    Cover(e.item.album.cover, 48.dp, 2.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Txt(e.item.track.title, 16f)
                        Txt(e.item.track.artistLine(), 14f, color = C.sub)
                    }
                    Box(
                        Modifier.size(48.dp).label("Move ${e.item.track.title}").pointerInput(e.slot) {
                            detectDragGestures(
                                onDragStart = { dragged = e.slot; dy = 0f },
                                onDragEnd = { dragged = null; dy = 0f },
                                onDragCancel = { dragged = null; dy = 0f },
                            ) { change, amount ->
                                change.consume()
                                dy += amount.y
                                val at = rows.indexOfFirst { it.slot == e.slot }
                                // Past half a row the song swaps with its neighbour and the offset carries on from its new place.
                                if (dy > rowPx / 2 && at < rows.lastIndex) { rows.add(at + 1, rows.removeAt(at)); dy -= rowPx }
                                else if (dy < -rowPx / 2 && at > 0) { rows.add(at - 1, rows.removeAt(at)); dy += rowPx }
                            }
                        },
                        contentAlignment = Alignment.Center,
                    ) { Icon(G.Handle, 16.dp, C.sub) }
                }
            }
        }
    }
}

/** Spotify's remove mark in edit lists: a thin ring with a minus. */
@Composable
private fun MinusRound(size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(size).border(1.5.dp, C.sub, CircleShape), contentAlignment = Alignment.Center) {
        Box(Modifier.width(size * 0.45f).height(1.5.dp).background(C.sub))
    }
}
