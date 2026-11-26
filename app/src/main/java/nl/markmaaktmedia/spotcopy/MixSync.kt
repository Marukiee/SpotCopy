package nl.markmaaktmedia.spotcopy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Your mixes as playlists on Navidrome, as proposed to PixelPlayer and the Mac app (MIXEN-NAVIDROME.md in the shared
 * notes): every mix is an ordinary playlist of your account with a mark at the end of its comment,
 * "[mix:daily:1:2026-11-26]" (kind, key, the day it was made). The first app of the day writes the day's mixes; the
 * others use them as they are. Only playlists with a mark are ever changed or removed by an app. While
 * [Prefs.mixSync] is off nothing is written, but the day's mixes another app wrote are still used.
 */
object MixSync {
    data class Mark(val kind: String, val key: String, val day: String)

    private val pattern = Regex("\\[mix:([a-z]+):([^:\\]]*):(\\d{4}-\\d{2}-\\d{2})]")
    /** The most songs written in one go: they go in the address, and some servers sit behind a proxy that caps it. */
    private const val MAX = 100

    /** The Mac's Your Mix from before the mark ("PixelPlayer daily mix 2026-11-26"), read as [mix:your::2026-11-26]. */
    private val legacy = Regex("^PixelPlayer daily mix (\\d{4}-\\d{2}-\\d{2})")

    fun markOf(p: NdPlaylist): Mark? = pattern.find(p.comment)?.let { Mark(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        ?: legacy.find(p.comment)?.takeIf { p.name == "Your Mix" }?.let { Mark("your", "", it.groupValues[1]) }

    /**
     * Mixes other apps make that this one only shows: Your Mix (the Mac's and PixelPlayer's) and PixelPlayer's one Daily
     * Mix. The newest of each (the oldest playlist when there are two), Your Mix first.
     */
    val others: List<Pair<NdPlaylist, Mark>>
        get() = Navidrome.playlists.filter { it.mine }.mapNotNull { p -> markOf(p)?.let { p to it } }
            .filter { (_, m) -> m.kind == "your" || (m.kind == "daily" && m.key.isEmpty()) }
            .groupBy { (_, m) -> m.kind + ":" + m.key }.values.map { g -> g.minBy { it.first.created } }
            .sortedBy { (_, m) -> if (m.kind == "your") 0 else 1 }
    fun isMix(p: NdPlaylist) = markOf(p) != null
    private fun today(): String = java.time.LocalDate.now().toString()

    /** The day's playlist for this mix, whoever wrote it (the oldest when there are two), or null. */
    fun ofToday(kind: String, key: String): NdPlaylist? =
        Navidrome.playlists.filter { p -> markOf(p)?.let { it.kind == kind && it.key == key && it.day == today() } == true }.minByOrNull { it.created }

    /** What happened, newest first, for Developer options. */
    val log = mutableStateListOf<String>()
    var last by mutableLongStateOf(0L)
        private set
    var busy by mutableStateOf(false)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    fun init() { last = Store.number("mix.last", 0) }

    /** Write the day's mixes in a moment (once the library has settled), unless they're there already; [again] writes them anyway. */
    fun soon(again: Boolean = false) {
        if (busy) return
        job?.cancel()
        job = scope.launch { delay(if (again) 0 else 3000); run(again) }
    }

    private fun note(text: String) {
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        log.add(0, "$time  $text")
        while (log.size > 30) log.removeAt(log.lastIndex)
    }

    private suspend fun run(again: Boolean) {
        when {
            !Prefs.mixSync -> { if (again) note("Saving mixes to Navidrome is off"); return }
            !Navidrome.connected -> { if (again) note("Not connected to Navidrome"); return }
            Prefs.offline -> { if (again) note("Offline mode is on"); return }
            Navidrome.loading -> { if (again) note("Still reading the library, try again in a moment"); return }
        }
        busy = true
        try {
            // Read the server's playlists right before writing: another app may have written today's mixes a moment ago.
            val now = Navidrome.playlistsNow() ?: run { note("Can't reach Navidrome right now"); return }
            // Mixes another app wrote that this phone hasn't read yet: read the library again so they show.
            if (now.any { p -> markOf(p)?.day == today() && Navidrome.playlists.none { it.id == p.id && it.comment == p.comment } }) Navidrome.refresh()
            val day = today()
            val mixes = Lib.mixes
            var wrote = 0
            for (m in mixes) {
                val key = m.n.toString()
                val mine = now.filter { it.mine && markOf(it)?.let { k -> k.kind == "daily" && k.key == key } == true }.sortedBy { it.created }
                val keep = mine.firstOrNull()
                // Two apps wrote at the same moment: the oldest stays, the other goes.
                mine.drop(1).forEach { if (Navidrome.deletePlaylist(it.id) == null) note("Removed a second ${it.name}") }
                if (!again && keep != null && markOf(keep)?.day == day) continue
                val songs = Lib.mixSongs(m).mapNotNull { Lib.onServer(it)?.key }.distinct().take(MAX)
                if (songs.isEmpty()) { note("Daily Mix $key has no songs on the server"); continue }
                Navidrome.writeMix(keep?.id, "Daily Mix $key", comment("daily", key, day), songs)
                    .onSuccess { wrote++ }
                    .onFailure { note("Daily Mix $key: ${it.message}") }
            }
            // A Daily Mix that isn't there any more today (fewer genres): its playlist was ours, so it goes.
            now.filter { it.mine && markOf(it)?.let { k -> k.kind == "daily" && (k.key.toIntOrNull() ?: 0) > mixes.size } == true }
                .forEach { if (Navidrome.deletePlaylist(it.id) == null) note("Removed ${it.name}, not a mix any more") }
            last = System.currentTimeMillis(); Store.setNumber("mix.last", last)
            note(if (wrote > 0) "Saved $wrote ${if (wrote == 1) "mix" else "mixes"} to Navidrome" else "The mixes on Navidrome are up to date")
        } finally { busy = false }
    }

    /** A readable comment for other apps, with the mark at the end. */
    private fun comment(kind: String, key: String, day: String) = "Made for you, new every day. [mix:$kind:$key:$day]"
}
