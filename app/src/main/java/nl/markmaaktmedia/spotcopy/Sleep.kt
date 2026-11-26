package nl.markmaaktmedia.spotcopy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The sleep timer, as Spotify's: after a number of minutes, or at the end of the song, the music pauses (here or on
 * the speaker). It keeps running with the screen off: the app stays linked to the player while it is on.
 */
object Sleep {
    var until by mutableLongStateOf(0L)
    var atEnd by mutableStateOf(false)
    val on get() = until > 0 || atEnd

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var song: String? = null

    fun start(minutes: Int) {
        off()
        until = System.currentTimeMillis() + minutes * 60_000L
        job = scope.launch {
            while (System.currentTimeMillis() < until) delay(1000)
            fire()
        }
    }

    fun endOfTrack() {
        off()
        atEnd = true
        song = Now.item?.key
        job = scope.launch {
            while (atEnd) {
                Now.tick()
                val total = Now.item?.track?.seconds?.times(1000L) ?: 0L
                // Pause just before the end, or right away if the next song has already begun.
                if (Now.item?.key != song || (total > 0 && total - Now.millis < 350)) fire()
                delay(200)
            }
        }
    }

    fun off() {
        job?.cancel(); job = null
        until = 0; atEnd = false
    }

    private fun fire() {
        off()
        if (Now.playing) Now.toggle()
    }

    /** "12 min" left, "end of track", or nothing when it is off. */
    fun label(): String? = when {
        atEnd -> "end of track"
        until > 0 -> ((until - System.currentTimeMillis()) / 60_000 + 1).coerceAtLeast(1).let { if (it >= 60) "1 h" else "$it min" }
        else -> null
    }
}
