package nl.markmaaktmedia.spotcopy

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // A screen to open straight away, for screenshots: home, search, find, library, album:<artist>,
        // artist:<name>, playlist:<name>, mix:<n>, player, devices, create.
        val start = intent.getStringExtra("screen") ?: "home"
        setContent { App(start) }
    }
}

/** A layer on top of a tab: a page, or searching itself. */
sealed interface Dest {
    data class Page(val ref: Ref) : Dest
    data object Find : Dest
}

private fun startDest(start: String): Dest? {
    val (kind, arg) = start.substringBefore(":") to start.substringAfter(":", "")
    return when (kind) {
        "album" -> Dest.Page(Ref.AlbumBy(arg))
        "artist" -> Dest.Page(Ref.Artist(arg))
        "playlist" -> Dest.Page(Ref.Playlist(arg))
        "mix" -> Dest.Page(Ref.Mix(arg.toInt()))
        "find" -> Dest.Find
        else -> null
    }
}

/** What the page area shows: a tab, and how deep into it. */
private data class Screen(val tab: Int, val depth: Int, val dest: Dest?)

@Composable
fun App(start: String) {
    var tab by remember { mutableIntStateOf(when (start) { "search", "find" -> 1; "library" -> 2; else -> 0 }) }
    // Every tab keeps its own pages, as on Spotify: switch tabs and come back to where you were.
    val stacks = remember { mutableStateListOf<List<Dest>>(emptyList(), emptyList(), emptyList()).also { s -> startDest(start)?.let { s[tab] = listOf(it) } } }
    var player by remember { mutableStateOf(start == "player" || start == "devices") }
    var devices by remember { mutableStateOf(start == "devices") }
    var create by remember { mutableStateOf(start == "create") }
    var query by rememberSaveable { mutableStateOf("") }
    val menu = Menus.open
    var lastMenu by remember { mutableStateOf<Menu?>(null) }
    if (menu != null) lastMenu = menu
    val stack = stacks[tab]

    fun back() {
        when {
            menu != null -> Menus.open = null
            devices -> devices = false
            create -> create = false
            player -> player = false
            stacks[tab].isNotEmpty() -> stacks[tab] = stacks[tab].dropLast(1)
            else -> tab = 0
        }
    }
    // Back closes the top layer first: a sheet, the player, a page, then the tab goes back to Home.
    BackHandler(enabled = menu != null || devices || create || player || stack.isNotEmpty() || tab != 0) { back() }

    // No sound yet, but time runs: the line moves and the next song comes, so the screens can be tried as if it played.
    LaunchedEffect(Now.playing, Now.index, Now.queue) {
        while (Now.playing) {
            delay(250)
            Now.position += 0.25f / Now.item.track.seconds
            if (Now.position >= 1f) {
                if (Now.loop) Now.position = 0f else Now.next()
            }
        }
    }

    val push: (Dest) -> Unit = { stacks[tab] = stacks[tab] + it }
    val open: (Ref) -> Unit = { push(Dest.Page(it)) }
    val homeList = rememberLazyListState()
    val searchList = rememberLazyListState()
    val libraryList = rememberLazyListState()

    Box(Modifier.fillMaxSize().background(C.bg)) {
        AnimatedContent(
            targetState = Screen(tab, stack.size, stack.lastOrNull()),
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
                    is Dest.Page -> CollectionScreen(Lib.open(d.ref), onBack = ::back, open = open)
                    Dest.Find -> FindScreen(query, { query = it }, onBack = ::back, open = open)
                    null -> when (s.tab) {
                        1 -> SearchScreen(searchList, open) { push(Dest.Find) }
                        2 -> LibraryScreen(libraryList, open, onSearch = { tab = 1; stacks[1] = listOf(Dest.Find) }, onCreate = { create = true })
                        else -> HomeScreen(homeList, open)
                    }
                }
            }
        }
        BottomBar(
            tab,
            onTab = { if (it == tab) stacks[tab] = emptyList() else tab = it },
            onOpenPlayer = { player = true },
            onDevices = { devices = true },
            onCreate = { create = true },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        AnimatedVisibility(
            player,
            enter = slideInVertically(Motion.enter) { it },
            exit = slideOutVertically(Motion.exit) { it },
        ) {
            PlayerScreen(onClose = { player = false }, onDevices = { devices = true })
        }
        AnimatedVisibility(devices || create || menu != null, enter = fadeIn(Motion.fadeIn), exit = fadeOut(Motion.fadeOut)) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).tap { devices = false; create = false; Menus.open = null })
        }
        AnimatedVisibility(
            devices,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(Motion.enter) { it },
            exit = slideOutVertically(Motion.exit) { it },
        ) {
            DevicesSheet(onDone = { devices = false })
        }
        AnimatedVisibility(
            create,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(Motion.enter) { it },
            exit = slideOutVertically(Motion.exit) { it },
        ) {
            CreateSheet(onDone = { create = false })
        }
        AnimatedVisibility(
            menu != null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(Motion.enter) { it },
            exit = slideOutVertically(Motion.exit) { it },
        ) {
            lastMenu?.let { m -> MenuSheet(m, open = { player = false; open(it) }, done = { Menus.open = null }) }
        }
    }
}
