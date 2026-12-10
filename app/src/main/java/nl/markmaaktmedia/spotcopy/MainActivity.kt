package nl.markmaaktmedia.spotcopy

import kotlinx.coroutines.flow.first
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val audio = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    private var access by mutableStateOf(false)
    /** A screen asked for while the app was already open (tests and screenshots). */
    private var request by mutableStateOf<String?>(null)
    private var scan: Job? = null

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = granted()
        if (access) rescan()
    }

    // When music is added to or removed from the phone, read it again (a moment later, as files come in bursts).
    private val changes = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (access) rescan(delayMs = 1500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        fastestScreen()
        access = granted()
        if (access && !Lib.scanned) rescan()
        Navidrome.restore(lifecycleScope)
        Onboarding.init(usedBefore = access || Store.flag("asked", false) || Navidrome.connected || Store.name.isNotBlank())
        openOnboarding(intent)
        contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, changes)
        // A screen to open straight away, for tests and screenshots: home, search, find, library, settings, login,
        // album:<id>, artist:<name>, playlist:<id>, mix:<n>, player, queue, lyrics, devices, create, onboarding:<page>,
        // settings:<section> (a page by its name, such as updates).
        val start = intent.getStringExtra("screen") ?: "home"
        InsetsGate.top = -1
        setContent { InsetsReady { App(start, Starts(!access, ::allow) { }, request) { request = null } } }
        // The logo Android shows on opening stays until the app knows where the status bar and the camera cutout are, so
        // its first frame is already in place instead of jumping down a moment later (Mark, 2026-12-01). Never longer
        // than a moment.
        val content = findViewById<android.view.View>(android.R.id.content)
        val opened = android.os.SystemClock.uptimeMillis()
        content.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                // Ready once the status bar's height the layout used (told by InsetsReady) is the window's.
                val window = content.rootWindowInsets?.let { androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(it, content) }
                val platform = window?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())?.top
                val go = (platform != null && InsetsGate.top == platform) || android.os.SystemClock.uptimeMillis() - opened > 800
                if (go) content.viewTreeObserver.removeOnPreDrawListener(this)
                return go
            }
        })
        // A skipped frame may not be asked for again by itself: after the moment, ask for one.
        content.postDelayed({ content.invalidate(); content.requestLayout() }, 850)
    }

    /**
     * Spotify draws at 120 Hz on the Oppo (its queue measured 8.3 ms a frame); without asking, ColorOS gives an app 90 Hz.
     * So ask for the fastest mode up to 120 Hz at the screen's current size, as Spotify gets.
     */
    private fun fastestScreen() {
        val screen = (if (android.os.Build.VERSION.SDK_INT >= 30) display else null) ?: @Suppress("DEPRECATION") windowManager.defaultDisplay
        val now = screen.mode
        screen.supportedModes
            .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight && it.refreshRate <= 121f }
            .maxByOrNull { it.refreshRate }
            ?.let { best -> window.attributes = window.attributes.also { it.preferredDisplayModeId = best.modeId } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        request = intent.getStringExtra("screen")
        openOnboarding(intent)
    }

    /** For tests and screenshots: "onboarding" or "onboarding:<page>" (welcome, music, server, login, mixes) shows that page. */
    private fun openOnboarding(intent: Intent) {
        // For screenshots in a debug build: "spin" puts Connect's spinner on a room (by its name) for 20 s, telling the speaker nothing.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            intent.getStringExtra("spin")?.let { n -> Sonos.speakers.firstOrNull { it.name == n }?.let { Sonos.expect(it.uuid, true) } }
            // "sonoshost": only that speaker's household (the pretend speakers on the computer), so tests never reach real ones.
            intent.getStringExtra("sonoshost")?.let { Sonos.onlyHost = it; Sonos.discover() }
            // "jamhost": a Jam at that address (tools/fake_jam.py host) shows in Connect as if found on the Wi-Fi, which an
            // emulator can't see; "jamwho" is its host's name. "jamdevice": an app to invite (fake_jam.py device).
            intent.getStringExtra("jamhost")?.let { a -> val who = intent.getStringExtra("jamwho") ?: "Mark"
                Jam.nearby = Jam.nearby.filter { it.key != "debug-jam" } + Jam.Nearby("debug-jam", who, "$who's Mac", "spotcopy-mac", a, "debug") }
            intent.getStringExtra("jamdevice")?.let { a -> val who = intent.getStringExtra("jamwho") ?: "Sam"
                Jam.nearby = Jam.nearby.filter { it.key != "debug-device" } + Jam.Nearby("debug-device", who, "$who's Pixel", "spotcopy-android", a, null) }
            // "sonoskeep" or "sonosplay": Keep playing this, or your own music, on that pretend room (by its name) once it is
            // found. Only with "sonoshost", so it never reaches a real speaker.
            listOf("sonoskeep", "sonosplay").forEach { k ->
                intent.getStringExtra(k)?.let { name ->
                    lifecycleScope.launch {
                        repeat(40) {
                            val room = Sonos.speakers.firstOrNull { it.name == name }
                            if (room != null && Sonos.onlyHost != null && !Sonos.searching) {
                                if (k == "sonoskeep") Sonos.keepPlaying(room) else Sonos.playOnly(room)
                                return@launch
                            }
                            kotlinx.coroutines.delay(500)
                        }
                    }
                }
            }
            // Chords for screenshots: "chords" = sample or tint (the made-up sheet of Night Signal, chords green or in the
            // words' colour), "playtitle" plays a song of this phone by its title, "chordsat" shows the chords at that
            // millisecond, "chordpaste" opens Add chords with a made-up page from Ultimate Guitar.
            intent.getStringExtra("chords")?.let { Chords.sample = true; Chords.allGreen = it == "green"; Chords.on = it != "off" }
            // "chordimportdir": imports every file in that folder (one the app may read, such as its own files folder).
            intent.getStringExtra("chordimportdir")?.let { dir ->
                Chords.import(java.io.File(dir).listFiles().orEmpty().sortedBy { it.name }.map { f -> f.name to { runCatching { f.readText() }.getOrNull() } })
            }
            // "chordhistory": opens Chord history for the song that plays.
            if (intent.getStringExtra("chordhistory") != null) Now.item?.let { Chords.history = it }
            // "chordcard": opens that chord's card, as a tap on it does.
            intent.getStringExtra("chordcard")?.let { Chords.card = it }
            intent.getStringExtra("chordsat")?.toLongOrNull()?.let { Chords.at = it }
            intent.getStringExtra("playtitle")?.let { title ->
                lifecycleScope.launch {
                    repeat(40) {
                        val album = Lib.local.firstOrNull { a -> a.tracks.any { it.title == title } }
                        if (album != null) {
                            Now.play(Lib.open(Ref.AlbumOf(album.id)), album.tracks.indexOfFirst { it.title == title })
                            kotlinx.coroutines.delay(1500)
                            Chords.at?.let { Now.seekMs(it) }
                            if (Now.playing) Now.toggle()
                            return@launch
                        }
                        kotlinx.coroutines.delay(500)
                    }
                }
            }
            if (intent.getStringExtra("chordpaste") != null) lifecycleScope.launch {
                kotlinx.coroutines.delay(2500)
                Now.item?.let { Chords.pasteText = Chords.PASTED; Chords.adding = it }
            }
            // Spotify on the emulator: "spotifybase" a pretend Spotify on the computer (tools/fake_spotify.py, "" to stop),
            // "spotifyfake" on or missing for a pretend Spotify app (off to stop), "spotifyfakecmd" pause, resume, next, lag
            // or lost as if done in that app, "spotifymix" a search whose Spotify songs play between songs of this phone.
            intent.getStringExtra("spotifybase")?.let { Spotify.testBase = it }
            intent.getStringExtra("spotifyfake")?.let { SpotifyPhone.fake = it.takeIf { v -> v != "off" } }
            intent.getStringExtra("spotifyfakecmd")?.let { FakeEngine.last?.outside(it) }
            // "spotifymix" with "only:" in front plays the Spotify songs alone, one after another.
            intent.getStringExtra("spotifymix")?.let { asked ->
                val term = asked.removePrefix("only:")
                Spotify.search(term)
                lifecycleScope.launch {
                    repeat(40) {
                        val found = Spotify.results(term)
                        val own = Lib.local.flatMap { Lib.items(it) }
                        if (found.isNotEmpty() && own.isNotEmpty()) {
                            val mix = if (asked.startsWith("only:")) found else own.take(found.size + 1).flatMapIndexed { i, o -> listOfNotNull(o, found.getOrNull(i)) }
                            Now.play(Collection(Ref.Search(term), Kind.Playlist, "Mix", "", "", Art.Blank, 0, mix), 0)
                            return@launch
                        }
                        kotlinx.coroutines.delay(500)
                    }
                }
            }
            // "update": preview (a pretend 9.9.9 that runs through every step without downloading), fail or clear.
            when (intent.getStringExtra("update")) {
                "preview" -> nl.markmaaktmedia.markupdate.MarkUpdate.get().showPreview()
                "fail" -> nl.markmaaktmedia.markupdate.MarkUpdate.get().showFailurePreview("No connection with GitHub")
                "clear" -> nl.markmaaktmedia.markupdate.MarkUpdate.get().reset()
            }
        }
        val s = intent.getStringExtra("screen") ?: return
        if (!s.startsWith("onboarding")) return
        val name = s.substringAfter(":", "welcome")
        Onboarding.show(Onboarding.Page.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: Onboarding.Page.Welcome)
    }

    private val debug get() = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

    override fun onStart() {
        super.onStart()
        Now.connect(this)
        Navidrome.wake()
        // Open, the app can be found for Jams and invited to one (a Jam you host keeps listening in the background).
        JamHost.listen(true, intent.getStringExtra("jamport")?.toIntOrNull()?.takeIf { debug } ?: 7766)
    }

    override fun onResume() {
        super.onResume()
        // New versions: at most every six hours on opening; back from "install unknown apps" the download goes on, and an
        // install that waited for the app to come forward asks now.
        nl.markmaaktmedia.markupdate.MarkUpdate.get().run { resume(); resumeConfirmation(); checkIfDueAsync() }
        // The chords folder read again on coming back: sheets that arrived meanwhile (Syncthing) show up in Songs with chords.
        Chords.reload()
        // Listens kept while there was no connection go to the server now.
        Scrobbles.send()
        val now = granted()
        if (now && !access) rescan()
        access = now
        // The Spotify app's first-time permission screen opens over this screen, only while it is in front.
        SpotifyPhone.front = java.lang.ref.WeakReference(this)
        Spotify.loginAbandoned()
    }

    override fun onPause() {
        SpotifyPhone.front = null
        super.onPause()
    }

    override fun onStop() {
        // While a speaker plays, the queue must keep moving with the screen off, so the link to the player stays.
        // A Jam you host keeps its queue moving too, for the guests.
        if (Sonos.active == null && Remote.active == null && !Sleep.on && !JamHost.on) Now.disconnect()
        JamHost.listen(false)
        super.onStop()
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(changes)
        super.onDestroy()
    }

    private fun granted() = ContextCompat.checkSelfPermission(this, audio) == PackageManager.PERMISSION_GRANTED

    /** Ask for the music (and the notification); after a "don't ask again", Android's own app page is the only way. */
    private fun allow() {
        val wanted = buildList { add(audio); if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS) }
        if (Store.flag("asked", false) && !shouldShowRequestPermissionRationale(audio)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else {
            Store.setFlag("asked", true)
            ask.launch(wanted.toTypedArray())
        }
    }

    private fun rescan(delayMs: Long = 0) {
        scan?.cancel()
        scan = lifecycleScope.launch {
            delay(delayMs)
            Lib.scan(this@MainActivity)
            Now.sync()
            Now.restore()
        }
    }
}

/** A layer on top of a tab: a page, searching, settings or the Navidrome login. */
sealed interface Dest {
    data class Page(val ref: Ref) : Dest
    data object Find : Dest
    data object Settings : Dest
    data class SettingsPage(val section: Section) : Dest
    data object SettingsSearch : Dest
    data object Login : Dest
    data object Recents : Dest
    data object Stats : Dest
    data object Account : Dest
    data object SpotifySetup : Dest
}

private fun startDest(start: String): Dest? {
    val (kind, arg) = start.substringBefore(":") to start.substringAfter(":", "")
    return when (kind) {
        "album" -> Dest.Page(Ref.AlbumOf(arg))
        "artist" -> Dest.Page(Ref.Artist(arg))
        "playlist" -> Dest.Page(Ref.Playlist(arg))
        "mix" -> Dest.Page(Ref.Mix(arg.toIntOrNull() ?: 1))
        "liked" -> Dest.Page(Ref.Liked)
        "find" -> Dest.Find
        "settings" -> Section.entries.firstOrNull { it.name.equals(arg, ignoreCase = true) }?.let { Dest.SettingsPage(it) } ?: Dest.Settings
        "login" -> Dest.Login
        "recents" -> Dest.Recents
        "stats" -> Dest.Stats
        "account" -> Dest.Account
        "spotifysetup" -> Dest.SpotifySetup
        else -> null
    }
}

/** What the page area shows: a tab, and how deep into it. */
private data class Screen(val tab: Int, val depth: Int, val dest: Dest?)

/** The status bar's height (px) the app's layout uses now; the opening logo stays until it is the window's (see onCreate). */
object InsetsGate {
    @Volatile var top = -1
}

/**
 * Tells [InsetsGate] once the insets the layout uses (the status bar with the camera cutout) are the window's: the very
 * first frame comes before them, and everything then jumped down a moment later (Mark, 2026-12-01).
 */
@Composable
private fun InsetsReady(content: @Composable () -> Unit) {
    val top = WindowInsets.statusBars.getTop(androidx.compose.ui.platform.LocalDensity.current)
    androidx.compose.runtime.SideEffect { InsetsGate.top = top }
    content()
}

@Composable
fun App(start: String, starts: Starts, request: String? = null, handled: () -> Unit = {}) {
    var tab by remember { mutableIntStateOf(when (start) { "search", "find" -> 1; "library" -> 2; else -> 0 }) }
    // Every tab keeps its own pages, as on Spotify: switch tabs and come back to where you were.
    val stacks = remember { mutableStateListOf<List<Dest>>(emptyList(), emptyList(), emptyList()).also { s -> startDest(start)?.let { s[tab] = listOf(it) } } }
    // The player as a sheet over everything: 0 is down (only the mini player shows), 1 is fully up. It follows the finger.
    val scope = rememberCoroutineScope()
    val sheetUp = remember { Animatable(if (start in listOf("player", "devices", "queue", "lyrics")) 1f else 0f) }
    var height by remember { mutableFloatStateOf(2400f) }
    val player = sheetUp.targetValue > 0.5f
    fun openPlayer() { scope.launch { sheetUp.animateTo(1f, Motion.up) } }
    fun closePlayer() { scope.launch { sheetUp.animateTo(0f, Motion.down) } }
    var pullFromOpen by remember { mutableStateOf<Boolean?>(null) }
    // Where the finger has the sheet, kept here at once: the snaps run later and would otherwise read an old value.
    val held = remember { floatArrayOf(0f) }
    fun pull(dy: Float) {
        if (pullFromOpen == null) { pullFromOpen = sheetUp.value > 0.5f; held[0] = sheetUp.value }
        held[0] = (held[0] - dy / height).coerceIn(0f, 1f)
        val to = held[0]
        scope.launch { sheetUp.snapTo(to) }
    }
    // A quarter of the way, or a flick, is enough to go; less and it springs back.
    fun release(velocity: Float) {
        val fromOpen = pullFromOpen ?: (sheetUp.value > 0.5f)
        pullFromOpen = null
        val go = if (fromOpen) sheetUp.value < 0.75f || velocity > 900f else sheetUp.value > 0.25f || velocity < -900f
        if (go == fromOpen) closePlayer() else openPlayer()
    }
    remember { if (start == "devices") Connect.open = true }
    var devices by Connect::open
    var create by remember { mutableStateOf(start == "create") }
    var queue by remember { mutableStateOf(start == "queue") }
    var lyrics by remember { mutableStateOf(start == "lyrics") }
    var query by rememberSaveable { mutableStateOf("") }
    var drawer by remember { mutableStateOf(start == "profile") }
    val menu = Menus.open
    var lastMenu by remember { mutableStateOf<Menu?>(null) }
    if (menu != null) lastMenu = menu
    val ask = Ask.open
    var lastAsk by remember { mutableStateOf<Ask.Kind?>(null) }
    if (ask != null) lastAsk = ask
    // A room's sheet comes from Connect and goes back there however it is closed (back, the arrow, a tap beside it).
    var fromRoom by remember { mutableStateOf(false) }
    LaunchedEffect(ask) {
        if (ask is Ask.Kind.Room) fromRoom = true
        else if (fromRoom) { fromRoom = false; if (ask == null && !Connect.open) { Connect.keepPlace = true; Connect.open = true } }
    }
    val stack = stacks[tab]
    val sheet = menu != null || create || ask != null

    fun back() {
        when {
            ask != null -> Ask.open = null
            drawer -> drawer = false
            menu != null -> Menus.open = null
            devices -> devices = false
            create -> create = false
            lyrics -> lyrics = false
            queue -> queue = false
            player -> closePlayer()
            stacks[tab].isNotEmpty() -> stacks[tab] = stacks[tab].dropLast(1)
            tab == 2 && LibSearch.on -> LibSearch.close()
            else -> tab = 0
        }
    }
    // Tapping a tab: another tab opens; the one you are on goes back to its start first, then scrolls to the top.
    fun onTab(t: Int) {
        when {
            // Back to Search with only the search open: a new, empty search with the keyboard up (Spotify).
            t != tab -> { if (t == 1 && stacks[1].lastOrNull() == Dest.Find) query = ""; tab = t }
            stacks[tab].isNotEmpty() -> stacks[tab] = emptyList()
            t == 2 && LibSearch.on -> LibSearch.close()
            else -> TabTaps.tap(t)
        }
    }
    // Back closes the top layer first: a sheet, Connect, lyrics, the queue, the player, a page, then the tab goes back to Home.
    BackHandler(enabled = drawer || sheet || devices || lyrics || queue || player || stack.isNotEmpty() || tab != 0) { back() }

    // First start: ask what to call you, once, so mixes and lists carry your name.
    LaunchedEffect(Unit) {
        if (Onboarding.page == null && Store.name.isBlank() && !Store.flag("askedName", false)) { Store.setFlag("askedName", true); delay(600); Ask.open = Ask.Kind.Name }
    }

    // The position line follows the player a few times a second while something plays.
    LaunchedEffect(Now.playing) {
        while (true) {
            Now.tick()
            delay(if (Now.playing) 250 else 1000)
        }
    }

    val push: (Dest) -> Unit = { stacks[tab] = stacks[tab] + it }
    LaunchedEffect(request) {
        val r = request ?: return@LaunchedEffect
        when (r) {
            "player" -> openPlayer()
            "queue" -> { openPlayer(); queue = true }
            "lyrics" -> { openPlayer(); LyricsOpen.ready = false; lyrics = true }
            "devices" -> devices = true
            "home", "search", "library" -> { tab = listOf("home", "search", "library").indexOf(r); stacks[tab] = emptyList() }
            else -> startDest(r)?.let { closePlayer(); push(it) }
        }
        handled()
    }
    // What you open moves to the front of Home and Your Library, but only once the page covers them: otherwise the
    // tiles swap places under the finger while the page fades in (Mix 1 turned into Mix 2).
    val open: (Ref) -> Unit = { ref -> closePlayer(); queue = false; lyrics = false; push(Dest.Page(ref)); scope.launch { delay(700); Store.opened(ref) } }
    // "Playing from search" leads back to the search, with the term it played from.
    val openOrSearch: (Ref) -> Unit = { ref -> if (ref is Ref.Search) { closePlayer(); queue = false; lyrics = false; query = ref.query; tab = 1; stacks[1] = listOf(Dest.Find) } else open(ref) }
    val withLogin = starts.copy(connect = { push(Dest.Login) })
    val profile = { drawer = true }
    val homeList = rememberLazyListState()
    val searchList = rememberLazyListState()
    val libraryList = rememberLazyListState()

    // Spotify's player stays upright; the rest follows the phone, with a rail on the left when it lies on its side.
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    val upright = sheetUp.targetValue > 0f || queue || lyrics
    LaunchedEffect(upright) {
        activity?.requestedOrientation = if (upright) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalWide provides wide) {
    // On its side the camera hole sits left or right; Spotify keeps its rail and pages clear of it.
    val cutout = if (wide) Modifier.windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.displayCutout.only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal)) else Modifier
    Box(Modifier.fillMaxSize().background(C.bg).then(cutout).onSizeChanged { height = it.height.toFloat() }) {
        AnimatedContent(
            targetState = Screen(tab, stack.size, stack.lastOrNull()),
            modifier = Modifier.padding(start = if (wide) RailWidth else 0.dp),
            transitionSpec = {
                when {
                    targetState.tab != initialState.tab -> fadeIn(Motion.fadeIn) togetherWith fadeOut(Motion.fadeOut)
                    targetState.depth > initialState.depth ->
                        (slideInHorizontally(Motion.enter) { it / 4 } + fadeIn(Motion.fadeIn)) togetherWith fadeOut(Motion.fadeOut)
                    else -> ContentTransform(
                        fadeIn(Motion.fadeIn),
                        slideOutHorizontally(Motion.exit) { it / 4 } + fadeOut(Motion.fadeOut),
                        targetContentZIndex = -1f,
                    )
                }
            },
            label = "page",
        ) { s ->
            Box(Modifier.fillMaxSize().background(C.bg)) {
                when (val d = s.dest) {
                    // A genre tile has a genre page of its own (Spotify); everything else is a list page.
                    is Dest.Page -> genreTile(d.ref)?.let { GenreScreen(it, onBack = ::back, open = open) } ?: CollectionScreen(Lib.open(d.ref), onBack = ::back, open = open)
                    Dest.Find -> FindScreen(query, { query = it }, onBack = ::back, open = open)
                    Dest.Settings -> SettingsScreen(onBack = ::back, onAccount = { push(Dest.Account) }, onSection = { push(Dest.SettingsPage(it)) }, onSearch = { push(Dest.SettingsSearch) })
                    is Dest.SettingsPage -> SettingsSection(d.section, onBack = ::back, onLogin = { push(Dest.Login) }, onAccount = { push(Dest.Account) }, starts = starts, onSearch = { push(Dest.SettingsSearch) })
                    Dest.SettingsSearch -> SettingsSearch(onBack = ::back) { s -> push(if (s == null || s == Section.Account) Dest.Account else Dest.SettingsPage(s)) }
                    Dest.Login -> LoginScreen(onBack = ::back)
                    Dest.Recents -> RecentsScreen(onBack = ::back, open = open)
                    Dest.Stats -> StatsScreen(onBack = ::back, open = open)
                    Dest.Account -> SettingsSection(Section.Account, onBack = ::back, onLogin = { push(Dest.Login) }, onAccount = {}, starts = starts)
                    Dest.SpotifySetup -> SpotifySetupScreen(onBack = ::back)
                    null -> when (s.tab) {
                        // Tapping the field starts a new search, empty and with the keyboard up (Spotify); back from a result keeps it.
                        1 -> SearchScreen(searchList, open, onFind = { query = ""; push(Dest.Find) }, onProfile = profile)
                        2 -> LibraryScreen(libraryList, open, onCreate = { Ask.open = Ask.Kind.NewPlaylist(emptyList()) }, onProfile = profile, start = withLogin)
                        else -> HomeScreen(homeList, open, onProfile = profile, start = withLogin, onRecents = { push(Dest.Recents) })
                    }
                }
            }
        }
        if (wide) Rail(tab, onTab = ::onTab, onOpenPlayer = ::openPlayer, onDevices = { devices = true }, open = open)
        else BottomBar(
            tab,
            onTab = ::onTab,
            onOpenPlayer = ::openPlayer,
            onPull = ::pull,
            onRelease = ::release,
            fade = { sheetUp.value },
            onDevices = { devices = true },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        // Only the drawing moves, not where touches land: a finger dragging the player down keeps its full distance.
        if (sheetUp.value > 0f && Now.item != null) Box(Modifier.fillMaxSize().drawWithContent { translate(top = (1f - sheetUp.value) * size.height) { this@drawWithContent.drawContent() } }) {
            PlayerScreen(
                onClose = ::closePlayer, onDevices = { devices = true }, onQueue = { queue = true }, onLyrics = { LyricsOpen.ready = false; lyrics = true },
                pulled = { sheetUp.value < 1f || sheetUp.isRunning }, onPull = ::pull, onRelease = ::release, open = openOrSearch,
            )
        }
        // Today's mixes to Navidrome when that's on: once the library has been read, and again each time it's read.
        LaunchedEffect(Prefs.mixSync, Navidrome.lastRead, Lib.mixes) { if (Prefs.mixSync) MixSync.soon() }
        // The server's similar artists (kept a month) and top songs (kept a week) for the artists you play most, once the
        // library has been read.
        LaunchedEffect(Navidrome.lastRead) { if (Navidrome.connected) { Similar.wantMost(Lib.artists); TopSongs.wantMost(Lib.artists); Scrobbles.send() } }
        QueueSheet(open = queue && Now.item != null, onClose = { queue = false })
        Connect.settings = { s -> closePlayer(); queue = false; lyrics = false; push(Dest.SettingsPage(s)) }
        SpotifySetup.open = { push(Dest.SpotifySetup) }
        ConnectSheet(open = devices, onClose = { devices = false })
        // The lyrics page grows out of the lyrics card in the player and shrinks back into it (Mark prefers that to
        // Spotify's page that is simply there).
        val grow = remember { Animatable(0f) }
        LaunchedEffect(lyrics) {
            if (lyrics) {
                // The page is built first, out of sight, and stands at the line being sung; then it grows, so no frame is lost.
                kotlinx.coroutines.withTimeoutOrNull(600) { androidx.compose.runtime.snapshotFlow { LyricsOpen.ready }.first { it } }
                grow.animateTo(1f, androidx.compose.animation.core.tween(380, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            } else {
                // Chords on the page fold away first, so the lines shrink back into the card where they belong.
                if (LyricsOpen.chordsOpen && grow.value >= 1f) { LyricsOpen.closing = true; kotlinx.coroutines.delay(230) }
                grow.animateTo(0f, androidx.compose.animation.core.tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                LyricsOpen.closing = false
            }
        }
        // Read through a lambda and a derived state, so the app isn't built again on every frame of the animation.
        val lyricsShown by remember { androidx.compose.runtime.derivedStateOf { lyrics || grow.value > 0f } }
        if (lyricsShown && Now.item != null) Grow({ grow.value }, LyricsOpen.from) { LyricsScreen(onClose = { lyrics = false }, reveal = { grow.value }) }
        Chords.adding?.let { AddChordsPage(it) { Chords.adding = null } }
        Chords.imported?.let { ChordImportPage(it) { Chords.imported = null } }
        Chords.history?.let { ChordHistoryPage(it) { Chords.history = null } }
        AnimatedVisibility(sheet, enter = fadeIn(Motion.fadeIn), exit = fadeOut(Motion.fadeOut)) {
            // Lighter as a sheet is dragged down, as Spotify's.
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - SheetDrag.shown }.background(Color.Black.copy(alpha = 0.7f)).tap { devices = false; create = false; Menus.open = null; Ask.open = null })
        }
        // The profile panel slides in from the left over a dark scrim, and back out.
        AnimatedVisibility(drawer, enter = fadeIn(Motion.fadeIn), exit = fadeOut(Motion.fadeOut)) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).tap { drawer = false })
        }
        AnimatedVisibility(drawer, enter = slideInHorizontally(Motion.enter) { -it }, exit = slideOutHorizontally(Motion.exit) { -it }) {
            ProfilePanel { d -> drawer = false; push(d) }
        }
        OnboardingScreen(starts)
        // What a list page opens over everything: Add to this playlist, Edit playlist, Sort and removing a download.
        PageLayers()
        // A new version as a sheet: over a dark scrim, Not now when it is tapped or dragged away.
        val update = rememberUpdate()
        val updateSheet = update.visible
        AnimatedVisibility(updateSheet, enter = fadeIn(Motion.fadeIn), exit = fadeOut(Motion.fadeOut)) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - SheetDrag.shown }.background(Color.Black.copy(alpha = 0.7f)).tap { if (update.phase == UpdatePhase.Rest) update.later() })
        }
        Slide(updateSheet, onDismiss = { update.later() }) { UpdateSheetContent(update) }
        // Above every sheet, as Spotify's messages always are.
        Toaster(Modifier.align(Alignment.BottomCenter).zIndex(1f))
        // A Jam's questions (someone asking to join, an invite) at the top, above every sheet.
        JamCards(Modifier.align(Alignment.TopCenter).zIndex(2f))
        Slide(menu != null, onDismiss = { Menus.open = null }) { lastMenu?.let { m -> MenuSheet(m, open = open, done = { Menus.open = null }) } }
        Slide(ask != null, onDismiss = { Ask.open = null }) { lastAsk?.let { k -> AskSheet(k, open = open) } }
        // How to play a chord, from a tap on it in the lyrics; back closes it.
        val card = Chords.card
        var lastCard by remember { mutableStateOf<String?>(null) }
        if (card != null) lastCard = card
        androidx.activity.compose.BackHandler(enabled = card != null) { Chords.card = null }
        // Over the same dark scrim as every sheet; a tap beside the card closes it (Mark, 2026-11-30).
        AnimatedVisibility(card != null, enter = fadeIn(Motion.fadeIn), exit = fadeOut(Motion.fadeOut)) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - SheetDrag.shown }.background(Color.Black.copy(alpha = 0.7f)).tap { Chords.card = null })
        }
        Slide(card != null, onDismiss = { Chords.card = null }) { lastCard?.let { ChordCardSheet(it) } }
    }
    }
}

/** Shows [content] clipped to a rounded box that grows from [from] (or the lower part of the screen) to the whole screen. */
@Composable
private fun Grow(progressOf: () -> Float, from: androidx.compose.ui.geometry.Rect?, content: @Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val corner = with(density) { 12.dp.toPx() }
    Box(
        Modifier.fillMaxSize().drawWithContent {
            val progress = progressOf()
            // Still being built (it hasn't started growing): nothing over the card yet.
            if (progress <= 0f) return@drawWithContent
            val full = androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height)
            val start = from ?: androidx.compose.ui.geometry.Rect(0f, size.height * 0.6f, size.width, size.height)
            fun mix(a: Float, b: Float) = a + (b - a) * progress
            val r = androidx.compose.ui.geometry.Rect(mix(start.left, full.left), mix(start.top, full.top), mix(start.right, full.right), mix(start.bottom, full.bottom))
            val path = androidx.compose.ui.graphics.Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(r, androidx.compose.ui.geometry.CornerRadius(corner * (1f - progress)))) }
            clipPath(path) { this@drawWithContent.drawContent() }
        },
    ) { content() }
}

/** How far the open sheet is dragged down (0 to 1), so the dark behind it lightens along. */
object SheetDrag { var shown by mutableFloatStateOf(0f) }

/**
 * A sheet that slides up from the bottom and back down, and follows the finger like Spotify's: drag it (or scroll its
 * list past the top) and it goes down with you, the dark behind it lightening; let go past a third of its height, or
 * flick, and it closes, else it springs back.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.Slide(visible: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    var y by remember { mutableFloatStateOf(0f) }
    var tall by remember { mutableFloatStateOf(1f) }
    var job by remember { mutableStateOf<Job?>(null) }
    val dismiss = androidx.compose.runtime.rememberUpdatedState(onDismiss)
    LaunchedEffect(visible) { if (visible) { job?.cancel(); y = 0f; SheetDrag.shown = 0f } }
    fun move(to: Float) { y = to.coerceAtLeast(0f); SheetDrag.shown = (y / tall).coerceIn(0f, 1f) }
    // Android's bottom sheet rule, as Spotify's menus behave (measured: dragged 43 % down it still came back): it closes
    // when where it would end up (a flick carries on a tenth of its speed) is past half its height.
    fun settle(v: Float) {
        job?.cancel()
        if ((y + v * 0.1f) / tall > 0.5f) { dismiss.value() }
        else job = scope.launch { androidx.compose.animation.core.animate(y, 0f, animationSpec = androidx.compose.animation.core.tween(250, easing = androidx.compose.animation.core.LinearOutSlowInEasing)) { v2, _ -> move(v2) } }
    }
    val nested = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (available.y >= 0f || y <= 0f) return androidx.compose.ui.geometry.Offset.Zero
                val used = maxOf(available.y, -y); move(y + used)
                return androidx.compose.ui.geometry.Offset(0f, used)
            }
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput || available.y <= 0f) return androidx.compose.ui.geometry.Offset.Zero
                job?.cancel(); move(y + available.y)
                return androidx.compose.ui.geometry.Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (y <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                settle(available.y); return available
            }
        }
    }
    AnimatedVisibility(
        visible,
        modifier = Modifier.align(Alignment.BottomCenter),
        enter = slideInVertically(Motion.enter) { it },
        exit = slideOutVertically(Motion.exit) { it },
    ) {
        Box(
            Modifier.onSizeChanged { tall = it.height.toFloat().coerceAtLeast(1f) }.graphicsLayer { translationY = y }
                .nestedScroll(nested)
                // Not Modifier.draggable: the rows' clicks take the touch first, and this still sees the drag.
                .pointerInput(Unit) {
                    val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                    detectVerticalDragGestures(
                        onDragStart = { tracker.resetTracking(); job?.cancel() },
                        onVerticalDrag = { change, amount ->
                            tracker.addPosition(change.uptimeMillis, androidx.compose.ui.geometry.Offset(0f, change.position.y + y))
                            move(y + amount); change.consume()
                        },
                        onDragEnd = { settle(tracker.calculateVelocity().y) },
                        onDragCancel = { settle(0f) },
                    )
                },
        ) { content() }
    }
}

/** The confirming line above the mini player; it goes by itself after a moment. */
@Composable
private fun Toaster(modifier: Modifier) {
    var shown by remember { mutableStateOf("") }
    Toast.text?.let { shown = it }
    LaunchedEffect(Toast.serial) {
        if (Toast.text != null) { delay(2200); Toast.text = null }
    }
    AnimatedVisibility(
        Toast.text != null,
        modifier = modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 150.dp, start = 16.dp, end = 16.dp),
        enter = fadeIn(Motion.fadeIn) + slideInVertically(Motion.enter) { it / 2 },
        exit = fadeOut(Motion.fadeOut) + slideOutVertically(Motion.exit) { it / 2 },
    ) {
        Box(Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Txt(shown, 14f, color = Color.Black, weight = Medium)
        }
    }
}
