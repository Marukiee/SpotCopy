package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The side panel behind your picture: your account on top, then Recents, Listening stats and Settings. Nothing else.
 * Measured on Spotify's own panel: 370 dp of #1F1F1F, the account in a #2A2A2A card 8 dp in from the sides and 16 dp
 * under the status bar, rows of 48 dp with white icons centred 28.4 dp in and the label from 54 dp.
 */
@Composable
fun ProfilePanel(go: (Dest) -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val panel = Color(0xFF1F1F1F)
    Column(Modifier.fillMaxHeight().width(370.dp).background(panel).tap().padding(top = top + 16.dp)) {
        Row(
            Modifier.padding(horizontal = 8.dp).fillMaxWidth().height(64.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF2A2A2A))
                .press(0.98f) { go(Dest.Account) }.padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(48.dp)
            Column(Modifier.padding(start = 12.dp)) {
                Txt(Store.name.ifBlank { "Your name" }, 18f, weight = Bold)
                Txt("View account", 13f, color = C.sub)
            }
        }
        Spacer(Modifier.height(1.dp))
        PanelRow(G.Recents, 22.5.dp, "Recents", panel) { go(Dest.Recents) }
        PanelRow(G.Stats, 20.2.dp, "Listening stats", panel) { go(Dest.Stats) }
        PanelRow(G.Gear, 24.dp, "Settings", panel) { go(Dest.Settings) }
    }
}

@Composable
private fun PanelRow(icon: G, size: androidx.compose.ui.unit.Dp, label: String, back: Color, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp).press(0.98f, onClick).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.8.dp), contentAlignment = Alignment.Center) { Icon(icon, size, Color.White, back = back) }
        Txt(label, 16f, Modifier.padding(start = 13.2.dp))
    }
}

/** A plain page with a back arrow and a title, as Spotify's settings pages. */
@Composable
private fun PageTop(title: String, onBack: () -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Row(Modifier.padding(top = top).fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).label("Back").press(0.9f, onBack), contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
        Txt(title, 18f, Modifier.padding(start = 8.dp), weight = Bold)
    }
}

/** What you opened and played last, newest first, under a heading per day as on Spotify: Today, Yesterday, then dates. */
@Composable
fun RecentsScreen(onBack: () -> Unit, open: (Ref) -> Unit) {
    // Once each: the Liked Songs tile from Search and Liked Songs itself are the same page.
    val pages = Store.recents.mapNotNull(Lib::find).distinctBy { it.ref }
    // Songs too, as Spotify's Recents (Mark, 2026-12-02): each once, when it was played last, here or (by Navidrome's
    // count) in another app; the phone's copy where there is one. A song played from a playlist, album or radio shows
    // under it ("you play songs from a playlist too"); a song played on its own, or from before the app kept where it was
    // played from, stands alone.
    val songs = remember(Store.songPlays.size, Lib.all.size) { playedSongs() }
    val blocks = remember(pages, songs) { recentBlocks(pages, songs) }
    val days = blocks.groupBy { dayOf(it.at) }
    val opened = remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    Column(Modifier.fillMaxSize().background(C.bg)) {
        PageTop("Recents", onBack)
        if (blocks.isEmpty()) Txt("What you play shows up here.", 15f, Modifier.padding(24.dp), color = C.sub)
        LazyColumn(contentPadding = PaddingValues(bottom = 190.dp)) {
            days.forEach { (day, group) ->
                item(key = "day/$day") { Txt(day, 16f, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp), weight = Bold) }
                group.forEach { b ->
                    val page = b.page
                    if (page != null) item(key = "page/$day/${page.ref.code()}") {
                        Row(Modifier.fillMaxWidth().press(0.98f) { open(page.ref) }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            ArtView(page.art, 64.dp, if (page.kind == Kind.Artist) 32.dp else 4.dp)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Txt(page.title, 16f)
                                Txt(page.subtitle, 13.5f, color = C.sub)
                            }
                        }
                    }
                    // Under a page at most four songs, the rest behind "more songs"; songs on their own each as a line.
                    val all = b.songs
                    val blockKey = "$day/${page?.ref?.code() ?: all.first().first.key}"
                    val shown = if (page == null || opened[blockKey] == true) all else all.take(4)
                    items(shown, key = { "song/$blockKey/${it.first.key}" }) { (item, _) -> SongLine(item, under = page != null) }
                    if (page != null && opened[blockKey] != true && all.size > 4) item(key = "more/$blockKey") {
                        Row(Modifier.fillMaxWidth().press(0.98f) { opened[blockKey] = true }.padding(start = 40.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Txt("+ ${all.size - 4} more songs", 14f, color = C.sub)
                        }
                    }
                }
            }
        }
    }
}

/** A song in Recents: its cover, title and "Song • artist"; under its playlist a little in and smaller. Tap plays it. */
@Composable
private fun SongLine(item: Item, under: Boolean) {
    Row(
        Modifier.fillMaxWidth().press(0.98f) {
            // Plays from its album, so what comes after is the rest of the album.
            val album = Lib.open(Ref.AlbumOf(item.album.id))
            Now.play(album, album.items.indexOfFirst { it.key == item.key }.coerceAtLeast(0))
        }.padding(start = if (under) 40.dp else 12.dp, top = if (under) 4.dp else 8.dp, bottom = if (under) 4.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(item.album.cover, if (under) 44.dp else 64.dp, 4.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Txt(item.track.title, if (under) 15f else 16f, color = if (Now.item?.key == item.key) C.green else C.text)
            Txt((if (under) "" else "Song \u2022 ") + item.track.artistLine(), 13.5f, color = C.sub)
        }
        Box(Modifier.size(48.dp).label("More").press(0.9f) { Menus.open = Menu(item = item) }, contentAlignment = Alignment.Center) { Icon(G.MoreVert, 16.dp, C.sub) }
    }
}

/** A block of Recents: a page you opened or played from, with the songs you played from it that day, or songs on their own. */
private class Block(val page: Collection?, val songs: List<Pair<Item, Long>>, val at: Long?)

/**
 * The blocks of Recents: per day, a page with the songs played from it that day (a page's time is its latest song, or
 * when it was opened); each song played on its own a block of one. Newest first.
 */
private fun recentBlocks(pages: List<Collection>, songs: List<Pair<Item, Long>>): List<Block> {
    fun day(at: Long?) = dayOf(at)
    val byCode = pages.associateBy { it.ref.code() }
    val out = mutableListOf<Block>()
    val withPage = HashMap<Pair<String, String>, MutableList<Pair<Item, Long>>>()
    for ((item, at) in songs) {
        val code = Store.playedFrom[item.key] ?: Store.playedFrom[Lib.onServer(item)?.key ?: ""]
        val ref = code?.let(Ref::parse)?.takeIf { it !is Ref.Search }
        val page = ref?.let { byCode[it.code()] ?: Lib.find(it) }
        if (page == null) out += Block(null, listOf(item to at), at)
        else withPage.getOrPut(day(at) to page.ref.code()) { mutableListOf() } += item to at
    }
    val used = HashSet<Pair<String, String>>()
    for ((k, list) in withPage) {
        val page = byCode[k.second] ?: Ref.parse(k.second)?.let(Lib::find) ?: continue
        out += Block(page, list.sortedByDescending { it.second }, list.maxOf { it.second })
        used += k
    }
    // Pages opened without a song played from them that day.
    for (p in pages) {
        val at = Store.openedAt[p.ref.code()]
        if ((day(at) to p.ref.code()) !in used) out += Block(p, emptyList(), at)
    }
    return out.sortedByDescending { it.at ?: 0L }
}

/**
 * Every song played, once, with when it was played last: here (Store.lastPlayed) or by Navidrome's count of the server's
 * songs (its "played", read only), the latest of the two; the phone's copy where there is one. At most the last 300.
 */
private fun playedSongs(): List<Pair<Item, Long>> {
    val latest = HashMap<String, Pair<Item, Long>>()
    fun add(item: Item, at: Long) {
        if (at <= 0) return
        val here = Lib.here(item)
        val known = latest[here.key]
        if (known == null || known.second < at) latest[here.key] = here to at
    }
    Store.lastPlayed.forEach { (key, at) -> Lib.item(key)?.let { add(it, at) } }
    Lib.all.forEach { if (it.track.played > 0) add(it, it.track.played) }
    return latest.values.sortedByDescending { it.second }.take(300)
}

/** The heading for a day: "Today", "Yesterday", else the date; what was opened before the app kept times is "Earlier". */
private fun dayOf(seconds: Long?): String {
    if (seconds == null) return "Earlier"
    val zone = java.time.ZoneId.systemDefault()
    val day = java.time.Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate()
    val today = java.time.LocalDate.now(zone)
    return when {
        day == today -> "Today"
        day == today.minusDays(1) -> "Yesterday"
        day.year == today.year -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH))
        else -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM yyyy", java.util.Locale.ENGLISH))
    }
}

/** Your listening, counted on this phone (plus what Navidrome counted): totals, top artists and top songs. */
@Composable
fun StatsScreen(onBack: () -> Unit, open: (Ref) -> Unit) {
    val songs = Store.songPlays.entries.mapNotNull { (k, n) -> Lib.item(k)?.let { it to n } }.sortedByDescending { it.second }
    val minutes = songs.sumOf { (item, n) -> item.track.seconds.toLong() * n } / 60
    val artists = Store.plays.entries.filter { Lib.albumsBy(it.key).isNotEmpty() }.sortedByDescending { it.value }.take(10)
    Column(Modifier.fillMaxSize().background(C.bg)) {
        PageTop("Listening stats", onBack)
        LazyColumn(contentPadding = PaddingValues(bottom = 190.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Big("${songs.sumOf { it.second }}", "plays", Modifier.weight(1f))
                    Big(if (minutes >= 60) "${minutes / 60} h" else "$minutes min", "listened", Modifier.weight(1f))
                    Big("${songs.size}", "songs", Modifier.weight(1f))
                }
            }
            if (artists.isNotEmpty()) item { SectionTitle("Top artists") }
            itemsIndexed(artists) { i, (name, n) ->
                Row(Modifier.fillMaxWidth().press(0.98f) { open(Ref.Artist(name)) }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt("${i + 1}", 15f, Modifier.width(28.dp), color = C.sub)
                    Cover(Lib.cover(name), 52.dp, 26.dp)
                    Txt(name, 16f, Modifier.weight(1f).padding(start = 12.dp))
                    Txt("${plays(n)} plays", 13.5f, color = C.sub)
                }
            }
            if (songs.isNotEmpty()) item { SectionTitle("Top songs") }
            itemsIndexed(songs.take(20)) { i, (item, n) ->
                Row(Modifier.fillMaxWidth().press(0.98f) { open(Ref.AlbumOf(item.album.id)) }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt("${i + 1}", 15f, Modifier.width(28.dp), color = C.sub)
                    Cover(item.album.cover, 48.dp, 2.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Txt(item.track.title, 16f)
                        Txt(item.track.artistLine(), 13.5f, color = C.sub)
                    }
                    Txt(plays(n), 13.5f, color = C.sub)
                }
            }
            if (songs.isEmpty()) item { Txt("Play some music and your numbers show up here.", 15f, Modifier.padding(24.dp), color = C.sub, lines = 2) }
        }
    }
}

@Composable
private fun Big(value: String, label: String, modifier: Modifier) {
    Column(modifier) {
        Txt(value, 28f, weight = Bold)
        Txt(label, 13.5f, color = C.sub)
    }
}

/** Your account: your name, and the Navidrome server you are logged in to. */
@Composable
fun AccountScreen(onBack: () -> Unit, onLogin: () -> Unit) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().background(C.bg)) {
        PageTop("Account", onBack)
        Row(Modifier.fillMaxWidth().press(0.98f) { Ask.open = Ask.Kind.Name }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(64.dp)
            Column(Modifier.padding(start = 16.dp)) {
                Txt(Store.name.ifBlank { "Your name" }, 22f, weight = Bold)
                Txt("Used in Made for you. Tap to change.", 13.5f, color = C.sub)
            }
        }
        Txt("Navidrome", 18f, Modifier.padding(start = 16.dp, top = 24.dp, bottom = 6.dp), weight = Bold)
        if (Navidrome.connected) {
            Line(Navidrome.user, Navidrome.server.orEmpty() + " • " + when {
                Navidrome.loading -> "reading library"
                Navidrome.problem != null -> Navidrome.problem!!
                Navidrome.viaAway -> "${Navidrome.albums.size} albums, over Tailscale"
                else -> "${Navidrome.albums.size} albums"
            })
            Line("Read the library again", "Picks up what was added to the server.") { scope.launch { Navidrome.refresh() } }
            Line("Log out", "SpotCopy forgets the server and your login.") { Ask.open = Ask.Kind.LogOut }
        } else Line("Connect Navidrome", "Play the music on your own server.", onLogin)
    }
}

@Composable
private fun Line(title: String, sub: String, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.press(0.98f, onClick) else Modifier).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Txt(title, 16f)
        Txt(sub, 13.5f, Modifier.padding(top = 2.dp), color = C.sub, lines = 2)
    }
}
