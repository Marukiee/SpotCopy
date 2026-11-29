package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight.Companion.Bold
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Chords with the lyrics: on or off (remembered), and per song the capo and how far the sound is transposed. */
object Chords {
    private var shown by mutableStateOf<Boolean?>(null)
    var on: Boolean
        get() = shown ?: Store.flag("chords", false).also { shown = it }
        set(v) { shown = v; if (!sample) Store.setFlag("chords", v) }
    private val capos = mutableStateMapOf<String, Int>()
    private val shifts = mutableStateMapOf<String, Int>()
    /** The song whose chords are being pasted, while Add chords is open. */
    var adding by mutableStateOf<Item?>(null)
    var pasteText by mutableStateOf("")

    /** For screenshots in a debug build: a made-up sheet for the sample song Night Signal, and the colour of the chords. */
    var sample by mutableStateOf(false)
    var green by mutableStateOf(true)
    /** For screenshots: the moment the chords are shown at, instead of where the song is. */
    var at by mutableStateOf<Long?>(null)

    fun sheet(item: Item): ChordSheet? = if (sample && item.track.title == "Night Signal") ChordPro.parse(SAMPLE) else null

    fun capo(item: Item, sheet: ChordSheet) = capos[item.key] ?: sheet.capo
    fun shift(item: Item) = shifts[item.key] ?: 0
    fun setCapo(item: Item, v: Int) { capos[item.key] = v.coerceIn(0, 11) }
    fun setShift(item: Item, v: Int) { shifts[item.key] = v.coerceIn(-11, 11) }

    /** The chords to play for a song, with its capo and transposition. */
    fun shapes(item: Item): ChordSheet? = sheet(item)?.let { it.shapes(capo(item, it), shift(item)) }

    /** Made up, over the made-up lyrics of the sample song (tools/sample_music.py); its last line is sung twice. */
    private const val SAMPLE = """{key: Am}

{comment: Intro}
[Am] [F] [C] [G]

{comment: Verse}
[Am]Night [F]Signal
[C]Paper boats along the [G]harbour wall
[Am]Neon fading [F]into blue
[C]Slow down, the [G]road will wait

{comment: Chorus}
[F]Streetlights hum a [C]quiet tune
[G]Somewhere a window [Am]opens wide
[F]Every corner [G]knows our [Am]names
"""

    /** A made-up page from Ultimate Guitar, for the screenshot of Add chords. */
    const val PASTED = """Night Signal Chords by Kestrel Bay
Capo: 2nd fret

[Intro]
Am  F  C  G

[Verse]
Am    F
Night Signal
C                         G
Paper boats along the harbour wall
Am          F
Neon fading into blue
C             G
Slow down, the road will wait

[Chorus]
F                 C
Streetlights hum a quiet tune
G                  Am
Somewhere a window opens wide
F            G     Am
Every corner knows our names
"""
}

/**
 * Under the lyrics page's top bar: Chords on or off (Spotify's chosen chip: green with black text), and while on the
 * transposition and the capo. A song without chords gets Add chords instead.
 */
@Composable
fun ChordChips(item: Item, modifier: Modifier = Modifier) {
    val sheet = Chords.sheet(item)
    Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sheet == null) {
            Row(
                Modifier.height(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.29f)).press(0.96f) { Chords.pasteText = ""; Chords.adding = item }
                    .padding(start = 12.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(G.Plus, 12.dp)
                Spacer(Modifier.width(6.dp))
                Txt("Add chords", 13f, weight = Bold)
            }
            return@Row
        }
        Box(
            Modifier.height(32.dp).clip(CircleShape).background(if (Chords.on) C.green else Color.Black.copy(alpha = 0.29f))
                .press(0.96f) { Chords.on = !Chords.on }.padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) { Txt("Chords", 13f, color = if (Chords.on) Color.Black else Color.White, weight = Bold) }
        if (Chords.on) {
            val shift = Chords.shift(item)
            val capo = Chords.capo(item, sheet)
            Stepper(if (shift == 0) "Transpose" else "Transpose ${if (shift > 0) "+" else ""}$shift", { Chords.setShift(item, shift - 1) }) { Chords.setShift(item, shift + 1) }
            Stepper(if (capo == 0) "No capo" else "Capo $capo", { Chords.setCapo(item, capo - 1) }) { Chords.setCapo(item, capo + 1) }
        }
    }
}

/** A label between a minus and a plus, as one pill. */
@Composable
private fun Stepper(label: String, minus: () -> Unit, plus: () -> Unit) {
    Row(Modifier.height(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.29f)), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp, 32.dp).label("Lower").press(0.9f, minus), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp, 1.8.dp).background(Color.White))
        }
        Txt(label, 13f, weight = Bold)
        Box(Modifier.size(36.dp, 32.dp).label("Higher").press(0.9f, plus), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp, 1.8.dp).background(Color.White))
            Box(Modifier.size(1.8.dp, 10.dp).background(Color.White))
        }
    }
}

/** The chords over the words, the row played now white and held where the lyrics hold their line; tap a row to go there. */
@Composable
fun ChordList(timeline: ChordTimeline, dim: Color, atMs: Long, textEnd: androidx.compose.ui.unit.Dp = 24.dp) {
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val at = if (timeline.synced) timeline.index(atMs) else -1
    val hold = with(density) { (260.dp - 22.9.dp).toPx() }
    LaunchedEffect(at) {
        if (at < 0) return@LaunchedEffect
        val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }
        if (info != null && Prefs.reduce) list.scrollBy(info.offset - hold)
        else if (info != null) list.animateScrollBy(info.offset - hold, tween(450, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        else list.scrollToItem(at, -hold.toInt())
    }
    LazyColumn(state = list, contentPadding = PaddingValues(start = 16.4.dp, end = textEnd, top = 22.9.dp, bottom = 400.dp)) {
        itemsIndexed(timeline.rows) { i, row ->
            val now = !timeline.synced || i == at
            val sung = timeline.synced && at >= 0 && i < at
            val time = row.ms
            ChordRowView(row.line, now, sung, dim, if (time != null && timeline.synced) Modifier.press(0.98f) { Now.seekMs(time) } else Modifier)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChordRowView(line: ChordLine, now: Boolean, sung: Boolean, dim: Color, modifier: Modifier) {
    val text by animateColorAsState(if (now) Color.White else dim, tween(160), label = "chordline")
    val chord by animateColorAsState(
        if (!Chords.green) (if (now) Color.White else dim) else if (now) C.green else C.green.copy(alpha = if (sung) 0.55f else 0.8f),
        tween(160), label = "chord",
    )
    val style = TextStyle(fontFamily = Sans, fontWeight = Bold, textGeometricTransform = narrow)
    when (line.kind) {
        ChordKind.Section -> androidx.compose.material3.Text(
            line.text, modifier.padding(top = 8.dp, bottom = 6.dp), color = dim.copy(alpha = 0.8f), fontSize = 14.sp, style = style,
        )
        ChordKind.Blank -> Spacer(Modifier.height(4.dp))
        ChordKind.Tab -> androidx.compose.material3.Text(
            line.text, modifier.padding(bottom = 2.dp), color = dim, fontSize = 12.sp, style = TextStyle(fontFamily = FontFamily.Monospace), softWrap = false,
        )
        ChordKind.Chords -> FlowRow(modifier.padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            line.parts.forEach { p ->
                p.chord?.let { androidx.compose.material3.Text(it, color = chord, fontSize = 16.sp, style = style) }
                p.text.trim().takeIf { it.isNotEmpty() }?.let { androidx.compose.material3.Text(it, color = text, fontSize = 16.sp, style = style) }
            }
        }
        ChordKind.Words -> {
            val hasChords = line.chords.isNotEmpty()
            FlowRow(modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(5.5.dp)) {
                chordWords(line.parts).forEach { word ->
                    Row {
                        word.forEach { piece ->
                            Column {
                                if (hasChords) androidx.compose.material3.Text(
                                    piece.chord ?: " ", Modifier.padding(end = if (piece.chord != null) 6.dp else 0.dp),
                                    color = chord, fontSize = 15.sp, lineHeight = 18.sp, style = style, softWrap = false,
                                )
                                androidx.compose.material3.Text(
                                    piece.text, color = text, fontSize = 20.7.sp, lineHeight = (20.7f * 1.14f).sp, style = style, softWrap = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A piece of a word: the chord played on its first letter, if any. */
data class ChordPiece(val chord: String?, val text: String)

/** A line's words, each split where a chord falls inside it, so a word and its chords always wrap together. */
fun chordWords(parts: List<ChordPart>): List<List<ChordPiece>> {
    val words = mutableListOf<List<ChordPiece>>()
    var word = mutableListOf<ChordPiece>()
    var pending: String? = null
    fun end() { if (word.isNotEmpty()) { words += word; word = mutableListOf() } }
    for (part in parts) {
        if (part.chord != null) {
            pending?.let { end(); words += listOf(ChordPiece(it, "")) }
            pending = part.chord
        }
        for (c in part.text) {
            when {
                c == ' ' -> end()
                pending != null -> { word += ChordPiece(pending, c.toString()); pending = null }
                word.isEmpty() -> word += ChordPiece(null, c.toString())
                else -> word[word.size - 1] = word.last().let { it.copy(text = it.text + c) }
            }
        }
    }
    end()
    pending?.let { words += listOf(ChordPiece(it, "")) }
    return words
}

/**
 * Add chords for one song, over everything: paste a sheet from Ultimate Guitar (or ChordPro), see it converted under it
 * and how well it follows the lyrics, then save.
 */
@Composable
fun AddChordsPage(item: Item, onClose: () -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var text by remember { mutableStateOf(Chords.pasteText) }
    val sheet = remember(text) { ChordText.sheet(text) }
    val lyrics = (Lyrics.of(item) as? Lyrics.State.Found)?.words
    val timeline = remember(sheet, lyrics) { ChordTimeline.make(sheet, lyrics, item.track.seconds * 1000L) }
    androidx.activity.compose.BackHandler { onClose() }
    Column(Modifier.fillMaxSize().background(C.bg).tap().padding(top = top, bottom = nav)) {
        Box(Modifier.fillMaxWidth().height(56.dp)) {
            Box(Modifier.padding(start = 4.dp).size(48.dp).align(Alignment.CenterStart).label("Close").press(0.9f, onClose), contentAlignment = Alignment.Center) { Icon(G.Close, 16.dp) }
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt("Add chords", 16f, weight = Bold)
                Txt(item.track.title, 12f, color = C.sub)
            }
            Box(
                Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).height(32.dp).clip(CircleShape)
                    .background(if (sheet.isEmpty) Color.White.copy(alpha = 0.3f) else Color.White).press(0.96f) { if (!sheet.isEmpty) onClose() }.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) { Txt("Save", 13f, color = Color.Black, weight = Bold) }
        }
        Column(Modifier.padding(horizontal = 16.dp).weight(1f)) {
            Txt("Paste the chords from Ultimate Guitar", 13f, Modifier.padding(top = 8.dp, bottom = 8.dp), color = C.sub, weight = Bold)
            Box(Modifier.fillMaxWidth().weight(0.9f).clip(RoundedCornerShape(8.dp)).background(C.tile).padding(12.dp)) {
                BasicTextField(
                    text, { text = it }, Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    textStyle = TextStyle(color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp),
                    cursorBrush = SolidColor(C.green),
                )
                if (text.isEmpty()) Txt("Copy the chords on the song's page and paste them here", 13f, color = C.dim, lines = 2)
            }
            Row(Modifier.padding(top = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val follows = timeline.synced && timeline.matched > 0
                Box(Modifier.size(18.dp).clip(CircleShape).background(if (follows) C.green else C.dim), contentAlignment = Alignment.Center) {
                    Icon(G.CheckSmall, 10.dp, Color.Black)
                }
                Spacer(Modifier.width(8.dp))
                Column {
                    Txt(
                        when {
                            sheet.isEmpty -> "Preview"
                            follows -> "Follows the lyrics: ${timeline.matched} of ${timeline.sung} lines"
                            else -> "No synced lyrics: the chords scroll with the song"
                        }, 13f, weight = Bold,
                    )
                    if (!sheet.isEmpty) Txt(
                        listOfNotNull(if (sheet.chords.size == 1) "1 chord" else "${sheet.chords.size} chords", if (sheet.capo > 0) "capo ${sheet.capo}" else null, sheet.key?.let { "key $it" })
                            .joinToString(" • "), 12f, color = C.sub,
                    )
                }
            }
            Box(Modifier.fillMaxWidth().weight(1.1f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1A1A1A))) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                    ChordTimeline.untimed(sheet).rows.forEach { row -> ChordRowView(row.line, true, false, C.sub, Modifier.padding(horizontal = 12.dp)) }
                }
            }
        }
    }
}
