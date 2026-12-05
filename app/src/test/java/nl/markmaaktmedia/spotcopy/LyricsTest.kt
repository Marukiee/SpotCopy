package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Test

/** Lyrics as found, mended where the source lost a line break. Made-up lines. */
class LyricsTest {
    @Test fun aLostLineBreakIsTwoLinesAgain() {
        val w = Lyrics.mendingLostBreaks(Lyrics.parse(
            "[01:19.19]Paper boats along the harbour wall\n[01:20.88]Neon fading into blue\n" +
                "[02:34.16]Paper boats along the harbour wallNeon fading into blue\n[02:35.83]Neon fading into blue",
        ))
        assertEquals(
            listOf("Paper boats along the harbour wall", "Neon fading into blue", "Paper boats along the harbour wall", "Neon fading into blue", "Neon fading into blue"),
            w.lines.map { it.text },
        )
        // Sung halfway to the next line.
        assertEquals((154_160L + 155_830L) / 2, w.lines[3].ms)
    }

    @Test fun aNameStaysWholeAndTheEndGetsTwoSeconds() {
        val names = Lyrics.mendingLostBreaks(Lyrics.parse("[00:10]Paul McCartney sings\n[00:12]Quiet tune"))
        assertEquals(listOf("Paul McCartney sings", "Quiet tune"), names.lines.map { it.text })
        val end = Lyrics.mendingLostBreaks(Lyrics.parse("[00:10]Slow down\n[00:14]Hold the moment, let it ringSlow down"))
        assertEquals(listOf("Slow down", "Hold the moment, let it ring", "Slow down"), end.lines.map { it.text })
        assertEquals(16_000L, end.lines[2].ms)
        // Plain lyrics: both halves without a time, in order.
        val plain = Lyrics.mendingLostBreaks(Lyrics.parse("Slow down\nHold the moment, let it ringSlow down"))
        assertEquals(listOf("Slow down", "Hold the moment, let it ring", "Slow down"), plain.lines.map { it.text })
    }
}
