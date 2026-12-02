package nl.markmaaktmedia.spotcopy

import org.junit.Test
import java.io.File

/**
 * Not a test of the code but of chord files: how each sheet in a folder lands on its song's synced lyrics, with the same
 * rules as the app. Runs only when asked, on the computer, without emulator:
 *
 *   CHORDS_DIR=<folder with .cho files> LYRICS_DIR=<folder with "<same name>.lrc"> [CHORDS_REPORT=<file>] \
 *     ./gradlew :app:testDebugUnitTest --tests '*ChordReportTest*' --rerun-tasks
 *
 * Writes a report (default app/build/chord-report.txt) per song: whether the sheet fits at all, sheet lines that come out
 * as extra rows between the lyrics (their words weren't found: shown twice or out of place), lyric lines without chords,
 * and chords that had to go with a neighbouring word. The report quotes lines, so it stays on the computer.
 */
class ChordReportTest {
    @Test fun report() {
        val chords = System.getenv("CHORDS_DIR")?.let(::File) ?: return
        val lyrics = System.getenv("LYRICS_DIR")?.let(::File) ?: return
        val out = StringBuilder()
        var ok = 0
        var issues = 0
        val sheets = chords.listFiles().orEmpty()
            .filter { it.isFile && !it.name.startsWith(".") && it.extension.lowercase() in ChordMatch.extensions }
            .sortedBy { it.name.lowercase() }
        for (file in sheets) {
            val lrc = File(lyrics, file.nameWithoutExtension + ".lrc")
            out.appendLine("== ${file.nameWithoutExtension}")
            if (!lrc.isFile) { out.appendLine("   no lyrics file ${lrc.name}"); continue }
            val words = Lyrics.parse(lrc.readText())
            val sheet = ChordPro.parse(file.readText())
            if (!words.synced) { out.appendLine("   lyrics not synced: the app shows the sheet on its own, chords don't follow the song"); issues++; continue }
            val timeline = ChordTimeline.make(sheet, words, null)
            if (!timeline.synced) {
                out.appendLine("   DOES NOT FIT: ${timeline.matched} of ${timeline.sung} sung lines match (needs 2 and a quarter): sheet shown on its own")
                issues++
                continue
            }
            val laid = ChordLyrics.make(timeline, words)!!
            val notes = mutableListOf<String>()
            laid.lines.forEachIndexed { i, l ->
                (l.before + l.after).filter { it.kind == ChordKind.Words }.forEach { notes += "   EXTRA ROW before lyric line ${i + 1}: ${it.text.trim()}" }
                l.chords.filter { !it.exact }.forEach { p -> notes += "   NEAR: ${p.chord} on lyric line ${i + 1} went with a neighbouring word" }
            }
            val withWords = words.lines.indices.filter { foldWords(words.lines[it].text).isNotEmpty() }
            val bare = withWords.filter { laid[it]?.chords.isNullOrEmpty() }
            bare.forEach { notes += "   NO CHORDS on lyric line ${it + 1}: ${words.lines[it].text.trim()}" }
            out.appendLine("   fits: ${timeline.matched} of ${timeline.sung} sung lines matched; ${withWords.size - bare.size} lyric lines with chords")
            notes.forEach { out.appendLine(it) }
            if (notes.isEmpty()) ok++ else issues++
        }
        out.insert(0, "Chord report: ${sheets.size} sheets, $ok without remarks, $issues with remarks\n\n")
        val target = System.getenv("CHORDS_REPORT")?.let(::File) ?: File("build/chord-report.txt")
        target.parentFile?.mkdirs()
        target.writeText(out.toString())
        println("Chord report written to ${target.absolutePath}")
    }
}
