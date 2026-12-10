package nl.markmaaktmedia.spotcopy

import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Home's chips, frame by frame on the test's own clock, so a slow emulator doesn't matter: choose Navidrome, the cross,
 * On this phone, and On this phone again. Frames go to the app's files/frames (pull them with adb); the chips' places
 * go to the log under "ChipFrames". Run on a debug build against the fake servers:
 * ./gradlew connectedDebugAndroidTest with ANDROID_SERIAL set to the emulator.
 */
@RunWith(AndroidJUnit4::class)
class ChipFramesTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val out by lazy {
        File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "frames").apply { deleteRecursively(); mkdirs() }
    }

    /** The chip with this text: the top one, as tiles and headers further down can say the same. */
    private fun chip(label: String): Pair<Int, SemanticsNode>? {
        val byText = rule.onAllNodesWithText(label).fetchSemanticsNodes()
        val nodes = byText.ifEmpty { rule.onAllNodesWithContentDescription(label).fetchSemanticsNodes() }
        return nodes.withIndex().filter { it.value.boundsInRoot.top < 400f }.minByOrNull { it.value.boundsInRoot.top }?.let { it.index to it.value }
    }

    private fun tap(label: String) {
        val (i, _) = chip(label) ?: error("no chip $label")
        val all = rule.onAllNodesWithText(label).fetchSemanticsNodes()
        (if (all.isNotEmpty()) rule.onAllNodesWithText(label) else rule.onAllNodesWithContentDescription(label))[i].performClick()
    }

    private fun shot(name: String) {
        val image = rule.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap()
        val top = Bitmap.createBitmap(image, 0, 0, image.width, (image.height * 0.42f).toInt())
        File(out, "$name.png").outputStream().use { top.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun lefts(): String = listOf("Clear filter", "All", "On this phone", "Navidrome")
        .joinToString(" ") { l -> "$l=" + (chip(l)?.second?.boundsInRoot?.left?.toInt() ?: "-") }

    /** Taps [label] and steps through the next half second, a frame at a time. Returns the left edges of [follow]. */
    private fun step(name: String, label: String, follow: String): List<Float> {
        val path = ArrayList<Float>()
        tap(label)
        for (f in 0..30) {
            rule.mainClock.advanceTimeByFrame()
            Log.i("ChipFrames", "$name f=$f ${lefts()}")
            chip(follow)?.second?.boundsInRoot?.left?.let { path += it }
            if (f % 2 == 0) shot("$name-%02d".format(f))
        }
        rule.mainClock.advanceTimeBy(600)
        shot("$name-end")
        return path
    }

    /** A chip that slides goes one way only, and no single frame jumps more than half the way. */
    private fun assertGlides(path: List<Float>) {
        if (path.size < 2) return
        val total = path.last() - path.first()
        if (abs(total) < 1f) return
        val steps = path.zipWithNext { a, b -> b - a }
        assertTrue("goes back and forth: $path", steps.all { it * total >= -0.5f })
        assertTrue("jumps: $path", steps.all { abs(it) <= abs(total) * 0.5f })
    }

    @Test
    fun homeChips() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("sonoshost", "10.0.2.2:1400")).use {
            // On the test's clock from the start: Home has animations that never end, so the test can't wait for "idle".
            rule.mainClock.autoAdvance = false
            val until = System.currentTimeMillis() + 90_000
            while (!(chip("Navidrome") != null && chip("All") != null && rule.onAllNodesWithText("Liked Songs").fetchSemanticsNodes().isNotEmpty())) {
                check(System.currentTimeMillis() < until) { "Home didn't show" }
                rule.mainClock.advanceTimeBy(200)
                Thread.sleep(50)
            }
            rule.mainClock.advanceTimeBy(1000)
            shot("0-start")
            assertGlides(step("1-navidrome", "Navidrome", "Navidrome"))
            assertGlides(step("2-clear", "Clear filter", "Navidrome"))
            assertGlides(step("3-phone", "On this phone", "On this phone"))
            assertGlides(step("4-again", "On this phone", "On this phone"))
            rule.mainClock.autoAdvance = true
        }
    }
}
