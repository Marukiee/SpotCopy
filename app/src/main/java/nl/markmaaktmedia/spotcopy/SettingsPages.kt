package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The settings pages, as Spotify groups them; only the ones with something that works here. */
enum class Section(val title: String, val icon: G, val size: Float) {
    Account("Account", G.SetAccount, 22.5f),
    Content("Content and display", G.SetContent, 16f),
    Privacy("Privacy and social", G.SetPrivacy, 21.3f),
    Playback("Playback", G.SetPlayback, 22.5f),
    Apps("Apps and devices", G.SetDevices, 20.2f),
    Data("Data-saving and offline", G.SetOffline, 22.5f),
    Quality("Media quality", G.SetQuality, 22.1f),
    Updates("Updates and what's new", G.SetUpdates, 21.5f),
    About("About and support", G.SetAbout, 22.5f),
    Developer("Developer options", G.Code, 22.5f),
}

/** Spotify's top bar on settings pages: #282828 under the status bar, the back arrow and the title in the middle. */
@Composable
private fun SettingsTop(title: String, onBack: () -> Unit, onSearch: (() -> Unit)? = null) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(Modifier.fillMaxWidth().background(Color(0xFF282828)).padding(top = top).height(55.6.dp)) {
        Box(Modifier.align(Alignment.CenterStart).padding(start = 7.dp).size(44.dp).label("Back").press(0.9f, onBack), contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
        Txt(title, 16f, Modifier.align(Alignment.Center).padding(horizontal = 64.dp), weight = Bold, align = TextAlign.Center)
        if (onSearch != null) Box(Modifier.align(Alignment.CenterEnd).padding(end = 7.dp).size(44.dp).label("Search settings").press(0.9f, onSearch), contentAlignment = Alignment.Center) {
            Icon(G.Search, 21.dp, back = Color(0xFF282828))
        }
    }
}

private fun saverName() = when (Prefs.dataSaver) { 0 -> "Always on"; 1 -> "Automatic"; else -> "Off" }

/**
 * Settings as Spotify's (measured on the Oppo): three tiles on top (Data Saver, Offline mode, Private session) of
 * 121 by 70.5 dp in #2A2A2A, then the subjects in rows of 60 dp with Spotify's icons, each opening its own page, and
 * Log out under them while Navidrome is connected.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, onAccount: () -> Unit, onSection: (Section) -> Unit, onSearch: () -> Unit) {
    Column(Modifier.fillMaxSize().background(C.bg)) {
        SettingsTop("Settings", onBack, onSearch)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 16.dp, bottom = 200.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile(G.DataSaver, 18.3.dp, "Data Saver mode", saverName(), Modifier.weight(1f)) { onSection(Section.Data) }
                Tile(G.OfflineTile, 21.7.dp, "Offline mode", if (Prefs.offline) "On" else "Off", Modifier.weight(1f)) {
                    Prefs.changeOffline(!Prefs.offline)
                    Toast.show(if (Prefs.offline) "Offline: only music on this phone" else "Back online")
                }
                Tile(G.PrivateTile, 21.dp, "Private session", if (Prefs.privateOn) "On" else "Off", Modifier.weight(1f)) {
                    Prefs.changePrivate(!Prefs.privateOn)
                    Toast.show(if (Prefs.privateOn) "Private session on for 6 hours" else "Private session off")
                }
            }
            Spacer(Modifier.height(7.5.dp))
            Section.entries.forEach { sec ->
                val sub = when (sec) {
                    Section.Account -> Store.name.ifBlank { "Your name" } + " • Navidrome • Spotify"
                    Section.Content -> "Font • Reduce animations"
                    Section.Privacy -> "Private session"
                    Section.Playback -> "Autoplay • Shuffle style • Chords"
                    Section.Apps -> "Local audio files • Sonos"
                    Section.Data -> "Data Saver mode • Offline mode"
                    Section.Quality -> "Wi-Fi streaming quality • Cellular streaming quality"
                    Section.Updates -> updatesLine()
                    Section.About -> "Version • Third-party licences"
                    Section.Developer -> "Onboarding • Mixes • Cache"
                }
                Subject(sec.icon, sec.size, sec.title, sub) { if (sec == Section.Account) onAccount() else onSection(sec) }
            }
            if (Navidrome.connected) Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.height(31.6.dp).clip(CircleShape).background(Color.White).press(0.96f) { Ask.open = Ask.Kind.LogOut }.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                    Txt("Log out", 14f, color = Color.Black, weight = Bold)
                }
            }
        }
    }
}

/** One of Spotify's three tiles: the icon, the name and what it is set to. */
@Composable
private fun Tile(icon: G, size: Dp, label: String, value: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.height(70.5.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF2A2A2A)).press(0.97f, onClick).padding(top = 7.2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.height(21.7.dp), contentAlignment = Alignment.Center) { Icon(icon, size, Color.White, back = Color(0xFF2A2A2A)) }
        Spacer(Modifier.height(6.dp))
        Txt(label, 11f)
        Txt(value, 11f, Modifier.offset(y = (-0.8).dp), color = C.sub)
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

/** One settings page: its own top bar, groups with a bold title, rows with a grey explanation and a switch or a choice. */
@Composable
fun SettingsSection(section: Section, onBack: () -> Unit, onLogin: () -> Unit, onAccount: () -> Unit, starts: Starts, onSearch: (() -> Unit)? = null) {
    Column(Modifier.fillMaxSize().background(C.bg)) {
        SettingsTop(section.title, onBack, onSearch)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 200.dp)) {
            when (section) {
                Section.Account -> AccountPage(onLogin)
                Section.Content -> FontSettings()
                Section.Privacy -> {
                    Group("Listening visibility")
                    SettingRow("Private session", "Temporarily hides what you open and play: no recents, no play counts and nothing in your mixes. Ends after 6 hours.", toggle = Prefs.privateOn) { Prefs.changePrivate(!Prefs.privateOn) }
                }
                Section.Playback -> PlaybackPage()
                Section.Apps -> AppsPage(starts)
                Section.Data -> DataPage()
                Section.Quality -> QualityPage()
                Section.Updates -> UpdatesPage()
                Section.About -> AboutPage()
                Section.Developer -> DeveloperPage()
            }
        }
    }
}

@Composable
private fun AccountPage(onLogin: () -> Unit) {
    val scope = rememberCoroutineScope()
    Group("Profile")
    SettingRow("Name", Store.name.ifBlank { "Not set yet" } + "\nUsed in Made for you and on your playlists.", onClick = { Ask.open = Ask.Kind.Name })
    Group("Navidrome")
    if (!Navidrome.connected) {
        SettingRow("Log in", "Play the music on your own server.", onClick = onLogin)
        SettingRow("Save mixes to Navidrome", MIX_SYNC, toggle = false, dim = true) { Toast.show("Log in to Navidrome first") }
    } else {
        val host = Navidrome.server.orEmpty().substringAfter("://").trimEnd('/')
        val state = when {
            Prefs.offline -> "Offline mode is on"
            Navidrome.loading -> "Reading your library"
            Navidrome.problem != null -> "Can't reach the server right now. Tries again by itself."
            else -> "Connected"
        }
        SettingRow("Server", "${Navidrome.user} • $host\n$state")
        val songs = Navidrome.albums.sumOf { it.tracks.size }
        val read = when {
            Navidrome.lastRead == 0L -> "Not read yet"
            System.currentTimeMillis() - Navidrome.lastRead < 60_000L -> "Read just now"
            else -> "Read " + android.text.format.DateUtils.getRelativeTimeSpanString(Navidrome.lastRead, System.currentTimeMillis(), 60_000L)
        }
        SettingRow("Read the library again", "$read • ${Navidrome.albums.size} albums, $songs songs, ${Navidrome.playlists.size} playlists", onClick = { if (!Navidrome.loading) scope.launch { Navidrome.refresh() } })
        SettingRow("Show in your library", "Off: server music only plays from playlists and search.", toggle = Navidrome.library) { Navidrome.showInLibrary(!Navidrome.library) }
        SettingRow("Save mixes to Navidrome", MIX_SYNC, toggle = Prefs.mixSync) { Prefs.changeMixSync(!Prefs.mixSync) }
        SettingRow("Likes as stars", "Your likes are stars on the server, and its stars show in Liked Songs. ${Navidrome.starred.size} starred.", toggle = Navidrome.likes) { Navidrome.syncLikes(!Navidrome.likes) }
        SettingRow("Log out", "Forgets the server and your login on this phone.", onClick = { Ask.open = Ask.Kind.LogOut })
    }
    SpotifySettings()
}

/**
 * Spotify, a beta as on the Mac: the switch for Spotify songs in Search, the login, and the Spotify app that plays them on
 * this phone. Short lines; where something is, as a bold path.
 */
@Composable
private fun SpotifySettings() {
    val context = LocalContext.current
    Row(Modifier.padding(start = 16.8.dp, top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("Spotify", 20f, weight = Bold)
        Spacer(Modifier.width(8.dp))
        BetaTag()
    }
    SettingRow("Spotify songs in Search", "Songs that aren't in your library play between your own.", toggle = Spotify.enabled) {
        val on = !Spotify.enabled
        Spotify.switchOn(on)
        // Switched on without a login: straight to Spotify's login page.
        if (on && !Spotify.loggedIn && Spotify.clientId.isNotBlank()) Spotify.logIn(context)
    }
    if (Spotify.builtIn.isEmpty()) {
        val id = Spotify.clientId
        PathRow("Client ID", if (id.isBlank()) "Not set. " else "\u2022\u2022\u2022\u2022 ${id.takeLast(4)}. ", "developer.spotify.com › Dashboard › your app") { Ask.open = Ask.Kind.SpotifyClient }
    }
    if (!Spotify.loggedIn) {
        val line = Spotify.problem ?: if (Spotify.loggingIn) "Logging in\u2026" else "Opens Spotify's login page."
        SettingRow("Log in with Spotify", line, dim = Spotify.clientId.isBlank()) {
            if (Spotify.clientId.isBlank()) Toast.show("Paste the Client ID first") else Spotify.logIn(context)
        }
    } else {
        SettingRow("Log out of Spotify", Spotify.name?.let { "Logged in as $it." } ?: "Logged in.", onClick = { Ask.open = Ask.Kind.SpotifyLogOut })
    }
    val installed = remember(SpotifyPhone.problem, SpotifyPhone.checking) { SpotifyPhone.installed(context) }
    val problem = SpotifyPhone.problem
    val line = when {
        !installed -> "Not on this phone. Tap to get it."
        SpotifyPhone.checking -> "Connecting\u2026"
        problem != null -> SpotifyPhone.text(problem) + "."
        SpotifyPhone.connected -> "Plays Spotify songs here. Premium only."
        else -> "Plays Spotify songs here (Premium). Tap to connect."
    }
    SettingRow("Spotify app", line) {
        if (!installed) SpotifyPhone.getApp(context) else (context as? android.app.Activity)?.let(SpotifyPhone::tryConnect)
    }
    // Only while it isn't working yet: what Spotify needs to know about this app, copied in one tap.
    if (!Spotify.loggedIn || problem == SpotifyEngine.Problem.Dashboard || problem == SpotifyEngine.Problem.NotAllowed) {
        PathRow("Set up your Spotify app", "Copies the redirect URI, package and SHA-1 for ", "your app › Edit settings") { SpotifyPhone.copySetup(context) }
    }
}

/** A row whose grey line ends in a bold path ("Spotify › your app"), as MarkMySteps writes where something is. */
@Composable
private fun PathRow(title: String, before: String, path: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().press(0.98f, onClick).padding(start = 16.8.dp, end = 16.8.dp, top = 10.dp, bottom = 12.dp)) {
        Txt(title, 16f)
        val text = androidx.compose.ui.text.buildAnnotatedString {
            append(before)
            pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = Bold, color = C.text)); append(path); pop()
        }
        androidx.compose.material3.Text(text, Modifier.padding(top = 3.dp), color = C.sub, fontSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = androidx.compose.ui.unit.TextUnit(16.25f, androidx.compose.ui.unit.TextUnitType.Sp), maxLines = 3, style = tight)
    }
}

@Composable
private fun PlaybackPage() {
    val context = LocalContext.current
    var lrclib by remember { mutableStateOf(Store.flag("lrclib", true)) }
    Group("Listening controls")
    SettingRow("Autoplay", "Similar songs will play when what you're listening to ends.", toggle = Prefs.autoplay) { Prefs.changeAutoplay(!Prefs.autoplay) }
    SettingRow("Mono audio", "Left and right speakers play the same audio.", toggle = Prefs.mono) { Prefs.changeMono(!Prefs.mono) }
    Txt("Shuffle", 16f, Modifier.padding(start = 16.8.dp, top = 4.dp))
    Txt("Pick your preferred Shuffle style.", 13f, Modifier.padding(start = 16.8.dp, end = 16.8.dp, top = 4.1.dp, bottom = 9.3.dp), color = C.sub)
    RadioRow("Fewer repeats", "Randomises while remembering recent plays, making songs you just heard less likely to repeat soon.", Prefs.shuffleStyle == 0) { Prefs.changeShuffleStyle(0) }
    RadioRow("Standard", "Shuffles songs in a random order; every song has an equal chance, even if that means you hear some songs more often than others.", Prefs.shuffleStyle == 1) { Prefs.changeShuffleStyle(1) }
    Line()
    Group("Volume controls")
    SettingRow("Volume normalisation", "Sets the same loudness level for all songs.", toggle = Prefs.normalise) { Prefs.changeNormalise(!Prefs.normalise) }
    if (Prefs.normalise) {
        Txt("Volume level", 16f, Modifier.padding(start = 16.8.dp, top = 4.dp))
        Txt("Adjust the volume for your environment.", 13f, Modifier.padding(start = 16.8.dp, end = 16.8.dp, top = 4.1.dp), color = C.sub)
        Info("A loud volume level may diminish audio quality.")
        RadioRow("Quiet", null, Prefs.level == 0) { Prefs.changeLevel(0) }
        RadioRow("Normal", null, Prefs.level == 1) { Prefs.changeLevel(1) }
        RadioRow("Loud", null, Prefs.level == 2) { Prefs.changeLevel(2) }
    }
    val eq = remember { android.content.Intent(android.media.audiofx.AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL) }
    SettingRow("Equalizer", "Adjust different frequencies to enhance your audio experience.", onClick = {
        eq.putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, PlaybackService.session)
            .putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            .putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC)
        if (runCatching { context.startActivity(eq) }.isFailure) Toast.show("This phone has no equalizer for apps")
    })
    Group("Lyrics")
    SettingRow("Lyrics under the cover", "Shows the line being sung under the cover in the player.", toggle = LyricLine.on) { LyricLine.on = !LyricLine.on }
    SettingRow("Look up lyrics online", "Asks LRCLIB for lyrics that aren't in the file or on your server. Sends the song's title and artist.", toggle = lrclib) {
        lrclib = !lrclib; Store.setFlag("lrclib", lrclib)
    }
    ChordSettings()
}

/** Chords over the lyrics: the folder they are kept in, importing files, and their colour. */
@Composable
private fun ChordSettings() {
    val context = LocalContext.current
    // Read again whenever the folder sheet chose another folder.
    val folder = remember(ChordFolder.changed) { ChordFolder.label() }
    val importFolder = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) Chords.import(ChordFolder.list(context, uri).map { (name, ref) -> name to { ChordFolder.read(context, ref) } })
    }
    val importFiles = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) Chords.import(uris.map { uri -> ChordFolder.name(context, uri) to { ChordFolder.read(context, uri.toString()) } })
    }
    Group("Chords")
    SettingRow("Chords folder", "$folder \u2022 ${Chords.entries.size} songs\nA folder Syncthing shares with your Mac gives both the same chords.", onClick = { Ask.open = Ask.Kind.ChordsFolder })
    SettingRow("Import a folder of chords", "Text copied from Ultimate Guitar, ChordPro or JSON from an export. Each goes with the song of the same title and artist.", onClick = { importFolder.launch(null) })
    SettingRow("Import chord files", "The same, for files you pick.", onClick = { importFiles.launch(arrayOf("*/*")) })
    SettingRow("All chords green", "Off: the chords have the colour of the words, and the line playing now has them green.", toggle = Chords.allGreen) { Chords.allGreen = !Chords.allGreen }
}

@Composable
private fun AppsPage(starts: Starts) {
    Group("Device management")
    if (starts.needsAccess) SettingRow("Local audio files", "SpotCopy can't see the music on this phone yet. Tap to allow it.", onClick = starts.allow)
    else SettingRow(
        "Local audio files",
        "Shows the music on this phone in Your Library. ${Lib.local.size} albums, ${Lib.local.sumOf { it.tracks.size }} songs" + if (Lib.scanning) " • reading" else ".",
        toggle = Prefs.local,
    ) { Prefs.changeLocal(!Prefs.local) }
    Group("Speakers")
    SettingRow("Sonos", if (Sonos.speakers.isEmpty()) "None found yet. They show up in Connect." else Sonos.speakers.joinToString(", ") { it.name })
    SettingRow("Add a speaker by address", "For a network where speakers can't be found by themselves.", onClick = { Ask.open = Ask.Kind.SonosHost })
    Group("Phones")
    SettingRow("PixelPlayer as remote player", "A paired phone with PixelPlayer's \"Use as remote player\" on shows up in Connect.")
}

@Composable
private fun DataPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Txt("Data Saver mode", 16f, Modifier.padding(start = 16.8.dp, top = 16.dp))
    Txt("Choose if you'd like to save data. \"On\" plays server music at Low quality.", 13f, Modifier.padding(start = 16.8.dp, end = 16.8.dp, top = 4.1.dp, bottom = 9.3.dp), color = C.sub, lines = 3)
    RadioRow("Always on", null, Prefs.dataSaver == 0) { Prefs.changeSaver(0) }
    RadioRow("Automatic", "Follows Android's Data Saver setting.", Prefs.dataSaver == 1) { Prefs.changeSaver(1) }
    RadioRow("Always off", null, Prefs.dataSaver == 2) { Prefs.changeSaver(2) }
    Line()
    Group("Offline")
    SettingRow("Offline mode", "Only the music on this phone: nothing from Navidrome and nothing looked up online.", toggle = Prefs.offline) { Prefs.changeOffline(!Prefs.offline) }
    Line()
    Group("Storage")
    var tick by remember { mutableStateOf(0) }
    val space by produceState<Triple<Long, Long, Long>?>(null, tick) {
        value = withContext(Dispatchers.IO) {
            val stat = android.os.StatFs(context.filesDir.path)
            Triple(stat.totalBytes, stat.availableBytes, folderSize(context.cacheDir))
        }
    }
    Txt("Storage breakdown", 16f, Modifier.padding(start = 16.8.dp, top = 4.dp, bottom = 10.dp))
    space?.let { (total, free, cache) ->
        val other = (total - free - cache).coerceAtLeast(0)
        Row(Modifier.padding(horizontal = 16.8.dp).fillMaxWidth().height(8.dp).clip(CircleShape).background(Color(0xFF535353))) {
            if (other > 0) Box(Modifier.weight(other.toFloat()).height(8.dp).background(Color(0xFF59A0F6)))
            if (cache > 0) Box(Modifier.weight(cache.coerceAtLeast(total / 400).toFloat()).height(8.dp).background(C.sub))
            if (free > 0) Spacer(Modifier.weight(free.toFloat()))
        }
        Spacer(Modifier.height(10.dp))
        Legend(Color(0xFF59A0F6), "Other apps", size(other))
        Legend(C.sub, "SpotCopy cache", size(cache))
        Legend(Color(0xFF535353), "Free", size(free))
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.8.dp, end = 16.8.dp, top = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Txt("Clear cache", 16f)
            Txt("Free up space by clearing covers and lyrics saved for faster loading. Your music stays.", 13f, Modifier.padding(top = 3.dp), color = C.sub, lines = 3)
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier.height(32.dp).clip(CircleShape).border(1.dp, Color(0xFF7C7C7C), CircleShape).press(0.95f) {
                scope.launch {
                    withContext(Dispatchers.IO) { context.cacheDir.listFiles()?.forEach { it.deleteRecursively() } }
                    runCatching { coil.Coil.imageLoader(context).memoryCache?.clear() }
                    tick++
                    Toast.show("Cache cleared")
                }
            }.padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) { Txt("Clear", 14f, weight = Bold) }
    }
}

private fun folderSize(f: java.io.File): Long = if (f.isFile) f.length() else f.listFiles()?.sumOf { folderSize(it) } ?: 0L

@Composable
private fun Legend(color: Color, label: String, value: String) {
    Row(Modifier.padding(horizontal = 16.8.dp, vertical = 3.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Txt(label, 13f, Modifier.padding(start = 8.dp).weight(1f))
        Txt(value, 13f)
    }
}

@Composable
private fun QualityPage() {
    // Positions as measured on Spotify's page.
    Row(Modifier.padding(start = 21.3.dp, top = 6.5.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(G.DevicePhone, 20.dp, C.green, back = C.bg)
        Txt("This phone", 20f, Modifier.padding(start = 17.dp), color = C.green, weight = Bold)
    }
    Txt("Changes apply to this device only", 13f, Modifier.padding(start = 16.8.dp, top = 6.7.dp), color = C.sub)
    Spacer(Modifier.height(10.7.dp))
    Group("Audio streaming quality")
    Info("For music from Navidrome. The quality changes from the next song that starts.")
    if (Prefs.saving) Info("Data Saver is on, so server music plays at Low.")
    Txt("Wi-Fi streaming quality", 16f, Modifier.padding(start = 16.8.dp, top = 9.dp))
    Txt("Choose the quality of your streaming when you're connected to Wi-Fi.", 13f, Modifier.padding(start = 16.8.dp, end = 16.8.dp, top = 4.1.dp, bottom = 9.3.dp), color = C.sub, lines = 2)
    QUALITIES.forEach { (k, t) -> RadioRow(t.first, t.second, Prefs.wifi == k) { Prefs.changeWifi(k) } }
    Txt("Cellular streaming quality", 16f, Modifier.padding(start = 16.8.dp, top = 16.dp))
    Txt("Choose the quality of your streaming when you're using mobile data.", 13f, Modifier.padding(start = 16.8.dp, end = 16.8.dp, top = 4.1.dp, bottom = 9.3.dp), color = C.sub, lines = 2)
    QUALITIES.forEach { (k, t) -> RadioRow(t.first, t.second, Prefs.cell == k) { Prefs.changeCell(k) } }
}

@Composable
private fun AboutPage() {
    var licences by remember { mutableStateOf(false) }
    ValueRow("Version", BuildInfo.version)
    Line()
    Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { licences = !licences }.padding(horizontal = 16.8.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("Third-party licences", 16f)
    }
    if (licences) listOf(
        "Jetpack Compose, Media3, AndroidX" to "Apache License 2.0",
        "Coil" to "Apache License 2.0",
        "OkHttp" to "Apache License 2.0",
        "Figtree" to "SIL Open Font License 1.1",
        "SpotCopy" to "AGPL-3.0, Mark Maakt Media",
    ).forEach { (name, licence) -> ValueRow(name, licence) }
}

/** The line under Updates and what's new on the settings page: a new version when there is one, else the version you have. */
@Composable
private fun updatesLine(): String {
    val state by androidx.compose.runtime.produceState<nl.markmaaktmedia.markupdate.UpdateState>(nl.markmaaktmedia.markupdate.UpdateState.Idle) {
        nl.markmaaktmedia.markupdate.MarkUpdate.get().state.collect { value = it }
    }
    return when (val s = state) {
        is nl.markmaaktmedia.markupdate.UpdateState.Available -> "New version ${s.release.versionName} • What's new"
        else -> "Version ${BuildInfo.version} • What's new"
    }
}

/**
 * Updates and what's new, as in Mark's other apps: the version, looking for updates by itself or now, and what changed in
 * each version (the changelog the build puts in the app). A new version opens the update sheet, also after Not now.
 */
@Composable
private fun UpdatesPage() {
    val updater = remember { nl.markmaaktmedia.markupdate.MarkUpdate.get() }
    val state by updater.state.collectAsState()
    val auto by updater.autoCheck.collectAsState()
    Group("Updates")
    ValueRow("Version", BuildInfo.version)
    SettingRow("Look for updates", "When you open SpotCopy, at most every six hours.", toggle = auto) { updater.setAutoCheck(!auto) }
    val (title, sub) = when (val s = state) {
        is nl.markmaaktmedia.markupdate.UpdateState.Checking -> "Checking for updates" to "Looking on GitHub"
        is nl.markmaaktmedia.markupdate.UpdateState.UpToDate -> "Check for updates" to "You have the newest version"
        is nl.markmaaktmedia.markupdate.UpdateState.Available -> "Update to ${s.release.versionName}" to "See what's new and update"
        is nl.markmaaktmedia.markupdate.UpdateState.Downloading -> "Downloading ${s.release.versionName}" to "${(s.progress * 100).toInt()}%"
        is nl.markmaaktmedia.markupdate.UpdateState.ReadyToInstall, is nl.markmaaktmedia.markupdate.UpdateState.Installing -> "Installing" to "SpotCopy closes for a moment to update"
        is nl.markmaaktmedia.markupdate.UpdateState.AwaitingConfirmation -> "Install ${s.release.versionName}" to "Tap to finish"
        is nl.markmaaktmedia.markupdate.UpdateState.NeedsPermission -> "Allow installing updates" to "Allow SpotCopy to install updates, then come back"
        is nl.markmaaktmedia.markupdate.UpdateState.Failed -> "Check for updates" to s.reason
        else -> "Check for updates" to "Looks for a new version of SpotCopy now"
    }
    SettingRow(title, sub) {
        when (val s = state) {
            is nl.markmaaktmedia.markupdate.UpdateState.Available -> UpdateAgain.tag = s.release.tag
            is nl.markmaaktmedia.markupdate.UpdateState.Downloading -> UpdateAgain.tag = s.release.tag
            is nl.markmaaktmedia.markupdate.UpdateState.AwaitingConfirmation -> updater.launchConfirmation()
            is nl.markmaaktmedia.markupdate.UpdateState.NeedsPermission -> updater.openInstallPermissionSettings()
            is nl.markmaaktmedia.markupdate.UpdateState.Checking, is nl.markmaaktmedia.markupdate.UpdateState.ReadyToInstall, is nl.markmaaktmedia.markupdate.UpdateState.Installing -> Unit
            else -> updater.checkAsync()
        }
    }
    Line()
    Group("What's new")
    Changelog.entries.forEachIndexed { i, e ->
        if (i > 0) Box(Modifier.padding(horizontal = 16.8.dp).fillMaxWidth().height(1.dp).background(Color(0xFF2A2A2A)))
        ChangeBlock(e, installed = e.version == BuildInfo.version)
    }
}

/** One version in What's new: the number (green "Installed" on the one you have), the date, its title and the lines. */
@Composable
private fun ChangeBlock(e: ChangeEntry, installed: Boolean) {
    Column(Modifier.fillMaxWidth().padding(start = 16.8.dp, end = 16.8.dp, top = 14.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(e.version, 16f, weight = Bold)
            if (installed) Box(Modifier.padding(start = 8.dp).clip(CircleShape).background(C.green).padding(horizontal = 7.dp, vertical = 2.dp)) {
                Txt("Installed", 11f, color = Color.Black, weight = Bold)
            }
            Spacer(Modifier.weight(1f))
            Txt(niceDate(e.date), 13f, color = C.sub)
        }
        if (e.title.isNotEmpty()) Txt(e.title, 14f, Modifier.padding(top = 3.dp), color = C.sub, lines = 2)
        listOf("New" to e.new, "Better" to e.better, "Fixed" to e.fixed).filter { it.second.isNotEmpty() }.forEach { (label, items) ->
            Txt(label, 12.5f, Modifier.padding(top = 12.dp, bottom = 2.dp), color = C.sub, weight = Bold)
            items.forEach { line ->
                Row(Modifier.padding(top = 5.dp)) {
                    Box(Modifier.padding(top = 7.dp).size(5.dp).clip(CircleShape).background(C.green))
                    Txt(line, 14.5f, Modifier.padding(start = 10.dp), lines = 3)
                }
            }
        }
    }
}

/** "2026-11-29" as "29 November 2026". */
private fun niceDate(iso: String): String = runCatching {
    java.time.LocalDate.parse(iso).format(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.ENGLISH))
}.getOrDefault(iso)

private const val MIX_SYNC = "Your Daily Mixes as playlists on your server, the same in every app you use. New every day."

/** Ours, not Spotify's: tools for trying things out. */
@Composable
private fun DeveloperPage() {
    val scope = rememberCoroutineScope()
    Group("Start")
    SettingRow("Show the onboarding again", "The welcome pages from the first start. Your settings stay as they are.", onClick = { Onboarding.again() })
    Group("Mixes")
    val last = when {
        MixSync.last == 0L -> "Not saved yet."
        System.currentTimeMillis() - MixSync.last < 60_000L -> "Saved just now."
        else -> "Last saved " + android.text.format.DateUtils.getRelativeTimeSpanString(MixSync.last, System.currentTimeMillis(), 60_000L) + "."
    }
    SettingRow(
        if (MixSync.busy) "Making mixes" else "Make mixes again now",
        (if (Prefs.mixSync) "Works out today's Daily Mixes again and saves them to Navidrome. " else "Saving mixes to Navidrome is off (Account). ") + last,
        dim = !Prefs.mixSync || !Navidrome.connected,
        onClick = { MixSync.soon(again = true) },
    )
    if (MixSync.log.isNotEmpty()) Column(Modifier.padding(start = 16.8.dp, end = 16.8.dp, bottom = 8.dp)) {
        MixSync.log.take(8).forEach { Txt(it, 12.5f, Modifier.padding(vertical = 2.dp), color = C.sub, lines = 2) }
    }
    Group("Navidrome")
    SettingRow(
        "Clear the Navidrome cache", "Forgets the saved copy of your library on this phone and reads it again from the server.",
        dim = !Navidrome.connected,
        onClick = { if (Navidrome.connected && !Navidrome.loading) scope.launch { Navidrome.forgetCache(); Navidrome.refresh() } else Toast.show("Log in to Navidrome first") },
    )
    Group("App")
    ValueRow("Version", BuildInfo.version)
    ValueRow("Albums", "${Lib.albums.size} (${Lib.local.size} on this phone)")
    ValueRow("Navidrome playlists", "${Navidrome.playlists.size}, of which ${Navidrome.playlists.count(MixSync::isMix)} mixes")
}

@Composable
private fun ValueRow(title: String, value: String) {
    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.8.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(title, 16f, Modifier.weight(1f))
        Txt(value, 13f, color = C.sub)
    }
}

/** Spotify's line between groups on a settings page. */
@Composable
private fun Line() = Box(Modifier.padding(top = 12.dp).fillMaxWidth().height(1.dp).background(Color(0xFF2A2A2A)))

/** Spotify's small note with an (i) in front. */
@Composable
private fun Info(text: String) {
    Row(Modifier.padding(start = 16.8.dp, end = 16.8.dp, top = 7.dp, bottom = 4.dp)) {
        Icon(G.SetAbout, 12.5.dp, C.text, Modifier.padding(top = 1.5.dp))
        Txt(text, 12.5f, Modifier.padding(start = 6.dp), lines = 3)
    }
}

/** One choice in Spotify's lists: the name, a grey line under it, and the round mark at the right. */
@Composable
private fun RadioRow(title: String, sub: String?, on: Boolean, onClick: () -> Unit) {
    // 56 dp from one choice to the next with a single grey line, as Spotify's.
    Row(Modifier.fillMaxWidth().press(0.98f, onClick).padding(start = 16.8.dp, end = 17.dp, top = 8.5.dp, bottom = 8.5.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Txt(title, 12.5f)
            if (sub != null) Txt(sub, 12.5f, Modifier.padding(top = 4.dp), color = C.sub, lines = 3)
        }
        Spacer(Modifier.width(16.dp))
        Radio(on)
    }
}

/** Spotify's radio mark: a grey ring of 19 dp, or a green ring with a green dot in it. */
@Composable
private fun Radio(on: Boolean) {
    val ring by animateColorAsState(if (on) C.green else Color(0xFF7C7C7C), tween(150), label = "radio")
    Canvas(Modifier.size(19.dp)) {
        val w = 1.6.dp.toPx()
        drawCircle(ring, radius = size.minDimension / 2 - w / 2, style = Stroke(w))
        if (on) drawCircle(C.green, radius = 5.dp.toPx(), center = Offset(size.width / 2, size.height / 2))
    }
}

/**
 * Your own typeface: import a zip as the browser saved it, a folder, or loose font files (Spotify Mix, say); a link to
 * where Mark gets Mix; and back to the default. It shows at once, without a restart.
 */
@Composable
private fun FontSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun run(block: suspend () -> String) { busy = true; scope.launch { val said = block(); busy = false; Toast.show(said) } }
    val files = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) run { OwnFont.import(context, uris) }
    }
    val folder = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) run { OwnFont.import(context, listOf(uri), tree = true) }
    }
    Group("Display preferences")
    SettingRow("Font", when {
        busy -> "Reading the font"
        OwnFont.family != null -> "${OwnFont.name}, ${OwnFont.styles} styles"
        else -> "Default (Figtree)"
    })
    SettingRow("Import font…", "A zip as you downloaded it, or .ttf, .otf and .woff files.", onClick = { if (!busy) files.launch(arrayOf("*/*")) })
    SettingRow("Import a folder…", "A folder with the font files, also in folders inside it.", onClick = { if (!busy) folder.launch(null) })
    SettingRow("Get the font", "Opens the Spotify Mix page in your browser.", onClick = {
        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(OwnFont.GET))) }
    })
    if (OwnFont.family != null) SettingRow("Use default", "Back to Figtree.", onClick = { OwnFont.reset(); Toast.show("Back to the default font") })
    SettingRow("Reduce animations", "Disables animations that play by themselves and can be distracting: the moving bars, the sliding lyric line and gliding lyrics.", toggle = Prefs.reduce) { Prefs.changeReduce(!Prefs.reduce) }
}

/** One setting that search can find: its name, the grey line, the page and the group on it, and other words for it. */
private class Found(val title: String, val sub: String, val section: Section?, val group: String = "", val words: String = "")

/** Everything in Settings that search finds (Spotify's settings search). */
private val INDEX = listOf(
    Found("Account", "", null, words = "profile name navidrome"),
    Found("Name", "Used in Made for you and on your playlists.", Section.Account, "Profile", "your name"),
    Found("Navidrome server", "Log in or out, and see if it's connected.", Section.Account, "Navidrome", "login log in server subsonic"),
    Found("Read the library again", "Picks up what was added to the server.", Section.Account, "Navidrome", "refresh sync reload"),
    Found("Show in your library", "Server music in Your Library, or only in playlists and search.", Section.Account, "Navidrome", "library albums"),
    Found("Save mixes to Navidrome", MIX_SYNC, Section.Account, "Navidrome", "daily mix mixes playlists sync"),
    Found("Developer options", "", null, words = "developer debug onboarding welcome mixes cache"),
    Found("Show the onboarding again", "The welcome pages from the first start.", Section.Developer, "Start", "welcome setup first start"),
    Found("Make mixes again now", "Works out today's Daily Mixes again and saves them to Navidrome.", Section.Developer, "Mixes", "daily mix regenerate sync"),
    Found("Clear the Navidrome cache", "Forgets the saved copy of your library and reads it again.", Section.Developer, "Navidrome", "cache reload"),
    Found("Likes as stars", "Your likes are stars on the server, and its stars show in Liked Songs.", Section.Account, "Navidrome", "favourites favorites liked heart"),
    Found("Log out", "Forgets the server and your login on this phone.", Section.Account, "Navidrome", "sign out logout"),
    Found("Spotify songs in Search", "Songs that aren't in your library play between your own.", Section.Account, "Spotify", "spotify beta search cloud"),
    Found("Log in with Spotify", "Spotify's login, with the Client ID of your own Spotify app.", Section.Account, "Spotify", "spotify login log in client id account"),
    Found("Spotify app", "Plays Spotify songs on this phone (Premium).", Section.Account, "Spotify", "spotify app remote play premium connect"),
    Found("Content and display", "", null),
    Found("Font", "Import your own font, such as Spotify Mix, or use the default.", Section.Content, "Display preferences", "typeface letter mix figtree import"),
    Found("Reduce animations", "Disables animations that play by themselves and can be distracting.", Section.Content, "Display preferences", "animation motion moving bars"),
    Found("Privacy and social", "", null),
    Found("Private session", "Temporarily hides what you open and play. Ends after 6 hours.", Section.Privacy, "Listening visibility", "privacy recents history"),
    Found("Playback", "", null),
    Found("Autoplay", "Similar songs will play when what you're listening to ends.", Section.Playback, "Listening controls", "radio continue endless"),
    Found("Mono audio", "Left and right speakers play the same audio.", Section.Playback, "Listening controls", "mono stereo hearing"),
    Found("Shuffle", "Pick your preferred Shuffle style: Fewer repeats or Standard.", Section.Playback, "Listening controls", "shuffle random fewer repeats standard"),
    Found("Volume normalisation", "Sets the same loudness level for all songs.", Section.Playback, "Volume controls", "loudness volume level replaygain normalize normalization"),
    Found("Volume level", "Quiet, Normal or Loud, for your environment.", Section.Playback, "Volume controls", "quiet normal loud loudness"),
    Found("Equalizer", "Adjust different frequencies to enhance your audio experience.", Section.Playback, "Volume controls", "eq bass treble sound"),
    Found("Lyrics under the cover", "Shows the line being sung under the cover in the player.", Section.Playback, "Lyrics", "lyrics line"),
    Found("Look up lyrics online", "Asks LRCLIB for lyrics that aren't in the file or on your server.", Section.Playback, "Lyrics", "lyrics lrclib internet"),
    Found("Apps and devices", "", null),
    Found("Local audio files", "Shows the music on this phone in Your Library.", Section.Apps, "Device management", "phone local music files storage"),
    Found("Sonos", "Speakers found on your network.", Section.Apps, "Speakers", "speaker speakers connect"),
    Found("Add a speaker by address", "For a network where speakers can't be found by themselves.", Section.Apps, "Speakers", "sonos ip address"),
    Found("PixelPlayer as remote player", "A paired phone with PixelPlayer shows up in Connect.", Section.Apps, "Phones", "bluetooth remote phone xperia connect"),
    Found("Data-saving and offline", "", null),
    Found("Data Saver mode", "Plays server music at Low quality to save data.", Section.Data, "Data Saver mode", "data saver mobile cellular"),
    Found("Offline mode", "Only the music on this phone: nothing from Navidrome and nothing looked up online.", Section.Data, "Offline", "offline internet"),
    Found("Storage breakdown", "How much space other apps, SpotCopy's cache and free space take.", Section.Data, "Storage", "storage space"),
    Found("Clear cache", "Free up space by clearing covers and lyrics saved for faster loading.", Section.Data, "Storage", "cache storage space"),
    Found("Media quality", "", null),
    Found("Wi-Fi streaming quality", "Choose the quality of your streaming when you're connected to Wi-Fi.", Section.Quality, "Audio streaming quality", "bitrate kbps wifi lossless original sound"),
    Found("Cellular streaming quality", "Choose the quality of your streaming when you're using mobile data.", Section.Quality, "Audio streaming quality", "bitrate kbps mobile data cellular lossless original"),
    Found("Updates and what's new", "", null),
    Found("Look for updates", "When you open SpotCopy, at most every six hours.", Section.Updates, "Updates", "update automatic new version github"),
    Found("Check for updates", "Looks for a new version of SpotCopy now.", Section.Updates, "Updates", "update new version install download"),
    Found("What's new", "What changed in each version.", Section.Updates, "What's new", "changelog changes release notes new"),
    Found("About and support", "", null),
    Found("Version", "The version of SpotCopy on this phone.", Section.About, words = "about update"),
    Found("Third-party licences", "The open source parts SpotCopy is made with.", Section.About, words = "licenses open source"),
)

private fun plain(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")

/** [text] with every word of the search in green, as Spotify marks what matched. */
private fun marked(text: String, words: List<String>) = androidx.compose.ui.text.buildAnnotatedString {
    append(text)
    val low = plain(text)
    for (w in words) {
        var at = low.indexOf(w)
        while (at >= 0 && w.isNotEmpty()) {
            addStyle(androidx.compose.ui.text.SpanStyle(color = C.green), at, (at + w.length).coerceAtMost(text.length))
            at = low.indexOf(w, at + w.length)
        }
    }
}

/**
 * Spotify's settings search (measured on the Oppo): "Search for a setting" in the top bar with the keyboard up, "What are
 * you looking for?" while empty, then every setting whose name, explanation or other words hold all the words you
 * typed, the words in green, with the page and group under it. A tap opens that page.
 */
@Composable
fun SettingsSearch(onBack: () -> Unit, open: (Section?) -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var query by remember { mutableStateOf("") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { focus.requestFocus() }
    val words = plain(query).split(' ').filter { it.isNotBlank() }
    val found = if (words.isEmpty()) emptyList() else INDEX.filter { f ->
        val all = plain(f.title + " " + f.sub + " " + f.words + " " + (f.section?.title ?: "") + " " + f.group)
        words.all { it in all }
    }.sortedByDescending { f -> words.count { it in plain(f.title) } }
    Column(Modifier.fillMaxSize().background(C.bg)) {
        Box(Modifier.fillMaxWidth().background(Color(0xFF282828)).padding(top = top).height(55.6.dp)) {
            Box(Modifier.align(Alignment.CenterStart).padding(start = 7.dp).size(44.dp).label("Back").press(0.9f, onBack), contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
            androidx.compose.foundation.text.BasicTextField(
                query, { query = it },
                Modifier.align(Alignment.CenterStart).padding(start = 53.3.dp, end = 56.dp).fillMaxWidth().focusRequester(focus),
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = androidx.compose.ui.unit.TextUnit(16f, androidx.compose.ui.unit.TextUnitType.Sp), fontFamily = Sans, textGeometricTransform = narrow),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(C.green),
                decorationBox = { field -> Box { if (query.isEmpty()) Txt("Search for a setting", 16f, color = C.sub); field() } },
            )
            if (query.isNotEmpty()) Box(Modifier.align(Alignment.CenterEnd).padding(end = 6.dp).size(44.dp).label("Clear").press(0.9f) { query = "" }, contentAlignment = Alignment.Center) {
                Icon(G.Close, 11.dp, back = Color(0xFF282828))
            }
        }
        if (words.isEmpty()) Column(Modifier.fillMaxWidth().padding(top = 61.dp, start = 40.dp, end = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt("What are you looking for?", 15f, weight = Bold, align = TextAlign.Center)
            Txt("Search for a specific setting or use a few keywords.", 15f, Modifier.padding(top = 3.dp), lines = 3, align = TextAlign.Center)
        } else if (found.isEmpty()) Column(Modifier.fillMaxWidth().padding(top = 61.dp, start = 40.dp, end = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt("Couldn't find \"$query\"", 15f, weight = Bold, align = TextAlign.Center, lines = 2)
            Txt("Try other words, or fewer.", 15f, Modifier.padding(top = 3.dp), align = TextAlign.Center)
        } else androidx.compose.foundation.lazy.LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 8.1.dp, bottom = 200.dp)) {
            items(found.size) { i ->
                val f = found[i]
                Column(Modifier.fillMaxWidth().press(0.98f) { open(f.section ?: Section.entries.firstOrNull { it.title == f.title }) }.padding(horizontal = 16.8.dp, vertical = 8.dp)) {
                    androidx.compose.material3.Text(marked(f.title, words), color = Color.White, fontSize = androidx.compose.ui.unit.TextUnit(16f, androidx.compose.ui.unit.TextUnitType.Sp), fontFamily = Sans, style = androidx.compose.ui.text.TextStyle(textGeometricTransform = narrow))
                    if (f.sub.isNotEmpty()) androidx.compose.material3.Text(
                        marked(f.sub, words), Modifier.padding(top = 4.5.dp), color = C.sub, maxLines = 3,
                        fontSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp), fontFamily = Sans, style = androidx.compose.ui.text.TextStyle(textGeometricTransform = narrow),
                    )
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val s = f.section
                        if (s == null) { Icon(G.Gear, 11.dp, C.sub); Txt("Settings", 10.8f, Modifier.padding(start = 6.dp), color = C.sub) }
                        else {
                            Icon(s.icon, 11.dp, C.sub)
                            Txt(s.title, 10.8f, Modifier.padding(start = 6.dp), color = C.sub)
                            // Spotify's thin arrow between page and group: 7.6 dp, from the top of the capitals to the baseline.
                            if (f.group.isNotEmpty() && f.group != s.title) {
                                Icon(G.Chevron, 8.4.dp, C.sub, Modifier.padding(start = 4.2.dp, end = 3.8.dp).offset(y = (-1.2).dp))
                                Txt(f.group, 10.8f, color = C.sub)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A group's title on a settings page: 20 sp bold, 16.8 dp in (measured). */
@Composable
private fun Group(title: String) = Txt(title, 20f, Modifier.padding(start = 16.8.dp, top = 24.dp, bottom = 8.dp), weight = Bold)

/** A row: the name, a grey explanation, and a switch when it has one. [dim] when it can't be used now (a tap says why). */
@Composable
private fun SettingRow(title: String, sub: String? = null, toggle: Boolean? = null, dim: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.press(0.98f, onClick) else Modifier).graphicsLayer { alpha = if (dim) 0.4f else 1f }
            .padding(start = 16.8.dp, end = 16.8.dp, top = 10.dp, bottom = 12.dp),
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
