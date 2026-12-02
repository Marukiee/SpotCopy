package nl.markmaaktmedia.spotcopy

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.common.C as M3
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs

/** A phone running PixelPlayer as remote player ("Use as remote player" on), reached over Bluetooth or, for tests, TCP. */
/** [busy]: paired and has PixelPlayer's remote player, but it didn't answer (it plays for another phone or app now): "In use" in Connect. */
data class RemotePhone(val name: String, val address: String, val tcp: Boolean = false, val busy: Boolean = false) {
    val key get() = (if (tcp) "tcp:" else "bt:") + address
}

/**
 * PixelPlayer's remote player, the way PixelPlayer on another phone uses it: the queue plays on that phone, from its
 * own copy of each file (both phones share the music folder through Syncthing), and SpotCopy is the remote control.
 * As with [Sonos], this phone's player keeps the queue and stays paused; here the other phone gets the whole queue
 * ahead, plays on by itself, and reports which song plays and where, which the player here follows.
 *
 * The language is PixelPlayer's own (RemoteProtocol.kt): one JSON object per line over Bluetooth RFCOMM. Songs travel
 * as the last three parts of their path plus the tags, so the other phone finds its own copy. When the line drops the
 * other phone plays on, and this one keeps trying to get back.
 */
object Remote {
    var devices by mutableStateOf<List<RemotePhone>>(emptyList())
    var searching by mutableStateOf(false)
    var active by mutableStateOf<RemotePhone?>(null)
    /** The line dropped; the other phone plays on while this one tries to get back. */
    var reconnecting by mutableStateOf(false)
    var playing by mutableStateOf(false)
    var durationMs by mutableLongStateOf(0L)
    /** The other phone's media volume, 0 to 100. */
    var volume by mutableIntStateOf(50)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var app: Context

    // Where the other phone was at its last report; between reports the position runs on by the clock.
    private var reportedMs = 0L
    private var reportedAt = 0L
    private var moving = false
    /** How many steps the other phone's media volume has (its volume keys'), 0 while unknown. */
    var steps = 0
        private set

    private var link: Link? = null
    /** Counts sessions, so work of an earlier one that is still under way does nothing. */
    private var session = 0
    private var readJob: Job? = null
    private var pingJob: Job? = null
    private var reconnectJob: Job? = null
    private var syncJob: Job? = null
    private var volumeJob: Job? = null

    // The last queue sent: its id, the song keys in order, the repeat mode, and the songs the other phone lacks.
    private var queueId = 0L
    private var sentIds: List<String> = emptyList()
    private var sentRepeat = Player.REPEAT_MODE_OFF
    private var missing: Set<String> = emptySet()
    private var acked = false
    /** Where in [sentIds] the other phone is, and the song it plays (or was last told to play). */
    private var remoteIndex = 0
    private var remoteId: String? = null
    private var lastTrackAt = 0L
    private var lastPlayPauseAt = 0L
    private var lastSeekAt = 0L
    private var lastVolumeAt = 0L
    private var lastVolumeSentAt = 0L
    private var lastHeldAt = 0L
    private var awaitingFirstState = false
    /** Asked for while the line was down, sent once it is back. */
    private var pendingPlay: Boolean? = null
    private var pendingSeek: Long? = null
    private var skipStreak = 0
    private var toldMissing: String? = null
    private var refillAt = -1
    private var pickedAway: String? = null

    // Lines opened while looking, kept so a tap connects at once.
    private class Standby(val phone: RemotePhone, val link: Link, val job: Job)
    private val standby = HashMap<String, Standby>()
    private val opening = Mutex()
    private var lookJob: Job? = null
    private var closeJob: Job? = null

    fun init(context: Context) {
        app = context.applicationContext
    }

    // Looking for remote players

    /** Bluetooth needs Android's permission from Android 12 on; asked for when Connect opens. */
    fun needsPermission(context: Context) = Build.VERSION.SDK_INT >= 31 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED

    /** Looks for remote players while Connect is open, every so often; lines found stay open a little while after. */
    fun look(on: Boolean) {
        if (!::app.isInitialized) return
        if (on) {
            closeJob?.cancel()
            if (lookJob?.isActive == true) return
            lookJob = scope.launch { while (isActive) { searchOnce(); delay(SEARCH_EVERY_MS) } }
        } else {
            lookJob?.cancel()
            lookJob = null
            searching = false
            closeJob?.cancel()
            closeJob = scope.launch { delay(STANDBY_KEEP_MS); standby.keys.toList().forEach(::dropStandby) }
        }
    }

    /** Again from the start, after Bluetooth was allowed. */
    fun lookAgain() {
        if (lookJob?.isActive != true) return
        lookJob?.cancel()
        lookJob = null
        look(true)
    }

    private suspend fun searchOnce() {
        searching = true
        try {
            val candidates = (testHosts() + pairedPhones()).distinctBy { it.key }
            val found = mutableListOf<RemotePhone>()
            for (phone in candidates) {
                // Never knock on the phone that plays: the knock would take its line over.
                val playing = active
                if (playing?.key == phone.key) { found += playing; continue }
                val answered = probe(phone)
                if (answered == null) {
                    // It has PixelPlayer's remote player but won't take us now: shown dimmed, as Spotify shows a device it can't reach.
                    if (!phone.tcp && phone.address in withService) found += phone.copy(busy = true)
                    continue
                }
                found += answered
                devices = (found + devices).distinctBy { it.key }
            }
            devices = found
        } finally {
            searching = false
        }
    }

    private suspend fun probe(phone: RemotePhone): RemotePhone? = opening.withLock {
        if (active?.key == phone.key) return@withLock null
        standby[phone.key]?.let { if (it.link.open) return@withLock it.phone; dropStandby(phone.key) }
        val (line, hello) = openWithHello(phone, PROBE_TIMEOUT_MS, session = false) ?: return@withLock null
        // A TCP test host names itself; a Bluetooth phone keeps the name it has in this phone's Bluetooth list.
        val named = if (phone.tcp) phone.copy(name = hello.optString("name").ifBlank { phone.name }) else phone
        // The player reports every second; nobody reads it until a tap. The pings keep the line from timing out.
        val job = scope.launch {
            launch { while (isActive && line.open) { delay(PING_MS); line.send(msg(PING)) } }
            try { for (m in line.messages) Unit } catch (_: Exception) { }
            // Taken for a session: the line stays open.
            if (!isActive) return@launch
            if (standby[phone.key]?.link === line) standby.remove(phone.key)
            line.close()
        }
        standby[phone.key] = Standby(named, line, job)
        named
    }

    private fun takeStandby(key: String): Link? {
        val s = standby.remove(key) ?: return null
        s.job.cancel()
        return s.link.takeIf { it.open }
    }

    private fun dropStandby(key: String) {
        standby.remove(key)?.let { it.job.cancel(); it.link.close() }
    }

    /** Test hook, as PixelPlayer's: each line `host:port name` in the app's files folder adds a player reached over TCP. */
    private fun testHosts(): List<RemotePhone> {
        val file = app.getExternalFilesDir(null)?.let { File(it, HOSTS_FILE) }?.takeIf { it.isFile } ?: return emptyList()
        return file.readLines().mapNotNull { line ->
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) return@mapNotNull null
            val address = t.substringBefore(' ')
            if (address.substringAfterLast(':').toIntOrNull() == null) return@mapNotNull null
            RemotePhone(t.substringAfter(' ', "").trim().ifEmpty { address }, address, tcp = true)
        }
    }

    /** Paired phones that say they have PixelPlayer's remote player (from their Bluetooth service list). */
    private var withService: Set<String> = emptySet()

    /** Paired phones; headphones, speakers and cars are left out, as knocking on those holds the radio for nothing. */
    @SuppressLint("MissingPermission")
    private fun pairedPhones(): List<RemotePhone> {
        if (needsPermission(app)) return emptyList()
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        return runCatching {
            if (!adapter.isEnabled) return emptyList()
            val phones = adapter.bondedDevices.orEmpty().filter { d ->
                val major = d.bluetoothClass?.majorDeviceClass
                major == null || major == BluetoothClass.Device.Major.PHONE
            }
            withService = phones.filter { d -> d.uuids?.any { it.uuid == SERVICE_UUID } == true }.map { it.address }.toSet()
            phones.map { d -> RemotePhone((if (Build.VERSION.SDK_INT >= 30) d.alias else null) ?: d.name ?: d.address, d.address) }
        }.getOrDefault(emptyList())
    }

    // Session

    /** Play on [phone]: the song that plays now carries on there from where it is, with the rest of the queue. */
    fun choose(phone: RemotePhone) {
        if (active?.key == phone.key) return
        if (active != null) end(null, pauseRemote = true, playHere = false)
        val gen = ++session
        val fromMs = Now.millis
        val wasPlaying = Now.playing
        active = phone
        reconnecting = false
        playing = wasPlaying
        lastPlayPauseAt = now()
        report(fromMs, wasPlaying)
        scope.launch {
            val line = opening.withLock { takeStandby(phone.key) ?: openWithHello(phone, CONNECT_TIMEOUT_MS, session = false)?.first }
            if (gen != session) { line?.close(); return@launch }
            if (line == null) {
                active = null
                Now.sync()
                Toast.show("Couldn't reach ${phone.name}")
                return@launch
            }
            // One place plays at a time, and only now, so a phone out of reach leaves the music where it was.
            if (Sonos.active != null) Sonos.stopHere()
            Now.localPause()
            pendingPlay = null
            pendingSeek = null
            startLink(gen, line)
            line.send(hello(session = true))
            syncNow(fromMs = fromMs)
        }
    }

    /** Back to this phone: the other phone pauses and this one plays on from the same spot. */
    fun release(playHere: Boolean = true) = end(null, pauseRemote = true, playHere = playHere)

    private fun end(message: String?, pauseRemote: Boolean, playHere: Boolean) {
        if (active == null) return
        session++
        val at = positionMs
        val wasPlaying = playing
        val song = remoteId
        listOf(readJob, pingJob, reconnectJob, syncJob, volumeJob).forEach { it?.cancel() }
        link?.let { l ->
            if (pauseRemote) l.send(msg(PAUSE))
            l.send(msg(BYE))
            // Lets the last messages out before the line closes.
            scope.launch { delay(300); l.close() }
        }
        link = null
        active = null
        reconnecting = false
        playing = false
        queueId = 0; sentIds = emptyList(); missing = emptySet(); acked = false; remoteIndex = 0; remoteId = null
        pendingPlay = null; pendingSeek = null; awaitingFirstState = false; skipStreak = 0; toldMissing = null; refillAt = -1
        Now.player?.let { c ->
            val i = song?.let { indexOf(c, it) }
            if (i != null) c.seekTo(i, at) else c.seekTo(at)
            if (playHere && wasPlaying) c.play()
        }
        Now.sync()
        message?.let(Toast::show)
    }

    private fun startLink(gen: Int, line: Link) {
        link = line
        readJob?.cancel()
        pingJob?.cancel()
        readJob = scope.launch {
            runCatching { for (m in line.messages) if (gen == session) runCatching { handle(m) } }
            if (gen == session && link === line) lost(gen)
        }
        pingJob = scope.launch {
            while (isActive && link === line) {
                delay(PING_MS)
                line.send(msg(PING))
                if (SystemClock.uptimeMillis() - line.heardAt > SILENT_LIMIT_MS) { line.close(); break }
            }
        }
    }

    /** The line dropped: the other phone plays on, and this one keeps trying to get back. */
    private fun lost(gen: Int) {
        val phone = active ?: return
        link = null
        pingJob?.cancel()
        reconnecting = true
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            var attempt = 0
            while (isActive && gen == session) {
                val opened = openWithHello(phone, RECONNECT_TIMEOUT_MS, session = true)
                if (gen != session) { opened?.first?.close(); return@launch }
                if (opened != null) {
                    awaitingFirstState = true
                    pickedAway = null
                    startLink(gen, opened.first)
                    reconnecting = false
                    return@launch
                }
                attempt++
                delay(if (attempt < FAST_RECONNECTS) RECONNECT_FAST_MS else RECONNECT_SLOW_MS)
            }
        }
    }

    // Messages from the other phone

    private fun handle(m: JSONObject) {
        val phone = active ?: return
        when (m.optString("t")) {
            STATE -> onState(m)
            QUEUED -> onQueued(m)
            VOLUME_HELD -> if (now() - lastHeldAt > HELD_TOAST_MS) {
                lastHeldAt = now()
                Toast.show("Confirm the volume warning on ${phone.name} to go louder")
            }
            BYE -> end("${phone.name} stopped playing", pauseRemote = false, playHere = false)
        }
    }

    private fun onState(s: JSONObject) {
        val phone = active ?: return
        val now = now()
        val qid = s.optLong("qid")
        val id = s.optString("id").takeIf { !s.isNull("id") && it.isNotEmpty() }
        val wants = s.optBoolean("play")
        if (s.has("vol") && now - lastVolumeAt > SETTLE_MS && volumeJob?.isActive != true) volume = s.optInt("vol", volume)
        s.optInt("steps").takeIf { it > 0 }?.let { steps = it }

        if (s.optBoolean("foreign")) {
            end("${phone.name} is playing something else now", pauseRemote = false, playHere = false)
            return
        }
        if (awaitingFirstState) {
            awaitingFirstState = false
            catchUp(qid, id, s.optLong("pos"), wants)
            Now.tick()
            return
        }
        // Our newest queue has not arrived there yet.
        if (qid != queueId || id == null) return
        // Another song than the one it was told to play: it moved on by itself (the end of a song, or its own buttons).
        // Right after a command it may still report the song before, which is not followed.
        val movedThere = id != remoteId
        val busy = now - lastTrackAt < TRACK_GRACE_MS || syncJob?.isActive == true
        if (busy && movedThere) return
        if (now - lastPlayPauseAt > PLAY_PAUSE_GRACE_MS) playing = wants
        durationMs = s.optLong("dur")
        if (now - lastSeekAt > SEEK_GRACE_MS) report(s.optLong("pos"), s.optBoolean("playing"))
        skipStreak = 0
        remoteId = id
        val at = nearestIndexOf(sentIds, id, remoteIndex)
        if (at >= 0) remoteIndex = at
        // The player here follows the song the other phone moved on to. When only the song here changed, that change
        // is on its way over and is not undone.
        if (movedThere && Now.item?.key != id) Now.player?.let { c -> indexOf(c, id)?.let { c.seekTo(it, s.optLong("pos")) } }
        // The other phone plays on by itself; before its queue runs short it gets the next songs.
        if (at >= 0 && at != refillAt && sentIds.size - at < REFILL_AT) { refillAt = at; follow() }
        Now.tick()
    }

    /** Back after the line dropped: what was changed here meanwhile goes over, otherwise this phone follows that one. */
    private fun catchUp(qid: Long, id: String?, positionMs: Long, wants: Boolean) {
        val local = Now.item?.key
        val changedHere = local != remoteId || pendingPlay != null || pendingSeek != null
        val sameQueue = qid == queueId && id != null
        if (!sameQueue) {
            // The other phone lost our queue (its app was restarted): it gets it again, from about where it was.
            val from = if (local == remoteId) this.positionMs else 0L
            sentIds = emptyList()
            remoteId = null
            syncNow(fromMs = from)
        } else if (local != remoteId) {
            // The song was changed here meanwhile: this phone leads, from the top of that song.
            remoteId = id
            syncNow(fromMs = if (local == id) positionMs else 0L)
        } else if (!changedHere) {
            playing = wants
            report(positionMs, wants)
        }
        pendingPlay?.let { link?.send(msg(if (it) PLAY else PAUSE)); lastPlayPauseAt = now() }
        pendingSeek?.let { link?.send(msg(SEEK).put("pos", it)); lastSeekAt = now() }
        pendingPlay = null
        pendingSeek = null
    }

    private fun onQueued(m: JSONObject) {
        val phone = active ?: return
        if (m.optLong("qid") != queueId) return
        val list = m.optJSONArray("missing")
        missing = (0 until (list?.length() ?: 0)).map { list!!.optString(it) }.toSet()
        acked = true
        if (m.optInt("found") == 0) {
            playing = false
            lastPlayPauseAt = now()
            Toast.show("None of these songs are on ${phone.name}")
            return
        }
        val current = Now.item ?: return
        if (current.key in missing) {
            tellMissing(current)
            // The other phone went on to the next song it has; the next report moves the player here along.
            lastTrackAt = 0
            remoteId = null
        }
    }

    private fun tellMissing(item: Item) {
        if (toldMissing == item.key) return
        toldMissing = item.key
        Toast.show("${item.track.title} isn't on ${active?.name ?: "the other phone"}, skipped")
    }

    // Following this phone

    /**
     * Called from [Now.sync] on every change in the player here. When the song there is another one than the other
     * phone plays (a tap on next, a song picked), it goes over; so do changes to what comes after it.
     */
    fun follow() {
        if (active == null) return
        if (link == null) {
            // Another song picked while the line is down: it shows from the top, standing still, and goes over once
            // the line is back.
            val key = Now.item?.key
            if (reconnecting && key != null && key != remoteId && key != pickedAway) { pickedAway = key; report(0, false) }
            return
        }
        syncJob?.cancel()
        syncJob = scope.launch {
            delay(SYNC_DEBOUNCE_MS)
            runCatching { syncNow() }
        }
    }

    /** Makes the other phone play what this one shows: a jump within the queue it has, or a new queue. */
    private fun syncNow(fromMs: Long? = null) {
        val line = link ?: return
        val w = window() ?: return
        val current = w.items[w.at]
        val change = current.key != remoteId
        if (change && acked && current.key in missing && current.key in sentIds) return skipMissing(current)
        val pos = fromMs ?: if (change) 0L else positionMs
        val at = nearestIndexOf(sentIds, current.key, remoteIndex)
        if (fromMs == null && at >= 0 && w.repeat == sentRepeat && sameAhead(at, w)) {
            if (change) {
                lastTrackAt = now()
                remoteIndex = at
                remoteId = current.key
                report(0, playing)
                line.send(msg(JUMP).put("qid", queueId).put("id", current.key).put("index", at).put("pos", pos).put("play", playing))
            }
            return
        }
        val tracks = w.items.map(::track)
        queueId = maxOf(queueId + 1, System.currentTimeMillis())
        sentIds = w.items.map { it.key }
        sentRepeat = w.repeat
        acked = false
        remoteIndex = w.at
        remoteId = current.key
        refillAt = -1
        lastTrackAt = now()
        skipStreak = 0
        if (change) report(pos, playing)
        line.send(
            msg(QUEUE).put("qid", queueId).put("items", JSONArray().apply { tracks.forEach { put(it) } })
                .put("index", w.at).put("pos", pos).put("play", playing).put("repeat", w.repeat),
        )
    }

    /** True when the other phone has the same songs ahead of [at] as this one, far enough to play on without us. */
    private fun sameAhead(at: Int, w: Window): Boolean {
        val there = sentIds.subList(at, sentIds.size)
        val here = w.items.subList(w.at, w.items.size).map { it.key }
        val shared = minOf(there.size, here.size)
        if (there.subList(0, shared) != here.subList(0, shared)) return false
        // The queue here ends within the window: the other phone must end at the same song.
        if (here.size <= AHEAD) return there.size == here.size
        return there.size >= MIN_AHEAD
    }

    /** A song the other phone doesn't have: skip on, as Sonos does with songs it can't play. */
    private fun skipMissing(item: Item) {
        tellMissing(item)
        val c = Now.player ?: return
        if (skipStreak < MAX_SKIPS && c.hasNextMediaItem()) {
            skipStreak++
            c.seekToNextMediaItem()
        } else {
            skipStreak = 0
            playing = false
            lastPlayPauseAt = now()
            link?.send(msg(PAUSE))
        }
    }

    /** The songs around the one here, in the order they play (shuffle included): some before it, then the rest ahead. */
    private class Window(val items: List<Item>, val at: Int, val repeat: Int)

    private fun window(): Window? {
        val c = Now.player ?: return null
        val t = c.currentTimeline
        val cur = c.currentMediaItemIndex
        val queue = Now.queue
        if (t.isEmpty || cur < 0 || cur >= t.windowCount || queue.size != t.windowCount) return null
        val shuffle = c.shuffleModeEnabled
        val before = ArrayDeque<Int>()
        var i = t.getPreviousWindowIndex(cur, Player.REPEAT_MODE_OFF, shuffle)
        while (i != M3.INDEX_UNSET && before.size < BEHIND) { before.addFirst(i); i = t.getPreviousWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle) }
        val ahead = mutableListOf(cur)
        i = t.getNextWindowIndex(cur, Player.REPEAT_MODE_OFF, shuffle)
        while (i != M3.INDEX_UNSET && ahead.size <= AHEAD) { ahead += i; i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle) }
        val order = before + ahead
        // Repeating everything only works over there when everything is over there.
        val repeat = if (c.repeatMode == Player.REPEAT_MODE_ALL && order.size < t.windowCount) Player.REPEAT_MODE_OFF else c.repeatMode
        if (order.any { queue[it].key != c.getMediaItemAt(it).mediaId }) return null
        return Window(order.map { queue[it] }, before.size, repeat)
    }

    /** A song as it travels: its key here, the end of its path, and the tags. Server songs go by the tags only. */
    private fun track(item: Item): JSONObject {
        val file = Lib.here(item).track.path
        return JSONObject().put("id", item.key).put("p", pathTail(file)).put("ti", item.track.title).put("ar", item.track.artist)
            .put("al", item.album.title).put("d", item.track.seconds * 1000L)
    }

    private fun indexOf(c: Player, key: String): Int? {
        val cur = c.currentMediaItemIndex
        return (0 until c.mediaItemCount).filter { c.getMediaItemAt(it).mediaId == key }.minByOrNull { abs(it - cur) }
    }

    // Controls

    val positionMs: Long
        get() {
            val p = if (moving) reportedMs + (now() - reportedAt) else reportedMs
            return if (durationMs > 0) p.coerceIn(0, durationMs) else p.coerceAtLeast(0)
        }

    private fun report(ms: Long, running: Boolean) {
        reportedMs = ms
        reportedAt = now()
        moving = running
    }

    /** A song was picked here: it should play there. */
    fun startPlaying() {
        playing = true
        lastPlayPauseAt = now()
        Now.tick()
    }

    fun toggle() {
        val at = positionMs
        playing = !playing
        lastPlayPauseAt = now()
        report(at, playing)
        if (link?.send(msg(if (playing) PLAY else PAUSE)) != true) pendingPlay = playing
        Now.tick()
    }

    fun seek(ms: Long) {
        report(ms.coerceAtLeast(0), moving)
        lastSeekAt = now()
        if (link?.send(msg(SEEK).put("pos", ms.coerceAtLeast(0))) != true) pendingSeek = ms
        Now.tick()
    }

    fun changeVolume(v: Int) {
        volume = v.coerceIn(0, 100)
        lastVolumeAt = now()
        // A drag gives a value every frame; the radio gets one every so often, and always the last.
        volumeJob?.cancel()
        val wait = (VOLUME_EVERY_MS - (now() - lastVolumeSentAt)).coerceAtLeast(0)
        volumeJob = scope.launch {
            delay(wait)
            lastVolumeSentAt = now()
            lastVolumeAt = now()
            link?.send(msg(VOLUME).put("v", volume))
        }
    }

    /** One step of the other phone's own volume up or down, as its volume keys would (PixelPlayer's adjustVolume). */
    fun adjustVolume(up: Boolean) {
        val s = steps.takeIf { it > 0 } ?: 15
        val step = Math.round(volume * s / 100f) + if (up) 1 else -1
        changeVolume(Math.round(step.coerceIn(0, s) * 100f / s))
    }

    // The line

    /** Opens a line and waits for the other side to say it is a PixelPlayer remote player. */
    private suspend fun openWithHello(phone: RemotePhone, timeoutMs: Int, session: Boolean): Pair<Link, JSONObject>? {
        val line = runCatching { open(phone, timeoutMs) }.getOrNull() ?: return null
        line.send(hello(session))
        val reply = withTimeoutOrNull(HELLO_TIMEOUT_MS) {
            var found: JSONObject? = null
            while (found == null) {
                val m = line.messages.receiveCatching().getOrNull() ?: break
                if (m.optString("t") == HELLO) found = m
            }
            found
        }
        if (reply == null || reply.optInt("v") < 1) { line.close(); return null }
        return line to reply
    }

    @SuppressLint("MissingPermission")
    private suspend fun open(phone: RemotePhone, timeoutMs: Int): Link = withContext(Dispatchers.IO) {
        if (phone.tcp) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(phone.address.substringBeforeLast(':'), phone.address.substringAfterLast(':').toInt()), timeoutMs)
                socket.tcpNoDelay = true
            } catch (e: Exception) { runCatching { socket.close() }; throw e }
            Link(socket, socket.getInputStream(), socket.getOutputStream())
        } else {
            check(!needsPermission(app)) { "No Bluetooth permission" }
            val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: error("No Bluetooth")
            check(adapter.isEnabled) { "Bluetooth is off" }
            val socket = adapter.getRemoteDevice(phone.address).createRfcommSocketToServiceRecord(SERVICE_UUID)
            // connect() has no timeout of its own and only stops when the socket is closed.
            val watchdog = launch { delay(timeoutMs.toLong()); runCatching { socket.close() } }
            try { socket.connect() } catch (e: Exception) { runCatching { socket.close() }; throw e } finally { watchdog.cancel() }
            Link(socket, socket.inputStream, socket.outputStream)
        }
    }

    /** One open line: JSON objects, one per line, both ways, on threads of their own so a slow radio holds nobody up. */
    private class Link(private val closer: Closeable, input: InputStream, output: OutputStream) {
        val messages = Channel<JSONObject>(Channel.UNLIMITED)
        private val outbox = LinkedBlockingQueue<String>(OUTBOX_SIZE)
        private val closed = AtomicBoolean(false)
        val open get() = !closed.get()
        /** When the last message came in, by the uptime clock. */
        @Volatile var heardAt = SystemClock.uptimeMillis()
            private set

        init {
            thread(isDaemon = true, name = "remote-out") {
                try {
                    val w = output.bufferedWriter(Charsets.UTF_8)
                    while (open) {
                        val line = outbox.take()
                        if (!open) break
                        w.write(line); w.write("\n"); w.flush()
                    }
                } catch (_: Exception) {
                } finally { close() }
            }
            thread(isDaemon = true, name = "remote-in") {
                try {
                    val r = input.bufferedReader(Charsets.UTF_8)
                    while (open) {
                        val line = r.readLine() ?: break
                        heardAt = SystemClock.uptimeMillis()
                        if (line.isBlank() || line.length > MAX_LINE) continue
                        runCatching { JSONObject(line) }.getOrNull()?.let { messages.trySend(it) }
                    }
                } catch (_: Exception) {
                } finally { close() }
            }
        }

        /** False once the line is closed, or so far behind that it is as good as gone. */
        fun send(m: JSONObject): Boolean {
            if (!open) return false
            if (!outbox.offer(m.toString())) { close(); return false }
            return true
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            outbox.offer("")
            messages.close()
            runCatching { closer.close() }
        }
    }

    // PixelPlayer's language (RemoteProtocol.kt, version 1)

    private val SERVICE_UUID: UUID = UUID.fromString("6f0c6a52-8d1e-4b0e-9f3a-2c7d1e5b9a41")
    private const val HELLO = "hello"
    private const val QUEUE = "queue"
    private const val JUMP = "jump"
    private const val PLAY = "play"
    private const val PAUSE = "pause"
    private const val SEEK = "seek"
    private const val VOLUME = "volume"
    private const val PING = "ping"
    private const val STATE = "state"
    private const val QUEUED = "queued"
    private const val BYE = "bye"
    private const val VOLUME_HELD = "volume_held"

    private fun msg(type: String) = JSONObject().put("t", type)

    private fun hello(session: Boolean) = msg(HELLO).put("v", 1).put("name", ownName()).put("role", "controller").put("session", session)

    private fun ownName() = Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL

    /** The end of a path both phones share: artist, album and file, without the folder the music lives in. */
    fun pathTail(path: String): String =
        if (path.isBlank() || path.contains("://")) "" else path.replace('\\', '/').split('/').filter { it.isNotEmpty() }.takeLast(3).joinToString("/")

    private fun nearestIndexOf(ids: List<String>, id: String, around: Int): Int =
        ids.indices.filter { ids[it] == id }.minByOrNull { abs(it - around) } ?: -1

    private fun now() = SystemClock.elapsedRealtime()

    private const val HOSTS_FILE = "remote_hosts.txt"
    private const val PROBE_TIMEOUT_MS = 6_000
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val RECONNECT_TIMEOUT_MS = 6_000
    private const val HELLO_TIMEOUT_MS = 3_000L
    private const val SEARCH_EVERY_MS = 20_000L
    private const val STANDBY_KEEP_MS = 20_000L
    private const val PING_MS = 2_000L
    /** About four missed pings; the other phone gives up on us after twelve seconds. */
    private const val SILENT_LIMIT_MS = 8_000L
    private const val FAST_RECONNECTS = 20
    private const val RECONNECT_FAST_MS = 3_000L
    private const val RECONNECT_SLOW_MS = 10_000L
    private const val SYNC_DEBOUNCE_MS = 150L
    private const val TRACK_GRACE_MS = 2_500L
    private const val PLAY_PAUSE_GRACE_MS = 2_000L
    private const val SEEK_GRACE_MS = 1_500L
    private const val SETTLE_MS = 1_500L
    private const val VOLUME_EVERY_MS = 80L
    private const val HELD_TOAST_MS = 30_000L
    private const val BEHIND = 20
    private const val AHEAD = 300
    /** With fewer songs ahead than this the other phone gets a fresh queue. */
    private const val MIN_AHEAD = 100
    /** Fewer songs than this left over there, and it gets the next ones. */
    private const val REFILL_AT = 50
    private const val MAX_SKIPS = 25
    private const val OUTBOX_SIZE = 64
    private const val MAX_LINE = 4 * 1024 * 1024
}
