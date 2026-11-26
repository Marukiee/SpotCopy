package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Lyrics over the cover's colour: the line being sung stays in view, sung lines white, the rest dark. Tap a line to go there. */
@Composable
fun LyricsScreen(onClose: () -> Unit) {
    val item = Now.item ?: return
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val back by animateColorAsState(tintColor(item.album.tint, 0.45f, 0.5f), tween(500), label = "lyrics")
    val state = Lyrics.of(item)
    val list = rememberLazyListState()
    val density = LocalDensity.current
    Column(Modifier.fillMaxSize().background(back).tap()) {
        Row(Modifier.padding(top = top).fillMaxWidth().height(60.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).label("Close").press(0.9f, onClose), contentAlignment = Alignment.Center) { Icon(G.Down, 11.dp) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(item.track.title, 14f, weight = Bold)
                Txt(item.track.artistLine(), 12.5f, color = Color.White.copy(alpha = 0.75f))
            }
            Spacer(Modifier.width(44.dp))
        }
        Box(Modifier.weight(1f)) {
            when (state) {
                Lyrics.State.Looking -> Txt("Looking for lyrics", 18f, Modifier.align(Alignment.Center), weight = Bold)
                Lyrics.State.None -> Column(Modifier.align(Alignment.Center).padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt("No lyrics for this song", 20f, weight = Bold, align = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Txt(if (Store.flag("lrclib", true)) "They aren't in the file, on your server or on LRCLIB." else "Allow looking online in Settings to find more.", 14f, color = Color.White.copy(alpha = 0.75f), lines = 3, align = TextAlign.Center)
                }
                is Lyrics.State.Found -> {
                    val words = state.words
                    val at = if (words.synced) words.lines.indexOfLast { it.ms <= Now.millis + 300 } else -1
                    LaunchedEffect(at) {
                        if (words.synced && at >= 0) list.animateScrollToItem(at, -with(density) { 140.dp.roundToPx() })
                    }
                    LazyColumn(state = list, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 200.dp)) {
                        itemsIndexed(words.lines) { i, line ->
                            val color = when {
                                !words.synced -> Color.White
                                i <= at -> Color.White
                                else -> Color.Black.copy(alpha = 0.55f)
                            }
                            val shown by animateColorAsState(color, tween(300), label = "line")
                            Txt(
                                line.text.ifBlank { "♪" }, 24f,
                                Modifier.fillMaxWidth().padding(vertical = 7.dp).then(if (words.synced) Modifier.press(0.98f) { Now.seekMs(line.ms) } else Modifier),
                                color = shown, weight = Bold, lines = 6,
                            )
                        }
                        if (!words.synced) item { Txt("These lyrics aren't synced to the song.", 13f, Modifier.padding(top = 24.dp), color = Color.White.copy(alpha = 0.7f), lines = 2) }
                    }
                }
            }
        }
        Row(Modifier.padding(bottom = bottom + 12.dp).padding(horizontal = 24.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
                Box(Modifier.fillMaxWidth(Now.position.coerceIn(0.005f, 1f)).height(4.dp).clip(CircleShape).background(Color.White))
            }
            Spacer(Modifier.width(18.dp))
            Box(Modifier.size(52.dp).clip(CircleShape).background(Color.White).press(0.94f) { Now.toggle() }, contentAlignment = Alignment.Center) {
                if (Now.playing) Icon(G.Pause, 17.5.dp, Color.Black) else Icon(G.Play, 16.4.dp, Color.Black, Modifier.padding(start = 2.dp))
            }
        }
    }
}

/** A few lines around the one being sung, in a card under the player's controls; tap it for all of them. */
@Composable
fun LyricsCard(item: Item, color: Color, onOpen: () -> Unit) {
    val state = Lyrics.of(item) as? Lyrics.State.Found ?: return
    val words = state.words
    val at = if (words.synced) words.lines.indexOfLast { it.ms <= Now.millis + 300 }.coerceAtLeast(0) else 0
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(12.dp)).background(color).press(0.98f, onOpen).padding(16.dp)) {
        // As Spotify's card: share and full screen on two dark rounds of 32 dp, 48 dp apart.
        val context = androidx.compose.ui.platform.LocalContext.current
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Lyrics", 16f, Modifier.weight(1f), weight = Bold)
            Box(
                Modifier.size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.29f)).label("Share lyrics")
                    .press(0.9f) { share(context, item.track.title + " by " + item.track.artistLine() + "\n\n" + words.lines.drop(at).take(4).joinToString("\n") { it.text }) },
                contentAlignment = Alignment.Center,
            ) { Icon(G.Share, 15.2.dp) }
            Spacer(Modifier.width(16.dp))
            Box(Modifier.size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.29f)).label("Open full screen lyrics").press(0.9f, onOpen), contentAlignment = Alignment.Center) {
                Icon(G.Expand, 13.7.dp)
            }
            Spacer(Modifier.width(4.6.dp))
        }
        Spacer(Modifier.height(10.dp))
        words.lines.drop(at).take(4).forEachIndexed { i, line ->
            Txt(line.text.ifBlank { "♪" }, 20f, Modifier.padding(vertical = 3.dp), color = if (i == 0 || !words.synced) Color.White else Color.Black.copy(alpha = 0.55f), weight = Bold, lines = 2)
        }
    }
}

/** Settings, in Spotify's plain list style. */
@Composable
fun SettingsScreen(onBack: () -> Unit, onLogin: () -> Unit, onAccount: () -> Unit, starts: Starts) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val scope = rememberCoroutineScope()
    var lrclib by remember { mutableStateOf(Store.flag("lrclib", true)) }
    Column(Modifier.fillMaxSize().background(C.bg)) {
        Row(Modifier.padding(top = top).fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).label("Back").press(0.9f, onBack), contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
            Txt("Settings", 18f, Modifier.padding(start = 8.dp), weight = Bold)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 200.dp)) {
            Group("Music on this phone")
            if (starts.needsAccess) SettingRow("Allow access to music", "SpotCopy can't see the music on this phone yet.", onClick = starts.allow)
            else SettingRow("Library", "${Lib.local.size} albums, ${Lib.local.sumOf { it.tracks.size }} songs" + if (Lib.scanning) " • reading" else "")
            Group("Navidrome")
            if (!Navidrome.connected) SettingRow("Server", "Not connected. Tap to log in.", onClick = onLogin)
            else {
                val host = Navidrome.server.orEmpty().substringAfter("://").trimEnd('/')
                val state = when {
                    Navidrome.loading -> "Reading your library"
                    Navidrome.problem != null -> "Can't reach the server right now. Tries again when the network is back."
                    else -> "Connected"
                }
                SettingRow("Server", "${Navidrome.user} • $host\n$state", onClick = onAccount)
                val songs = Navidrome.albums.sumOf { it.tracks.size }
                val read = when {
                    Navidrome.lastRead == 0L -> "Not read yet"
                    System.currentTimeMillis() - Navidrome.lastRead < 60_000L -> "Read just now"
                    else -> "Read " + android.text.format.DateUtils.getRelativeTimeSpanString(Navidrome.lastRead, System.currentTimeMillis(), 60_000L)
                }
                SettingRow("Read the library again", "$read • ${Navidrome.albums.size} albums, $songs songs, ${Navidrome.playlists.size} playlists", onClick = { if (!Navidrome.loading) scope.launch { Navidrome.refresh() } })
                SettingRow("Show in your library", "Off: server music only plays from playlists and search.", toggle = Navidrome.library) { Navidrome.showInLibrary(!Navidrome.library) }
                SettingRow("Likes as stars", "Your likes are stars on the server, and its stars show in Liked Songs. ${Navidrome.starred.size} starred.", toggle = Navidrome.likes) { Navidrome.syncLikes(!Navidrome.likes) }
                SettingRow("Streaming quality", QUALITIES.first { it.first == Navidrome.quality }.second, onClick = { Ask.open = Ask.Kind.Quality })
                SettingRow("Log out", "Forgets the server and your login on this phone.", onClick = { Ask.open = Ask.Kind.LogOut })
            }
            Group("Sonos")
            SettingRow("Speakers", if (Sonos.speakers.isEmpty()) "None found yet. They show up in Connect to a device." else Sonos.speakers.joinToString(", ") { it.name })
            SettingRow("Add a speaker by address", "For a network where speakers can't be found by themselves.", onClick = { Ask.open = Ask.Kind.SonosHost })
            Group("Playback")
            var line by remember { mutableStateOf(Store.flag("lyricLine", true)) }
            SettingRow("Lyrics under the cover", "Shows the line being sung under the cover in the player, as Spotify does.", toggle = line) {
                line = !line; Store.setFlag("lyricLine", line)
            }
            SettingRow("Look up lyrics online", "Asks LRCLIB for lyrics that aren't in the file or on your server. Sends the song's title and artist.", toggle = lrclib) {
                lrclib = !lrclib; Store.setFlag("lrclib", lrclib)
            }
            Group("About")
            SettingRow("Version", BuildInfo.version)
            SettingRow("SpotCopy", "Made by Mark Maakt Media. AGPL-3.0. Type: Figtree, SIL Open Font License.")
        }
    }
}

@Composable
private fun Group(title: String) = Txt(title, 18f, Modifier.padding(start = 16.dp, top = 26.dp, bottom = 6.dp), weight = Bold)

@Composable
private fun SettingRow(title: String, sub: String? = null, toggle: Boolean? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.press(0.98f, onClick) else Modifier).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Txt(title, 16f, weight = Medium)
            if (sub != null) Txt(sub, 13.5f, Modifier.padding(top = 2.dp), color = C.sub, lines = 3)
        }
        if (toggle != null) Switch(toggle)
    }
}

/** Spotify's switch: a green track with the knob right when on, grey when off. */
@Composable
private fun Switch(on: Boolean) {
    val track by animateColorAsState(if (on) C.green else Color(0xFF727272), tween(180), label = "switch")
    Box(Modifier.padding(start = 12.dp).size(46.dp, 26.dp).clip(CircleShape).background(track), contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(Modifier.padding(3.dp).size(20.dp).clip(CircleShape).background(Color.White))
    }
}

/** Logging in to Navidrome. Nothing is written to the server; the password is turned into a token and forgotten. */
@Composable
fun LoginScreen(onBack: () -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(Navidrome.server ?: "") }
    var user by remember { mutableStateOf(Navidrome.user) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (address.isEmpty()) first.requestFocus() }
    Column(Modifier.fillMaxSize().background(C.bg).verticalScroll(rememberScrollState()).padding(bottom = keyboard + 24.dp)) {
        Row(Modifier.padding(top = top).fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).label("Back").press(0.9f, onBack), contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
        }
        Column(Modifier.padding(horizontal = 24.dp)) {
            Txt("Connect Navidrome", 28f, weight = Bold)
            Spacer(Modifier.height(8.dp))
            Txt("Log in to your own server to play its music here. SpotCopy only reads from it.", 14.5f, color = C.sub, lines = 3)
            Spacer(Modifier.height(28.dp))
            Field("Server address", address, { address = it }, "192.168.1.10:4533 or music.example.com", KeyboardType.Uri, Modifier.focusRequester(first))
            Field("Username", user, { user = it }, "", KeyboardType.Text)
            Field("Password", password, { password = it }, "", KeyboardType.Password, secret = true)
            if (problem != null) Txt(problem!!, 14f, Modifier.padding(top = 4.dp, bottom = 8.dp), color = Color(0xFFF15E6C), lines = 3)
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier.fillMaxWidth().height(52.dp).clip(CircleShape).background(if (busy) C.green.copy(alpha = 0.6f) else C.green)
                    .press(0.97f) {
                        if (busy) return@press
                        busy = true; problem = null
                        scope.launch {
                            problem = Navidrome.login(address, user.trim(), password)
                            busy = false
                            if (problem == null) { password = ""; Toast.show("Connected to Navidrome"); onBack() }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Txt(if (busy) "Logging in" else "Log in", 16f, color = Color.Black, weight = Bold) }
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, hint: String, type: KeyboardType, modifier: Modifier = Modifier, secret: Boolean = false) {
    Txt(label, 14f, Modifier.padding(bottom = 8.dp), weight = Bold)
    Box(Modifier.padding(bottom = 18.dp).fillMaxWidth().height(52.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF2A2A2A)).padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
        if (value.isEmpty() && hint.isNotEmpty()) Txt(hint, 15f, color = C.dim)
        BasicTextField(
            value, onChange, modifier.fillMaxWidth(), singleLine = true,
            textStyle = TextStyle(color = C.text, fontSize = 16.sp, fontFamily = Sans, fontWeight = FontWeight.Medium),
            cursorBrush = SolidColor(C.green),
            keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        )
    }
}

/** Small questions in a sheet: a new playlist's name, which playlist to add to, a new name, sure to delete. */
object Ask {
    sealed interface Kind {
        data class NewPlaylist(val songs: List<String>) : Kind
        data class AddTo(val songs: List<String>) : Kind
        data class Rename(val id: String) : Kind
        data class Delete(val id: String) : Kind
        data object Name : Kind
        data object SonosHost : Kind
        data object Sleep : Kind
        data object Sort : Kind
        data class Room(val uuid: String) : Kind
        data class SavedIn(val key: String) : Kind
        data object Quality : Kind
        data object LogOut : Kind
    }
    var open by mutableStateOf<Kind?>(null)
}

@Composable
fun AskSheet(kind: Ask.Kind, open: (Ref) -> Unit) {
    val done = { Ask.open = null }
    Sheet(Modifier.padding(bottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding())) {
        when (kind) {
            is Ask.Kind.NewPlaylist -> NameField("Give your playlist a name", "My playlist #${Lists.yours().size + 1}", "Create") { name ->
                done()
                Lists.create(name, kind.songs.mapNotNull(Lib::item)) { id -> open(Ref.Playlist(id)) }
            }
            is Ask.Kind.Rename -> {
                val name = Lists.yours().firstOrNull { it.first == kind.id }?.second ?: return@Sheet
                NameField("Rename playlist", name, "Save", start = name) { Lists.rename(kind.id, it); done() }
            }
            Ask.Kind.Name -> NameField("What should we call you?", "Your name", "Save", start = Store.name.ifBlank { Navidrome.user.replaceFirstChar { it.uppercase() } }) { Store.rename(it); done() }
            Ask.Kind.Sleep -> SleepSheet(done)
            is Ask.Kind.Room -> RoomSheet(kind.uuid, done)
            is Ask.Kind.SavedIn -> SavedInSheet(kind.key, done)
            Ask.Kind.Sort -> {
                // As Spotify's sort sheet: the choice in green with a tick.
                Txt("Sort by", 18f, Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp), weight = Bold)
                SORTS.forEachIndexed { i, label ->
                    Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { Store.sortBy(i); done() }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt(label, 16f, Modifier.weight(1f), color = if (Store.sort == i) C.green else C.text)
                        if (Store.sort == i) Icon(G.Tick, 14.dp, C.green)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Ask.Kind.Quality -> {
                Txt("Streaming quality", 18f, Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp), weight = Bold)
                QUALITIES.forEach { (kbps, label) ->
                    Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { Navidrome.streamAt(kbps); done() }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt(label, 16f, Modifier.weight(1f), color = if (Navidrome.quality == kbps) C.green else C.text)
                        if (Navidrome.quality == kbps) Icon(G.Tick, 14.dp, C.green)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Ask.Kind.LogOut -> {
                Txt("Log out of Navidrome?", 20f, Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp), weight = Bold, lines = 2)
                Txt("Your playlists and stars stay on the server.", 14f, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = C.sub, lines = 2)
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
                    OutlinePill("Cancel", onClick = done)
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.height(32.dp).clip(CircleShape).background(C.green).press(0.95f) { Navidrome.logout(); done() }.padding(horizontal = 15.dp), contentAlignment = Alignment.Center) {
                        Txt("Log out", 13f, color = Color.Black, weight = Bold)
                    }
                }
            }
            Ask.Kind.SonosHost -> NameField("Speaker address", "192.168.1.20", "Add") { Store.addSonosHost(it); Sonos.discover(); done(); Toast.show("Looking for the speaker") }
            is Ask.Kind.Delete -> {
                val name = Lists.yours().firstOrNull { it.first == kind.id }?.second ?: return@Sheet
                Txt("Delete $name?", 20f, Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp), weight = Bold, lines = 2)
                Txt("The songs stay where they are; only this list goes.", 14f, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = C.sub, lines = 2)
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
                    OutlinePill("Cancel", onClick = done)
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.height(32.dp).clip(CircleShape).background(C.green).press(0.95f) { Lists.delete(kind.id); done() }.padding(horizontal = 15.dp), contentAlignment = Alignment.Center) {
                        Txt("Delete", 13f, color = Color.Black, weight = Bold)
                    }
                }
            }
            is Ask.Kind.AddTo -> {
                Txt("Add to playlist", 18f, Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp), weight = Bold)
                Row(Modifier.fillMaxWidth().press(0.98f) { Ask.open = Ask.Kind.NewPlaylist(kind.songs) }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(52.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF333333)), contentAlignment = Alignment.Center) { Icon(G.Plus, 20.dp, C.sub) }
                    Txt("New playlist", 16f, Modifier.padding(start = 14.dp), weight = Medium)
                }
                val yours = Lists.yours()
                LazyColumn(Modifier.height((yours.size.coerceAtMost(5) * 68).dp)) {
                    items(yours, key = { it.first }) { (id, name) ->
                        val c = Lib.open(Ref.Playlist(id))
                        Row(Modifier.fillMaxWidth().press(0.98f) { Lists.add(id, kind.songs.mapNotNull(Lib::item)); done() }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            ArtView(c.art, 52.dp)
                            Column(Modifier.padding(start = 14.dp)) {
                                Txt(name, 16f, weight = Medium)
                                Txt(Lib.songs(Lists.size(id)) + if (id.startsWith("nd:")) " • Navidrome" else "", 13.5f, color = C.sub)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun NameField(title: String, hint: String, action: String, start: String = "", onDone: (String) -> Unit) {
    // The suggestion is selected, so typing replaces it.
    var text by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(start, androidx.compose.ui.text.TextRange(0, start.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Txt(title, 20f, weight = Bold, align = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        Box(Modifier.fillMaxWidth().border(0.dp, Color.Transparent), contentAlignment = Alignment.Center) {
            if (text.text.isEmpty()) Txt(hint, 28f, color = C.dim, weight = Bold)
            BasicTextField(
                text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                textStyle = TextStyle(color = C.text, fontSize = 28.sp, fontFamily = Sans, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                cursorBrush = SolidColor(C.green),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        }
        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(1.dp).background(C.sub))
        Spacer(Modifier.height(28.dp))
        Box(Modifier.height(48.dp).clip(CircleShape).background(C.green).press(0.96f) { onDone(text.text) }.padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
            Txt(action, 15f, color = Color.Black, weight = Bold)
        }
    }
}

/** A short line at the bottom that confirms what just happened ("Added to Liked Songs"). */
object Toast {
    var text by mutableStateOf<String?>(null)
    var serial by mutableStateOf(0)
    fun show(message: String) { text = message; serial++ }
}

object BuildInfo {
    var version = ""
}

val SORTS = listOf("Recents", "Recently added", "Alphabetical", "Creator")

/** Navidrome streaming quality: the highest bitrate in kbps (transcoded to mp3), 0 for the files as they are. */
val QUALITIES = listOf(0 to "Original files", 320 to "Very high (320 kbps)", 192 to "High (192 kbps)", 128 to "Normal (128 kbps)")

/** Spotify's "Saved in": Liked Songs and your playlists, each with a tick or a plus; New playlist at the top right. */
@Composable
fun SavedInSheet(key: String, done: () -> Unit) {
    val item = Lib.item(key) ?: return
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("Saved in", 22f, Modifier.weight(1f), weight = Bold)
        Txt("New playlist", 15f, Modifier.press(0.95f) { Ask.open = Ask.Kind.NewPlaylist(listOf(key)) }, color = C.green, weight = Bold)
    }
    SavedRow({ LikedCover(48.dp, 3.dp) }, "Liked Songs", null, Now.liked(item)) { Now.toggleLike(item) }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF3F3F3F)))
    Lists.yours().forEach { (id, name) ->
        val c = Lib.open(Ref.Playlist(id))
        val inIt = c.items.any { it.key == Lib.here(item).key || it.key == Lib.onServer(item)?.key }
        SavedRow({ ArtView(c.art, 48.dp, 3.dp) }, name, "by ${c.owner} • ${Lib.songs(c.items.size)}", inIt) {
            if (inIt) Lists.remove(id, item) else Lists.add(id, listOf(item))
        }
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun SavedRow(art: @Composable () -> Unit, name: String, sub: String?, on: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(72.dp).press(0.98f, onClick).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        art()
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Txt(name, 16f)
            if (sub != null) Txt(sub, 13.5f, color = C.sub)
        }
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            if (on) Icon(G.Check, 22.5.dp, C.green, back = C.sheet) else Icon(G.AddCircle, 22.5.dp, C.sub)
        }
    }
}
