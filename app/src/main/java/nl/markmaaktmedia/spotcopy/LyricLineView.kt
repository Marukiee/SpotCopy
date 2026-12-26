package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * A line of the lyrics page, drawn word by word so it can change its wrapping smoothly: should it wrap anew, the words
 * that go to a new line slide there and the lines below move along, instead of jumping (Mark, 2026-11-30; since
 * 2026-12-13 the line sung now no longer grows, so this hardly happens). Wraps exactly as a Text of the same style (the whole line is laid out as one paragraph; the words only
 * follow it). With [chords], room opens above each line of text as they come in ([unfold] 0 to 1) and the chords are
 * drawn there, over their letter; a chord that would overlap the one before it moves right, the words never do.
 */
@Composable
fun LyricLineView(
    text: String, size: Float, color: Color, modifier: Modifier = Modifier,
    chords: List<ChordLyrics.Placed> = emptyList(), chordColor: Color = color, unfold: () -> Float = { 0f },
    spots: ((List<Pair<Rect, String>>) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 48)
    val shown = text.ifBlank { "♪" }
    val spans = remember(shown) { WORD.findAll(shown).map { it.range.first to it.range.last + 1 }.toList().ifEmpty { listOf(0 to shown.length) } }
    val style = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = size.sp, lineHeight = (size * 1.14f).sp, textGeometricTransform = narrow)
    val chordStyle = ChordOverStyle.let { it.copy(fontSize = (it.fontSize.value * size / 20.7f).sp) }
    val reflow = remember(shown) { Reflow() }
    // Other chord names on the same line (Simplify, Transpose, Capo): the old names fade out where they stood while the new
    // ones fade in, so they seem to turn into each other. A new song's line starts afresh.
    val swap = remember(shown) { Swap(chords) }
    LaunchedEffect(chords) {
        if (swap.now == chords) return@LaunchedEffect
        swap.before = swap.now
        swap.now = chords
        if (Prefs.reduce) { swap.progress.snapTo(1f); swap.before = null; return@LaunchedEffect }
        swap.progress.snapTo(0f)
        swap.progress.animateTo(1f, androidx.compose.animation.core.tween(240))
        swap.before = null
    }
    // Only once a word has gone to another line (it never goes back to 0), so a line that never rewraps starts no work.
    if (reflow.generation > 0) LaunchedEffect(reflow.generation) {
        val start = androidx.compose.runtime.withFrameNanos { it }
        while (reflow.progress.floatValue < 1f) {
            val t = androidx.compose.runtime.withFrameNanos { it }
            reflow.progress.floatValue = ((t - start) / 340_000_000f).coerceIn(0f, 1f)
        }
    }
    val roomFull = with(density) { (CHORD_ROOM_SP * size / 20.7f).sp.toPx() }
    val gap = with(density) { 6.dp.toPx() }
    val current = swap.now
    val earlier = swap.before
    val has = current.isNotEmpty() || !earlier.isNullOrEmpty()
    fun eased() = androidx.compose.animation.core.FastOutSlowInEasing.transform(reflow.progress.floatValue)
    fun room() = if (has) roomFull * unfold() else 0f
    // One plain node, laid out and drawn by hand: no layout within the layout per line, so the lyrics page builds its
    // first frame fast (Mark felt a hitch opening it, 2026-12-10). The words are only laid out one by one while they
    // glide to another line or while chords are shown; otherwise the line is drawn as the one paragraph it is, which
    // puts every word in the very same place.
    androidx.compose.foundation.layout.Spacer(
        modifier.fillMaxWidth().semantics { contentDescription = shown }
            .layout { measurable, c ->
                val para = measurer.measure(shown, style, constraints = Constraints(maxWidth = c.maxWidth))
                val width = if (c.hasBoundedWidth) c.maxWidth else para.size.width
                val rows = spans.map { para.getLineForOffset(it.first) }
                // A word went to another line of text: from where everything is drawn now, glide to the new places.
                if (reflow.rows != null && reflow.rows != rows && !Prefs.reduce) {
                    reflow.from = spans.indices.map { reflow.drawn[it] }
                    reflow.fromHeight = reflow.drawnHeight
                    reflow.progress.floatValue = 0f
                    reflow.generation++
                }
                reflow.rows = rows
                reflow.para = para
                val e = eased()
                val goal = para.size.height + room() * para.lineCount
                val from = reflow.fromHeight
                val h = (if (e < 1f && from > 0f) from + (goal - from) * e else goal).also { reflow.drawnHeight = it }.roundToInt()
                val p = measurable.measure(Constraints.fixed(width, h))
                layout(width, h) { p.place(0, 0) }
            }
            .drawBehind {
                val para = reflow.para ?: return@drawBehind
                val rows = reflow.rows ?: return@drawBehind
                val e = eased()
                val k = if (has) unfold() else 0f
                val room = roomFull * k
                val gliding = e < 1f && reflow.from.isNotEmpty()
                // Where each word stands now, as the left end of its baseline (with the room the chords have opened).
                val placed = ArrayList<Offset>(spans.size)
                for (i in spans.indices) {
                    val row = rows[i]
                    val goal = Offset(para.getHorizontalPosition(spans[i].first, true), para.getLineBaseline(row) + room * (row + 1))
                    val from = reflow.from.getOrNull(i)
                    val at = if (gliding && from != null) Offset(from.x + (goal.x - from.x) * e, from.y + (goal.y - from.y) * e) else goal
                    placed += at
                    reflow.drawn[i] = at
                }
                if (!gliding && k <= 0f) { drawText(para, color = color); return@drawBehind }
                val words = reflow.words(measurer, shown, spans)
                for (i in words.indices) drawText(words[i], color = color, topLeft = Offset(placed[i].x, placed[i].y - words[i].firstBaseline))
                if (!has || k <= 0f) return@drawBehind
                val hits = ArrayList<Pair<Rect, String>>(current.size)
                val p = swap.progress.value
                fun layer(list: List<ChordLyrics.Placed>, alpha: Float, collect: Boolean) {
                    // The same chord right after itself shows once (Mark, 2026-12-26: "1 keer is goed").
                    val hidden = repeated(list.map { it.chord })
                    val shown = list.indices.filter { !hidden[it] }
                    val texts = shown.map { measurer.measure(list[it].chord, chordStyle) }
                    val word = IntArray(shown.size)
                    val xs = FloatArray(shown.size)
                    var lastRow = -1
                    var right = Float.NEGATIVE_INFINITY
                    shown.forEachIndexed { n, index ->
                        val c = list[index]
                        val w = spans.indexOfLast { it.first <= c.at }.coerceAtLeast(0)
                        val within = (c.at - spans[w].first).coerceAtLeast(0)
                        val length = spans[w].second - spans[w].first
                        val dx = if (within >= length) words[w].size.width + gap else words[w].getHorizontalPosition(within, true)
                        var x = placed[w].x + dx
                        if (rows[w] != lastRow) { lastRow = rows[w]; right = Float.NEGATIVE_INFINITY }
                        if (x < right + gap) x = right + gap
                        right = x + texts[n].size.width
                        word[n] = w
                        xs[n] = x
                    }
                    // Never over the right edge: a chord that doesn't fit moves left to the edge, and one before it only as
                    // far as they would otherwise overlap (Mark, 2026-12-26: "de am wordt daar afgekapt").
                    var limit = this.size.width
                    var row = -1
                    for (n in shown.indices.reversed()) {
                        if (rows[word[n]] != row) { row = rows[word[n]]; limit = this.size.width }
                        if (xs[n] + texts[n].size.width > limit) xs[n] = maxOf(0f, limit - texts[n].size.width)
                        limit = xs[n] - gap
                    }
                    shown.forEachIndexed { n, index ->
                        val w = word[n]
                        val t = texts[n]
                        val x = xs[n]
                        val rowTop = placed[w].y - (para.getLineBaseline(rows[w]) - para.getLineTop(rows[w])) - room
                        // In the upper part of its room, so there is air between a chord and its word.
                        val y = rowTop - roomFull * (1f - k) + (roomFull - t.size.height) * 0.25f
                        if (alpha > 0f) drawText(t, color = chordColor, topLeft = Offset(x, y), alpha = k * k * alpha)
                        if (collect) hits += Rect(x, y, x + t.size.width, y + t.size.height) to list[index].chord
                    }
                }
                if (earlier != null && p < 1f) layer(earlier, 1f - p, false)
                layer(current, if (earlier != null) p else 1f, true)
                spots?.invoke(hits)
            },
    )
}

/** A word of a line: anything between spaces (made once, not for every line). */
private val WORD = Regex("\\S+")

/** The chords a line shows now, the ones it showed before while they fade into each other, and how far that is. */
private class Swap(first: List<ChordLyrics.Placed>) {
    var now by androidx.compose.runtime.mutableStateOf(first)
    var before by androidx.compose.runtime.mutableStateOf<List<ChordLyrics.Placed>?>(null)
    val progress = androidx.compose.animation.core.Animatable(1f)
}

/** What a line remembers between frames to glide from its old wrapping to its new one. */
private class Reflow {
    var rows: List<Int>? = null
    var from: List<Offset?> = emptyList()
    var fromHeight = 0f
    val drawn = HashMap<Int, Offset>()
    var drawnHeight = 0f
    val progress = mutableFloatStateOf(1f)
    var generation by mutableIntStateOf(0)
    /** The line as one paragraph, as last laid out. */
    var para: TextLayoutResult? = null
    private var words: List<TextLayoutResult> = emptyList()
    private var wordsOf: TextLayoutResult? = null

    /** Each word on its own, in the paragraph's style; only made when they are drawn one by one. */
    fun words(measurer: androidx.compose.ui.text.TextMeasurer, shown: String, spans: List<Pair<Int, Int>>): List<TextLayoutResult> {
        val p = para ?: return emptyList()
        if (wordsOf !== p) { words = spans.map { (s, e) -> measurer.measure(shown.substring(s, e), p.layoutInput.style) }; wordsOf = p }
        return words
    }
}
