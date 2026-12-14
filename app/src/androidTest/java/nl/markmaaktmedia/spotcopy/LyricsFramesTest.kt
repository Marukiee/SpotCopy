package nl.markmaaktmedia.spotcopy

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The lyrics page growing out of the card in the player and shrinking back, frame by frame on the test's own clock.
 * Frames go to the app's files/lyrics; per frame the log ("LyricsFrames") has how long the frame's work took for real,
 * so a frame that does too much shows. Run on a debug build against the fake servers, with a song that has lyrics.
 */
@RunWith(AndroidJUnit4::class)
class LyricsFramesTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val out by lazy {
        File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "lyrics").apply { deleteRecursively(); mkdirs() }
    }

    private fun shot(name: String) {
        val image = rule.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun has(label: String) = rule.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()

    /** How long the app's main thread has worked so far, in its own processor time (other busy apps don't count). */
    private fun cpu(): Long {
        var t = 0L
        InstrumentationRegistry.getInstrumentation().runOnMainSync { t = android.os.Debug.threadCpuTimeNanos() }
        return t
    }

    private fun frames(name: String, count: Int, shots: Boolean) {
        var sum = 0.0
        var cpuSum = 0.0
        for (f in 0 until count) {
            val c = cpu()
            val t = SystemClock.elapsedRealtimeNanos()
            rule.mainClock.advanceTimeByFrame()
            val ms = (SystemClock.elapsedRealtimeNanos() - t) / 1_000_000.0
            val cpuMs = (cpu() - c) / 1_000_000.0
            sum += ms
            cpuSum += cpuMs
            Log.i("LyricsFrames", "$name f=$f work=%.1fms cpu=%.1fms".format(ms, cpuMs))
            if (shots) shot("$name-%02d".format(f))
        }
        Log.i("LyricsFrames", "$name total=%.1fms cpu=%.1fms".format(sum, cpuSum))
    }

    /** Opens the page from the card's button and closes it again, a frame at a time. */
    private fun openAndClose(name: String, shots: Boolean, trace: Boolean = false) {
        // With -e trace 1: a sampled method trace of the first frames, in files/lyrics.trace, to see where the time goes.
        val main = InstrumentationRegistry.getInstrumentation()
        fun start(file: String) = main.runOnMainSync { android.os.Debug.startMethodTracingSampling(File(out.parentFile, file).path, 64 shl 20, 100) }
        fun stop() = main.runOnMainSync { android.os.Debug.stopMethodTracing() }
        // With -e trace 1: sampled method traces of the first two frames and of frames 10 to 20 (the page growing), in
        // files/lyrics-first.trace and files/lyrics-grow.trace, to see where the time goes.
        if (trace) start("lyrics-first.trace")
        rule.onAllNodesWithContentDescription("Open full screen lyrics")[0].performClick()
        if (trace) {
            frames("$name-open", 2, false)
            stop()
            frames("$name-open-wait", 8, false)
            start("lyrics-grow.trace")
            frames("$name-open-grow", 10, false)
            stop()
            frames("$name-open-rest", 20, false)
        } else frames("$name-open", 40, shots)
        rule.mainClock.advanceTimeBy(800)
        if (shots) shot("$name-open-end")
        rule.onAllNodesWithContentDescription("Close")[0].performClick()
        frames("$name-close", 30, shots)
        rule.mainClock.advanceTimeBy(800)
    }

    @Test
    fun growAndShrink() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val start = Intent(context, MainActivity::class.java).putExtra("screen", "player").putExtra("sonoshost", "10.0.2.2:1400")
        // -e chords tint -e playtitle "Night Signal": the made-up chord sheet of the sample song, laid on its lyrics.
        val args = InstrumentationRegistry.getArguments()
        for (k in listOf("chords", "playtitle", "chordsat")) args.getString(k)?.let { start.putExtra(k, it) }
        ActivityScenario.launch<MainActivity>(start).use {
            rule.mainClock.autoAdvance = false
            val until = System.currentTimeMillis() + 90_000
            while (!has("Open full screen lyrics")) {
                check(System.currentTimeMillis() < until) { "no lyrics card" }
                rule.mainClock.advanceTimeBy(200)
                Thread.sleep(50)
            }
            // -e shots off: no screenshots, only the work per frame (a busy computer can make taking them time out).
            val shots = args.getString("shots") != "off"
            // -e play 1: the song plays while the page opens and closes, as it mostly does (the position ticks then).
            if (args.getString("play") != null && has("Play")) rule.onAllNodesWithContentDescription("Play")[0].performClick()
            rule.onAllNodesWithContentDescription("Open full screen lyrics")[0].performScrollTo()
            rule.mainClock.advanceTimeBy(1500)
            if (shots) shot("0-card")
            // The first time in a fresh app (nothing warmed up yet), then twice more as when opened again.
            openAndClose("1", false)
            openAndClose("2", false)
            openAndClose("3", shots, trace = args.getString("trace") != null)
            rule.mainClock.autoAdvance = true
        }
    }
}
