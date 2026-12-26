package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import android.content.Context
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight.Companion.Bold
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Chords with the lyrics: on or off (remembered), the chords library (a folder of ChordPro files, the app's own or one
 * picked by the user such as a Syncthing folder shared with the Mac), and per song the capo and transposition.
 */
object Chords {
    private var shown by mutableStateOf<Boolean?>(null)
    var on: Boolean
        get() = shown ?: Store.flag("chords", false).also { shown = it }
        set(v) { shown = v; if (!sample) Store.setFlag("chords", v) }
    private var green by mutableStateOf<Boolean?>(null)
    /** Every chord in Spotify's green; off (the default) the chords have the words' colour and the line playing now is green. */
    var allGreen: Boolean
        get() = green ?: Store.flag("chordsAllGreen", false).also { green = it }
        set(v) { green = v; Store.setFlag("chordsAllGreen", v) }

    /** The sheets in the chords folder, read in the background. */
    var entries by mutableStateOf<List<ChordEntry>>(emptyList())
        private set
    /** While the folder is being read; and when it was read last (ms), for Songs with chords. */
    var reading by mutableStateOf(false)
        private set
    var readAt by mutableStateOf(0L)
        private set
    /** Watches a folder opened directly, so sheets Syncthing brings in show up by themselves while the app is open. */
    private var watcher: android.os.FileObserver? = null
    private var soon: kotlinx.coroutines.Job? = null
    private val found = HashMap<String, ChordEntry?>()
    private var context: Context? = null
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

    /**
     * Your own capo and transposition per song as set on this phone (with when), and as set on any device (from the
     * speelstand files in a picked chords folder). The newest per song counts.
     */
    private val plays = mutableStateMapOf<String, PlayStates.State>()
    private var sharedPlays by mutableStateOf<Map<String, PlayStates.State>>(emptyMap())
    /** The way of playing each chord picked last, as its shape ("x32010"), so a change in how the list is worked out never moves it. */
    private val variants = mutableStateMapOf<String, String>()

    /** The song whose chords are being pasted or edited, while Add chords is open. */
    var adding by mutableStateOf<Item?>(null)
    var pasteText by mutableStateOf("")
    /** The chord whose shapes show, while its card is open. */
    var card by mutableStateOf<String?>(null)
    /** What the last import found, while its list shows. */
    var imported by mutableStateOf<List<ImportRow>?>(null)

    /** For screenshots in a debug build: a made-up sheet for the sample song Night Signal. */
    var sample by mutableStateOf(false)
    /** For screenshots: the moment the chords are shown at, instead of where the song is. */
    var at by mutableStateOf<Long?>(null)

    fun init(context: Context) {
        this.context = context.applicationContext
        val saved = Store.text("chordPlay")
        if (saved.isNotEmpty()) plays.putAll(PlayStates.decode(saved))
        else {
            // From before sharing: the capo and transposition kept on this phone, as an old change (a newer one elsewhere wins).
            val capos = HashMap<String, Int>(); val shifts = HashMap<String, Int>()
            readMap("chordCapo", capos); readMap("chordShift", shifts)
            for (key in capos.keys + shifts.keys) plays[key] = PlayStates.State(capos[key], shifts[key] ?: 0, 1)
        }
        runCatching { val o = org.json.JSONObject(Store.text("chordShapes").ifEmpty { "{}" }); o.keys().forEach { variants[it] = o.getString(it) } }
        reload()
    }

    /** What was read of each file, by ref with when it last changed, so reading the folder again only reads what changed. */
    private var cache = HashMap<String, Pair<Long, ChordEntry?>>()

    /**
     * Reads the folder again: files that came from the Mac (through Syncthing) show up. Only new and changed files are
     * read; Syncthing's conflict copies are left out, as they would compete with the real sheet.
     */
    fun reload() {
        val ctx = context ?: return
        val known = cache
        val shown = entries
        reading = true
        watch()
        scope.launch {
            val (read, kept, same) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val kept = HashMap<String, Pair<Long, ChordEntry?>>()
                val files = ChordFolder.files(ctx).filter { f ->
                    f.name.substringAfterLast('.', "").lowercase() in ChordMatch.extensions && !f.name.startsWith(".") && !f.name.contains(".sync-conflict-")
                }
                for (f in files) {
                    val before = known[f.ref]
                    kept[f.ref] = if (before != null && before.first == f.changed && f.changed != 0L) before
                    else f.changed to ChordFolder.read(ctx, f.ref)?.let { ChordEntry(f.name, f.ref, ChordPro.parse(it), ChordEntry.isAuto(it)) }?.takeIf { !it.sheet.isEmpty }
                }
                val read = kept.values.mapNotNull { it.second }.sortedBy { it.name }
                Triple(read, kept, read == shown)
            }
            cache = kept
            // Only when a file came, went or changed: the lyrics page reads the folder each time it opens, and matching
            // every sheet to the song again on the next open made it hitch (Mark, 2026-12-12).
            if (!same || entries !== shown) {
                found.clear()
                entries = read
            }
            // Capo and transposition of all devices, and this phone's own file (also the first time a folder is picked).
            sharedPlays = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ChordFolder.readPlays(ctx) }
            writePlays()
            readAt = System.currentTimeMillis()
            reading = false
        }
    }

    /** Reads the folder again a moment after files in it changed (Syncthing writes a file in steps). */
    private fun watch() {
        val dir = ChordFolder.path
        if (dir == null) { watcher?.stopWatching(); watcher = null; return }
        if (watcher != null) return
        val events = android.os.FileObserver.CLOSE_WRITE or android.os.FileObserver.MOVED_TO or android.os.FileObserver.MOVED_FROM or android.os.FileObserver.DELETE or android.os.FileObserver.CREATE
        watcher = object : android.os.FileObserver(dir, events) {
            override fun onEvent(event: Int, path: String?) {
                if (path == null || path.startsWith(".")) return
                scope.launch { soon?.cancel(); soon = scope.launch { kotlinx.coroutines.delay(1500); reload() } }
            }
        }.also { it.startWatching() }
    }

    /** A different folder was chosen: stop watching the old one (the next read watches the new one). */
    fun folderChanged() { watcher?.stopWatching(); watcher = null }

    /** The phone's name and its own id (made once, then kept), for its speelstand file. */
    private val device: Pair<String, String> by lazy {
        val ctx = context
        val name = ctx?.let { runCatching { android.provider.Settings.Global.getString(it.contentResolver, "device_name") }.getOrNull() } ?: android.os.Build.MODEL ?: "Phone"
        var id = Store.text("chordDevice")
        if (id.isEmpty()) { id = java.util.UUID.randomUUID().toString().replace("-", "").take(6); Store.setText("chordDevice", id) }
        name to id
    }

    /** Keeps this phone's capo and transposition: in its settings, and in its own file in a picked chords folder. */
    private fun writePlays() {
        if (sample) return
        val states = plays.toMap()
        Store.setText("chordPlay", PlayStates.encode(states, device.first))
        val ctx = context ?: return
        if (!ChordFolder.shared) return
        val (name, id) = device
        scope.launch(kotlinx.coroutines.Dispatchers.IO) { ChordFolder.writePlays(ctx, states, name, id) }
    }

    /** The newest capo and transposition for a song, of this phone and the other devices. */
    private fun play(item: Item): PlayStates.State? {
        val key = songKey(item)
        return PlayStates.merge(listOfNotNull(plays[key]?.let { mapOf(key to it) }, sharedPlays[key]?.let { mapOf(key to it) }))[key]
    }

    private fun setPlay(item: Item, capo: Int?, transpose: Int, simplify: Boolean = simple(item)) {
        plays[songKey(item)] = PlayStates.State(capo, transpose, maxOf(System.currentTimeMillis(), (play(item)?.changed ?: 0) + 1), simplify)
        writePlays()
    }

    fun key(item: Item) = SongKey(item.track.title, item.track.artist, item.album.title, item.track.seconds * 1000L)

    /** The library's sheet for a song, found by its title and artist. */
    fun entry(item: Item): ChordEntry? {
        val list = entries
        // A real sheet before one the chord tool made (until the tool clears its own away the next night).
        if (!found.containsKey(item.key)) found[item.key] = ChordMatch.sheet(key(item), list.filter { !it.auto }) ?: ChordMatch.sheet(key(item), list)
        return found[item.key]
    }

    fun sheet(item: Item): ChordSheet? {
        if (sample && item.track.title == "Night Signal" && entries.isEmpty()) return ChordPro.parse(SAMPLE)
        return entry(item)?.sheet
    }

    /** The file's text when Add chords opened, to notice a change from another device before saving over it. */
    private var openedText: String? = null

    /**
     * Saves pasted or edited chords for a song, over its earlier file if it had one; what was there is kept as a version.
     * When the file changed on another device since Add chords opened, that text is kept as a version too (saving keeps
     * whatever is on disk), and a short message says so.
     */
    fun save(item: Item, sheet: ChordSheet) {
        val ctx = context ?: return
        val earlier = entry(item)?.ref
        val opened = openedText
        openedText = null
        scope.launch {
            val changed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val onDisk = earlier?.let { ChordFolder.read(ctx, it) }
                ChordFolder.write(ctx, earlier, ChordMatch.fileName(item.track.title, item.track.artist), ChordPro.format(ChordMatch.forSong(sheet, key(item))))
                onDisk != null && opened != null && onDisk != opened
            }
            if (changed) Toast.show("Changed on another device: both kept")
            reload()
        }
    }

    /**
     * Approves a sheet the chord tool made: the same file without its first lines starting with # (the mark and the
     * certainty), what was there kept as a version. Then it shows in Songs with chords, and the tool leaves it alone.
     */
    fun approve(item: Item) {
        val ctx = context ?: return
        val e = entry(item)?.takeIf { it.auto } ?: return
        scope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ChordFolder.read(ctx, e.ref)?.let { text ->
                    ChordFolder.write(ctx, e.ref, e.name, text.lines().dropWhile { it.removePrefix("\uFEFF").startsWith("#") }.joinToString("\n"))
                }
            }
            reload()
            Toast.show("Added to Songs with chords")
        }
    }

    /** The song whose old versions show, while Chord history is open. */
    var history by mutableStateOf<Item?>(null)

    /**
     * The name of a song's versions folder: its own file's name; for a song whose file is gone, the name it gets when saved,
     * or else the versions folder whose newest version is this song's (a removed file that had another name).
     */
    private fun stem(item: Item): String? {
        entry(item)?.let { return ChordVersions.stem(it.name) }
        val ctx = context ?: return null
        val usual = ChordVersions.stem(ChordMatch.fileName(item.track.title, item.track.artist))
        if (ChordFolder.versions(ctx, usual).isNotEmpty()) return usual
        return ChordFolder.versionStems(ctx).firstOrNull { stem ->
            val newest = ChordFolder.versions(ctx, stem).firstOrNull()?.let { ChordFolder.read(ctx, it.ref) }?.let(ChordPro::parse)
            newest != null && ChordMatch.rank(newest.title.orEmpty(), newest.artist.orEmpty(), key(item)) != null
        }
    }

    /** The song's old versions, newest first (read from the folder, so call it off the main thread). */
    fun versions(item: Item): List<ChordFolder.Item> = context?.let { ctx -> stem(item)?.let { ChordFolder.versions(ctx, it) } }.orEmpty()

    fun read(ref: String): String? = context?.let { ChordFolder.read(it, ref) }

    /** Puts an old version back; what is there now becomes a version first. */
    fun restore(item: Item, version: ChordFolder.Item) {
        val ctx = context ?: return
        val ref = entry(item)?.ref
        scope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                // A removed file comes back under the name it had (its versions folder's name).
                val name = entry(item)?.name ?: (stem(item) ?: ChordVersions.stem(ChordMatch.fileName(item.track.title, item.track.artist))) + ".cho"
                ChordFolder.read(ctx, version.ref)?.let { ChordFolder.write(ctx, ref, name, it) }
            }
            reload()
            Toast.show("Chords restored")
        }
    }

    fun remove(item: Item) {
        val ctx = context ?: return
        val ref = entry(item)?.ref ?: return
        scope.launch { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ChordFolder.delete(ctx, ref) }; reload() }
    }

    /** Opens Add chords: empty for a song without chords, with its chords for one that has them. */
    fun edit(item: Item) {
        pasteText = sheet(item)?.let(ChordPro::format) ?: ""
        openedText = null
        entry(item)?.ref?.let { ref -> context?.let { ctx -> scope.launch { openedText = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ChordFolder.read(ctx, ref) } } } }
        adding = item
    }

    private fun songKey(item: Item) = PlayStates.key(item.track.artist, item.track.title)
    fun capo(item: Item, sheet: ChordSheet) = play(item)?.capo ?: sheet.capo
    fun shift(item: Item) = play(item)?.transpose ?: 0
    fun setCapo(item: Item, v: Int) = setPlay(item, v.coerceIn(0, 11), shift(item))
    fun setShift(item: Item, v: Int) = setPlay(item, play(item)?.capo, v.coerceIn(-11, 11))
    /**
     * Every chord of this song as its plain chord (Ultimate Guitar's Simplify), kept per song with its capo and
     * transposition (Mark, 2026-12-26: "per nummer"); off by default. The sheet itself stays as written.
     */
    fun simple(item: Item) = play(item)?.simplify ?: false
    fun setSimple(item: Item, v: Boolean) = setPlay(item, play(item)?.capo, shift(item), v)
    /** Which way of playing a chord was picked last (its place in ChordShapes.voicings), remembered on this phone. */
    fun variant(chord: String): Int {
        val shape = variants[chord] ?: return 0
        return ChordShapes.voicings(chord).indexOfFirst { it.text == shape }.coerceAtLeast(0)
    }
    fun setVariant(chord: String, v: Int) {
        val shapes = ChordShapes.voicings(chord)
        if (v !in shapes.indices) return
        variants[chord] = shapes[v].text
        if (!sample) Store.setText("chordShapes", org.json.JSONObject(variants.toMap()).toString())
    }

    private fun readMap(key: String, into: MutableMap<String, Int>) = runCatching {
        val o = org.json.JSONObject(Store.text(key).ifEmpty { "{}" })
        o.keys().forEach { into[it] = o.getInt(it) }
    }

    /** The chords to play for a song, with its capo and transposition. */
    fun shapes(item: Item): ChordSheet? = sheet(item)?.let { it.shapes(capo(item, it), shift(item)) }?.let { if (simple(item)) it.simplified() else it }

    /** One line of an import's list: the file, the song it went with, or why not (and the kept file, to link by hand). */
    data class ImportRow(val file: String, val song: String? = null, val problem: String? = null, val savedRef: String? = null)

    /** Reads chord files (or every file in a picked folder), saves each with the song it goes with, and lists what happened. */
    fun import(files: List<Pair<String, () -> String?>>) {
        val ctx = context ?: return
        scope.launch {
            val rows = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val songs = ChordMatch.SongIndex(Lib.all) { key(it) }
                var current = entries
                val out = mutableListOf<ImportRow>()
                for ((name, text) in files.filter { (n, _) -> n.substringAfterLast('.', "").lowercase() in ChordImport.extensions && !n.startsWith(".") }) {
                    val content = text() ?: run { out += ImportRow(name, problem = "Couldn't be read"); null } ?: continue
                    val sheets = ChordImport.read(name, content)
                    if (sheets.isEmpty()) out += ImportRow(name, problem = "No chord sheet in this file")
                    for (f in sheets) {
                        val label = if (sheets.size > 1) "$name: ${f.title}" else name
                        if (f.onlyLink) { out += ImportRow(label, problem = "Only a link to the tab, not the chords: paste them with Add chords"); continue }
                        if (f.sheet.isEmpty) { out += ImportRow(label, problem = if (f.sheet.lines.any { it.kind == ChordKind.Tab }) "Only tablature, no chords" else "No chords in this file"); continue }
                        val song = songs.song(f.title, f.artist)
                        if (song != null) {
                            val earlier = ChordMatch.sheet(key(song), current)?.ref
                            val ref = ChordFolder.write(ctx, earlier, ChordMatch.fileName(song.track.title, song.track.artist), ChordPro.format(ChordMatch.forSong(f.sheet, key(song))))
                            if (ref != null) current = current.filter { it.ref != ref } + ChordEntry(ref, ref, ChordMatch.forSong(f.sheet, key(song)))
                            out += ImportRow(label, song = "${song.track.title} \u2022 ${song.track.artist}")
                        } else {
                            // Kept under its own name: it links by itself once the song is in the library, or by hand now.
                            val own = SongKey(f.title, f.artist)
                            val ref = ChordFolder.write(ctx, null, ChordMatch.fileName(f.title, f.artist), ChordPro.format(ChordMatch.forSong(f.sheet, own)))
                            val who = if (f.artist.isEmpty()) "" else " by ${f.artist}"
                            out += ImportRow(label, problem = "No song called \u201C${f.title}\u201D$who in your library", savedRef = ref)
                        }
                    }
                }
                out
            }
            reload()
            imported = rows
        }
    }

    /** Links a sheet that found no song to the one picked by hand: the file then carries that song's title and artist. */
    fun link(ref: String, item: Item) {
        val ctx = context ?: return
        scope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ChordFolder.read(ctx, ref)?.let { ChordFolder.write(ctx, ref, "", ChordPro.format(ChordMatch.forSong(ChordPro.parse(it), key(item)))) }
            }
            reload()
        }
    }

    /** Made up, over the made-up lyrics of the sample song (tools/sample_music.py); its last line is sung twice. */
    private const val SAMPLE = """{key: Am}

{comment: Intro}
{start_of_tab}
e|-----------------|-----------------|
B|-----1-------1---|-----1-------1---|
G|---2-------2-----|---2-------2-----|
D|-2-------2-------|-3-------3-------|
A|-----------------|-----------------|
E|-----------------|-----------------|
   PM---------------------------------|
{end_of_tab}

{start_of_tab}
e|-----------------|-----------------|
B|-----1-------1---|-----3-------3---|
G|---0-------0-----|---0-------0-----|
D|-2-------2-------|-0-------0-------|
A|-3-------3-------|-2-------2-------|
E|-----------------|-3---------------|
   PM---------------|
{end_of_tab}
[Am] [F] [C] [G]

{comment: Verse}
[Am7]Night [Fmaj7]Signal
[Csus2]Paper boats along the [G/B]harbour wall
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
 * Under the lyrics page's top bar, for a song with chords: Chords on or off (Spotify's chosen chip: green with black
 * text), and while on the transposition and the capo.
 */
@Composable
fun ChordChips(item: Item, modifier: Modifier = Modifier) {
    val sheet = Chords.sheet(item)
    Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // A song without chords shows nothing here: Add chords is in the menu behind the three dots.
        if (sheet == null) return@Row
        val chip by animateColorAsState(if (Chords.on) C.green else Color.Black.copy(alpha = 0.29f), tween(220), label = "chordschip")
        val chipText by animateColorAsState(if (Chords.on) Color.Black else Color.White, tween(220), label = "chordschiptext")
        Box(
            Modifier.height(32.dp).clip(CircleShape).background(chip)
                .press(0.96f) { Chords.on = !Chords.on }.padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) { Txt("Chords", 13f, color = chipText, weight = Bold) }
        // Transpose and capo fade in as the chords come in, and out as they go (just a fade: Mark, 2026-11-30).
        androidx.compose.animation.AnimatedVisibility(
            Chords.on,
            enter = androidx.compose.animation.fadeIn(tween(260, 60)),
            exit = androidx.compose.animation.fadeOut(tween(180)),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val shift = Chords.shift(item)
                val capo = Chords.capo(item, sheet)
                Stepper("Transpose", if (shift == 0) null else signed(shift), TRANSPOSE_WIDEST, { Chords.setShift(item, shift - 1) }) { Chords.setShift(item, shift + 1) }
                Stepper(if (capo == 0) "No capo" else "Capo", if (capo == 0) null else "$capo", CAPO_WIDEST, { Chords.setCapo(item, capo - 1) }) { Chords.setCapo(item, capo + 1) }
            }
        }
    }
}

private fun signed(n: Int) = if (n > 0) "+$n" else "$n"

/** Every label and number a stepper can show, so it keeps the width of the widest and never jumps (Mark, 2026-11-30). */
private val TRANSPOSE_WIDEST = (-11..11).map { "Transpose" to (if (it == 0) null else signed(it)) }
private val CAPO_WIDEST = (0..11).map { if (it == 0) "No capo" to null else "Capo" to "$it" }

/** A label between a minus and a plus, as one pill, as wide as the widest of [widest] whatever it shows now. */
@Composable
private fun Stepper(label: String, value: String?, widest: List<Pair<String, String?>>, minus: () -> Unit, plus: () -> Unit) {
    Row(Modifier.height(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.29f)), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp, 32.dp).label("Lower").press(0.9f, minus), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp, 1.8.dp).background(Color.White))
        }
        // The number set apart from the word, with room between them (Mark, 2026-11-30). Unseen copies of every possible
        // text hold the widest width; the one shown sits in the middle of it.
        Box(contentAlignment = Alignment.Center) {
            widest.forEach { (l, v) ->
                Row(Modifier.graphicsLayer { alpha = 0f }) {
                    Txt(l, 13f, weight = Bold)
                    if (v != null) Txt(v, 13f, Modifier.padding(start = 7.dp), weight = Bold)
                }
            }
            Row {
                Txt(label, 13f, weight = Bold)
                if (value != null) Txt(value, 13f, Modifier.padding(start = 7.dp), weight = Bold)
            }
        }
        Box(Modifier.size(36.dp, 32.dp).label("Higher").press(0.9f, plus), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp, 1.8.dp).background(Color.White))
            Box(Modifier.size(1.8.dp, 10.dp).background(Color.White))
        }
    }
}

/** The chords over the words, the row played now white and held where the lyrics hold their line; tap a row to go there. */
@Composable
fun ChordList(timeline: ChordTimeline, dim: Color, atMs: Long, textEnd: androidx.compose.ui.unit.Dp = 24.dp, unfold: () -> Float = { 1f }) {
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val at = if (timeline.synced) timeline.index(atMs) else -1
    // As the lyrics with chords: held high, so more of what is still to come shows (Mark, 2026-12-02).
    val hold = with(density) { (150.dp - 22.9.dp).toPx() }
    LaunchedEffect(at) {
        if (at < 0) return@LaunchedEffect
        val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }
        if (info != null && Prefs.reduce) list.scrollBy(info.offset - hold)
        else if (info != null) list.animateScrollBy(info.offset - hold, tween(450, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        else list.scrollToItem(at, -hold.toInt())
    }
    // While the chord rows open or close, the line played now stays where it is held, instead of sliding down as the rows
    // above it grow.
    val atNow by androidx.compose.runtime.rememberUpdatedState(at)
    LaunchedEffect(Unit) {
        var moving = false
        androidx.compose.runtime.snapshotFlow { unfold() }.collect { k ->
            if (atNow >= 0 && (k < 1f || moving)) list.scrollToItem(atNow, -hold.toInt())
            moving = k < 1f
        }
    }
    val tabChars = remember(timeline) { timeline.rows.filter { it.line.kind == ChordKind.Tab }.maxOfOrNull { it.line.text.trimEnd().length } ?: 0 }
    androidx.compose.runtime.CompositionLocalProvider(LocalTabChars provides tabChars) {
    LazyColumn(state = list, contentPadding = PaddingValues(start = 16.4.dp, end = textEnd, top = 22.9.dp, bottom = 400.dp)) {
        itemsIndexed(timeline.rows) { i, row ->
            val now = !timeline.synced || i == at
            val sung = timeline.synced && at >= 0 && i < at
            val time = row.ms
            ChordRowView(row.line, now, sung, dim, if (time != null && timeline.synced) Modifier.press(0.98f) { Now.seekMs(time) } else Modifier, playing = timeline.synced && i == at, unfold = unfold)
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChordRowView(line: ChordLine, now: Boolean, sung: Boolean, dim: Color, modifier: Modifier, playing: Boolean = false, tappable: Boolean = true, unfold: () -> Float = { 1f }, asWritten: Boolean = false) {
    val text by animateColorAsState(if (now) Color.White else dim, tween(160), label = "chordline")
    // By default the chords have the words' colour and the line playing now has them green; or all green (Settings).
    val chord by animateColorAsState(
        if (!Chords.allGreen) (if (playing) C.green else if (now) Color.White else dim) else if (now) C.green else C.green.copy(alpha = if (sung) 0.55f else 0.8f),
        tween(160), label = "chord",
    )
    // A tap on a chord shows how to play it.
    fun Modifier.card(name: String) = if (tappable && name.isNotEmpty()) this.tap { Chords.card = name } else this
    // The same chord right after itself shows once (Mark, 2026-12-26: "1 keer is goed"); the editor shows the sheet as written.
    val repeated = if (asWritten) List(line.parts.size) { false } else line.repeated
    val style = TextStyle(fontFamily = Sans, fontWeight = Bold, textGeometricTransform = narrow)
    when (line.kind) {
        ChordKind.Section -> androidx.compose.material3.Text(
            line.text, modifier.opening(unfold).padding(top = 8.dp, bottom = 6.dp), color = dim.copy(alpha = 0.8f), fontSize = 14.sp, style = style,
        )
        ChordKind.Blank -> Spacer(Modifier.height(4.dp))
        // Tab as a staff in the app's look; text that isn't string lines ("e|---") keeps the even cells.
        ChordKind.Tab -> {
            val staff = remember(line.text) { TabStaff.parse(line.text) }
            if (staff != null) TabStaffView(staff, text, modifier.padding(top = 4.dp, bottom = 12.dp))
            else TabBlock(line.text, text, modifier.padding(bottom = if (line.text.contains('\n')) 10.dp else 2.dp))
        }
        ChordKind.Chords -> FlowRow(modifier.opening(unfold).padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), itemVerticalAlignment = Alignment.Bottom) {
            line.parts.forEachIndexed { i, p ->
                // Other names (Simplify, Transpose, Capo) fade into each other.
                p.chord?.takeUnless { repeated[i] }?.let { name -> androidx.compose.animation.Crossfade(name, Modifier.card(name), tween(240), label = "chordname") { n -> androidx.compose.material3.Text(n, color = chord, fontSize = 16.sp, style = style) } }
                // Repeats and bar lines don't show as words: the repeat comes small after the last chord.
                p.text.trim().takeIf { it.isNotEmpty() && !ChordLine.onlyMarks(it) }?.let { androidx.compose.material3.Text(it, color = text, fontSize = 16.sp, style = style) }
            }
            line.repeat?.let { r ->
                androidx.compose.material3.Text(r, Modifier.padding(start = 0.dp, bottom = 1.dp), color = dim.copy(alpha = 0.75f), fontSize = (16f * 0.72f).sp, style = style)
            }
        }
        ChordKind.Words -> {
            val hasChords = line.chords.isNotEmpty()
            // As big as every lyric line, the one played now too, so switching chords never makes it jump (Mark,
            // 2026-11-30) and it never wraps anew when it is played (Mark, 2026-12-13).
            val wordSize = LYRIC_SIZE
            FlowRow(modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(5.5.dp)) {
                // A repeated chord leaves its word cut where it falls, with no name over it, so the words stand where they
                // stood with Simplify off.
                chordWords(line.parts.mapIndexed { i, p -> if (repeated[i]) p.copy(chord = "") else p }).forEach { word ->
                    Row {
                        word.forEach { piece ->
                            Column {
                                if (hasChords) androidx.compose.animation.Crossfade(
                                    piece.chord ?: " ", (piece.chord?.let { Modifier.card(it) } ?: Modifier).opening(unfold).padding(end = if (piece.chord != null) 6.dp else 0.dp, bottom = 3.dp),
                                    tween(240), label = "chordname",
                                ) { n -> androidx.compose.material3.Text(n, color = chord, fontSize = 15.sp, lineHeight = 18.sp, style = style, softWrap = false) }
                                androidx.compose.material3.Text(
                                    piece.text, color = text, fontSize = wordSize.sp, lineHeight = (wordSize * 1.14f).sp, style = style, softWrap = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A row of chords opening as the chords come in (and closing as they go): its room grows from nothing, so the words move
 * apart smoothly, while the chords drop into that room from just above the words and fade in. Read while laying out, so
 * the switch costs no recomposition.
 */
private fun Modifier.opening(f: () -> Float) = this.layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    val k = f()
    if (k >= 1f) return@layout layout(p.width, p.height) { p.place(0, 0) }
    val h = (p.height * k).roundToInt()
    layout(p.width, h) { p.placeWithLayer(0, h - p.height) { alpha = k * k } }
}

/** The other way round: there with chords off, making room as they come in (the ♪ of a pause the sheet plays a part in). */
fun Modifier.closing(f: () -> Float) = opening { 1f - f() }

/**
 * Tab, drawn in cells of one width so every dash, fret and bar line stands under the one above it, whatever the phone's
 * "monospace" font really is (on Mark's Oppo it wasn't). A block (lines joined by newlines) that doesn't fit at a readable
 * size is broken at its bar lines into staffs, as a tab book does, each later staff starting with the strings' names again
 * (Mark, 2026-11-30). A single line gets the size [LocalTabChars] gives the whole sheet.
 */
@Composable
fun TabBlock(text: String, color: Color, modifier: Modifier = Modifier) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer(cacheSize = 64)
    val density = LocalDensity.current
    val lines = remember(text) { text.split('\n').map { it.trimEnd() } }
    val shared = LocalTabChars.current
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = constraints.maxWidth.toFloat()
        val base = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp)
        // The cell: as wide as the widest of the characters tab uses, at 10 sp.
        val cell10 = remember(measurer) { "0-|8Mme".maxOf { measurer.measure(it.toString(), base).size.width.toFloat() } }
        val longest = lines.maxOfOrNull { it.length } ?: 1
        val readable = 9f
        val fitsAt = { chars: Int -> 10f * width / (cell10 * maxOf(chars, 1)) }
        val staffs: List<IntRange> = if (lines.size == 1 && shared > 0) listOf(0 until longest)
            else if (fitsAt(longest) >= readable) listOf(0 until longest)
            else splitAtBars(lines, longest, maxChars = (10f * width / (cell10 * readable)).toInt())
        val prefix = lines.firstOrNull { it.length > 2 && it[1] == '|' }?.let { 2 } ?: 0
        val widest = staffs.withIndex().maxOf { (n, r) -> r.last - r.first + 1 + if (n > 0) prefix else 0 }
        val size = (if (lines.size == 1 && shared > 0) fitsAt(maxOf(shared, longest)) else fitsAt(widest)).coerceIn(6.5f, 12f)
        val style = base.copy(fontSize = size.sp)
        val cell = cell10 * size / 10f
        val lineH = with(density) { (size * 1.3f).sp.toPx() }
        val gap = with(density) { 8.dp.toPx() }
        val height = staffs.size * lines.size * lineH + (staffs.size - 1) * gap
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(with(density) { height.toDp() })) {
            staffs.forEachIndexed { n, range ->
                val top = n * (lines.size * lineH + gap)
                lines.forEachIndexed { l, line ->
                    val shown = (if (n > 0 && prefix > 0) line.take(prefix) else "") + line.substring(minOf(range.first, line.length), minOf(range.last + 1, line.length))
                    shown.forEachIndexed { c, ch ->
                        if (ch == ' ') return@forEachIndexed
                        val t = measurer.measure(ch.toString(), style)
                        drawText(t, color = color, topLeft = androidx.compose.ui.geometry.Offset(c * cell + (cell - t.size.width) / 2f, top + l * lineH + (lineH - t.size.height) / 2f))
                    }
                }
            }
        }
    }
}

/** Where to break a block of tab: at bar lines (the first string line's "|"), each staff at most [maxChars] wide with the names. */
private fun splitAtBars(lines: List<String>, longest: Int, maxChars: Int): List<IntRange> {
    val strings = lines.firstOrNull { it.count { c -> c == '|' } >= 2 } ?: return listOf(0 until longest)
    val bars = strings.indices.filter { strings[it] == '|' }
    val prefix = if (strings.length > 2 && strings[1] == '|') 2 else 0
    val out = mutableListOf<IntRange>()
    var start = 0
    while (start < longest) {
        val room = maxChars - (if (out.isEmpty()) 0 else prefix)
        // The furthest bar line that still fits; a staff always takes at least one bar.
        val end = bars.lastOrNull { it > start + prefix && it - start + 1 <= room } ?: bars.firstOrNull { it > start + prefix } ?: (longest - 1)
        val stop = if (longest - start <= room) longest - 1 else end
        out += start..stop
        start = stop + 1
        if (start < longest && out.size > 1 || start < longest) {
            // A later staff starts after the bar line it broke at; its names are added in front.
            if (start < longest && strings.getOrNull(start - 1) == '|') { /* already past the bar line */ }
        }
    }
    return out.filter { it.last >= it.first }
}

/** The longest tab line of the sheet on screen, so all its tab lines share the one size that fits the widest. */
val LocalTabChars = androidx.compose.runtime.compositionLocalOf { 0 }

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
                Txt(if (Chords.sheet(item) == null) "Add chords" else "Edit chords", 16f, weight = Bold)
                Txt(item.track.title, 12f, color = C.sub)
            }
            Box(
                Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).height(32.dp).clip(CircleShape)
                    .background(if (sheet.isEmpty) Color.White.copy(alpha = 0.3f) else Color.White).press(0.96f) { if (!sheet.isEmpty) { Chords.save(item, sheet); onClose() } }.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) { Txt("Save", 13f, color = Color.Black, weight = Bold) }
        }
        Column(Modifier.padding(horizontal = 16.dp).weight(1f)) {
            // Chords that were removed can come back from their history instead of being pasted again.
            val earlier by androidx.compose.runtime.produceState(false, item.key) {
                value = Chords.entry(item) == null && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Chords.versions(item).isNotEmpty() }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt("Paste the chords from Ultimate Guitar", 13f, Modifier.weight(1f), color = C.sub, weight = Bold)
                if (earlier) Box(
                    Modifier.height(30.dp).clip(CircleShape).border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                        .press(0.96f) { onClose(); Chords.history = item }.padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) { Txt("Earlier versions", 12f, weight = Bold) }
            }
            Box(Modifier.fillMaxWidth().weight(0.9f).clip(RoundedCornerShape(8.dp)).background(C.tile).padding(12.dp)) {
                BasicTextField(
                    text, { text = it }, Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    textStyle = TextStyle(color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp),
                    cursorBrush = SolidColor(C.green),
                )
                if (text.isEmpty()) Txt("Copy the chords on the song's page and paste them here", 13f, color = C.dim, lines = 2)
            }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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
                            timeline.sung > 0 -> "Only ${timeline.matched} of ${timeline.sung} lines in the lyrics: the chords scroll along"
                            else -> "No synced lyrics: the chords scroll with the song"
                        }, 13f, weight = Bold,
                    )
                    if (!sheet.isEmpty) Txt(
                        listOfNotNull(if (sheet.chords.size == 1) "1 chord" else "${sheet.chords.size} chords", if (sheet.capo > 0) "capo ${sheet.capo}" else null, sheet.key?.let { "key $it" })
                            .joinToString(" • "), 12f, color = C.sub,
                    )
                }
                Spacer(Modifier.weight(1f))
                // The capo the chords are written for, set in the text itself so Save keeps it (Mark, 2026-12-02: "een plek
                // waar je dat makkelijk kan aanpassen"). The same capsule as over the lyrics.
                if (!sheet.isEmpty) {
                    val capo = sheet.capo
                    Stepper(if (capo == 0) "No capo" else "Capo", if (capo == 0) null else "$capo", CAPO_WIDEST,
                        { if (capo > 0) text = ChordText.settingCapo(capo - 1, text) }) { if (capo < 11) text = ChordText.settingCapo(capo + 1, text) }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1.1f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1A1A1A))) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                    ChordTimeline.untimed(sheet).rows.forEach { row -> ChordRowView(row.line, true, false, C.sub, Modifier.padding(horizontal = 12.dp), tappable = false, asWritten = true) }
                }
            }
        }
    }
}

/** The chord's card, as a sheet from the bottom: its name, a diagram of the neck, and arrows through the ways to play it. */
@Composable
fun ChordCardSheet(name: String) {
    val shapes = remember(name) { ChordShapes.voicings(name) }
    val index = Chords.variant(name).coerceIn(0, maxOf(0, shapes.size - 1))
    Sheet {
        Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(name, 22f, weight = Bold)
            Spacer(Modifier.height(12.dp))
            if (shapes.isEmpty()) {
                Txt("No diagram for this chord", 14f, Modifier.padding(vertical = 60.dp), color = C.sub)
            } else {
                ChordDiagram(shapes[index], Modifier.size(170.dp, 200.dp))
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).label("Previous shape").press(0.9f) { if (index > 0) Chords.setVariant(name, index - 1) }, contentAlignment = Alignment.Center) {
                        Icon(G.Back, 16.dp, if (index > 0) Color.White else C.dim)
                    }
                    Txt("${index + 1} of ${shapes.size}", 14f, Modifier.width(72.dp), color = C.sub, weight = Bold, align = androidx.compose.ui.text.style.TextAlign.Center)
                    Box(Modifier.size(48.dp).label("Next shape").press(0.9f) { if (index < shapes.size - 1) Chords.setVariant(name, index + 1) }, contentAlignment = Alignment.Center) {
                        Icon(G.Back, 16.dp, if (index < shapes.size - 1) Color.White else C.dim, Modifier.graphicsLayer { rotationZ = 180f })
                    }
                }
            }
        }
    }
}

/**
 * Six strings and five frets, low E on the left: green dots where the fingers go, a bar for a barre, x over a string that
 * is not played and o over an open one. Up the neck the starting fret stands beside it.
 */
@Composable
fun ChordDiagram(voicing: Voicing, modifier: Modifier = Modifier) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.foundation.Canvas(modifier) {
        val start = voicing.startFret
        val left = 28.dp.toPx(); val right = 12.dp.toPx(); val top = 28.dp.toPx(); val bottom = 8.dp.toPx()
        val width = size.width - left - right; val height = size.height - top - bottom
        val gap = width / 5; val row = height / 5
        val line = Color.White.copy(alpha = 0.55f)
        val thin = 1.dp.toPx()
        for (s in 0..5) drawLine(line, androidx.compose.ui.geometry.Offset(left + s * gap, top), androidx.compose.ui.geometry.Offset(left + s * gap, top + height), thin)
        for (f in 0..5) drawLine(line, androidx.compose.ui.geometry.Offset(left, top + f * row), androidx.compose.ui.geometry.Offset(left + width, top + f * row), if (f == 0 && start == 1) 4.dp.toPx() else thin)
        val label = TextStyle(color = C.sub, fontSize = 12.sp, fontWeight = Bold, fontFamily = Sans)
        if (start > 1) {
            val t = measurer.measure("$start", label)
            drawText(t, topLeft = androidx.compose.ui.geometry.Offset(left - 10.dp.toPx() - t.size.width, top + row / 2 - t.size.height / 2))
        }
        val dot = row * 0.62f
        voicing.barre?.let { (from, to, fret) ->
            val y = top + (fret - start + 0.5f) * row
            drawRoundRect(C.green, androidx.compose.ui.geometry.Offset(left + from * gap - dot / 2, y - dot / 2), androidx.compose.ui.geometry.Size((to - from) * gap + dot, dot), androidx.compose.ui.geometry.CornerRadius(dot / 2))
        }
        voicing.frets.forEachIndexed { s, fret ->
            val x = left + s * gap
            when {
                fret == null -> {
                    val t = measurer.measure("\u00D7", label.copy(fontSize = 14.sp))
                    drawText(t, topLeft = androidx.compose.ui.geometry.Offset(x - t.size.width / 2, top - 14.dp.toPx() - t.size.height / 2))
                }
                fret == 0 -> drawCircle(Color.White.copy(alpha = 0.8f), 5.dp.toPx(), androidx.compose.ui.geometry.Offset(x, top - 14.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx()))
                voicing.barre?.let { (from, to, f) -> fret == f && s in from..to } == true -> Unit
                else -> drawCircle(C.green, dot / 2, androidx.compose.ui.geometry.Offset(x, top + (fret - start + 0.5f) * row))
            }
        }
    }
}

/**
 * What an import of chord files gave, over everything: each file, the song it went with, or why it didn't. A sheet that
 * found no song is kept under its own title and can be linked to a song by hand here.
 */
@Composable
fun ChordImportPage(rows: List<Chords.ImportRow>, onClose: () -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var list by remember(rows) { mutableStateOf(rows) }
    var picking by remember { mutableStateOf<Chords.ImportRow?>(null) }
    var query by remember { mutableStateOf("") }
    androidx.activity.compose.BackHandler { if (picking != null) picking = null else onClose() }
    Column(Modifier.fillMaxSize().background(C.bg).tap().padding(top = top, bottom = nav)) {
        Box(Modifier.fillMaxWidth().height(56.dp)) {
            Box(Modifier.padding(start = 4.dp).size(48.dp).align(Alignment.CenterStart).label("Close").press(0.9f) { if (picking != null) picking = null else onClose() }, contentAlignment = Alignment.Center) {
                Icon(if (picking != null) G.Back else G.Close, 16.dp)
            }
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(if (picking != null) "Choose song" else "Import chords", 16f, weight = Bold)
                Txt(picking?.file ?: "${list.count { it.problem == null }} of ${list.size} added to your chords", 12f, color = C.sub)
            }
        }
        val pick = picking
        if (pick == null) {
            LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
                itemsIndexed(list.sortedBy { if (it.problem != null) 0 else 1 }) { _, r ->
                    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(20.dp).clip(CircleShape).background(if (r.problem == null) C.green else Color(0xFFFFA640)), contentAlignment = Alignment.Center) {
                            if (r.problem == null) Icon(G.CheckSmall, 11.dp, Color.Black) else Txt("!", 13f, color = Color.Black, weight = Bold)
                        }
                        Column(Modifier.padding(start = 14.dp).weight(1f)) {
                            Txt(r.file, 15f, weight = Bold)
                            Txt(r.problem ?: r.song.orEmpty(), 13f, color = C.sub)
                        }
                        if (r.savedRef != null) Box(
                            Modifier.padding(start = 8.dp).height(32.dp).clip(CircleShape).border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                                .press(0.96f) { query = ""; picking = r }.padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) { Txt("Choose song", 13f, weight = Bold) }
                    }
                }
            }
        } else {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().height(44.dp).clip(RoundedCornerShape(6.dp)).background(C.tile).padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                BasicTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 15.sp, fontFamily = Sans), cursorBrush = SolidColor(C.green))
                if (query.isEmpty()) Txt("Search your songs", 15f, color = C.dim)
            }
            val words = Names.fold(query).split(' ').filter { it.isNotEmpty() }
            val songs = remember(query) { Lib.all.filter { s -> val t = Names.fold(s.track.title + " " + s.track.artist); words.all { t.contains(it) } }.take(200) }
            LazyColumn {
                itemsIndexed(songs) { _, song ->
                    Row(Modifier.fillMaxWidth().height(64.dp).press(0.98f) {
                        pick.savedRef?.let { Chords.link(it, song) }
                        list = list.map { if (it == pick) it.copy(problem = null, song = "${song.track.title} \u2022 ${song.track.artist}", savedRef = null) else it }
                        picking = null
                    }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(song.album.cover, 48.dp, 3.dp)
                        Column(Modifier.padding(start = 12.dp)) {
                            Txt(song.track.title, 16f)
                            Txt(song.track.artist, 13f, color = C.sub)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The song's chords as they were: every saved, imported, removed or restored version, newest first. A tap shows that
 * version's chords with Restore (what is there now becomes a version first, so nothing is lost).
 */
@Composable
fun ChordHistoryPage(item: Item, onClose: () -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val versions by androidx.compose.runtime.produceState<List<ChordFolder.Item>?>(null, item.key) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Chords.versions(item) }
    }
    var picked by remember { mutableStateOf<ChordFolder.Item?>(null) }
    val text by androidx.compose.runtime.produceState<String?>(null, picked) {
        value = picked?.let { p -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Chords.read(p.ref) } }
    }
    androidx.activity.compose.BackHandler { if (picked != null) picked = null else onClose() }
    Column(Modifier.fillMaxSize().background(C.bg).tap().padding(top = top, bottom = nav)) {
        Box(Modifier.fillMaxWidth().height(56.dp)) {
            Box(Modifier.padding(start = 4.dp).size(48.dp).align(Alignment.CenterStart).label("Close").press(0.9f) { if (picked != null) picked = null else onClose() }, contentAlignment = Alignment.Center) {
                Icon(if (picked != null) G.Back else G.Close, 16.dp)
            }
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt("Chord history", 16f, weight = Bold)
                Txt(picked?.let { versionDay(it.name) + ", " + versionTime(it.name) } ?: item.track.title, 12f, color = C.sub)
            }
            val p = picked
            if (p != null) Box(
                Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).height(32.dp).clip(CircleShape).background(Color.White)
                    .press(0.96f) { Chords.restore(item, p); onClose() }.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) { Txt("Restore", 13f, color = Color.Black, weight = Bold) }
        }
        val p = picked
        if (p == null) {
            val list = versions
            Txt(
                when { list == null -> ""; list.size == 1 -> "1 older version"; else -> "${list.size} older versions" },
                13f, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp), color = C.sub, weight = Bold,
            )
            LazyColumn {
                itemsIndexed(list.orEmpty()) { _, v ->
                    Column(Modifier.fillMaxWidth().height(64.dp).press(0.98f) { picked = v }.padding(horizontal = 16.dp), verticalArrangement = Arrangement.Center) {
                        Txt(versionDay(v.name), 16f)
                        Txt(versionTime(v.name), 13f, color = C.sub)
                    }
                }
            }
            Txt("Every save keeps the version before it, also on your other devices.", 12f, Modifier.padding(16.dp), color = C.dim, lines = 2)
        } else {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().weight(1f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1A1A1A))) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                    text?.let { t -> ChordTimeline.untimed(ChordPro.parse(t)).rows.forEach { row -> ChordRowView(row.line, true, false, C.sub, Modifier.padding(horizontal = 12.dp), tappable = false, asWritten = true) } }
                }
            }
        }
    }
}

/** "Today", "Yesterday" or "30 Nov 2026" for a version's name. */
private fun versionDay(name: String): String {
    val ms = ChordVersions.date(name) ?: return name
    val day = java.util.Calendar.getInstance().apply { timeInMillis = ms }
    val now = java.util.Calendar.getInstance()
    fun same(a: java.util.Calendar, b: java.util.Calendar) = a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) && a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
    if (same(day, now)) return "Today"
    if (same(day, (now.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, -1) })) return "Yesterday"
    return java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.ENGLISH).format(java.util.Date(ms))
}

private fun versionTime(name: String): String = ChordVersions.date(name)?.let { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ENGLISH).format(java.util.Date(it)) }.orEmpty()

/**
 * Where the chords are kept, as a sheet like Sort's: the folders on the phone that hold chord files (a Syncthing folder
 * shared with the Mac), the app's own folder, or another folder through Android's picker. Opening folders on the phone
 * needs access to all files, which the user switches on in Android's settings; the sheet sees it when they come back.
 * Looking for folders runs off the main thread and stops after a few seconds, so the sheet never hangs.
 */
@Composable
fun ChordFolderSheet(done: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var allowed by remember { mutableStateOf(ChordFolder.canOpenAll()) }
    // Back from Android's settings: the sheet notices the switch without being opened again.
    LaunchedEffect(allowed) { while (!allowed) { kotlinx.coroutines.delay(500); allowed = ChordFolder.canOpenAll() } }
    val found by androidx.compose.runtime.produceState<List<Pair<java.io.File, Int>>?>(null, allowed) {
        value = if (allowed) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ChordFolder.found() } else emptyList()
    }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { ChordFolder.choose(context, uri); Chords.folderChanged(); Chords.reload(); done() }
    }
    val path = ChordFolder.path
    Txt("Chords folder", 18f, Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp), weight = Bold)
    if (!allowed) FolderRow("Find folders on this phone", "Allow access to your files first", false) {
        runCatching { context.startActivity(ChordFolder.allFilesSettings(context)) }
    }
    val list = found
    if (allowed && list == null) FolderRow("Looking for chords on this phone…", null, false) {}
    list?.forEach { (dir, n) ->
        FolderRow(dir.name, "${ChordFolder.place(dir)} • ${Lib.songs(n)}", dir.absolutePath == path?.absolutePath) {
            ChordFolder.choosePath(dir); Chords.folderChanged(); Chords.reload(); done()
        }
    }
    if (allowed && list != null && list.isEmpty()) FolderRow("No chord files found on this phone", "Folders with .cho files show up here", false) {}
    path?.takeIf { p -> list?.none { it.first.absolutePath == p.absolutePath } == true }?.let { p ->
        FolderRow(p.name, ChordFolder.place(p), true) {}
    }
    FolderRow("In the app", "Only on this phone", !ChordFolder.shared) { ChordFolder.choose(context, null); Chords.folderChanged(); Chords.reload(); done() }
    FolderRow("Another folder", if (ChordFolder.tree != null) "${ChordFolder.label()} • with Android's folder picker" else "With Android's folder picker", ChordFolder.tree != null) {
        runCatching { pick.launch(null) }
    }
    Spacer(Modifier.height(8.dp))
}

/** A row of the folder sheet: name, where it is, and Sort's green with a tick for the one in use. */
@Composable
private fun FolderRow(title: String, sub: String?, chosen: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(if (sub == null) 52.dp else 62.dp).press(0.98f, onClick).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Txt(title, 16f, color = if (chosen) C.green else C.text)
            if (sub != null) Txt(sub, 13.5f, color = C.sub)
        }
        if (chosen) Icon(G.Tick, 14.dp, C.green)
    }
}

/**
 * An extra row of the sheet between the lyric lines (a part's name, a line of only chords, tab, a line only the sheet
 * has): it opens from nothing as the chords come in, and closes as they go.
 */
@Composable
fun ChordExtraRow(line: ChordLine, dim: Color, unfold: () -> Float, now: Boolean = false) {
    Box(Modifier.opening(unfold)) { ChordRowView(line, now = now, sung = false, dim = dim, modifier = Modifier, playing = now) }
}

/** Chords over the lyrics: as big and bold as the sheet's, in a room this high above each line of text. */
val ChordOverStyle: TextStyle get() = TextStyle(fontFamily = Sans, fontWeight = Bold, textGeometricTransform = narrow, fontSize = 15.sp)
/** The room a line of chords takes above its words: a little more than the chords are high, so they don't crowd the words. */
const val CHORD_ROOM_SP = 24f

/** A chord drawn over a lyric line: its name, where (top left) and its measured text. */
class ChordSpot(val name: String, val x: Float, val y: Float, val text: androidx.compose.ui.text.TextLayoutResult)

/**
 * Where a lyric line's chords go: over their letter, in the room above that line of text. With [k] below 1 the room is
 * still opening and the chords sit higher, coming down into it. Two chords never overlap: the later one moves right; the
 * words never move for them.
 */
fun chordSpots(
    layout: androidx.compose.ui.text.TextLayoutResult, chords: List<ChordLyrics.Placed>, k: Float,
    measurer: androidx.compose.ui.text.TextMeasurer, style: TextStyle, room: Float, gap: Float,
): List<ChordSpot> {
    val length = layout.layoutInput.text.length
    if (length == 0) return emptyList()
    val out = ArrayList<ChordSpot>(chords.size)
    var lastLine = -1
    var right = Float.NEGATIVE_INFINITY
    for (c in chords) {
        val at = c.at.coerceIn(0, length)
        val line = layout.getLineForOffset(at.coerceAtMost(length - 1))
        val text = measurer.measure(c.chord, style)
        var x = if (at >= length) layout.getLineRight(line) + gap else layout.getHorizontalPosition(at, true)
        if (line != lastLine) { lastLine = line; right = Float.NEGATIVE_INFINITY }
        if (x < right + gap) x = right + gap
        right = x + text.size.width
        val y = layout.getLineTop(line) - room * (1f - k) + (room - text.size.height) / 2f
        out += ChordSpot(c.chord, x, y, text)
    }
    return out
}
