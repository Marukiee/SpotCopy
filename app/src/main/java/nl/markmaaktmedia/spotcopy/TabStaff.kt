package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Tab as a staff in the app's own look instead of dashes (Mark, 2026-11-30: "die streepjes enz is lelijk"): thin string
 * lines with their names, thin bar lines, the frets in the app's letter on their string (the line stops around them),
 * and "PM" and the like as a label with a dotted line under the strings. A tab too wide for the screen is broken at its
 * bar lines into rows, as a tab book does. Null when the text isn't tab with string lines ("e|---").
 */
class TabStaff private constructor(val names: List<String>, val bars: List<Bar>, val marks: List<Mark>) {
    /** A bar: how many columns of the tab it spans, and the notes in it (column within the bar, string, what is played). */
    class Bar(val columns: Int, val notes: List<Note>)
    class Note(val column: Int, val string: Int, val text: String, val span: Int)
    /** A remark over a stretch, such as palm muting: its label and the columns it covers (counted over the whole tab). */
    class Mark(val label: String, val from: Int, val to: Int)

    companion object {
        private val stringLine = Regex("""^\s*([A-Ga-g][#b]?)\s*\|(.*)$""")

        fun parse(text: String): TabStaff? {
            val lines = text.split('\n').map { it.trimEnd() }.filter { it.isNotBlank() }
            val found = lines.map { stringLine.find(it) }
            val at = lines.indices.filter { found[it] != null }
            if (at.size < 2) return null
            val names = at.map { found[it]!!.groupValues[1] }
            // Two staffs written one under the other (e B G D A E, then e B G D A E again) are one staff that goes on: the
            // shortest run of names that repeats is one staff, also when a name comes twice in it (E B G D A E).
            val size = (2..names.size).firstOrNull { p -> names.size % p == 0 && names.indices.all { names[it] == names[it % p] } } ?: names.size
            val bars = mutableListOf<Bar>()
            val marks = mutableListOf<Mark>()
            for (k in 0 until names.size / size) {
                val rows = at.subList(k * size, (k + 1) * size)
                val next = if ((k + 1) * size < at.size) at[(k + 1) * size] else lines.size
                // Remarks belong to the staff they are written under.
                val remarks = (rows.first() until next).filter { found[it] == null }.map { lines[it] }
                staff(rows.map { found[it]!! }, remarks, base = bars.sumOf { it.columns + 1 }, bars, marks)
            }
            return TabStaff(names.take(size), bars, marks)
        }

        /** One staff's bars and remarks, added to [bars] and [marks]; [base] is where it starts in the whole tab's columns. */
        private fun staff(strings: List<MatchResult>, remarks: List<String>, base: Int, bars: MutableList<Bar>, marks: MutableList<Mark>) {
            val bodies = strings.map { it.groupValues[2] }
            // Where the body starts in the raw line, so remark lines (written under the strings) line up with it.
            val offset = strings.first().let { m -> m.range.first + m.value.indexOf('|') + 1 }
            val width = bodies.maxOf { it.length }
            var start = 0
            var notes = mutableListOf<Note>()
            var c = 0
            while (c < width) {
                if (bodies.any { it.getOrNull(c) == '|' }) {
                    if (c > start) bars += Bar(c - start, notes)
                    notes = mutableListOf()
                    start = c + 1
                    c++
                    continue
                }
                bodies.forEachIndexed { s, body ->
                    val ch = body.getOrNull(c) ?: return@forEachIndexed
                    val starts = ch.isDigit() && body.getOrNull(c - 1)?.isDigit() != true
                    if (starts) {
                        var end = c
                        while (body.getOrNull(end + 1)?.isDigit() == true) end++
                        notes += Note(c - start, s, body.substring(c, end + 1), end - c + 1)
                    } else if (ch in "xX") notes += Note(c - start, s, "\u00D7", 1)
                    else if (ch in "hpbr/\\~s") notes += Note(c - start, s, ch.toString(), 1)
                }
                c++
            }
            if (width > start) bars += Bar(width - start, notes)
            // Remarks: a word (PM, let ring) followed by dashes up to where it ends.
            for (line in remarks) {
                Regex("""([A-Za-z.][A-Za-z. ]*?)(-+\|?|\s*$)""").findAll(line).forEach { m ->
                    val label = m.groupValues[1].trim()
                    if (label.isNotEmpty()) marks += Mark(label, base + m.range.first - offset, base + m.range.last - offset)
                }
            }
        }
    }
}

@Composable
fun TabStaffView(staff: TabStaff, color: Color, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 64)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = constraints.maxWidth.toFloat()
        val fret = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 12.sp, textGeometricTransform = narrow)
        val small = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 10.sp, textGeometricTransform = narrow)
        // A little more room between the strings and between the notes (Mark, 2026-12-01).
        val gapLine = with(density) { 15.dp.toPx() }
        val lane = if (staff.marks.isEmpty()) 0f else with(density) { 18.dp.toPx() }
        val rowGap = with(density) { 26.dp.toPx() }
        val namesW = staff.names.maxOf { measurer.measure(it, small).size.width } + with(density) { 10.dp.toPx() }
        // As many bars on a row as fit with at least 6.5 dp a column; the row then spreads to the full width (at most 11 dp).
        val minUnit = with(density) { 7.5.dp.toPx() }
        val maxUnit = with(density) { 12.dp.toPx() }
        val pad = with(density) { 6.dp.toPx() }
        val room = width - namesW
        val rows = remember(staff, room) {
            val out = mutableListOf<List<Int>>()
            var row = mutableListOf<Int>()
            var cols = 0
            staff.bars.forEachIndexed { i, b ->
                if (row.isNotEmpty() && (cols + b.columns) * minUnit + (row.size + 1) * 2 * pad > room) { out += row; row = mutableListOf(); cols = 0 }
                row += i
                cols += b.columns
            }
            if (row.isNotEmpty()) out += row
            out
        }
        val strings = staff.names.size
        val rowH = (strings - 1) * gapLine + lane
        val height = rows.size * rowH + (rows.size - 1) * rowGap + with(density) { 10.dp.toPx() }
        val firstColumn = remember(staff) { staff.bars.runningFold(0) { a, b -> a + b.columns + 1 } }
        Canvas(Modifier.fillMaxWidth().height(with(density) { height.toDp() })) {
            val line = color.copy(alpha = color.alpha * 0.35f)
            val stroke = 1.dp.toPx()
            rows.forEachIndexed { r, barsOnRow ->
                val top = with(density) { 5.dp.toPx() } + r * (rowH + rowGap)
                val cols = barsOnRow.sumOf { staff.bars[it].columns }
                val unit = ((room - barsOnRow.size * 2 * pad) / cols).coerceAtMost(maxUnit)
                // The names of the strings at the start of every row.
                staff.names.forEachIndexed { s, n ->
                    val t = measurer.measure(n, small)
                    drawText(t, color = line.copy(alpha = color.alpha * 0.7f), topLeft = Offset(0f, top + s * gapLine - t.size.height / 2f))
                }
                // Where each note is drawn, so the string lines stop around it.
                val gaps = Array(strings) { mutableListOf<Pair<Float, Float>>() }
                val drawn = mutableListOf<Triple<androidx.compose.ui.text.TextLayoutResult, Offset, Int>>()
                var x = namesW
                val barX = mutableListOf(x)
                val barStart = mutableMapOf<Int, Pair<Float, Float>>()
                for (b in barsOnRow) {
                    val bar = staff.bars[b]
                    barStart[b] = x + pad to unit
                    for (note in bar.notes) {
                        val t = measurer.measure(note.text, if (note.text.length == 1 && !note.text[0].isDigit()) small else fret)
                        val cx = x + pad + (note.column + note.span / 2f) * unit
                        val y = top + note.string * gapLine
                        val half = t.size.width / 2f + 2.dp.toPx()
                        gaps[note.string] += (cx - half) to (cx + half)
                        drawn += Triple(t, Offset(cx - t.size.width / 2f, y - t.size.height / 2f), note.string)
                    }
                    x += bar.columns * unit + 2 * pad
                    barX += x
                }
                val end = x
                for (s in 0 until strings) {
                    val y = top + s * gapLine
                    var from = namesW
                    for ((a, b) in gaps[s].sortedBy { it.first }) {
                        if (a > from) drawLine(line, Offset(from, y), Offset(a, y), stroke)
                        from = maxOf(from, b)
                    }
                    if (end > from) drawLine(line, Offset(from, y), Offset(end, y), stroke)
                }
                for (bx in barX) drawLine(line, Offset(bx, top), Offset(bx, top + (strings - 1) * gapLine), stroke)
                for ((t, at, _) in drawn) drawText(t, color = color, topLeft = at)
                // Remarks under the strings, over the stretch they cover on this row.
                for (m in staff.marks) {
                    for (b in barsOnRow) {
                        val (bx, u) = barStart[b] ?: continue
                        val first = firstColumn[b]
                        val last = first + staff.bars[b].columns - 1
                        val a = maxOf(m.from, first)
                        val z = minOf(m.to, last)
                        // A remark that runs a column or two past a bar line (tab is often off by one) doesn't spill over.
                        if (a > z || (m.from < first && z - a < 2)) continue
                        val y = top + (strings - 1) * gapLine + lane * 0.7f
                        val x0 = bx + (a - first) * u
                        val x1 = bx + (z - first + 1) * u
                        var lineFrom = x0
                        if (m.from >= first) {
                            val t = measurer.measure(m.label, small)
                            drawText(t, color = line.copy(alpha = color.alpha * 0.8f), topLeft = Offset(x0, y - t.size.height / 2f))
                            lineFrom = x0 + t.size.width + 4.dp.toPx()
                        }
                        if (x1 > lineFrom) drawLine(line, Offset(lineFrom, y), Offset(x1, y), stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
                    }
                }
            }
        }
    }
}
