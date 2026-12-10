package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * One room, and the rooms it plays together with (its group). [paired]: the room itself is a set of speakers, a stereo
 * pair or a home theatre with surrounds or a sub, which Spotify shows with its two-speaker icon.
 */
data class Speaker(val uuid: String, val name: String, val host: String, val coordinator: String, val group: List<String>, val model: String = "", val paired: Boolean = false)

/**
 * Sonos, the way PixelPlayer does it: found with SSDP (and any address added by hand), rooms and groups from the
 * zone group topology, played with UPnP AVTransport. Navidrome songs go to the speaker as their stream url; songs on
 * this phone through a small web server here. The phone's own player keeps the queue and stays paused meanwhile; the
 * song and the ones after it go into the speaker's own Sonos queue (Mark, 2026-12-06, as PixelPlayer and the Mac), so the
 * music goes on when the phone sleeps or leaves the house, and an app that follows the speaker sees what comes next.
 */
object Sonos {
    val speakers = mutableStateListOf<Speaker>()
    var active by mutableStateOf<Speaker?>(null)
    private var playingState by mutableStateOf(false)
    /** Plays on the speaker; changing it stops or starts the clock that runs the position line on. */
    var playing: Boolean
        get() = playingState
        set(v) { if (v != playingState) { mark(positionNow()); playingState = v } }
    var durationMs by mutableStateOf(0L)

    // The position line: the speaker tells where it is about once a second, in whole seconds, so between its answers the
    // line runs on by the clock (as smooth as playing here). After a new song it stands at the start until the speaker
    // plays that song, so it doesn't run on with the old one and jump back (Mark: "dan hapert hij een beetje").
    private var basePos = 0L
    private var baseAt = 0L
    /** The stream sent last while the speaker still reports the song before ("" while its address is being worked out). */
    private var awaiting: String? = null
    private var awaitingSince = 0L
    /** Right after a seek the speaker can still report the old spot: its answers wait a moment. */
    private var quietUntil = 0L
    private val running get() = playingState && awaiting == null
    private fun mark(ms: Long) { basePos = ms; baseAt = android.os.SystemClock.elapsedRealtime() }

    /** Where the song is on the speaker now. */
    fun positionNow(): Long {
        val p = if (running) basePos + (android.os.SystemClock.elapsedRealtime() - baseAt) else basePos
        return if (durationMs > 0) p.coerceAtMost(durationMs) else p
    }
    val positionMs: Long get() = positionNow()
    var volume by mutableIntStateOf(30)
    /** Each room's own volume, for the rooms in the group that plays. */
    val volumes = androidx.compose.runtime.mutableStateMapOf<String, Int>()
    private var shares: Map<String, Int>? = null
    private var sharesAt = 0L
    var searching by mutableStateOf(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    private var poll: Job? = null
    private var sentKey: String? = null
    /** Seen playing since the last song was sent: only then does a stop mean the song ended. */
    private var heard = false
    /** Where a paused song should start once it plays, when the speaker wouldn't seek before playing. */
    private var pendingSeekMs = 0L

    /**
     * Rooms (and groups, as "group:<lead>") a tap is still waiting on, for Connect's spinner: to play there or join
     * ([Wait.joining]), or to leave. Done when the room is in the group that plays (or out of it) and, when music should
     * play, the speaker itself says PLAYING; given up after 20 seconds.
     */
    class Wait(val joining: Boolean, val needsPlay: Boolean, val since: Long)
    val waiting = androidx.compose.runtime.mutableStateMapOf<String, Wait>()
    /** What went wrong after a tap, shown under the room in Connect until the next tap. */
    val trouble = androidx.compose.runtime.mutableStateMapOf<String, String>()
    /** The speaker's own word that it plays (GetTransportInfo), not that it was told to. */
    private var reallyPlaying = false

    /**
     * What the other groups play while Connect is open, by the id of the room that leads them: another app, the Sonos
     * app, Spotify, the radio or the TV. Without the position, so Connect only redraws when the song or its state changes.
     */
    val others = androidx.compose.runtime.mutableStateMapOf<String, SpeakerNow>()

    /**
     * Keep playing this (Mark, 2026-12-02, as on the Mac): a group that plays something else is taken over as it plays.
     * [active] is its lead; the player shows what it plays and its buttons work it (play, pause, next, back, seek, volume),
     * while the speaker's own queue goes on as it was. SpotCopy's own song and queue wait on the phone, paused. Picking a
     * song of your own plays it there; going back to the phone or to another speaker brings your own song back, paused,
     * and leaves the speaker playing its music.
     */
    var following by mutableStateOf(false)
        private set
    /** What the taken-over group plays, as a song: the library's own copy when it has it, else as the speaker names it. */
    var followItem by mutableStateOf<Item?>(null)
        private set
    /** Where the taken-over group's music comes from (the Sonos queue, Spotify, the radio, the TV), for the player's heading. */
    var followSource by mutableStateOf(SpeakerNow.Source.Queue)
        private set
    /**
     * What comes after the song on a taken-over speaker when it isn't a queue this app can read: Spotify, the radio or
     * the TV plays on (or the Sonos queue, while it hasn't told its songs yet).
     */
    val playsOn: String? get() = if (!following) null else if (followSource != SpeakerNow.Source.Queue) "${followSource.label} plays on" else if (followQueue.isEmpty()) "The Sonos queue plays on" else null

    /**
     * The taken-over group's own queue, when it plays one (Mark, 2026-12-06: Keep playing this showed only the song):
     * read from the speaker (a Browse of "Q:0", reads only) when it moves to another song and every five seconds, as the
     * app that filled it adds the rest of its songs in the background. Each song as the library's copy where it has one.
     * The queue belongs to that app: a tap plays a song of it, nothing is removed or moved.
     */
    var followQueue by mutableStateOf<List<Item>>(emptyList())
        private set
    /** Where the taken-over group is in [followQueue], from 0; -1 when not known. */
    var followAt by mutableIntStateOf(-1)
        private set
    /** The taken-over group's own shuffle and repeat (its PlayMode); repeat as Media3 counts it (0 off, 1 one, 2 all). */
    var followShuffle by mutableStateOf(false)
        private set
    var followRepeat by mutableIntStateOf(0)
        private set
    /**
     * The songs that come next on the taken-over group, as positions in [followQueue]. Shuffled, any other song can come
     * next and Sonos doesn't tell which, so all of them show in the queue's order; on repeat the start follows the end.
     */
    val followNext: List<Int>
        get() {
            val at = followAt
            if (at !in followQueue.indices) return emptyList()
            val after = (at + 1 until followQueue.size).toList()
            return if (followShuffle || followRepeat == 2) after + (0 until at) else after
        }
    /** The songs as the speaker told them last: only a change maps them to the library again. */
    private var queueRead: List<QueueSong> = emptyList()
    private var queueReadAt: Pair<Int, SpeakerNow.Source>? = null
    private var followTick = 0
    /** Right after a tap on shuffle or repeat the speaker can still report the old mode: its answers wait a moment. */
    private var modeQuietUntil = 0L
    /** While a change you made in the taken-over group's queue is on its way, a reading can't undo it on the screen. */
    private var queueQuietUntil = 0L
    private var queueEdits = 0
    private val editLock = Mutex()
    /** The song shown, so a reading of the same song only moves the position line. */
    private var shownKey = ""

    /** A tap on a room or group in Connect: show the spinner until it has come through. */
    fun expect(key: String, joining: Boolean, needsPlay: Boolean = joining && playsNow() && Now.item != null) {
        trouble.remove(key)
        val w = Wait(joining, needsPlay, System.currentTimeMillis())
        waiting[key] = w
        scope.launch { delay(20_000); if (waiting[key] === w) waiting.remove(key) }
    }

    /** Clears the waits that have come through. */
    private fun settle() {
        val a = active
        waiting.toMap().forEach { (key, w) ->
            val inPlay = if (key.startsWith("group:")) a?.uuid == key.removePrefix("group:")
            else speakers.firstOrNull { it.uuid == key }?.let { r -> a != null && r.coordinator == a.uuid } == true
            // Leaving is done once the room stands alone, whether or not anything plays here.
            val alone = speakers.firstOrNull { it.uuid == key }?.let { r -> speakers.none { it.uuid != r.uuid && it.coordinator == r.coordinator } } ?: true
            val done = if (w.joining) inPlay && (!w.needsPlay || reallyPlaying) else alone
            if (done) waiting.remove(key)
        }
    }

    /** A tap didn't come through: the spinners go and the reason shows under those rooms (or as a message when none waits). */
    private fun fail(text: String) {
        if (waiting.isEmpty()) { Toast.show(text); return }
        waiting.keys.toList().forEach { trouble[it] = text }
        waiting.clear()
    }
    private lateinit var app: Context

    fun init(context: Context) {
        app = context.applicationContext
        Files.start(app)
        speakers.addAll(Store.savedSpeakers().map { it.copy(name = unescape(it.name), group = it.group.map(::unescape)) })
        discover()
    }

    /** Look for speakers: SSDP on the Wi-Fi, plus the addresses added by hand, then ask one for the groups. */
    /** For tests in a debug build: only this speaker's household is used (the pretend speakers on the computer), never the network's. */
    var onlyHost: String? = null

    /**
     * While Connect is open: how the rooms are grouped, read again from a speaker every few seconds (reads only), so a change
     * made in the Sonos app shows up. The list only changes when something did, so nothing moves without a reason.
     */
    suspend fun reread() {
        if (searching) return
        val host = onlyHost ?: active?.host ?: speakers.firstOrNull()?.host ?: return
        val fresh = runCatching { topology(host) }.getOrNull()?.distinctBy { it.uuid }?.sortedBy { it.name } ?: return
        if (fresh.isEmpty()) return
        fun shape(l: List<Speaker>) = l.map { Triple(it.uuid, it.coordinator, it.name) }
        if (shape(fresh) == shape(speakers)) return
        speakers.clear(); speakers.addAll(fresh)
        Store.saveSpeakers(speakers)
        active = active?.let { a -> speakers.firstOrNull { it.uuid == a.uuid } ?: a }
        settle()
    }

    fun discover() {
        if (searching) return
        searching = true
        scope.launch {
            val hosts = onlyHost?.let { listOf(it) } ?: withContext(Dispatchers.IO) { (ssdp() + Store.sonosHosts()).distinct() }
            val found = mutableListOf<Speaker>()
            for (host in hosts) {
                val groups = runCatching { topology(host) }.getOrNull() ?: continue
                found += groups
                break
            }
            // A test switched to the pretend speakers during this search: look again, only there, and keep none of this.
            if (onlyHost != null && hosts != listOf(onlyHost)) { searching = false; discover(); return@launch }
            // No speaker told how the rooms are grouped (Sonos was slow to answer): keep the last good list rather than one
            // row per box, which would list each part of a stereo pair or home theatre on its own and lose the groups.
            if (found.isEmpty() && speakers.isEmpty()) hosts.forEach { h -> runCatching { single(h) }.getOrNull()?.let(found::add) }
            // A test with only the pretend speakers never keeps a remembered list of real ones, also when the pretend
            // ones don't answer.
            if (found.isNotEmpty() || speakers.isEmpty() || onlyHost != null) {
                speakers.clear(); speakers.addAll(found.distinctBy { it.uuid }.sortedBy { it.name })
                Store.saveSpeakers(speakers)
            }
            active = active?.let { a -> speakers.firstOrNull { it.uuid == a.uuid } ?: a }
            searching = false
        }
    }

    private fun ssdp(): List<String> {
        val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("spotcopy-sonos")?.apply { setReferenceCounted(false); acquire() }
        val found = LinkedHashSet<String>()
        try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 1500
                val ask = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\n" +
                    "ST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n").toByteArray()
                repeat(2) { socket.send(DatagramPacket(ask, ask.size, InetAddress.getByName("239.255.255.250"), 1900)) }
                val buf = ByteArray(2048)
                val end = System.currentTimeMillis() + 2000
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try { socket.receive(p) } catch (e: Exception) { break }
                    val text = String(p.data, 0, p.length)
                    Regex("(?i)LOCATION:\\s*http://([^/\\s]+)/").find(text)?.groupValues?.get(1)?.let(found::add)
                }
            }
        } catch (_: Exception) {
        } finally { lock?.release() }
        return found.toList()
    }

    private suspend fun topology(host: String): List<Speaker> {
        val state = call(host, ZGT, "GetZoneGroupState")["ZoneGroupState"] ?: return emptyList()
        val out = mutableListOf<Speaker>()
        Regex("<ZoneGroup [^>]*Coordinator=\"([^\"]+)\"[^>]*>(.*?)</ZoneGroup>", RegexOption.DOT_MATCHES_ALL).findAll(state).forEach { g ->
            val coordinator = g.groupValues[1]
            val members = Regex("<ZoneGroupMember ([^>]*)/?>").findAll(g.groupValues[2]).mapNotNull { m ->
                val a = m.groupValues[1]
                // Values inside the group state are XML-escaped once more ("Thijs&apos; kamer").
                fun attr(n: String) = Regex("$n=\"([^\"]*)\"").find(a)?.groupValues?.get(1)?.let(::unescape)
                if (attr("Invisible") == "1") return@mapNotNull null
                val uuid = attr("UUID") ?: return@mapNotNull null
                val location = attr("Location") ?: return@mapNotNull null
                val host = Regex("http://([^/]+)/").find(location)?.groupValues?.get(1) ?: return@mapNotNull null
                // A stereo pair carries ChannelMapSet, a home theatre with surrounds or a sub HTSatChanMapSet.
                Speaker(uuid, attr("ZoneName") ?: "Sonos", host, coordinator, emptyList(), paired = attr("ChannelMapSet") != null || attr("HTSatChanMapSet") != null)
            }.toList()
            val names = members.map { it.name }
            members.forEach { out += it.copy(group = names) }
        }
        return out
    }

    /** A speaker that does not tell its group (or a pretend one): just itself. */
    private suspend fun single(host: String): Speaker? {
        val xml = withContext(Dispatchers.IO) { http.newCall(Request.Builder().url("http://$host/xml/device_description.xml").build()).execute().use { it.body.string() } }
        val name = Regex("<roomName>([^<]*)</roomName>").find(xml)?.groupValues?.get(1)?.let(::unescape) ?: return null
        val uuid = Regex("<UDN>uuid:([^<]*)</UDN>").find(xml)?.groupValues?.get(1) ?: host
        return Speaker(uuid, name, host, uuid, listOf(name), Regex("<modelName>([^<]*)</modelName>").find(xml)?.groupValues?.get(1).orEmpty())
    }

    /** The speaker that plays for a group: commands go to it. */
    private fun coordinatorOf(s: Speaker) = speakers.firstOrNull { it.uuid == s.coordinator } ?: s

    /**
     * Whether music plays right now, wherever: on a speaker, on the other phone or here. A speaker you pick only starts
     * playing when it did (Mark: paused on the phone stays paused on the speaker, as with Spotify).
     */
    private fun playsNow(): Boolean = when {
        active != null -> playing
        Remote.active != null -> Remote.playing
        else -> Now.playing
    }

    /** What a group plays, read from the room that leads it (three reads); null when it didn't answer. */
    private suspend fun nowPlaying(lead: Speaker): SpeakerNow? = runCatching {
        val transport = call(lead.host, AVT, "GetTransportInfo", "InstanceID" to "0")
        val position = call(lead.host, AVT, "GetPositionInfo", "InstanceID" to "0")
        val media = runCatching { call(lead.host, AVT, "GetMediaInfo", "InstanceID" to "0") }.getOrDefault(emptyMap())
        SpeakerNow.parse(transport, position, media, lead.host)
    }.getOrNull()

    /** While Connect is open: what every group that isn't ours plays, all at once (reads only). */
    suspend fun readOthers() {
        val leads = speakers.filter { it.uuid == it.coordinator && it.uuid != active?.uuid }
        val found = kotlinx.coroutines.coroutineScope {
            leads.map { l -> async { l.uuid to nowPlaying(l) } }.map { it.await() }
        }
        val at = android.os.SystemClock.elapsedRealtime()
        found.forEach { (id, now) -> if (now != null) readAt[id] = now.positionMs to at }
        val fresh = found.mapNotNull { (id, now) -> now?.takeIf { it.hasContent }?.let { id to it.copy(positionMs = 0) } }.toMap()
        others.keys.filter { it !in fresh }.forEach { others.remove(it) }
        fresh.forEach { (id, now) -> if (others[id] != now) others[id] = now }
    }

    /** Where each other group was in its song at its last reading, and when: a takeover starts the line from there. */
    private val readAt = HashMap<String, Pair<Long, Long>>()
    private fun guessedPosition(id: String, now: SpeakerNow): Long {
        val (ms, at) = readAt[id] ?: return 0L
        return ms + if (now.state == SpeakerNow.State.Playing) android.os.SystemClock.elapsedRealtime() - at else 0L
    }

    /** Keep playing this: take over the group of [lead] as it plays. What played here or on our other speaker stops. */
    fun keepPlaying(lead: Speaker) {
        val group = coordinatorOf(lead)
        if (Remote.active != null) Remote.release(playHere = false)
        val before = active
        if (before != null && !following && before.uuid != group.uuid) stopHere()
        poll?.cancel()
        dropQueue()
        Now.localPause()
        following = true
        active = group
        sentKey = null; awaiting = null; wanted = null; pendingSeekMs = 0L; heard = false
        shownKey = ""
        forgetFollowQueue()
        others.remove(group.uuid)?.let { n -> showRead(n.copy(positionMs = guessedPosition(group.uuid, n))) }
        poll = scope.launch { while (isActive) { refresh(); delay(1000) } }
        readVolumes()
        scope.launch { runCatching { volume = call(group.host, RC, "GetVolume", "InstanceID" to "0", "Channel" to "Master")["CurrentVolume"]?.toInt() ?: volume } }
        Now.sync()
    }

    /** Lets the taken-over group go as it plays; the phone's own song and queue are back, paused. */
    fun letGo() {
        if (!following) return
        following = false
        followItem = null
        forgetFollowQueue()
        poll?.cancel(); active = null; playing = false; durationMs = 0L
        Now.sync()
    }

    /** A song of your own while a group was taken over: it plays there, as Play my music here would (Mark). */
    fun mine() {
        if (!following) return
        following = false
        followItem = null
        forgetFollowQueue()
        sentKey = null
    }

    private fun forgetFollowQueue() {
        followQueue = emptyList(); followAt = -1; queueRead = emptyList(); queueReadAt = null; followTick = 0; queueQuietUntil = 0L
        followShuffle = false; followRepeat = 0
    }

    /** A song in the taken-over group's queue was tapped: the speaker plays it (to its number, then Play). */
    fun followJump(i: Int) {
        val s = active ?: return
        if (!following || i !in followQueue.indices || i == followAt) return
        quietUntil = android.os.SystemClock.elapsedRealtime() + 1800
        scope.launch {
            runCatching {
                call(s.host, AVT, "Seek", "InstanceID" to "0", "Unit" to "TRACK_NR", "Target" to (i + 1).toString())
                call(s.host, AVT, "Play", "InstanceID" to "0", "Speed" to "1")
            }.onFailure { fail("${s.name} can't skip here") }
        }
    }

    /**
     * A song of the taken-over group's queue moved, dragged in the queue (Mark, 2026-12-06): it moves in the speaker's own
     * queue, so the app that filled it keeps up. Only songs after the one that plays; the queue shows it at once.
     */
    fun followMove(from: Int, to: Int) {
        val at = followAt
        if (!following || from == to || from !in followQueue.indices || to !in followQueue.indices || from <= at || to <= at) return
        followQueue = followQueue.toMutableList().apply { add(to, removeAt(from)) }
        queueRead = queueRead.toMutableList().apply { if (from in indices && to in indices) add(to, removeAt(from)) }
        // Before which song, numbered as before the move, it goes: past its own place counts one further.
        val before = if (to > from) to + 2 else to + 1
        editFollowQueue { s -> call(s.host, AVT, "ReorderTracksInQueue", "InstanceID" to "0", "StartingIndex" to (from + 1).toString(), "NumberOfTracks" to "1", "InsertBefore" to before.toString(), "UpdateID" to "0") }
    }

    /** A song taken out of the taken-over group's queue (swiped away); never the one that plays. */
    fun followRemove(i: Int) {
        if (!following || i !in followQueue.indices || i <= followAt) return
        followQueue = followQueue.toMutableList().apply { removeAt(i) }
        queueRead = queueRead.toMutableList().apply { if (i in indices) removeAt(i) }
        editFollowQueue { s -> call(s.host, AVT, "RemoveTrackFromQueue", "InstanceID" to "0", "ObjectID" to "Q:0/${i + 1}", "UpdateID" to "0") }
    }

    /** A song of the taken-over group's queue to right after the one that plays. */
    fun followPlayNext(i: Int) { if (i > followAt + 1) followMove(i, followAt + 1) }

    /** Everything after the song that plays out of the taken-over group's queue. */
    fun followClear() {
        val at = followAt
        val after = followQueue.size - at - 1
        if (!following || at < 0 || after <= 0) return
        followQueue = followQueue.take(at + 1)
        queueRead = queueRead.take(at + 1)
        editFollowQueue { s -> call(s.host, AVT, "RemoveTrackRangeFromQueue", "InstanceID" to "0", "UpdateID" to "0", "StartingIndex" to (at + 2).toString(), "NumberOfTracks" to after.toString()) }
    }

    /**
     * Sends a change of the taken-over group's queue, one at a time in the order they were made, then reads the queue
     * again once the last one is through; a reading in between can't undo what shows.
     */
    private fun editFollowQueue(edit: suspend (Speaker) -> Unit) {
        val s = active ?: return
        queueEdits++
        queueQuietUntil = android.os.SystemClock.elapsedRealtime() + 4000
        scope.launch {
            editLock.withLock {
                runCatching { edit(s) }.onFailure { fail("${s.name} didn't change its queue") }
                if (--queueEdits == 0 && following && active?.uuid == s.uuid) {
                    queueQuietUntil = 0L
                    nowPlaying(s)?.let { readFollowQueue(s, it, force = true) }
                }
            }
        }
    }

    /** Shuffle on the taken-over group itself (its PlayMode), as the Sonos app sets it. */
    fun followToggleShuffle() = setFollowMode(!followShuffle, followRepeat)
    /** Repeat on the taken-over group: off, the whole queue, this song, as Spotify's button goes round. */
    fun followCycleRepeat() = setFollowMode(followShuffle, when (followRepeat) { 0 -> 2; 2 -> 1; else -> 0 })

    private fun setFollowMode(shuffle: Boolean, repeat: Int) {
        val s = active ?: return
        if (!following) return
        // Spotify, the radio and the TV have no Sonos queue to shuffle or repeat.
        if (followSource != SpeakerNow.Source.Queue) { Toast.show("Shuffle and repeat for ${followSource.label} are set there"); return }
        val before = followShuffle to followRepeat
        followShuffle = shuffle; followRepeat = repeat
        modeQuietUntil = android.os.SystemClock.elapsedRealtime() + 4000
        Now.sync()
        scope.launch {
            runCatching { call(s.host, AVT, "SetPlayMode", "InstanceID" to "0", "NewPlayMode" to SpeakerNow.playMode(shuffle, repeat)) }.onFailure {
                if (following && followShuffle == shuffle && followRepeat == repeat) { followShuffle = before.first; followRepeat = before.second; Now.sync() }
                fail("${s.name} didn't respond")
            }
        }
    }

    /** The taken-over group's queue and its shuffle and repeat, read again (reads only). */
    private suspend fun readFollowQueue(s: Speaker, now: SpeakerNow, force: Boolean = false) {
        runCatching { call(s.host, AVT, "GetTransportSettings", "InstanceID" to "0")["PlayMode"] }.getOrNull()?.let { mode ->
            if (following && android.os.SystemClock.elapsedRealtime() >= modeQuietUntil &&
                (SpeakerNow.shuffleOf(mode) != followShuffle || SpeakerNow.repeatOf(mode) != followRepeat)) {
                followShuffle = SpeakerNow.shuffleOf(mode); followRepeat = SpeakerNow.repeatOf(mode)
                Now.sync()
            }
        }
        if (now.source != SpeakerNow.Source.Queue) {
            if (followQueue.isNotEmpty()) { followQueue = emptyList(); queueRead = emptyList() }
            followAt = -1
            return
        }
        if (!force && android.os.SystemClock.elapsedRealtime() < queueQuietUntil) return
        // A speaker that doesn't answer keeps the queue it showed.
        val songs = readQueue(s) ?: return
        if (!following || active?.uuid != s.uuid || (!force && android.os.SystemClock.elapsedRealtime() < queueQuietUntil)) return
        if (songs != queueRead) {
            queueRead = songs
            val byTitle = Lib.all.groupBy { loose(it.track.title) }
            followQueue = songs.map { q -> songFor(q.title, q.artist, q.album, q.art, q.uri, q.durationMs, byTitle) }
        }
        followAt = (now.track - 1).takeIf { it in followQueue.indices } ?: -1
    }

    /** A speaker's own queue (a Browse of "Q:0", page by page), or null when it doesn't answer. Reads only. */
    private suspend fun readQueue(s: Speaker): List<QueueSong>? = runCatching {
        val songs = ArrayList<QueueSong>()
        while (songs.size < FOLLOW_QUEUE_LIMIT) {
            val out = call(s.host, CD, "Browse", "ObjectID" to "Q:0", "BrowseFlag" to "BrowseDirectChildren",
                "Filter" to "dc:title,res,dc:creator,upnp:album,upnp:albumArtURI", "StartingIndex" to songs.size.toString(),
                "RequestedCount" to "100", "SortCriteria" to "")
            val page = SpeakerNow.queueItems(out["Result"].orEmpty(), s.host)
            songs += page
            val total = out["TotalMatches"]?.toIntOrNull() ?: songs.size
            if (page.isEmpty() || songs.size >= total) break
        }
        songs
    }.getOrNull()

    /** The next song on a taken-over group, or the one before (back to the start when it has played a few seconds). */
    fun skip(forward: Boolean, always: Boolean = false) {
        val s = active ?: return
        if (!forward && !always && positionNow() > 3000) { seek(0); return }
        quietUntil = android.os.SystemClock.elapsedRealtime() + 1800
        scope.launch { runCatching { call(s.host, AVT, if (forward) "Next" else "Previous", "InstanceID" to "0") }.onFailure { fail("${s.name} can't skip here") } }
    }

    /** What the taken-over group plays now: a new song shows as one, the same song only moves the line along. */
    private fun showRead(now: SpeakerNow) {
        val key = now.title + "|" + now.artist + "|" + now.album
        val plays = now.state == SpeakerNow.State.Playing
        if (followSource != now.source) followSource = now.source
        if (key != shownKey) {
            shownKey = key
            followItem = itemFor(now)
            durationMs = now.durationMs
            wanted = null
            playingState = plays
            mark(now.positionMs)
            Now.sync()
            return
        }
        if (now.durationMs > 0) durationMs = now.durationMs
        heard(plays)
        if (android.os.SystemClock.elapsedRealtime() >= quietUntil && kotlin.math.abs(positionNow() - now.positionMs) > 1500) mark(now.positionMs)
    }

    /**
     * The song as the player shows it: the library's own copy when it has the song (so its cover, lyrics and chords come
     * along), found by the Navidrome stream another app sent or by title and artist; else the song as the speaker names it,
     * with the speaker's cover. Such a song isn't liked, saved or sent to Navidrome.
     */
    private fun itemFor(now: SpeakerNow): Item = songFor(now.title.ifEmpty { now.source.label }, now.artist, now.album, now.art, now.trackUri, now.durationMs)

    /** A song as a speaker names it, as the player shows it: see [itemFor]. [byTitle]: the library by [loose] title, for many at once. */
    private fun songFor(title: String, artist: String, album: String, art: String?, uri: String, durationMs: Long, byTitle: Map<String, List<Item>>? = null): Item {
        // The library's copy with the length the speaker gives, so the times under the line match what plays.
        fun own(it: Item) = if (durationMs > 0) it.copy(track = it.track.copy(seconds = (durationMs / 1000).toInt())) else it
        SpeakerNow.streamId(uri)?.let { id -> Lib.item("nd:$id")?.let { return own(it) } }
        val t = loose(title)
        val a = loose(artist)
        if (t.isNotEmpty()) (byTitle?.get(t) ?: Lib.all.filter { loose(it.track.title) == t })
            .firstOrNull { a.isEmpty() || loose(it.track.artist).let { x -> x.contains(a) || a.contains(x) } }?.let { return own(it) }
        return Item(
            Track("$SPEAKER_SONG$title|$artist|$album", title, (durationMs / 1000).toInt(), artist, 0, ""),
            Album("sonos-album:$album|$artist", album, artist, "", art, emptyList(), local = false),
        )
    }

    private fun loose(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** Play here: the song continues on the speaker from where it was, playing if it played and paused if it was paused. */
    fun choose(s: Speaker?, play: Boolean = playsNow()) {
        letGo()
        // One place plays at a time: a phone playing as remote player lets go first, and the speaker starts where it was.
        if (s != null && Remote.active != null) Remote.release(playHere = false)
        active = s?.let(::coordinatorOf)
        sentKey = null
        poll?.cancel()
        dropQueue()
        if (s == null) { playing = false; return }
        reallyPlaying = false
        Now.localPause()
        val item = Now.item
        if (item == null) fail("Nothing to play yet") else start(item, Now.millis, play = play, reset = true)
        poll = scope.launch { while (isActive) { refresh(); delay(1130) } }
        readVolumes()
        scope.launch { runCatching { volume = call(active!!.host, RC, "GetVolume", "InstanceID" to "0", "Channel" to "Master")["CurrentVolume"]?.toInt() ?: volume } }
    }

    /**
     * Play on this one room alone. A room in a Sonos group comes out of it first (or, when it leads the group, the others
     * go), so the rooms it was grouped with don't play along; what played before on another speaker stops.
     */
    fun playOnly(room: Speaker) {
        // Another speaker while one was taken over: your own music goes there (paused, as it waited on the phone).
        letGo()
        val others = speakers.filter { it.coordinator == room.coordinator && it.uuid != room.uuid }
        val before = active
        val play = playsNow()
        if (others.isEmpty() && before?.uuid == room.uuid) { settle(); return }
        scope.launch {
            if (others.isNotEmpty()) {
                if (room.uuid == room.coordinator) others.forEach { o -> runCatching { call(o.host, AVT, "BecomeCoordinatorOfStandaloneGroup", "InstanceID" to "0") } }
                else runCatching { call(room.host, AVT, "BecomeCoordinatorOfStandaloneGroup", "InstanceID" to "0") }
                val out = if (room.uuid == room.coordinator) others.map { it.uuid }.toSet() else setOf(room.uuid)
                speakers.replaceAll { if (it.uuid in out) it.copy(coordinator = it.uuid) else it }
            }
            if (before != null && before.uuid != room.uuid) stopHere()
            choose(speakers.firstOrNull { it.uuid == room.uuid } ?: room, play)
            settle()
            discover()
        }
    }

    /** Play on a whole Sonos group as it is (its lead takes the commands); what played before on another speaker stops. */
    fun playGroup(lead: Speaker) {
        if (following && active?.uuid != lead.uuid) letGo()
        val before = active
        if (before?.uuid == lead.uuid) { settle(); return }
        val play = playsNow()
        if (before != null) stopHere()
        choose(lead, play)
        settle()
    }

    /** Take a Sonos group apart: every room but the lead leaves; the lead plays on if it played. */
    fun ungroup(lead: Speaker) = speakers.filter { it.coordinator == lead.uuid && it.uuid != lead.uuid }.forEach(::leave)

    /** Stop on the speaker and let go of it (the phone takes over). */
    fun stopHere() {
        // A taken-over group keeps its own music.
        if (following) { letGo(); return }
        val s = active ?: return
        poll?.cancel(); active = null; playing = false; sentKey = null
        dropQueue()
        scope.launch { runCatching { call(s.host, AVT, "Pause", "InstanceID" to "0") } }
    }

    /**
     * Called whenever the phone's queue changes (another song, songs added, moved or taken out, shuffle, repeat): the
     * speaker's queue follows. A song that is in it already is played there by its number; else the queue starts anew.
     */
    fun follow(item: Item?) {
        if (active == null || following || item == null) return
        val upcoming = upcomingKeys()
        val mode = wantedMode()
        if (item.key == sentKey && upcoming == sentUpcoming && mode == sentMode) return
        sentUpcoming = upcoming
        if (item.key != sentKey) start(item, 0, play = true, reset = false) else scheduleSync()
    }

    /** A song chosen for the speaker: the line goes to where it starts at once and waits there for the speaker. */
    private fun start(item: Item, fromMs: Long, play: Boolean, reset: Boolean) {
        sentKey = item.key
        heard = false
        awaiting = ""; awaitingSince = android.os.SystemClock.elapsedRealtime()
        mark(fromMs)
        durationMs = item.track.seconds * 1000L
        if (reset) pendingReset = fromMs to play else pendingJump = true
        scheduleSync(if (reset) 0 else SYNC_WAIT_MS)
    }

    // The speaker's queue as SpotCopy put it there: the song playing and the ones after it, in the phone's order (its
    // shuffle included), capped; more are added as the phone gets further. Changed only under [queueLock], so a song
    // added in the background never lands between the commands of a new start.
    private class Queued(val key: String, val url: String)
    private val mirror = ArrayList<Queued>()
    /** Songs the speaker can't get (not on the server, not on this phone): left out of its queue, so the ones after still play. */
    private val leftOut = HashSet<String>()
    private val queueLock = Mutex()
    private var syncJob: Job? = null
    private var appendJob: Job? = null
    private var generation = 0
    private var pendingJump = false
    private var pendingReset: Pair<Long, Boolean>? = null
    private var sentUpcoming: List<String> = emptyList()
    private var sentMode = "NORMAL"
    /** When the speaker was last told to go to another song: its answers about which song it plays wait a moment. */
    private var trackCommandAt = 0L
    private var resetAt = 0L
    private var strange = 0
    private var ticks = 0
    private var holdUntil = 0L

    private fun queueUri(s: Speaker) = "x-rincon-queue:${s.uuid}#0"
    private fun upcomingKeys() = Now.upNext.take(MAX_UPCOMING).mapNotNull { Now.queue.getOrNull(it)?.key }
    /** Repeat one plays the song again on the speaker itself; shuffle and repeat all are the phone's order and its end. */
    private fun wantedMode() = if (Now.repeat == androidx.media3.common.Player.REPEAT_MODE_ONE) "REPEAT_ONE" else "NORMAL"

    /** The speaker's queue is no longer ours to follow (another speaker, the phone, a takeover). */
    private fun dropQueue() {
        generation++
        syncJob?.cancel(); appendJob?.cancel()
        pendingJump = false; pendingReset = null
        mirror.clear(); leftOut.clear(); sentUpcoming = emptyList(); strange = 0
    }

    private fun scheduleSync(wait: Long = SYNC_WAIT_MS) {
        syncJob?.cancel()
        val gen = ++generation
        syncJob = scope.launch {
            delay(wait)
            // The phone is still taking over a change made on the speaker: what it reports meanwhile isn't sent back.
            while (android.os.SystemClock.elapsedRealtime() < holdUntil) delay(100)
            withContext(NonCancellable) {
                queueLock.withLock {
                    val s = active ?: return@withLock
                    if (gen != generation || following) return@withLock
                    val item = Now.item ?: return@withLock
                    // The phone hasn't caught up with the song chosen yet: the change it reports next starts this again.
                    if (item.key != sentKey) return@withLock
                    val reset = pendingReset
                    val jump = pendingJump
                    pendingReset = null; pendingJump = false
                    runCatching {
                        if (reset != null) fullReset(s, item, reset.first, reset.second) else syncNow(s, item, jump)
                    }.onFailure { if (active?.uuid == s.uuid) { awaiting = null; fail("${s.name} didn't take the song") } }
                }
            }
        }
    }

    /**
     * Makes the speaker's queue match the phone's: a song already in it plays by its number (a skip, a tap in the queue),
     * the songs after it are put right without touching the one that plays; only a song that isn't in it starts anew.
     */
    private suspend fun syncNow(s: Speaker, item: Item, jump: Boolean) {
        appendJob?.cancel()
        if (mirror.isNotEmpty()) {
            // Someone else may have just moved or taken out songs there: taken over first, so the right song plays. The
            // phone's queue then follows that, and what it reports next is compared again; nothing goes back now.
            val order = takeSpeakerOrder(s, -1)
            val pos = call(s.host, AVT, "GetPositionInfo", "InstanceID" to "0")
            val media = call(s.host, AVT, "GetMediaInfo", "InstanceID" to "0")["CurrentURI"].orEmpty()
            var index = (pos["Track"]?.toIntOrNull() ?: 0) - 1
            if (order != Order.Foreign && media == queueUri(s) && index in mirror.indices && SpeakerNow.sameStream(mirror[index].url, pos["TrackURI"].orEmpty())) {
                if (mirror[index].key != item.key) {
                    val found = mirror.indices.filter { mirror[it].key == item.key }.minByOrNull { kotlin.math.abs(it - index) } ?: -1
                    if (found >= 0) {
                        trackCommandAt = android.os.SystemClock.elapsedRealtime()
                        awaiting = mirror[found].url
                        call(s.host, AVT, "Seek", "InstanceID" to "0", "Unit" to "TRACK_NR", "Target" to (found + 1).toString())
                        if (jump || playing) call(s.host, AVT, "Play", "InstanceID" to "0", "Speed" to "1")
                        if (jump) playing = true
                        pendingSeekMs = 0L
                    }
                    index = found
                }
                if (index >= 0) {
                    setMode(s)
                    if (order != Order.Taken) replaceUpcoming(s, index, upcomingItems())
                    return
                }
            } else if (!jump) return  // Not our queue any more: the takeover check decides; only a song you chose takes it back.
        }
        fullReset(s, item, 0, play = jump || playing)
    }

    /** The phone's song first in a fresh speaker queue, the next two right after it, the rest in the background. */
    private suspend fun fullReset(s: Speaker, item: Item, fromMs: Long, play: Boolean) {
        appendJob?.cancel()
        val now = android.os.SystemClock.elapsedRealtime()
        trackCommandAt = now; resetAt = now; strange = 0
        val stream = streamFor(item) ?: run {
            awaiting = null
            // A Spotify song that isn't on the server too plays on the phone only, for now.
            fail(if (Spotify.isSpotify(item.key)) "Spotify songs don't play on ${s.name} yet" else "This song isn't on your server, so ${s.name} can't play it")
            return
        }
        if (sentKey == item.key) awaiting = stream.url
        // Spotify takes a speaker back half a second after losing it, unless it was paused first (PixelPlayer measured it).
        val media = runCatching { call(s.host, AVT, "GetMediaInfo", "InstanceID" to "0")["CurrentURI"].orEmpty() }.getOrDefault("")
        if (media.isNotEmpty() && media != queueUri(s)) { runCatching { call(s.host, AVT, "Pause", "InstanceID" to "0") }; delay(300) }
        // Just out of a group, a speaker can turn the song down for a moment: tried again a few times, briefly.
        var tries = 0
        while (true) {
            val ok = runCatching {
                call(s.host, AVT, "RemoveAllTracksFromQueue", "InstanceID" to "0")
                mirror.clear()
                addToQueue(s, item, stream)
                call(s.host, AVT, "SetAVTransportURI", "InstanceID" to "0", "CurrentURI" to queueUri(s), "CurrentURIMetaData" to "")
            }
            if (ok.isSuccess) break
            if (++tries >= 4 || active?.uuid != s.uuid) throw ok.exceptionOrNull() ?: Exception()
            delay(350)
        }
        sentMode = ""
        setMode(s)
        // Paused, the song waits at the right moment; a speaker that won't seek before it plays gets it on Play.
        pendingSeekMs = 0L
        if (fromMs > 2000) {
            val sought = runCatching { call(s.host, AVT, "Seek", "InstanceID" to "0", "Unit" to "REL_TIME", "Target" to hms(fromMs)) }
            if (sought.isFailure) { if (play) sought.getOrThrow() else pendingSeekMs = fromMs }
        }
        if (play) call(s.host, AVT, "Play", "InstanceID" to "0", "Speed" to "1")
        playing = play
        appendTracks(s, upcomingItems())
    }

    /** The songs after the one that plays, in the phone's order, without those the speaker can't get. */
    private fun upcomingItems() = Now.upNext.take(MAX_UPCOMING).mapNotNull { Now.queue.getOrNull(it) }.filter { it.key !in leftOut }

    private suspend fun setMode(s: Speaker) {
        val mode = wantedMode()
        if (mode == sentMode) return
        // Tried once: a speaker that won't take it plays on as it was, and isn't asked again for every change.
        sentMode = mode
        runCatching { call(s.host, AVT, "SetPlayMode", "InstanceID" to "0", "NewPlayMode" to mode) }
    }

    /** The songs after [index] made the same as [wanted]: what already matches stays, the rest goes and the new ones are added. */
    private suspend fun replaceUpcoming(s: Speaker, index: Int, wanted: List<Item>) {
        val have = mirror.subList(index + 1, mirror.size).map { it.key }
        var same = 0
        while (same < have.size && same < wanted.size && have[same] == wanted[same].key) same++
        if (same == have.size && same == wanted.size) return
        if (same < have.size) {
            call(s.host, AVT, "RemoveTrackRangeFromQueue", "InstanceID" to "0", "UpdateID" to "0",
                "StartingIndex" to (index + 2 + same).toString(), "NumberOfTracks" to (have.size - same).toString())
            mirror.subList(index + 1 + same, mirror.size).clear()
        }
        appendTracks(s, wanted.drop(same))
    }

    /** The next two right away, the rest in the background, one at a time between other commands. */
    private suspend fun appendTracks(s: Speaker, tracks: List<Item>) {
        tracks.take(2).forEach { addOrLeaveOut(s, it) }
        val rest = tracks.drop(2)
        if (rest.isEmpty()) return
        val gen = generation
        appendJob = scope.launch {
            for (t in rest) {
                if (!isActive || gen != generation || active?.uuid != s.uuid) break
                val stream = streamFor(t)
                val ok = queueLock.withLock {
                    withContext(NonCancellable) {
                        if (gen != generation || active?.uuid != s.uuid) return@withContext false
                        if (stream == null) { leftOut += t.key; true }
                        else runCatching { addToQueue(s, t, stream) }.isSuccess
                    }
                }
                if (!ok) break
            }
        }
    }

    private suspend fun addOrLeaveOut(s: Speaker, item: Item) {
        val stream = streamFor(item) ?: run { leftOut += item.key; return }
        addToQueue(s, item, stream)
    }

    private suspend fun addToQueue(s: Speaker, item: Item, stream: Stream) {
        call(s.host, AVT, "AddURIToQueue", "InstanceID" to "0", "EnqueuedURI" to stream.url, "EnqueuedURIMetaData" to didl(item, stream.url, stream.mime),
            "DesiredFirstTrackNumberEnqueued" to "0", "EnqueueAsNext" to "0")
        mirror += Queued(item.key, stream.url)
    }

    /**
     * Play or pause shows at once, as Spotify's: the button doesn't wait for the speaker (Mark, 2026-12-02: he couldn't
     * see whether he had pressed it). What the speaker reports against it in the next few seconds doesn't count; if it
     * never follows, or doesn't answer, the button goes back.
     */
    fun toggle() {
        val s = active ?: return
        val want = !playing
        playing = want
        wanted = want
        wantedAt = android.os.SystemClock.elapsedRealtime()
        scope.launch {
            runCatching {
                if (!want) call(s.host, AVT, "Pause", "InstanceID" to "0")
                else {
                    call(s.host, AVT, "Play", "InstanceID" to "0", "Speed" to "1")
                    val at = pendingSeekMs
                    pendingSeekMs = 0L
                    if (at > 2000) runCatching { call(s.host, AVT, "Seek", "InstanceID" to "0", "Unit" to "REL_TIME", "Target" to hms(at)) }
                }
            }.onFailure {
                if (wanted == want) { wanted = null; playing = !want; fail("${s.name} didn't respond") }
            }
        }
    }

    /** The last tap on play or pause and when, while the speaker hasn't caught up with it yet. */
    private var wanted: Boolean? = null
    private var wantedAt = 0L

    /** What the speaker reports: it counts, unless it goes against a tap of the last few seconds that it hasn't followed yet. */
    private fun heard(nowPlaying: Boolean) {
        val w = wanted
        if (w != null && android.os.SystemClock.elapsedRealtime() - wantedAt < 4_000) {
            if (nowPlaying != w) return
        }
        wanted = null
        playing = nowPlaying
    }

    fun seek(ms: Long) {
        val s = active ?: return
        mark(ms)
        quietUntil = android.os.SystemClock.elapsedRealtime() + 1800
        scope.launch { runCatching { call(s.host, AVT, "Seek", "InstanceID" to "0", "Unit" to "REL_TIME", "Target" to hms(ms)) } }
    }

    fun changeVolume(v: Int) {
        val s = active ?: return
        volume = v.coerceIn(0, 100)
        scope.launch { runCatching { call(s.host, RC, "SetVolume", "InstanceID" to "0", "Channel" to "Master", "DesiredVolume" to volume.toString()) } }
    }

    /** The rooms that play together with the active one, the active one first. */
    val members: List<Speaker> get() = active?.let { a -> speakers.filter { it.coordinator == a.uuid }.sortedByDescending { it.uuid == a.uuid } }.orEmpty()

    /** Read every room's volume in the group that plays. */
    fun readVolumes(of: List<Speaker> = members) {
        of.forEach { m ->
            scope.launch { runCatching { call(m.host, RC, "GetVolume", "InstanceID" to "0", "Channel" to "Master")["CurrentVolume"]?.toInt() }.getOrNull()?.let { volumes[m.uuid] = it } }
        }
    }

    /** One room set by hand: the next group change works from the rooms as they are then, as PixelPlayer does. */
    fun setRoomVolume(room: Speaker, v: Int) {
        shares = null
        sendRoomVolume(room, v)
    }

    private fun sendRoomVolume(room: Speaker, v: Int) {
        volumes[room.uuid] = v.coerceIn(0, 100)
        scope.launch { runCatching { call(room.host, RC, "SetVolume", "InstanceID" to "0", "Channel" to "Master", "DesiredVolume" to volumes[room.uuid].toString()) } }
    }

    /** The group volume: the average of the rooms. */
    val groupVolume: Int get() = members.mapNotNull { volumes[it.uuid] }.takeIf { it.isNotEmpty() }?.average()?.toInt() ?: volume

    /**
     * Set the group volume so every room arrives at 0 and at 100 together (Mark: "dat ze dan tegelijk bij de 0 en de 100
     * komen"): below where the rooms were, each goes down in proportion to its volume; above it, each goes up in
     * proportion to the room it has left. Rooms at 50 and 25 meet at 0 and at 100; the slider stays their average.
     * Each gesture works from where the rooms were when it began.
     */
    fun setGroupVolume(v: Int) {
        val rooms = members
        if (rooms.size < 2) { changeVolume(v); return }
        val now = System.currentTimeMillis()
        val base = shares?.takeIf { now - sharesAt < 1500 && it.keys == rooms.map { r -> r.uuid }.toSet() }
            ?: rooms.associate { it.uuid to (volumes[it.uuid] ?: volume) }
        shares = base; sharesAt = now
        groupTargets(base, v).forEach { (uuid, t) -> rooms.firstOrNull { it.uuid == uuid }?.let { sendRoomVolume(it, t) } }
    }

    /** Where each room goes for this group volume: down towards 0 or up towards 100 in step with the others, so they arrive together. */
    fun groupTargets(base: Map<String, Int>, groupVolume: Int): Map<String, Int> {
        val target = groupVolume.coerceIn(0, 100).toDouble()
        val avg = base.values.average()
        if (base.isEmpty() || avg <= 0.0) return base.mapValues { target.toInt() }
        if (avg >= 100.0) return base.mapValues { 100 }
        return base.mapValues { (_, v) ->
            val to = if (target <= avg) v * target / avg else v + (100 - v) * (target - avg) / (100 - avg)
            Math.round(to.coerceIn(0.0, 100.0)).toInt()
        }
    }

    /** Put a room in the group that plays now, or take it out again. */
    fun join(room: Speaker) {
        val lead = active ?: return
        scope.launch {
            val ok = runCatching { call(room.host, AVT, "SetAVTransportURI", "InstanceID" to "0", "CurrentURI" to "x-rincon:${lead.uuid}", "CurrentURIMetaData" to "") }.isSuccess
            if (!ok) { fail("${room.name} didn't answer"); return@launch }
            speakers.replaceAll { if (it.uuid == room.uuid) it.copy(coordinator = lead.uuid) else it }
            settle()
            readVolumes(); discover()
        }
    }

    fun leave(room: Speaker) {
        scope.launch {
            val ok = runCatching { call(room.host, AVT, "BecomeCoordinatorOfStandaloneGroup", "InstanceID" to "0") }.isSuccess
            if (!ok) { fail("${room.name} didn't answer"); return@launch }
            speakers.replaceAll { if (it.uuid == room.uuid) it.copy(coordinator = it.uuid) else it }
            settle()
            volumes.remove(room.uuid); discover()
        }
    }

    /**
     * Position and state from the speaker. When it moved to another song of its queue by itself (the end of a song, its
     * own buttons, the Sonos app), the phone's queue goes along; at the end of its queue the phone's queue goes on.
     */
    private suspend fun refresh() {
        val s = active ?: return
        if (following) {
            val now = nowPlaying(s) ?: return
            if (!following || active?.uuid != s.uuid) return
            showRead(now)
            // The queue again when the speaker moved to another song, and every five seconds.
            val at = now.track to now.source
            if (at != queueReadAt || ++followTick % 5 == 0) { queueReadAt = at; readFollowQueue(s, now) }
            return
        }
        runCatching {
            val pos = call(s.host, AVT, "GetPositionInfo", "InstanceID" to "0")
            val state = call(s.host, AVT, "GetTransportInfo", "InstanceID" to "0")["CurrentTransportState"]
            val rel = ms(pos["RelTime"])
            val uri = pos["TrackURI"].orEmpty()
            val index = (pos["Track"]?.toIntOrNull() ?: 0) - 1
            val now = android.os.SystemClock.elapsedRealtime()
            val busy = syncJob?.isActive == true || now - trackCommandAt < 4000
            ticks++
            if (!busy && mirror.isNotEmpty()) {
                val media = if (ticks % 2 == 0 || index !in mirror.indices) call(s.host, AVT, "GetMediaInfo", "InstanceID" to "0")["CurrentURI"].orEmpty() else null
                fun ours() = (media == null || media == queueUri(s)) && index in mirror.indices && SpeakerNow.sameStream(mirror[index].url, uri)
                // Another app that follows this speaker (or the Sonos app) may have moved or taken out songs: taken over
                // here, every few seconds and before anything counts as someone else's music.
                val read = if (now - resetAt > 6000 && (!ours() || strange > 0 || ticks % 4 == 0)) adoptSpeakerQueue(s, index) else null
                // A queue with songs this app never sent is someone else's, also when it plays the same song at this number.
                val ours = ours() && read != Order.Foreign
                if (!ours) {
                    // Another app or the Sonos app put its own music on: this one lets go rather than steer someone else's queue.
                    if (++strange >= 2 && now - resetAt > 6000) takenOver(s)
                    // Someone else's song says nothing about where ours was.
                    return@runCatching
                } else {
                    strange = 0
                    if (mirror[index].key != sentKey && state != "STOPPED") moved(mirror[index].key, rel)
                }
            }
            // Still the song before (or its address not known yet): the line keeps waiting at the start, for at most 6 s.
            val wait = awaiting
            if (wait != null) {
                val arrived = wait.isNotEmpty() && uri.isNotEmpty() && SpeakerNow.sameStream(wait, uri)
                if (!arrived && now - awaitingSince < 6000) { heard(state == "PLAYING" || state == "TRANSITIONING"); return@runCatching }
                awaiting = null
                mark(rel)
            }
            ms(pos["TrackDuration"]).takeIf { it > 0 }?.let { durationMs = it }
            if (state == "PLAYING") heard = true
            reallyPlaying = state == "PLAYING"
            heard(state == "PLAYING" || state == "TRANSITIONING")
            // The speaker counts whole seconds: only a real difference (a seek elsewhere, a stall) moves the line.
            if (now >= quietUntil && kotlin.math.abs(positionNow() - rel) > 1500) mark(rel)
            // The speaker played the last song it had: the phone's queue goes on when it has more (repeat, or songs further
            // than the speaker was given), which starts the speaker again.
            if (heard && state == "STOPPED" && !busy) { heard = false; if (mirror.isEmpty() || mirror.last().key == sentKey) Now.next() }
        }
        settle()
    }

    /**
     * Someone else moved or took out songs in the speaker's queue: another app that follows the speaker (Keep playing
     * this) or the Sonos app (Mark, 2026-12-06: moving songs in the other app, this one should keep up). The order is
     * taken over, on the phone too, and what was taken out leaves the phone's queue. A song this app never sent changes
     * nothing here: that is someone else's music, for the check that lets go. So it never sends anything back.
     */
    private suspend fun adoptSpeakerQueue(s: Speaker, index: Int): Order? {
        // Not while songs are still being added: those would look like someone else's.
        if (!queueLock.tryLock()) return null
        return try { takeSpeakerOrder(s, index) } finally { queueLock.unlock() }
    }

    private enum class Order { Same, Taken, Foreign }

    /**
     * The speaker's queue read and, when someone else moved or took out songs, taken over: see [adoptSpeakerQueue].
     * [index]: where the speaker said it was, to pick the phone's song when it is in the queue twice. Under [queueLock].
     */
    private suspend fun takeSpeakerOrder(s: Speaker, index: Int): Order {
        val urls = readQueue(s)?.map { it.uri } ?: return Order.Same
        if (active?.uuid != s.uuid || following || mirror.isEmpty()) return Order.Same
        if (urls.size == mirror.size && urls.indices.all { SpeakerNow.sameTrack(mirror[it].url, urls[it]) }) return Order.Same
        val left = mirror.toMutableList()
        val order = urls.map { u -> left.firstOrNull { SpeakerNow.sameTrack(it.url, u) }?.also { left.remove(it) } ?: return Order.Foreign }
        mirror.clear(); mirror += order
        // The phone's queue goes the same way; until it has, a change it reports doesn't go back to the speaker.
        holdUntil = android.os.SystemClock.elapsedRealtime() + 1500
        // Where the phone's song is now: a number read before the queue can be from before the change.
        val at = mirror.indices.filter { mirror[it].key == sentKey }.minByOrNull { kotlin.math.abs(it - index) }
            ?: ((runCatching { call(s.host, AVT, "GetPositionInfo", "InstanceID" to "0")["Track"]?.toIntOrNull() }.getOrNull() ?: 0) - 1)
        if (at in mirror.indices) {
            val after = mirror.drop(at + 1).map { it.key }
            sentUpcoming = after
            Now.takeOrder(after, left.map { it.key })
        }
        return Order.Taken
    }

    /** The speaker went on to another song of its queue by itself: the phone's queue goes along, so nothing is sent back. */
    private fun moved(key: String, rel: Long) {
        if (!Now.moveTo(key)) return
        sentKey = key
        awaiting = null
        Lib.item(key)?.let { durationMs = it.track.seconds * 1000L }
        mark(rel)
    }

    /** Someone else's music plays there now: the phone lets go, its own song back where the speaker was, paused. */
    private fun takenOver(s: Speaker) {
        val at = positionNow()
        poll?.cancel(); active = null; playing = false; sentKey = null
        dropQueue()
        Now.player?.seekTo(at)
        Toast.show("${s.name} plays something else now")
        Now.sync()
    }

    /** A song as the speaker fetches it, and its type for the speaker. */
    private class Stream(val url: String, val mime: String)

    /**
     * Where the speaker fetches a song, as PixelPlayer does: the copy on Navidrome when there is one (a speaker fetches from
     * the server more steadily than from a phone that may sleep), the file as it is unless the speaker can't play that
     * (above 48 kHz, Opus, DSD: then an MP3 at 320 kbps); a song only on this phone from the phone's own little server.
     */
    private suspend fun streamFor(item: Item): Stream? {
        val server = if (Prefs.offline) null else Lib.onServer(item)
        if (server != null) {
            val info = Navidrome.fileInfo(server)
            val suffix = info?.format?.lowercase().orEmpty()
            val convert = suffix in NOT_FOR_SPEAKERS || (info?.hz ?: 0) > 48_000
            Navidrome.sonosUrl(server.key.removePrefix("nd:"), convert)?.let { return Stream(SonosAddresses.streamForSonos(it, addresses()), if (convert) "audio/mpeg" else mimeOf(suffix)) }
        }
        if (!item.key.startsWith("local:")) return null
        val ext = item.track.path.substringAfterLast('.', "").lowercase()
        return Files.url("song/" + item.key.removePrefix("local:"))?.let { Stream(it, mimeOf(ext)) }
    }

    private val NOT_FOR_SPEAKERS = setOf("opus", "dsf", "dff", "dsd", "ape", "wv", "mpc", "tak")
    private fun mimeOf(suffix: String) = when (suffix) {
        "flac" -> "audio/flac"
        "m4a", "mp4", "aac", "alac" -> "audio/mp4"
        "ogg", "oga" -> "audio/ogg"
        "wav" -> "audio/wav"
        "aif", "aiff" -> "audio/aiff"
        else -> "audio/mpeg"
    }

    /** The addresses the speakers get for Navidrome, from Settings › Apps and devices › Speakers. */
    private fun addresses() = SonosAddresses.Settings(Navidrome.server, Prefs.sonosHome, Prefs.sonosCover)

    private fun didl(item: Item, url: String, mime: String = "audio/mpeg"): String {
        // The server's cover first, also for the copy on this phone: the Sonos app shows covers only over https, which a
        // phone never serves, and the phone's file may have no cover of its own.
        val server = (if (Prefs.offline) null else Lib.onServer(item))?.album?.cover as? String
        val art = server?.let { SonosAddresses.coverForSonos(it, addresses()) } ?: when (val c = item.album.cover) {
            is String -> SonosAddresses.coverForSonos(c, addresses())
            is android.net.Uri -> if (item.album.id.startsWith("local:")) Files.url("art/" + item.album.id.removePrefix("local:")) else c.toString()
            else -> null
        }
        fun e(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        return "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">" +
            "<item id=\"${e(item.key)}\" parentID=\"spotcopy\" restricted=\"true\"><dc:title>${e(item.track.title)}</dc:title>" +
            "<dc:creator>${e(item.track.artistLine())}</dc:creator><upnp:album>${e(item.album.title)}</upnp:album>" +
            (art?.let { "<upnp:albumArtURI>${e(it)}</upnp:albumArtURI>" } ?: "") +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo=\"http-get:*:$mime:*\"" +
            (if (item.track.seconds > 0) " duration=\"${hms(item.track.seconds * 1000L)}\"" else "") + ">${e(url)}</res></item></DIDL-Lite>"
    }

    private const val AVT = "/MediaRenderer/AVTransport/Control|urn:schemas-upnp-org:service:AVTransport:1"
    private const val CD = "/MediaServer/ContentDirectory/Control|urn:schemas-upnp-org:service:ContentDirectory:1"
    /** How long the phone's changes gather before the speaker's queue follows them. */
    private const val SYNC_WAIT_MS = 250L
    /** Songs after the one playing that go into the speaker's queue; more follow as the phone gets further. */
    private const val MAX_UPCOMING = 50
    /** Songs read from a taken-over group's queue at most. */
    private const val FOLLOW_QUEUE_LIMIT = 500
    private const val RC = "/MediaRenderer/RenderingControl/Control|urn:schemas-upnp-org:service:RenderingControl:1"
    private const val ZGT = "/ZoneGroupTopology/Control|urn:schemas-upnp-org:service:ZoneGroupTopology:1"

    /** One UPnP SOAP call; gives back the answer's fields by name. */
    private suspend fun call(host: String, service: String, action: String, vararg args: Pair<String, String>): Map<String, String> = withContext(Dispatchers.IO) {
        val (path, urn) = service.split("|")
        fun e(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:$action xmlns:u=\"$urn\">" +
            args.joinToString("") { (k, v) -> "<$k>${e(v)}</$k>" } + "</u:$action></s:Body></s:Envelope>"
        val request = Request.Builder().url("http://$host$path").header("SOAPACTION", "\"$urn#$action\"").header("Connection", "close")
            .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType())).build()
        http.newCall(request).execute().use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) throw java.io.IOException("$action ${r.code}")
            val inner = Regex("<u:${action}Response[^>]*>(.*)</u:${action}Response>", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1).orEmpty()
            Regex("<(\\w+)>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL).findAll(inner).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
        }
    }

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
    private fun hms(ms: Long) = "%d:%02d:%02d".format(ms / 3600000, ms / 60000 % 60, ms / 1000 % 60)
    private fun ms(t: String?): Long = t?.split(":")?.mapNotNull { it.substringBefore(".").toLongOrNull() }?.takeIf { it.size == 3 }?.let { (h, m, s) -> (h * 3600 + m * 60 + s) * 1000 } ?: 0

    /** A small web server so a speaker can fetch songs and covers that live on this phone. Only those two kinds of address. */
    private object Files {
        private var port = 0
        private var ctx: Context? = null

        fun start(context: Context) {
            if (port != 0) return
            ctx = context
            val server = ServerSocket()
            server.reuseAddress = true
            // A fixed port when it is free, so the address stays the same between runs; any port otherwise.
            runCatching { server.bind(InetSocketAddress(48765)) }.onFailure { server.bind(InetSocketAddress(0)) }
            port = server.localPort
            thread(isDaemon = true, name = "spotcopy-files") {
                while (true) {
                    val client = runCatching { server.accept() }.getOrNull() ?: continue
                    thread(isDaemon = true) { runCatching { serve(client) }; runCatching { client.close() } }
                }
            }
        }

        fun url(path: String): String? = address()?.let { "http://$it:$port/$path" }

        private fun address(): String? {
            val cm = ctx?.getSystemService(ConnectivityManager::class.java) ?: return null
            val net = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
                ?: cm.activeNetwork ?: return null
            return cm.getLinkProperties(net)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = 15000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val first = reader.readLine() ?: return
            var range: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", true)) range = line.substringAfter(":").trim()
            }
            val path = first.split(" ").getOrNull(1) ?: return
            val head = first.startsWith("HEAD")
            val id = path.substringAfterLast("/").toLongOrNull()
            val uri = when {
                path.startsWith("/song/") && id != null -> "content://media/external/audio/media/$id"
                path.startsWith("/art/") && id != null -> "content://media/external/audio/albumart/$id"
                else -> null
            }
            val out = socket.getOutputStream()
            val resolver = ctx?.contentResolver
            val fd = uri?.let { u -> runCatching { resolver?.openAssetFileDescriptor(u.toUri(), "r") }.getOrNull() }
            if (fd == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
            fd.use {
                val size = fd.length.takeIf { it > 0 } ?: fd.parcelFileDescriptor.statSize
                val type = if (path.startsWith("/art/")) "image/jpeg" else resolver?.getType(uri.toUri()) ?: "audio/mpeg"
                var start = 0L
                var end = size - 1
                range?.removePrefix("bytes=")?.split("-")?.let { (a, b) -> start = a.toLongOrNull() ?: 0; end = b.toLongOrNull() ?: (size - 1) }
                val partial = range != null
                out.write(("HTTP/1.1 ${if (partial) "206 Partial Content" else "200 OK"}\r\nContent-Type: $type\r\nAccept-Ranges: bytes\r\n" +
                    "Content-Length: ${end - start + 1}\r\n" + (if (partial) "Content-Range: bytes $start-$end/$size\r\n" else "") + "Connection: close\r\n\r\n").toByteArray())
                if (head) return
                fd.createInputStream().use { input ->
                    input.skip(start)
                    var left = end - start + 1
                    val buf = ByteArray(64 * 1024)
                    while (left > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) break
                        out.write(buf, 0, n); left -= n
                    }
                }
            }
        }
    }
}
