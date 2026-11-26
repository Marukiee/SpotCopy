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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.animateScrollBy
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

/** A lighter shade of the page colour, as Spotify colours the lines that aren't being sung (and the times). */
fun shade(back: Color, light: Float): Color {
    val hsl = FloatArray(3)
    androidx.core.graphics.ColorUtils.colorToHSL(android.graphics.Color.rgb((back.red * 255).toInt(), (back.green * 255).toInt(), (back.blue * 255).toInt()), hsl)
    hsl[2] = light
    return Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
}

/**
 * Lyrics, as Spotify's page (measured on the Oppo at 420 dpi): the cover's colour flat behind it, the title and artist
 * in the top bar between the arrow and the dots (the player's menu), lines of 20.7 sp with 16 dp between them in a
 * light shade of that colour, the line being sung white and 1.2 times bigger and held in the middle of the list.
 * Under it the position line, the times, a 64 dp play button and share. It opens in one frame, as Spotify's does;
 * while the lyrics are looked up it shows Spotify's grey bars.
 */
@Composable
fun LyricsScreen(onClose: () -> Unit) {
    val item = Now.item ?: return
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val state = Lyrics.of(item)
    val back by animateColorAsState(if (state is Lyrics.State.Looking) Color(0xFF343434) else tintColor(item.album.tint, 0.45f, 0.5f), tween(350), label = "lyrics")
    val dim = shade(back, 0.86f)
    val context = androidx.compose.ui.platform.LocalContext.current
    // On a phone with buttons at the bottom, everything at the bottom moves up out of their way.
    val lift = (nav - 28.dp).coerceAtLeast(0.dp)
    Box(Modifier.fillMaxSize().background(back).tap()) {
        Box(Modifier.padding(top = top).fillMaxWidth().height(67.8.dp)) {
            Box(Modifier.padding(start = 15.2.dp, top = 16.4.dp).size(42.dp).label("Close").press(0.9f, onClose), contentAlignment = Alignment.Center) { Icon(G.Down, 10.7.dp) }
            Column(Modifier.align(Alignment.TopCenter).padding(top = 20.dp, start = 64.dp, end = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(item.track.title, 13f, weight = Bold, align = TextAlign.Center)
                Txt(item.track.artistLine(), 13f, Modifier.padding(top = 1.1.dp), align = TextAlign.Center)
            }
            Box(
                Modifier.align(Alignment.TopEnd).padding(end = 15.6.dp, top = 15.4.dp).size(42.dp).label("More")
                    .press(0.9f) { Menus.open = Menu(item = item, from = Now.from, player = true) },
                contentAlignment = Alignment.Center,
            ) { Icon(G.MoreVert, 17.9.dp) }
        }
        Box(Modifier.padding(top = top + 67.8.dp, bottom = 149.dp + lift).fillMaxSize().clipToBounds()) {
            when (state) {
                Lyrics.State.Looking -> LyricBars()
                Lyrics.State.None -> Column(Modifier.align(Alignment.Center).padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt("No lyrics for this song", 20f, weight = Bold, align = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Txt(if (Store.flag("lrclib", true)) "They aren't in the file, on your server or on LRCLIB." else "Allow looking online in Settings to find more.", 14f, color = dim, lines = 3, align = TextAlign.Center)
                }
                is Lyrics.State.Found -> LyricList(state.words, dim)
            }
        }
        // The position line 131 dp above the bottom edge, the times under it, the play button and share at the bottom.
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = lift).fillMaxWidth()) {
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(24.dp)
                    .pointerInput(Unit) { detectTapGestures { Now.seek((it.x / size.width).coerceIn(0f, 1f)) } },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f)))
                Box(Modifier.fillMaxWidth(Now.position.coerceIn(0.005f, 1f)).height(3.dp).clip(CircleShape).background(Color.White))
                Box(Modifier.fillMaxWidth(Now.position.coerceIn(0.005f, 1f)), contentAlignment = Alignment.CenterEnd) {
                    Box(Modifier.offset(x = 4.dp).size(8.dp).clip(CircleShape).background(Color.White))
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.8.dp)) {
                Txt(duration((Now.millis / 1000).toInt()), 12f, Modifier.weight(1f), color = shade(back, 0.77f))
                Txt(duration(item.track.seconds.coerceAtLeast(0)), 12f, color = shade(back, 0.77f))
            }
            Box(Modifier.fillMaxWidth().padding(top = 8.4.dp, bottom = 32.4.dp).height(64.dp)) {
                Box(
                    Modifier.align(Alignment.Center).size(64.dp).clip(CircleShape).background(Color.White).label(if (Now.playing) "Pause" else "Play").press(0.94f) { Now.toggle() },
                    contentAlignment = Alignment.Center,
                ) {
                    if (Now.playing) Icon(G.Pause, 21.8.dp, Color.Black) else Icon(G.Play, 20.4.dp, Color.Black, Modifier.padding(start = 2.3.dp))
                }
                Box(
                    Modifier.align(Alignment.CenterEnd).padding(end = 16.5.dp).size(48.dp).label("Share").press(0.9f) { share(context, "${item.track.title} by ${item.track.artistLine()}") },
                    contentAlignment = Alignment.Center,
                ) { Icon(G.Share, 19.8.dp) }
            }
        }
    }
}

/** The lines, with the one being sung white, bigger and held in the middle; tap a line to go there. */
@Composable
private fun LyricList(words: Words, dim: Color) {
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val at = if (words.synced) words.lines.indexOfLast { it.ms <= Now.millis + 300 } else -1
    // Spotify keeps the line being sung with its top 325 dp below the top bar (the middle of the list), and glides there.
    val hold = with(density) { (324.6.dp - 22.9.dp).toPx() }
    LaunchedEffect(at) {
        if (at < 0) return@LaunchedEffect
        val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }
        if (info != null) list.animateScrollBy(info.offset - hold, tween(450, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        else list.scrollToItem(at, -hold.toInt())
    }
    LazyColumn(state = list, contentPadding = PaddingValues(start = 16.4.dp, end = 24.dp, top = 22.9.dp, bottom = 400.dp)) {
        itemsIndexed(words.lines) { i, line ->
            val now = words.synced && i == at
            val color by animateColorAsState(if (now || !words.synced) Color.White else dim, tween(160), label = "line")
            val size by androidx.compose.animation.core.animateFloatAsState(if (now) 25f else 20.7f, tween(250), label = "size")
            androidx.compose.material3.Text(
                line.text.ifBlank { "\u266A" },
                Modifier.fillMaxWidth().padding(bottom = 16.dp).then(if (words.synced) Modifier.press(0.98f) { Now.seekMs(line.ms) } else Modifier),
                color = color, fontSize = size.sp, lineHeight = (size * 1.14f).sp, fontWeight = Bold, fontFamily = Sans, style = androidx.compose.ui.text.TextStyle(textGeometricTransform = narrow),
            )
        }
        if (!words.synced) item { Txt("These lyrics aren't synced to the song.", 13f, Modifier.padding(top = 24.dp), color = dim, lines = 2) }
    }
}

/** Spotify's grey bars while the lyrics are looked up: three groups of three, as measured. */
@Composable
private fun LyricBars() {
    Column(Modifier.padding(start = 16.dp, top = 24.6.dp)) {
        repeat(3) { g ->
            listOf(254.dp, 307.dp, 220.dp).forEachIndexed { i, w ->
                Box(Modifier.padding(bottom = if (i < 2) 16.4.dp else 40.4.dp).width(w).height(23.6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF494949)))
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
        // As on the lyrics page: the line before, the line being sung white and bigger, the next ones in a light shade.
        val from = if (words.synced) (at - 1).coerceAtLeast(0) else 0
        val dim = shade(color, 0.86f)
        words.lines.drop(from).take(4).forEachIndexed { j, line ->
            val now = words.synced && from + j == at
            androidx.compose.material3.Text(
                line.text.ifBlank { "\u266A" }, Modifier.padding(start = 4.4.dp, bottom = 16.dp),
                color = if (now || !words.synced) Color.White else dim, fontSize = (if (now) 25f else 20.7f).sp,
                lineHeight = ((if (now) 25f else 20.7f) * 1.14f).sp, fontWeight = Bold, fontFamily = Sans, style = androidx.compose.ui.text.TextStyle(textGeometricTransform = narrow), maxLines = 2,
            )
        }
    }
}

/** The settings pages, as Spotify groups them: a list of subjects, each with its own page. */
enum class Section(val title: String, val icon: G, val size: Float) {
    Navidrome("Navidrome", G.SetOffline, 22.5f),
    Phone("Music on this phone", G.DevicePhone, 21f),
    Display("Content and display", G.SetContent, 16f),
    Playback("Playback", G.SetPlayback, 22.5f),
    Speakers("Speakers", G.SetDevices, 20.2f),
    Quality("Media quality", G.SetQuality, 22.1f),
    About("About", G.SetAbout, 22.5f),
}

/** Spotify's top bar on settings pages: #282828 under the status bar, the back arrow and the title in the middle. */
@Composable
private fun SettingsTop(title: String, onBack: () -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(Modifier.fillMaxWidth().background(Color(0xFF282828)).padding(top = top).height(55.6.dp)) {
        Box(Modifier.align(Alignment.CenterStart).padding(start = 7.dp).size(44.dp).label("Back").press(0.9f, onBack), contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
        Txt(title, 16f, Modifier.align(Alignment.Center).padding(horizontal = 64.dp), weight = Bold, align = TextAlign.Center)
    }
}

/**
 * Settings as Spotify's: subjects in rows of 60 dp, an icon centred 28 dp in, the name and a grey line of what is in it;
 * each opens its own page. Your account sits on top, and Log out under the list while Navidrome is connected.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, onAccount: () -> Unit, onSection: (Section) -> Unit) {
    Column(Modifier.fillMaxSize().background(C.bg)) {
        SettingsTop("Settings", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 200.dp)) {
            Subject(G.SetAccount, 22.5f, "Account", Store.name.ifBlank { "Your name" } + " \u2022 Navidrome", onAccount)
            Section.entries.forEach { sec ->
                val sub = when (sec) {
                    Section.Navidrome -> if (Navidrome.connected) "Read the library again \u2022 Likes as stars" else "Not connected"
                    Section.Phone -> "Library \u2022 Access to music"
                    Section.Display -> "Font \u2022 " + if (OwnFont.family != null) OwnFont.name else "Default"
                    Section.Playback -> "Lyrics under the cover \u2022 Lyrics online"
                    Section.Speakers -> "Sonos \u2022 Add a speaker"
                    Section.Quality -> "Streaming quality"
                    Section.About -> "Version \u2022 Licence"
                }
                Subject(sec.icon, sec.size, sec.title, sub) { onSection(sec) }
            }
            if (Navidrome.connected) Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.height(31.6.dp).clip(CircleShape).background(Color.White).press(0.96f) { Ask.open = Ask.Kind.LogOut }.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                    Txt("Log out", 14f, color = Color.Black, weight = Bold)
                }
            }
        }
    }
}

@Composable
private fun Subject(icon: G, size: Float, title: String, sub: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(60.4.dp).press(0.98f, onClick).padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.4.dp), contentAlignment = Alignment.Center) { Icon(icon, size.dp, Color.White) }
        Column(Modifier.padding(start = 12.2.dp)) {
            Txt(title, 16f)
            Txt(sub, 13f, Modifier.padding(top = 2.dp), color = C.sub)
        }
    }
}

/** One settings page: its own top bar, groups with a bold title, rows with a grey explanation and a switch. */
@Composable
fun SettingsSection(section: Section, onBack: () -> Unit, onLogin: () -> Unit, onAccount: () -> Unit, starts: Starts) {
    val scope = rememberCoroutineScope()
    var lrclib by remember { mutableStateOf(Store.flag("lrclib", true)) }
    Column(Modifier.fillMaxSize().background(C.bg)) {
        SettingsTop(section.title, onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 200.dp)) {
            when (section) {
                Section.Navidrome -> {
                    Group("Server")
                    if (!Navidrome.connected) SettingRow("Log in", "Not connected. Play the music on your own server.", onClick = onLogin)
                    else {
                        val host = Navidrome.server.orEmpty().substringAfter("://").trimEnd('/')
                        val state = when {
                            Navidrome.loading -> "Reading your library"
                            Navidrome.problem != null -> "Can't reach the server right now. Tries again by itself."
                            else -> "Connected"
                        }
                        SettingRow("Server", "${Navidrome.user} \u2022 $host\n$state", onClick = onAccount)
                        val songs = Navidrome.albums.sumOf { it.tracks.size }
                        val read = when {
                            Navidrome.lastRead == 0L -> "Not read yet"
                            System.currentTimeMillis() - Navidrome.lastRead < 60_000L -> "Read just now"
                            else -> "Read " + android.text.format.DateUtils.getRelativeTimeSpanString(Navidrome.lastRead, System.currentTimeMillis(), 60_000L)
                        }
                        SettingRow("Read the library again", "$read \u2022 ${Navidrome.albums.size} albums, $songs songs, ${Navidrome.playlists.size} playlists", onClick = { if (!Navidrome.loading) scope.launch { Navidrome.refresh() } })
                        Group("Library")
                        SettingRow("Show in your library", "Off: server music only plays from playlists and search.", toggle = Navidrome.library) { Navidrome.showInLibrary(!Navidrome.library) }
                        SettingRow("Likes as stars", "Your likes are stars on the server, and its stars show in Liked Songs. ${Navidrome.starred.size} starred.", toggle = Navidrome.likes) { Navidrome.syncLikes(!Navidrome.likes) }
                        Group("Login")
                        SettingRow("Log out", "Forgets the server and your login on this phone.", onClick = { Ask.open = Ask.Kind.LogOut })
                    }
                }
                Section.Phone -> {
                    Group("Library")
                    if (starts.needsAccess) SettingRow("Allow access to music", "SpotCopy can't see the music on this phone yet.", onClick = starts.allow)
                    else SettingRow("Library", "${Lib.local.size} albums, ${Lib.local.sumOf { it.tracks.size }} songs" + if (Lib.scanning) " \u2022 reading" else "")
                }
                Section.Display -> FontSettings()
                Section.Playback -> {
                    Group("Lyrics")
                    SettingRow("Lyrics under the cover", "Shows the line being sung under the cover in the player, as Spotify does.", toggle = LyricLine.on) { LyricLine.on = !LyricLine.on }
                    SettingRow("Look up lyrics online", "Asks LRCLIB for lyrics that aren't in the file or on your server. Sends the song's title and artist.", toggle = lrclib) {
                        lrclib = !lrclib; Store.setFlag("lrclib", lrclib)
                    }
                }
                Section.Speakers -> {
                    Group("Sonos")
                    SettingRow("Speakers", if (Sonos.speakers.isEmpty()) "None found yet. They show up in Connect." else Sonos.speakers.joinToString(", ") { it.name })
                    SettingRow("Add a speaker by address", "For a network where speakers can't be found by themselves.", onClick = { Ask.open = Ask.Kind.SonosHost })
                }
                Section.Quality -> {
                    Group("Streaming")
                    SettingRow("Streaming quality", if (Navidrome.connected) QUALITIES.first { it.first == Navidrome.quality }.second else "For music from Navidrome. Log in first.", onClick = { if (Navidrome.connected) Ask.open = Ask.Kind.Quality })
                }
                Section.About -> {
                    Group("SpotCopy")
                    SettingRow("Version", BuildInfo.version)
                    SettingRow("SpotCopy", "Made by Mark Maakt Media. AGPL-3.0. Type: Figtree, SIL Open Font License.")
                }
            }
        }
    }
}

/**
 * Your own typeface: import a zip as the browser saved it, a folder, or loose .ttf and .otf files (Spotify Mix, say);
 * a link to where Mark gets Mix; and back to the default. It shows at once, without a restart.
 */
@Composable
private fun FontSettings() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun run(block: suspend () -> String) { busy = true; scope.launch { val said = block(); busy = false; Toast.show(said) } }
    val files = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) run { OwnFont.import(context, uris) }
    }
    val folder = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) run { OwnFont.import(context, listOf(uri), tree = true) }
    }
    Group("Font")
    SettingRow("Font", when {
        busy -> "Reading the font"
        OwnFont.family != null -> "${OwnFont.name}, ${OwnFont.styles} styles"
        else -> "Default (Figtree)"
    })
    SettingRow("Import font\u2026", "A zip as you downloaded it, or .ttf and .otf files.", onClick = { if (!busy) files.launch(arrayOf("*/*")) })
    SettingRow("Import a folder\u2026", "A folder with the font files, also in folders inside it.", onClick = { if (!busy) folder.launch(null) })
    SettingRow("Get the font", "Opens the Spotify Mix page in your browser.", onClick = {
        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(OwnFont.GET))) }
    })
    if (OwnFont.family != null) SettingRow("Use default", "Back to Figtree.", onClick = { OwnFont.reset(); Toast.show("Back to the default font") })
}

/** A group's title on a settings page: 20 sp bold, 16.8 dp in (measured). */
@Composable
private fun Group(title: String) = Txt(title, 20f, Modifier.padding(start = 16.8.dp, top = 24.dp, bottom = 8.dp), weight = Bold)

@Composable
private fun SettingRow(title: String, sub: String? = null, toggle: Boolean? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.press(0.98f, onClick) else Modifier).padding(start = 16.8.dp, end = 16.8.dp, top = 10.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Txt(title, 16f)
            if (sub != null) Txt(sub, 13f, Modifier.padding(top = 3.dp), color = C.sub, lines = 3)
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
        data object PhoneQuality : Kind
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
            Ask.Kind.PhoneQuality -> PhoneQualitySheet(done)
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
                    Txt("New playlist", 16f, Modifier.padding(start = 14.dp))
                }
                val yours = Lists.yours()
                LazyColumn(Modifier.height((yours.size.coerceAtMost(5) * 68).dp)) {
                    items(yours, key = { it.first }) { (id, name) ->
                        val c = Lib.open(Ref.Playlist(id))
                        Row(Modifier.fillMaxWidth().press(0.98f) { Lists.add(id, kind.songs.mapNotNull(Lib::item)); done() }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            ArtView(c.art, 52.dp)
                            Column(Modifier.padding(start = 14.dp)) {
                                Txt(name, 16f)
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
/** The short names in the tag in Connect, as Spotify shows "Normal" or "Very high". */
val QUALITY_TAGS = mapOf(0 to "Original", 320 to "Very high", 192 to "High", 128 to "Normal")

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
