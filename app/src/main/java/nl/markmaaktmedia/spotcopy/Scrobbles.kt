package nl.markmaaktmedia.spotcopy

import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

/**
 * What you listen to here goes to Navidrome as well, so the server keeps one listening history for every app
 * (PixelPlayer and SpotCopy for Mac send theirs too; Mark, 2026-12-02: "maak dat het gesynchroniseerd wordt").
 *
 * The same rules as PixelPlayer (NavidromeScrobbles): a song counts once half of it or four minutes were heard (thirty
 * seconds without a length), as Last.fm and ListenBrainz count, so skipping through a list counts nothing. A listen is
 * kept on the phone first and sent with the time it started, also later when there was no connection. A song from this
 * phone goes as the server's copy of it; without one it waits up to fourteen days (a new file may still reach the
 * server), then it is let go. Nothing is sent in a private session.
 */
object Scrobbles {
    private const val KEY = "scrobbles.pending"
    private const val MOST_PENDING = 5_000
    private const val FOUR_MINUTES = 4 * 60_000L
    private const val WAIT_FOR_SERVER_COPY = 14L * 24 * 3600 * 1000
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val lock = Mutex()

    /** A listen still to reach the server: the song (its key here) and when it started. */
    data class Pending(val key: String, val startedAt: Long) {
        fun code() = "$startedAt:$key"
        companion object {
            fun of(code: String): Pending? {
                val at = code.substringBefore(':', "").toLongOrNull() ?: return null
                val key = code.substringAfter(':', "").takeIf { it.isNotBlank() } ?: return null
                return Pending(key, at)
            }
        }
    }

    /** The rule of Last.fm and ListenBrainz. */
    fun counts(listenedMs: Long, durationMs: Long): Boolean =
        listenedMs >= if (durationMs > 0) minOf(durationMs / 2, FOUR_MINUTES) else 30_000L

    private fun pending(): List<Pending> = runCatching {
        val a = JSONArray(Store.text(KEY).ifEmpty { "[]" })
        List(a.length()) { a.getString(it) }.mapNotNull(Pending::of)
    }.getOrDefault(emptyList())

    private fun save(list: List<Pending>) = Store.setText(KEY, JSONArray(list.sortedBy { it.startedAt }.takeLast(MOST_PENDING).map { it.code() }).toString())

    /** A song was heard long enough: kept, then sent. */
    fun listened(key: String, startedAt: Long) {
        if (Prefs.privateOn || !Navidrome.connected) return
        scope.launch {
            lock.withLock { save(pending() + Pending(key, startedAt)) }
            send()
        }
    }

    /** Sends what is waiting, oldest first; stops at the first that can't go now (no connection, a login that stopped). */
    fun send() {
        if (!Navidrome.connected) return
        scope.launch {
            lock.withLock {
                for (p in pending().sortedBy { it.startedAt }) {
                    val item = Lib.item(p.key)
                    val server = if (p.key.startsWith("nd:")) p.key else item?.let(Lib::onServer)?.key
                    if (server == null) {
                        if (System.currentTimeMillis() - p.startedAt > WAIT_FOR_SERVER_COPY) save(pending() - p)
                        continue
                    }
                    when (Navidrome.scrobble(server.removePrefix("nd:"), p.startedAt)) {
                        Navidrome.Sent.Done, Navidrome.Sent.Refused -> save(pending() - p)
                        Navidrome.Sent.Later -> return@withLock
                    }
                }
            }
        }
    }
}

/**
 * How long the song playing now has been heard (wall clock, while it plays, on the phone or a speaker), so it counts once
 * it passes the rule; told about every change of song and of play or pause.
 */
object Listening {
    private var key: String? = null
    private var duration = 0L
    private var heard = 0L
    private var since = 0L
    private var started = 0L
    private var told = false

    fun update(songKey: String?, playing: Boolean, durationMs: Long) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (songKey != key) {
            check(now)
            key = songKey
            duration = durationMs
            heard = 0L
            told = false
            since = if (playing) now else 0L
            started = System.currentTimeMillis()
            return
        }
        if (durationMs > 0) duration = durationMs
        if (playing && since == 0L) since = now
        if (!playing && since != 0L) { heard += now - since; since = 0L }
        check(now)
    }

    private fun check(now: Long) {
        val k = key ?: return
        if (told) return
        val total = heard + if (since != 0L) now - since else 0L
        if (Scrobbles.counts(total, duration)) {
            told = true
            Scrobbles.listened(k, System.currentTimeMillis() - total)
        }
    }
}

/**
 * Tells the server what plays now, as the Mac does, so Navidrome's Now playing (and apps that read it) show it: at a new
 * song, at play and pause, and every 30 s while it plays and the player is on screen. Only songs the server has, never in
 * a private session, and never a listen: that stays [Scrobbles]. Servers without the report get the older call.
 */
object PlayingReport {
    private const val EVERY = 30_000L
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private var key: String? = null
    private var playing = false
    private var last = 0L
    /** The login the report was found missing on: then only the older call, until another login. */
    private var unknownOn: String? = null

    fun update(songKey: String?, isPlaying: Boolean, positionMs: Long) {
        val now = android.os.SystemClock.elapsedRealtime()
        val before = key
        val wasPlaying = playing
        val state = when {
            songKey != before -> if (songKey == null) "stopped" else if (isPlaying) "starting" else null
            isPlaying != wasPlaying -> if (isPlaying) "playing" else "paused"
            isPlaying && now - last >= EVERY -> "playing"
            else -> null
        }
        key = songKey
        playing = isPlaying
        state ?: return
        last = now
        val song = (if (state == "stopped") before else songKey) ?: return
        if (Prefs.privateOn || !Navidrome.connected) return
        val id = (if (song.startsWith("nd:")) song else Lib.item(song)?.let(Lib::onServer)?.key)?.removePrefix("nd:") ?: return
        val position = if (state == "starting") 0L else positionMs.coerceAtLeast(0)
        val login = "${Navidrome.server}|${Navidrome.user}"
        scope.launch {
            if (unknownOn != login) when (Navidrome.reportPlayback(id, position, state)) {
                Navidrome.Report.Done, Navidrome.Report.Later -> return@launch
                Navidrome.Report.Unknown -> unknownOn = login
            }
            // The older call only knows "this plays now": at a new song and when it plays again, not every 30 s.
            if (state == "starting" || (state == "playing" && !wasPlaying)) Navidrome.nowPlaying(id)
        }
    }
}
