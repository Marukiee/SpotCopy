package nl.markmaaktmedia.spotcopy

import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.text.drawText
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
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import kotlinx.coroutines.flow.collectLatest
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
fun LyricsScreen(onClose: () -> Unit, reveal: () -> Float = { 1f }) {
    val item = Now.item ?: return
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val state = Lyrics.of(item)
    // The chords folder read again on opening: a sheet that came from the Mac (through Syncthing) shows up.
    LaunchedEffect(item.key) { Chords.reload() }
    // Chords over the words, when the song has them and they are on; the row of chips under the top bar always.
    val chordSheet = Chords.shapes(item)
    val words0 = (state as? Lyrics.State.Found)?.words
    // Worked out while the player showed (see [ChordLayout]), so opening the page doesn't do it in its first frame.
    val chordLayout = remember(chordSheet, words0) { chordSheet?.let { ChordLayout.of(it, words0, item.track.seconds * 1000L) } }
    val chordTimeline = chordLayout?.first
    val chordsShown = Chords.on && chordTimeline != null && state !is Lyrics.State.Looking
    // The chords laid on the lyrics' own lines: switching them on changes no word, only room opens above the lines.
    val chordLyrics = chordLayout?.second
    val seamless by androidx.compose.runtime.rememberUpdatedState(chordLyrics != null)
    // Chords switched on: the words cross over from the lyrics to the chord sheet's in a short crossfade, while the chord
    // rows open between them. Switched off: the rows close first, then the words cross back. There is always text: the
    // crossfade never lets both fade at once (Mark, 2026-11-30). Only a switch animates; opening the page shows them at once.
    val unfold = remember { androidx.compose.animation.core.Animatable(if (Chords.on) 1f else 0f) }
    val cross = remember { androidx.compose.animation.core.Animatable(if (Chords.on) 1f else 0f) }
    LaunchedEffect(Chords.on) {
        val target = if (Chords.on) 1f else 0f
        if (unfold.value == target && cross.value == target) return@LaunchedEffect
        if (Prefs.reduce) { unfold.snapTo(target); cross.snapTo(target); return@LaunchedEffect }
        if (seamless) {
            cross.snapTo(target)
            unfold.animateTo(target, tween(if (Chords.on) 520 else 380, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            return@LaunchedEffect
        }
        val fade = tween<Float>(160, easing = androidx.compose.animation.core.LinearEasing)
        if (Chords.on) {
            launch { cross.animateTo(1f, fade) }
            unfold.animateTo(1f, tween(520, delayMillis = 60, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        } else {
            unfold.animateTo(0f, tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            cross.animateTo(0f, fade)
        }
    }
    // While the page grows out of the lyrics card or shrinks back into it, the chords are folded away, so the lyrics travel
    // as the card's own lines (no moment without text); they open once the page stands, and fold as soon as it starts to
    // close (Mark, 2026-12-01).
    // Watched outside the page's build: the page isn't built again when it stands or starts to close (that made the end of
    // opening hitch, Mark 2026-12-12).
    val fold = remember { androidx.compose.animation.core.Animatable(if (reveal() >= 1f) 1f else 0f) }
    androidx.compose.runtime.SideEffect { LyricsOpen.chordsOpenOf = { chordLyrics != null && Chords.on && fold.value > 0f } }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { (reveal() < 1f) to LyricsOpen.closing }.collectLatest { (pageMoving, closing) ->
            val target = if (pageMoving || closing) 0f else 1f
            if (Prefs.reduce) fold.snapTo(target)
            else fold.animateTo(target, tween(if (target == 0f) 200 else 360, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
    }
    val chordK = { unfold.value * fold.value }
    val chordsMoving by remember { androidx.compose.runtime.derivedStateOf { (if (Chords.on) 1f else 0f).let { unfold.value != it || cross.value != it } } }
    val chordsLeft by remember { androidx.compose.runtime.derivedStateOf { unfold.value > 0f || cross.value > 0f } }
    // The row of chips only for a song with chords (Add chords is in the menu); the list starts lower only then.
    val chips = if (chordSheet != null) 44.dp else 0.dp
    val back by animateColorAsState(if (state is Lyrics.State.Looking) Color(0xFF343434) else tintColor(item.album.tint, 0.45f, 0.5f), tween(350), label = "lyrics")
    val dim = shade(back, 0.86f)
    // On a phone with buttons at the bottom, everything at the bottom moves up out of their way.
    val lift = (nav - 28.dp).coerceAtLeast(0.dp)
    // Share, as Spotify's: pick the lines first ("Select Lyrics"), then a sheet with the card and where to send it.
    var picking by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    // Where the finger has the position line under the lyrics, as in the player.
    val seek = rememberSeekFinger(item)
    val chosen = remember { androidx.compose.runtime.mutableStateListOf<Int>() }
    androidx.activity.compose.BackHandler(enabled = picking && !sharing) { picking = false; chosen.clear() }
    // While growing out of the card: the card's colour turns into the page's, and what's on it shows from a third of the way.
    // [reveal] is read only where things are drawn or placed, so the growing page is never built again frame by frame
    // (that made opening and closing jump: Mark saw a glitch and text that didn't glide).
    val cardColor = LyricsOpen.color
    val shownOf = { ((reveal() - 0.35f) / 0.65f).coerceIn(0f, 1f) }
    // The card's lines travel to their place on the page while it grows (same sizes, so they only move); the page's own
    // list takes over at the very end, where both lie on top of each other. No moment without text.
    val flyFrom = LyricsOpen.from
    // With the chords laid on the lyrics they fold away while the page moves, so the lines can travel then too.
    val flyWords = (state as? Lyrics.State.Found)?.words?.takeIf { it.synced && (!chordsShown || chordLyrics != null) }
    val canFly = flyFrom != null && flyWords != null && !picking
    // The page's own list is the text that travels: laid out with the card's line width (so lines break the same), it
    // starts where the card's lines are and slides to its place with the growing panel. Only a GPU translation.
    val density = LocalDensity.current
    val tops = remember { mutableStateMapOf<Int, Float>() }
    val screenW = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
    val textEnd = flyFrom?.let { with(density) { (screenW - 16.4.dp - (it.width.toDp() - 36.4.dp)).coerceAtLeast(16.dp) } } ?: 24.dp
    val flyAt by remember(flyWords) { androidx.compose.runtime.derivedStateOf { flyWords?.lines?.indexOfLast { it.ms <= Now.millis + 300 } ?: -1 } }
    // Where the line before the sung one stands in the list: read only where it is drawn and placed, so the list
    // scrolling (which moves it) doesn't build the page again on every frame.
    val measuredOf = { tops[(flyAt - 1).coerceAtLeast(0)] }
    // Nothing to fly (no synced lyrics, or none at all): the page is ready to grow at once.
    LaunchedEffect(canFly) { if (!canFly) LyricsOpen.ready = true }
    Box(
        Modifier.fillMaxSize().drawBehind {
            val r = reveal()
            drawRect(if (r < 1f && cardColor != Color.Unspecified) androidx.compose.ui.graphics.lerp(cardColor, back, r) else back)
        }.tap(),
    ) {
        Box(Modifier.padding(top = top).fillMaxWidth().height(67.8.dp).graphicsLayer { alpha = shownOf() }) {
            Box(
                Modifier.padding(start = 15.2.dp, top = 16.4.dp).size(42.dp).label("Close").press(0.9f) { if (picking) { picking = false; chosen.clear() } else onClose() },
                contentAlignment = Alignment.Center,
            ) { Icon(G.Down, 10.7.dp) }
            Column(Modifier.align(Alignment.TopCenter).padding(top = 20.dp, start = 64.dp, end = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (picking) {
                    Txt("Select Lyrics", 13f, weight = Bold, align = TextAlign.Center)
                    Txt(if (chosen.size == 1) "1 line selected" else "${chosen.size} lines selected", 13f, Modifier.padding(top = 1.1.dp), align = TextAlign.Center)
                } else {
                    Txt(item.track.title, 13f, weight = Bold, align = TextAlign.Center)
                    Txt(item.track.artistLine(), 13f, Modifier.padding(top = 1.1.dp), align = TextAlign.Center)
                }
            }
            if (!picking) Box(
                Modifier.align(Alignment.TopEnd).padding(end = 15.6.dp, top = 15.4.dp).size(42.dp).label("More")
                    .press(0.9f) { Menus.open = Menu(item = item, from = Now.from, player = true, lyrics = true) },
                contentAlignment = Alignment.Center,
            ) { Icon(G.MoreVert, 17.9.dp) }
        }
        if (!picking && chordSheet != null) ChordChips(item, Modifier.padding(top = top + 67.8.dp).graphicsLayer { alpha = shownOf() })
        Box(
            // While it grows or shrinks the growing panel already clips; clipping the list too cut off the card's lower lines.
            Modifier.padding(top = top + 67.8.dp + if (picking) 0.dp else chips, bottom = 149.dp + lift).fillMaxSize().graphicsLayer {
                val r = reveal()
                val measured = measuredOf()
                // Clipped once it stands (as clipToBounds did), set here so the page isn't built again when it stands.
                clip = r >= 1f
                alpha = if (canFly) (if (r < 1f && measured == null) 0f else 1f) else shownOf()
                if (r < 1f && canFly && flyFrom != null && measured != null) {
                    val left = 1f - r
                    translationX = (flyFrom.left + 20.4.dp.toPx() - 16.4.dp.toPx()) * left
                    translationY = (flyFrom.top + 58.dp.toPx() - ((top + 67.8.dp + chips).toPx() + measured)) * left
                }
            }.drawWithContent {
                // The card shows nothing above its first line, so while the page grows (or shrinks) the lines above it come
                // in (or go) from the top, instead of one sitting over the card's "Lyrics".
                val r = reveal()
                val measured = measuredOf()
                if (r < 1f && canFly && measured != null) clipRect(top = (measured - 6.dp.toPx()) * (1f - r)) { this@drawWithContent.drawContent() }
                else drawContent()
            },
        ) {
            when (state) {
                Lyrics.State.Looking -> LyricBars()
                Lyrics.State.None -> Column(Modifier.align(Alignment.Center).padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt("No lyrics for this song", 20f, weight = Bold, align = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Txt(if (Store.flag("lrclib", true)) "They aren't in the file, on your server or on LRCLIB." else "Allow looking online in Settings to find more.", 14f, color = dim, lines = 3, align = TextAlign.Center)
                }
                is Lyrics.State.Found -> if (picking) LyricPick(state.words, chosen, back)
                    else if (chordLyrics != null) LyricList(state.words, dim, textEnd, tops, chords = chordLyrics, unfold = chordK) { LyricsOpen.ready = true }
                    // A sheet that can't be laid along the lyrics (no synced lyrics, or another version): shown on its own.
                    else Box(Modifier.fillMaxSize()) {
                        // Both lists lie on top of each other while the chords come or go, each in its own place, so neither
                        // starts over at the end of the switch.
                        val chordsHere = chordTimeline != null && (chordsShown || chordsLeft)
                        if (!chordsHere || !chordsShown || chordsMoving) Box(Modifier.fillMaxSize().graphicsLayer {
                            alpha = if (!chordsHere) 1f else 1f - cross.value
                        }) { LyricList(state.words, dim, textEnd, tops) { LyricsOpen.ready = true } }
                        if (chordsHere && chordTimeline != null) Box(Modifier.fillMaxSize().graphicsLayer { alpha = cross.value }) {
                            // The chords stand ready at once, so the page may grow.
                            LaunchedEffect(Unit) { LyricsOpen.ready = true }
                            ChordListNow(chordTimeline, dim, unfold = { unfold.value })
                        }
                    }
            }
        }
        if (picking) {
            val ready = chosen.isNotEmpty()
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 32.4.dp + lift)) {
                Box(
                    Modifier.size(114.dp, 48.dp).clip(CircleShape).background(if (ready) Color.White else Color.White.copy(alpha = 0.25f))
                        .press(0.96f) { if (ready) sharing = true },
                    contentAlignment = Alignment.Center,
                ) { Txt("Continue", 15f, color = if (ready) Color.Black else Color.White.copy(alpha = 0.5f), weight = Bold) }
            }
        } else {
        // The position line 131 dp above the bottom edge, the times under it, the play button and share at the bottom.
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = lift).fillMaxWidth().graphicsLayer { alpha = shownOf() }) {
            // The player's own line: dragged, the knob and the time follow the finger (Mark, 2026-12-13).
            Seek(seek)
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.8.dp)) {
                Elapsed(Modifier.weight(1f), 12f, shade(back, 0.77f), seek.ms)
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
                    Modifier.align(Alignment.CenterEnd).padding(end = 16.5.dp).size(48.dp).label("Share")
                        .press(0.9f) { if (state is Lyrics.State.Found) picking = true else Ask.open = Ask.Kind.Share(key = item.key) },
                    contentAlignment = Alignment.Center,
                ) { Icon(G.Share, 19.8.dp) }
            }
        }
        }
        if (canFly && flyFrom != null) FlyHeader(flyFrom, screenW, reveal)
        val words = (state as? Lyrics.State.Found)?.words
        if (sharing && words != null) LyricShareSheet(
            item, chosen.sorted().mapNotNull { words.lines.getOrNull(it)?.text }, back,
            onEdit = { sharing = false },
            onClose = { sharing = false; picking = false; chosen.clear() },
        )
    }
}

/** "Select Lyrics": every line white; tap up to five to share, a picked one turns into a white pill as Spotify's. */
@Composable
private fun LyricPick(words: Words, chosen: androidx.compose.runtime.snapshots.SnapshotStateList<Int>, back: Color) {
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 22.9.dp, bottom = 120.dp)) {
        itemsIndexed(words.lines) { i, line ->
            val on = i in chosen
            androidx.compose.material3.Text(
                line.text.ifBlank { "\u266A" },
                Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(8.dp)).background(if (on) Color.White else Color.Transparent)
                    .then(if (line.text.isBlank()) Modifier else Modifier.press(0.98f) {
                        if (on) chosen.remove(i) else if (chosen.size >= 5) Toast.show("You can share up to 5 lines") else chosen.add(i)
                    })
                    .padding(horizontal = 15.5.dp, vertical = 5.dp),
                color = if (on) back else Color.White, fontSize = 20.7f.sp, lineHeight = (20.7f * 1.14f).sp, fontWeight = Bold, fontFamily = Sans,
                style = androidx.compose.ui.text.TextStyle(textGeometricTransform = narrow),
            )
        }
    }
}

/**
 * The room above and below the line sung now: it lights up and gets air, but keeps its size, so it never wraps anew
 * (growing it pushed words to the next line, and that dropped frames too: Mark, 2026-12-13).
 */
private val SUNG_ROOM = 8.dp

/** The size of every lyric line, in the lyrics card and on the lyrics page, the line sung now too (Spotify's 20.7). */
const val LYRIC_SIZE = 20.7f

/**
 * Which line has the room around it, and how far that room has moved there from the line before: one value the lines
 * read while laid out, so a new line sung lays the list out for a moment but never builds it again.
 */
private class SungRoom(at: Int) {
    var to by mutableStateOf(at)
        private set
    private var start by mutableStateOf(if (at >= 0) mapOf(at to 1f) else emptyMap())
    val progress = androidx.compose.animation.core.Animatable(1f)

    /** How much of its room line [i] has now, 0 to 1. */
    fun of(i: Int): Float {
        val t = progress.value
        val s = start[i] ?: 0f
        return if (i == to) s + (1f - s) * t else s * (1f - t)
    }

    /** How much room (0 to 2 rooms a line) the lines from [first] up to [at] have now: they give it up as [at] takes it. */
    fun above(first: Int, at: Int): Float = (start.keys + to).filter { it in first until at }.sumOf { 2.0 * of(it) }.toFloat()

    /** Lets the room go to line [at], starting from where it all stands now; [progress] then runs to 1. */
    suspend fun moveTo(at: Int) {
        start = (start.keys + to).associateWith { of(it) }.filterValues { it > 0f }
        to = at
        progress.snapTo(0f)
    }
}

/** Lays line [i] out with its share of [room] above and below it, [px] each when it has all of it. */
private fun Modifier.sungRoom(room: SungRoom, i: Int, px: Float) = layout { measurable, constraints ->
    val r = (px * room.of(i)).roundToInt()
    val p = measurable.measure(constraints.copy(minHeight = 0))
    layout(p.width, p.height + 2 * r) { p.place(0, r) }
}

/** The lines, with the one being sung white, with room around it and held in the middle; tap a line to go there. */
@Composable
private fun LyricList(
    words: Words, dim: Color, textEnd: androidx.compose.ui.unit.Dp = 24.dp, tops: androidx.compose.runtime.snapshots.SnapshotStateMap<Int, Float>? = null,
    chords: ChordLyrics? = null, unfold: () -> Float = { 0f }, onSettled: () -> Unit = {},
) {
    // Only the line index is followed, not every tick of the position, so the list isn't built again a few times a second.
    val sungAt by remember(words) { androidx.compose.runtime.derivedStateOf { if (words.synced) words.lines.indexOfLast { it.ms <= Now.millis + 300 } else -1 } }
    // Starts at the line being sung, so the first frame lays out the lines that will show, not the top of the song.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = sungAt.coerceAtLeast(0))
    // Where each line sits in the list (not moved by the panel's slide), for the lyric card's lines to start from.
    val box = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    val density = LocalDensity.current
    // With chords on, an intro or a line of only chords lights up in its turn (the time the sheet's timing gave it): then it
    // is the row played now, not the lyric line before it.
    val extras = remember(chords) {
        chords?.lines?.flatMapIndexed { i, l ->
            l.before.mapIndexed { n, e -> Triple(i, n, e) } + l.after.mapIndexed { n, e -> Triple(i, 1000 + n, e) }
        }?.filter { it.third.lightsAt != null && (it.third.kind == ChordKind.Chords || it.third.kind == ChordKind.Words || it.third.kind == ChordKind.Tab) }.orEmpty()
    }
    // Built again when the part lit changes, not every tick of the position.
    val extraLit by remember(chords, words, extras) { androidx.compose.runtime.derivedStateOf {
        if (chords == null || !Chords.on || !words.synced) null else {
            val t = Now.millis + 300
            // A ♪ pause that made room for the sheet's part counts not as a line: its part lights up from its start.
            val from = if (sungAt >= 0) (sungAt downTo 0).firstOrNull { it !in chords.pauses } else null
            val since = from?.let { words.lines[it].ms } ?: Long.MIN_VALUE
            extras.lastOrNull { it.third.lightsAt!! <= t && it.third.lightsAt!! > since }
        }
    } }
    val extraNow = extraLit
    val lineNow = if (extraNow != null) -1 else sungAt
    // The row the list holds in the middle: the lyric line sung now, or the one an extra row played now sits with.
    val at = extraNow?.first ?: sungAt
    // The line being sung is held at a fixed height and the list glides there. Held higher than Spotify's 325 dp, so more of what is still to come shows than of what has been (Mark, 2026-12-02);
    // with chords on (taller rows) higher still. Switching chords, the line glides from one to the other.
    val plainHold = with(density) { (230.dp - 22.9.dp).toPx() }
    val chordHold = with(density) { (150.dp - 22.9.dp).toPx() }
    fun holdAt(k: Float) = plainHold + (chordHold - plainHold) * k
    val hold = holdAt(if (chords != null) unfold() else 0f)
    var settled by remember { mutableStateOf(false) }
    val room = remember { SungRoom(at) }
    val roomPx = with(density) { SUNG_ROOM.toPx() }
    LaunchedEffect(at) {
        // The lines above the new one that give up their room make it rise by as much: the list glides that much less.
        // (Lines above the first one shown move nothing.)
        val rising = room.above(list.firstVisibleItemIndex, at) * roomPx
        room.moveTo(at)
        if (Prefs.reduce || !settled) room.progress.snapTo(1f)
        else launch { room.progress.animateTo(1f, tween(250, easing = androidx.compose.animation.core.FastOutSlowInEasing)) }
        if (at >= 0) {
            // The line's text where a sung line is held; its room lies above that.
            val goal = hold - roomPx
            val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }
            // The first time straight to the line (the page is still hidden then), later gliding along with the song.
            if (info != null && (Prefs.reduce || !settled)) list.scrollBy(info.offset - rising - goal)
            else if (info != null) list.animateScrollBy(info.offset - rising - goal, tween(450, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            else list.scrollToItem(at, -goal.toInt())
        }
        if (!settled) {
            // One frame more, so every line has its place: then the page may grow out of the card.
            androidx.compose.runtime.withFrameNanos { }
            androidx.compose.runtime.withFrameNanos { }
            settled = true
            onSettled()
        }
    }
    // While the chords open or close above the lines, the line sung now stays where it is held, instead of sliding down as
    // the rooms above it grow.
    if (chords != null) {
        val atNow by androidx.compose.runtime.rememberUpdatedState(at)
        LaunchedEffect(Unit) {
            var moving = false
            androidx.compose.runtime.snapshotFlow { unfold() }.collect { k ->
                if (atNow >= 0 && ((k > 0f && k < 1f) || moving)) list.scrollToItem(atNow, -(holdAt(k) - roomPx * room.of(atNow)).toInt())
                moving = k > 0f && k < 1f
            }
        }
    }
    LazyColumn(Modifier.onGloballyPositioned { box[0] = it }, state = list, contentPadding = PaddingValues(start = 16.4.dp, end = textEnd, top = 22.9.dp, bottom = 400.dp)) {
        itemsIndexed(words.lines) { i, line ->
            val now = words.synced && i == lineNow
            val color by animateColorAsState(if (now || !words.synced) Color.White else dim, tween(160), label = "line")
            // Where the line stands in the list with its room (for the card's lines to fly from), then the room around
            // the line sung now (or the line an extra row played now belongs to). Every line keeps one size.
            val placed = (if (tops == null) Modifier else Modifier.onGloballyPositioned { c -> box[0]?.let { b -> val y = b.localPositionOf(c, androidx.compose.ui.geometry.Offset.Zero).y; if (tops[i] != y) tops[i] = y } })
                .sungRoom(room, i, roomPx)
            val lc = chords?.get(i)
            if (lc != null) {
                // The same line as without chords; the chords open above it (and the sheet's extra rows around it).
                // The rows of the part played now light up together (a tab's lines share one time).
                fun lit(e: ChordLyrics.Extra) = extraNow != null && extraNow.first == i && e.lightsAt != null && e.lightsAt == extraNow.third.lightsAt
                androidx.compose.runtime.CompositionLocalProvider(LocalTabChars provides chords.tabChars) {
                    Column(placed) {
                        lc.before.forEach { e -> ChordExtraRow(e.line, dim, unfold, lit(e)) }
                        // A ♪ pause the sheet plays a part in makes room as the chords come in: that part stands there already.
                        if (i in chords.pauses) Box(Modifier.closing(unfold)) { ChordLyricLine(line, words.synced, now, color, dim, lc.chords, unfold) }
                        else ChordLyricLine(line, words.synced, now, color, dim, lc.chords, unfold)
                        lc.after.forEach { e -> ChordExtraRow(e.line, dim, unfold, lit(e)) }
                    }
                }
                return@itemsIndexed
            }
            LyricLineView(
                line.text, LYRIC_SIZE, color,
                placed.padding(bottom = 16.dp).then(if (words.synced) Modifier.press(0.98f) { Now.seekMs(line.ms) } else Modifier),
            )
        }
        if (!words.synced) item { Txt("These lyrics aren't synced to the song.", 13f, Modifier.padding(top = 24.dp), color = dim, lines = 2) }
    }
}

/**
 * A lyric line with its chords over it: exactly the line of the lyrics page (same size, wrapping and place), with room
 * opening above each line of its text as the chords come in ([unfold] 0 to 1) and the chords drawn there. A tap on a
 * chord shows how to play it; anywhere else goes to the line, as always.
 */
@Composable
private fun ChordLyricLine(line: Line, synced: Boolean, now: Boolean, color: Color, dim: Color, chords: List<ChordLyrics.Placed>, unfold: () -> Float) {
    val has = chords.isNotEmpty()
    val reach = with(LocalDensity.current) { 8.dp.toPx() }
    // As the sheet's: chords in the words' colour and green on the line sung now, or all green (Settings).
    val chordColor by animateColorAsState(
        if (!Chords.allGreen) (if (now) C.green else dim) else if (now) C.green else C.green.copy(alpha = 0.8f), tween(160), label = "chordover",
    )
    val down = remember { floatArrayOf(0f, 0f) }
    val hits = remember { arrayOf<List<Pair<androidx.compose.ui.geometry.Rect, String>>>(emptyList()) }
    LyricLineView(
        line.text, LYRIC_SIZE, color,
        Modifier.padding(bottom = 16.dp)
            .then(if (has) Modifier.pointerInput(Unit) { awaitEachGesture { val d = awaitFirstDown(requireUnconsumed = false); down[0] = d.position.x; down[1] = d.position.y } } else Modifier)
            .then(if (synced || has) Modifier.press(0.98f) {
                // A tap on a chord shows how to play it; anywhere else goes to the line, as always.
                val hit = if (has && unfold() > 0.5f) hits[0].firstOrNull { (r, _) -> r.inflate(reach).contains(androidx.compose.ui.geometry.Offset(down[0], down[1])) } else null
                if (hit != null) Chords.card = hit.second else if (synced) Now.seekMs(line.ms)
            } else Modifier),
        chords = chords, chordColor = chordColor, unfold = unfold, spots = { hits[0] = it },
    )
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

/** The chord sheet at the moment the song is at, in a part of its own: read in the page, every tick built it all again. */
@Composable
private fun ChordListNow(timeline: ChordTimeline, dim: Color, unfold: () -> Float) = ChordList(timeline, dim, (Chords.at ?: Now.millis) + 300, unfold = unfold)

/**
 * The card's own top ("Lyrics", share, full screen) riding on the growing panel's top-left corner, fading out in the first
 * part (and back in when it closes), instead of vanishing at once. Its own part of the page: it comes and goes (at 40 % of
 * the way) without the page being built again, which made opening hitch (Mark, 2026-12-12).
 */
@Composable
private fun FlyHeader(flyFrom: androidx.compose.ui.geometry.Rect, screenW: androidx.compose.ui.unit.Dp, reveal: () -> Float) {
    val headerOut by remember { androidx.compose.runtime.derivedStateOf { reveal() >= 0.4f } }
    if (headerOut) return
    with(LocalDensity.current) {
        Row(
            Modifier.offset { val r = reveal(); androidx.compose.ui.unit.IntOffset((flyFrom.left * (1f - r)).toInt(), (flyFrom.top * (1f - r)).toInt()) }
                .layout { measurable, constraints ->
                    val wide = (flyFrom.width + (screenW.toPx() - flyFrom.width) * reveal()).toInt().coerceAtLeast(0)
                    val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                .padding(16.dp).graphicsLayer { alpha = (1f - reveal() / 0.4f).coerceIn(0f, 1f) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Txt("Lyrics", 16f, Modifier.weight(1f), weight = Bold)
            Box(Modifier.size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.29f)), contentAlignment = Alignment.Center) { Icon(G.Share, 15.2.dp) }
            Spacer(Modifier.width(16.dp))
            Box(Modifier.size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.29f)), contentAlignment = Alignment.Center) { Icon(G.Expand, 13.7.dp) }
            Spacer(Modifier.width(4.6.dp))
        }
    }
}

/** Where the lyrics page grows from: the card in the player, and its colour. */
object LyricsOpen {
    var from by mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
    var color by mutableStateOf(Color.Unspecified)
    /** The page has been built and stands at the line being sung, so it can grow out of the card. */
    var ready by mutableStateOf(false)
    /** The page shows chords laid on the lyrics; closing folds them first, so the lines go back into the card in place. */
    val chordsOpen get() = chordsOpenOf()
    var chordsOpenOf: () -> Boolean = { false }
    /** Closing has begun: the chords fold away before the page shrinks (Mark, 2026-12-01). */
    var closing by mutableStateOf(false)
}

/**
 * The chords laid on a song's lyrics, worked out once for a sheet and its lyrics: in the background while the player
 * shows ([ChordWarmup]), so the lyrics page finds them ready instead of working them out in its first frame (that made
 * opening it hitch, Mark 2026-12-10).
 */
object ChordLayout {
    private class Done(val sheet: ChordSheet, val words: Words?, val ms: Long, val timeline: ChordTimeline, val lyrics: ChordLyrics?)
    private var last: Done? = null

    @Synchronized
    fun of(sheet: ChordSheet, words: Words?, ms: Long): Pair<ChordTimeline, ChordLyrics?> {
        last?.let { if (it.ms == ms && it.sheet == sheet && it.words == words) return it.timeline to it.lyrics }
        val timeline = ChordTimeline.make(sheet, words, ms)
        val lyrics = if (words != null) ChordLyrics.make(timeline, words) else null
        last = Done(sheet, words, ms, timeline, lyrics)
        return timeline to lyrics
    }
}

/** Works out the song's chords on its lyrics in the background while the player shows, ready for the lyrics page. */
@Composable
private fun ChordWarmup(item: Item, words: Words) {
    val sheet = Chords.shapes(item) ?: return
    LaunchedEffect(sheet, words) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ChordLayout.of(sheet, words, item.track.seconds * 1000L) }
    }
}

/** A few lines around the one being sung, in a card under the player's controls; tap it for all of them. */
@Composable
fun LyricsCard(item: Item, color: Color, open: () -> Unit) {
    val state = Lyrics.of(item) as? Lyrics.State.Found ?: return
    val words = state.words
    ChordWarmup(item, words)
    // The same line lit as on the page: none before the first line is sung. Built again when it changes, not every tick.
    val at by remember(words) { androidx.compose.runtime.derivedStateOf { if (words.synced) words.lines.indexOfLast { it.ms <= Now.millis + 300 } else 0 } }
    // The full page grows out of this card (Mark's wish; Spotify just opens it): remember where the card is.
    var bounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val onOpen = { LyricsOpen.from = bounds; LyricsOpen.color = color; open() }
    Column(
        // Kept up to date while the page is open too, so it shrinks back to where the card is now (the player may have moved).
        Modifier.fillMaxWidth().padding(bottom = 16.dp).onGloballyPositioned { bounds = it.boundsInRoot(); if (LyricsOpen.from != null) LyricsOpen.from = bounds }
            .clip(RoundedCornerShape(12.dp)).background(color).press(0.98f, onOpen).padding(16.dp),
    ) {
        // As Spotify's card: share and full screen on two dark rounds of 32 dp, 48 dp apart. Share opens the share panel
        // with the card's lines on a lyrics card.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Lyrics", 16f, Modifier.weight(1f), weight = Bold)
            Box(
                Modifier.size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.29f)).label("Share lyrics")
                    .press(0.9f) { Ask.open = Ask.Kind.Share(key = item.key, lines = words.lines.drop(at.coerceAtLeast(0)).map { it.text }.filter { it.isNotBlank() }.take(4)) },
                contentAlignment = Alignment.Center,
            ) { Icon(G.Share, 15.2.dp) }
            Spacer(Modifier.width(16.dp))
            Box(Modifier.size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.29f)).label("Open full screen lyrics").press(0.9f, onOpen), contentAlignment = Alignment.Center) {
                Icon(G.Expand, 13.7.dp)
            }
            Spacer(Modifier.width(4.6.dp))
        }
        Spacer(Modifier.height(10.dp))
        // As on the lyrics page: the line before, the line being sung white with room around it, the next ones in a light
        // shade. All as big, so a line never wraps anew when it is sung (Mark, 2026-12-13).
        val from = (at - 1).coerceAtLeast(0)
        val dim = shade(color, 0.86f)
        words.lines.drop(from).take(4).forEachIndexed { j, line ->
            val now = words.synced && from + j == at
            val room = if (now) SUNG_ROOM else 0.dp
            androidx.compose.material3.Text(
                line.text.ifBlank { "\u266A" }, Modifier.padding(start = 4.4.dp, top = room, bottom = 16.dp + room),
                color = if (now || !words.synced) Color.White else dim, fontSize = LYRIC_SIZE.sp,
                lineHeight = (LYRIC_SIZE * 1.14f).sp, fontWeight = Bold, fontFamily = Sans, style = androidx.compose.ui.text.TextStyle(textGeometricTransform = narrow), maxLines = 6,
            )
        }
    }
}

/** Logging in to Navidrome. Nothing is written to the server; the password is turned into a token and forgotten. */
@Composable
fun LoginScreen(onBack: () -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val scope = rememberCoroutineScope()
    // After Use on a phone's server: its address and user in the fields; the password is yours to type.
    var address by remember { mutableStateOf(Navidrome.server ?: ServerOffer.chosen?.url ?: "") }
    var user by remember { mutableStateOf(Navidrome.user.ifEmpty { ServerOffer.chosen?.user ?: "" }) }
    androidx.compose.runtime.DisposableEffect(Unit) { if (!Navidrome.connected) Remote.look(true); onDispose { if (!Navidrome.connected) Remote.look(false) } }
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
            Txt("Log in to your own server to play its music here.", 14.5f, color = C.sub, lines = 3)
            Spacer(Modifier.height(28.dp))
            // A PixelPlayer phone that has a server: one tap puts it in the fields.
            ServerOffer.now?.takeIf { address.isEmpty() }?.let { o ->
                Box(Modifier.padding(bottom = 18.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF242424))) {
                    OfferRow(o) { ServerOffer.use(o); address = o.url; user = o.user }
                }
            }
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
                            if (problem == null) { password = ""; ServerOffer.loggedIn(); Toast.show("Connected to Navidrome"); onBack() }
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
            textStyle = TextStyle(color = C.text, fontSize = 16.sp, fontFamily = Sans, fontWeight = FontWeight.Medium, textGeometricTransform = narrow),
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
        data object SonosHome : Kind
        /** Navidrome's second address, such as its Tailscale one. */
        data object Away : Kind
        data object SonosCover : Kind
        data object Sleep : Kind
        data object Sort : Kind
        /** A room's sheet, or a group's ([group]); [from]: the group whose sheet it was opened from, where its arrow goes back to. */
        data class Room(val uuid: String, val group: Boolean = false, val from: String? = null) : Kind
        data class SavedIn(val key: String) : Kind
        data object Quality : Kind
        data object LogOut : Kind
        data object PhoneQuality : Kind
        /** Spotify's share panel for a song ([key]) or a list ([ref]); [lines] when it comes from the lyrics card. */
        data class Share(val key: String? = null, val ref: Ref? = null, val lines: List<String> = emptyList()) : Kind
        /** Which artist to go to, for a song with more than one. */
        data class Artists(val key: String) : Kind
        /** All of a song's credits. */
        data class Credits(val key: String) : Kind
        data class SongInfo(val key: String) : Kind
        data object Jam : Kind
        data object JamJoin : Kind
        /** Where the chords are kept: folders on the phone, the app's own, or Android's picker. */
        data object ChordsFolder : Kind
        /** The Client ID of your own Spotify app, pasted. */
        data object SpotifyClient : Kind
        data object SpotifyLogOut : Kind
    }
    var open by mutableStateOf<Kind?>(null)
}

@Composable
fun AskSheet(kind: Ask.Kind, open: (Ref) -> Unit) {
    val done = { Ask.open = null }
    // Naming a new playlist is a whole screen, as Spotify's, not a sheet.
    if (kind is Ask.Kind.NewPlaylist) {
        NewPlaylistScreen { name ->
            done()
            Lists.create(name, kind.songs.mapNotNull(Lib::item)) { id -> open(Ref.Playlist(id)) }
        }
        return
    }
    Sheet(Modifier.padding(bottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding())) {
        when (kind) {
            is Ask.Kind.NewPlaylist -> {}
            is Ask.Kind.Share -> {
                val what = kind.ref?.let { ShareWhat.of(Lib.open(it)) }
                    ?: kind.key?.let { k -> (Lib.item(k) ?: Now.queue.firstOrNull { it.key == k })?.let { ShareWhat.of(it) } }
                    ?: return@Sheet
                ShareSheet(what, kind.lines, done)
            }
            is Ask.Kind.Artists -> ArtistsSheet(kind.key, open, done)
            is Ask.Kind.Credits -> CreditsSheet(kind.key, open, done)
            is Ask.Kind.SongInfo -> SongInfoSheet(kind.key)
            Ask.Kind.Jam -> JamSheet(done)
            Ask.Kind.JamJoin -> JamJoinSheet(done)
            Ask.Kind.ChordsFolder -> ChordFolderSheet(done)
            is Ask.Kind.Rename -> {
                val name = Lists.yours().firstOrNull { it.first == kind.id }?.second ?: return@Sheet
                NameField("Rename playlist", name, "Save", start = name) { Lists.rename(kind.id, it); done() }
            }
            Ask.Kind.Name -> NameField("What should we call you?", "Your name", "Save", start = Store.name.ifBlank { Navidrome.user.replaceFirstChar { it.uppercase() } }) { Store.rename(it); done() }
            Ask.Kind.Sleep -> SleepSheet(done)
            is Ask.Kind.Room -> RoomSheet(kind.uuid, kind.group, kind.from, done)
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
                    Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { Prefs.changeWifi(kbps); done() }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt(label.first, 16f, Modifier.weight(1f), color = if (Prefs.wifi == kbps) C.green else C.text)
                        if (Prefs.wifi == kbps) Icon(G.Tick, 14.dp, C.green)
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
            Ask.Kind.SpotifyClient -> NameField("Client ID", "Paste it here", "Save", start = Spotify.clientId.takeIf { Spotify.builtIn.isEmpty() }.orEmpty()) { Spotify.setClient(it); done() }
            Ask.Kind.SpotifyLogOut -> {
                Txt("Log out of Spotify?", 20f, Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp), weight = Bold, lines = 2)
                Txt("Spotify songs you saw stay in your queue and recents.", 14f, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = C.sub, lines = 2)
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
                    OutlinePill("Cancel", onClick = done)
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.height(32.dp).clip(CircleShape).background(C.green).press(0.95f) { Spotify.logOut(); done() }.padding(horizontal = 15.dp), contentAlignment = Alignment.Center) {
                        Txt("Log out", 13f, color = Color.Black, weight = Bold)
                    }
                }
            }
            Ask.Kind.SonosHost -> NameField("Speaker address", "192.168.1.20", "Add") { Store.addSonosHost(it); Sonos.discover(); done(); Toast.show("Looking for the speaker") }
            // Empty clears it.
            Ask.Kind.SonosHome -> NameField("Home address", "192.168.1.10:4533", "Save", Prefs.sonosHome) { v ->
                if (v.isBlank() || SonosAddresses.normalize(v) != null) { Prefs.changeSonosHome(v); done() } else Toast.show("That isn't an address")
            }
            // Empty clears it.
            Ask.Kind.Away -> NameField("Tailscale address", "100.101.102.103", "Save", Navidrome.away.removePrefix("http://")) { v ->
                Navidrome.changeAway(v)?.let(Toast::show) ?: done()
            }
            Ask.Kind.SonosCover -> NameField("Cover address", "music.example.com", "Save", Prefs.sonosCover) { v ->
                if (v.isBlank() || SonosAddresses.normalizeCover(v) != null) { Prefs.changeSonosCover(v); done() } else Toast.show("Covers need an https address")
            }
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
                textStyle = TextStyle(color = C.text, fontSize = 28.sp, fontFamily = Sans, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, textGeometricTransform = narrow),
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

/**
 * Naming a new playlist on a whole screen, as Spotify's: on a dark grey fade, "Give your playlist a name", the name big
 * and bold over a line (the suggestion selected, so typing replaces it) and a green Create. Back leaves without one.
 * A blank name becomes the suggestion. Sizes and colours are from knowledge of the app, not measured.
 */
@Composable
private fun NewPlaylistScreen(onCreate: (String) -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val suggestion = remember { "My playlist #${Lists.yours().size + 1}" }
    var text by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(suggestion, androidx.compose.ui.text.TextRange(0, suggestion.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val create = { onCreate(text.text.trim().ifBlank { suggestion }) }
    Column(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color(0xFF535353), 0.7f to C.bg)).tap()
            // A drag stays here: the screen doesn't slide away as a sheet does.
            .pointerInput(Unit) { detectVerticalDragGestures { change, _ -> change.consume() } }
            .padding(top = top, bottom = keyboard).padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Txt("Give your playlist a name", 24f, weight = Bold, align = TextAlign.Center, lines = 2)
        Spacer(Modifier.height(40.dp))
        BasicTextField(
            text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
            textStyle = TextStyle(
                color = C.text, fontSize = 36.sp, fontFamily = Sans, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                textGeometricTransform = narrow, letterSpacing = (-0.019f * 36).sp,
            ),
            cursorBrush = SolidColor(C.green),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { create() }),
        )
        Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(1.dp).background(C.sub))
        Spacer(Modifier.height(40.dp))
        Box(Modifier.height(48.dp).clip(CircleShape).background(C.green).label("Create").press(0.96f) { create() }.padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
            Txt("Create", 16f, color = Color.Black, weight = Bold)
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
val QUALITY_TAGS = mapOf(0 to "Original", 24 to "Low", 96 to "Normal", 160 to "High", 320 to "Very high")

/** Spotify's streaming qualities with the line under each; 0 is the file as it is on the server, -1 automatic. */
val QUALITIES = listOf(
    -1 to ("Automatic" to "Adjusts your quality (not the original files) to suit your connection."),
    24 to ("Low" to "24 kbps \u2022 0.01 GB/hr"),
    96 to ("Normal" to "96 kbps \u2022 0.04 GB/hr"),
    160 to ("High" to "160 kbps \u2022 0.07 GB/hr"),
    320 to ("Very high" to "320 kbps \u2022 0.14 GB/hr"),
    0 to ("Original" to "The files as they are on your server"),
)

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
