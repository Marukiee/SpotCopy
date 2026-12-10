package nl.markmaaktmedia.spotcopy

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * One Jam line (SPOTCOPY-JAM-VOORSTEL.md): JSON objects, one per line, both ways, on threads of their own. A line is read
 * as bytes up to 64 KB and thrown away whole when longer, before anything parses it, as it may come from anyone on the Wi-Fi.
 */
class JamLink(private val socket: Socket) {
    val messages = Channel<JSONObject>(Channel.UNLIMITED)
    private val outbox = LinkedBlockingQueue<String>(512)
    private val closed = AtomicBoolean(false)
    val open get() = !closed.get()
    /** When the last message came in, by the uptime clock. */
    @Volatile var heardAt = SystemClock.uptimeMillis()
        private set
    val address: String = socket.inetAddress?.hostAddress.orEmpty()

    init {
        thread(isDaemon = true, name = "jam-out") {
            try {
                val w = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
                while (open) {
                    val line = outbox.take()
                    if (!open || line === LAST) break
                    w.write(line); w.write("\n"); w.flush()
                }
            } catch (_: Exception) {
            } finally { close() }
        }
        thread(isDaemon = true, name = "jam-in") {
            try {
                val input = socket.getInputStream().buffered(16 * 1024)
                val line = ByteArrayOutputStream()
                var dropping = false
                while (open) {
                    val b = input.read()
                    if (b < 0) break
                    if (b != '\n'.code) {
                        if (!dropping) { line.write(b); if (line.size() > MAX_LINE) { dropping = true; line.reset() } }
                        continue
                    }
                    heardAt = SystemClock.uptimeMillis()
                    if (dropping) { dropping = false; continue }
                    val text = line.toString(Charsets.UTF_8.name()); line.reset()
                    if (text.isBlank()) continue
                    runCatching { JSONObject(text) }.getOrNull()?.let { messages.trySend(it) }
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

    /** Sends [m] as the last message, then closes once it has gone out (a bye that arrives instead of a cut line). */
    fun finish(m: JSONObject) {
        if (!open) return
        if (!outbox.offer(m.toString()) || !outbox.offer(LAST)) close()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        outbox.offer("")
        messages.close()
        runCatching { socket.close() }
    }

    companion object {
        const val MAX_LINE = 64 * 1024
        /** In the outbox: close after what came before it went out. */
        private val LAST = String(charArrayOf('\u0000'))

        suspend fun open(address: String, timeoutMs: Int = 5000): JamLink = withContext(Dispatchers.IO) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address.substringBeforeLast(':'), address.substringAfterLast(':').toInt()), timeoutMs)
                socket.tcpNoDelay = true
            } catch (e: Exception) { runCatching { socket.close() }; throw e }
            JamLink(socket)
        }
    }
}

/**
 * A Jam (Mark, 2026-12-10): listening together on the same Wi-Fi with SpotCopy and PixelPlayer. Friends join too; everyone
 * adds songs to the queue of the one that plays (the host), who decides whether guests may also skip and pause. This part
 * is the guest's: joining, what the host plays and its queue (with who added what), searching the host's music and adding.
 * The host's side is [JamHost].
 */
object Jam {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** A Jam (or an app that could join one) on this Wi-Fi, as it offers itself. */
    data class Nearby(val key: String, val who: String, val name: String, val app: String, val address: String, val jam: String?)
    data class By(val gid: String, val who: String)
    data class Person(val gid: String, val who: String, val name: String, val app: String)
    /** A song as it goes over the line: the host's id, the end of its path, title, artist, album and length. */
    data class Song(val id: String, val p: String, val ti: String, val ar: String, val al: String, val d: Long) {
        fun json() = JSONObject().put("id", id).put("p", p).put("ti", ti).put("ar", ar).put("al", al).put("d", d)
        companion object {
            fun of(o: JSONObject) = Song(o.optString("id"), o.optString("p"), o.optString("ti"), o.optString("ar"), o.optString("al"), o.optLong("d"))
        }
    }

    /** What the Wi-Fi offers: Jams to join (with [Nearby.jam]) and apps to invite (without). */
    var nearby by mutableStateOf<List<Nearby>>(emptyList())

    /** An invite to someone's Jam, while its card shows. */
    data class Invite(val who: String, val name: String, val app: String, val address: String, val jam: String, val token: String)
    var invited by mutableStateOf<Invite?>(null)
        private set
    /** Hosts whose invites you put off with Not now, until the app starts again. */
    private val muted = HashSet<String>()

    /** An invite came in on the Jam listener: one card at a time, none from a host you said Not now to. */
    internal fun invitedBy(m: JSONObject, from: String) {
        val who = m.optString("host").take(40)
        val key = who + "|" + m.optString("name")
        if (guest || waiting != null || invited != null || key in muted || m.optInt("v") != 1) return
        val port = m.optInt("port").takeIf { it in 1..65535 } ?: return
        invited = Invite(who, m.optString("name").take(60), m.optString("app").take(30), "$from:$port", m.optString("jam"), m.optString("invite"))
        // An invite that nobody answers goes away again with its token.
        scope.launch { delay(120_000); if (invited?.token == m.optString("invite")) invited = null }
    }

    fun acceptInvite() {
        val i = invited ?: return
        invited = null
        join(Nearby("invite", i.who, i.name, i.app, i.address, i.jam), i.token)
    }

    fun declineInvite() {
        val i = invited ?: return
        invited = null
        muted += i.who + "|" + i.name
    }

    /** Who you invited in the last two minutes (as long as the token lasts), by their key. */
    var invitedNow by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Invites an app on this Wi-Fi to the Jam you host: a short line with a one-time token. */
    fun invite(n: Nearby) {
        invitedNow = invitedNow + n.key
        scope.launch { delay(120_000); invitedNow = invitedNow - n.key }
        scope.launch {
            val line = runCatching { JamLink.open(n.address) }.getOrNull() ?: run { Toast.show("Can't reach ${n.who}"); return@launch }
            line.send(JSONObject().put("t", INVITE).put("v", 1).put("jam", JamHost.jam).put("host", me()).put("name", deviceName()).put("app", APP)
                .put("port", JamHost.port).put("invite", JamHost.token()))
            delay(800)
            line.close()
        }
    }

    // The guest's side

    /** Whose Jam this is, once let in; null when not in one. */
    var host by mutableStateOf<String?>(null)
        private set
    /** The Jam asked to join, while its host decides. */
    var waiting by mutableStateOf<Nearby?>(null)
        private set
    val guest get() = host != null
    var you by mutableStateOf("")
        private set
    var control by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var song by mutableStateOf<Song?>(null)
        private set
    var people by mutableStateOf<List<Person>>(emptyList())
        private set
    /** The host's queue around what plays: [index] is the song playing, as a place in [queue]. */
    var queue by mutableStateOf<List<Song>>(emptyList())
        private set
    var by by mutableStateOf<List<By?>>(emptyList())
        private set
    var index by mutableStateOf(-1)
        private set
    private var offset = 0
    private var pos = 0L
    private var posAt = 0L

    /** Covers the host sent, by its song id, as small files here. */
    val covers = mutableStateMapOf<String, File>()
    private val asked = HashSet<String>()
    private val wanted = LinkedHashSet<String>()

    private var link: JamLink? = null
    private var jobs = listOf<Job>()
    private var req = 0
    private val answers = HashMap<Int, CompletableDeferred<JSONObject>>()

    /** Where it plays now, by the host's last word and the time since. */
    fun positionMs(): Long = if (playing) pos + (SystemClock.uptimeMillis() - posAt) else pos

    /** The host's name as the Jam is called: "Mark's Jam". */
    fun title(who: String) = if (who.endsWith("s")) "$who' Jam" else "$who's Jam"

    /** The name others see for you: the one you set, else this phone's. */
    fun me(): String = Store.text(NAME).ifBlank { Store.name }.ifBlank { deviceName() }.take(40)

    fun join(n: Nearby, invite: String? = null) {
        if (guest || waiting != null) leave()
        waiting = n
        scope.launch {
            val line = runCatching { JamLink.open(n.address) }.getOrNull()
            if (line == null) { waiting = null; Toast.show("Can't reach ${title(n.who)}"); return@launch }
            link = line
            line.send(JSONObject().put("t", HELLO).put("v", 1).put("name", deviceName()).put("who", me()).put("app", APP).apply { invite?.let { put("invite", it) } })
            jobs = listOf(
                scope.launch { for (m in line.messages) handle(n, m) ; if (link === line) ended(null) },
                scope.launch { while (isActive && line.open) { delay(PING_MS); line.send(JSONObject().put("t", PING)) } },
                scope.launch {
                    while (isActive && line.open) {
                        delay(1000)
                        if (SystemClock.uptimeMillis() - line.heardAt > SILENT_MS) { line.close(); break }
                    }
                },
                scope.launch { while (isActive && line.open) { delay(250); askCover() } },
            )
        }
    }

    /** Out of the Jam (or no longer asking): the host's music plays on there. */
    fun leave() {
        link?.finish(JSONObject().put("t", BYE))
        reset()
    }

    private fun reset() {
        jobs.forEach { it.cancel() }; jobs = emptyList()
        link = null
        host = null; waiting = null; you = ""; control = false; playing = false; song = null
        people = emptyList(); queue = emptyList(); by = emptyList(); index = -1
        answers.values.forEach { it.cancel() }; answers.clear()
    }

    private fun ended(why: String?) {
        val was = host ?: waiting?.who
        reset()
        when (why) {
            "declined" -> Toast.show("${was ?: "The host"} didn't let you in")
            "removed" -> Toast.show("You're no longer in ${title(was ?: "the")}")
            "ended" -> Toast.show("${title(was ?: "The")} has ended")
            "full" -> Toast.show("${title(was ?: "The")} is full")
            "version" -> Toast.show("${was ?: "The host"} has another version of SpotCopy")
            "nojam" -> Toast.show("${was ?: "That device"} has no Jam now")
            null -> if (was != null) Toast.show("Lost ${title(was)}")
        }
        Now.sync()
    }

    private fun handle(n: Nearby, m: JSONObject) {
        when (m.optString("t")) {
            WAIT -> waiting = n
            WELCOME -> {
                if (m.optInt("v", 1) != 1) { link?.close(); return }
                // Your own music waits here, paused, as when following another device.
                if (Now.playing) Now.toggle()
                waiting = null
                host = m.optString("host").ifBlank { n.who }
                you = m.optString("you")
                control = m.optBoolean("control")
                Now.sync()
            }
            STATE -> {
                if (!guest) return
                playing = m.optBoolean("playing")
                pos = m.optLong("pos"); posAt = SystemClock.uptimeMillis()
                control = m.optBoolean("control")
                m.optJSONObject("song")?.let { s -> Song.of(s).let { if (it != song) { song = it; want(it.id) } } }
                people = m.optJSONArray("people")?.let { a -> List(a.length()) { a.getJSONObject(it) }.map { Person(it.optString("gid"), it.optString("who"), it.optString("name"), it.optString("app")) } } ?: people
            }
            QUEUE -> {
                if (!guest) return
                val items = m.optJSONArray("items") ?: JSONArray()
                val list = List(items.length()) { items.getJSONObject(it) }
                offset = m.optInt("offset")
                queue = list.map(Song::of)
                by = list.map { o -> o.optJSONObject("by")?.let { By(it.optString("gid"), it.optString("who")) } }
                index = m.optInt("index") - offset
                queue.forEach { want(it.id) }
            }
            RESULTS -> answers.remove(m.optInt("req"))?.complete(m)
            COVER -> {
                val id = m.optString("id")
                val jpg = m.optString("jpg").takeIf { it.isNotEmpty() } ?: return
                scope.launch(Dispatchers.IO) {
                    val bytes = runCatching { android.util.Base64.decode(jpg, android.util.Base64.DEFAULT) }.getOrNull() ?: return@launch
                    val dir = File(app.cacheDir, "jam").apply { mkdirs() }
                    val f = File(dir, "${id.hashCode().toUInt()}_${bytes.size}.jpg")
                    f.writeBytes(bytes)
                    withContext(Dispatchers.Main) { covers[id] = f }
                }
            }
            NOPE -> when (m.optString("why")) {
                "missing" -> Toast.show("${host ?: "The host"} doesn't have ${m.optString("ti").ifBlank { "this song" }}")
                "control" -> Toast.show("${host ?: "The host"} decides what plays")
                "slow" -> Toast.show("Slow down a little")
            }
            BYE -> { val why = m.optString("why").ifBlank { null }; link?.close(); ended(why ?: "ended") }
        }
    }

    private fun want(id: String) { if (id.isNotEmpty() && id !in covers && id !in asked) wanted += id }

    /** One cover at a time, a few a second, as the host allows. */
    private fun askCover() {
        val id = wanted.firstOrNull() ?: return
        wanted.remove(id); asked += id
        link?.send(JSONObject().put("t", COVER_GET).put("id", id))
    }

    /** Songs in the host's music for [q], or null when the host doesn't answer. */
    suspend fun search(q: String): List<Song>? {
        val line = link ?: return null
        val n = ++req
        val answer = CompletableDeferred<JSONObject>()
        answers[n] = answer
        line.send(JSONObject().put("t", SEARCH).put("req", n).put("q", q))
        val m = withTimeoutOrNull(5000) { answer.await() } ?: run { answers.remove(n); return null }
        val songs = m.optJSONArray("songs") ?: return emptyList()
        return List(songs.length()) { Song.of(songs.getJSONObject(it)) }.onEach { want(it.id) }
    }

    /** Adds a song to the Jam: one of the host's (as found in its music), or one of yours that the host looks up. */
    fun add(item: Item) {
        val line = link ?: return
        val id = jamId(item)
        if (id != null) line.send(JSONObject().put("t", ADD).put("id", id))
        else line.send(JSONObject().put("t", ADD).put("match", JSONObject().put("ti", item.track.title).put("ar", item.track.artist)
            .put("al", item.album.title).put("d", item.track.seconds * 1000L).put("p", item.track.path.split('/').takeLast(3).joinToString("/"))))
        Toast.show("Added to ${title(host ?: "the")}")
    }

    /** Takes a song out of the Jam's queue (your own additions, or any when the host lets guests control it). */
    fun remove(i: Int) {
        val s = queue.getOrNull(i) ?: return
        if (!canRemove(i)) { Toast.show("${host ?: "The host"} decides about songs others added"); return }
        link?.send(JSONObject().put("t", DO).put("do", "remove").put("at", offset + i).put("id", s.id))
    }

    fun canRemove(i: Int) = i > index && (control || by.getOrNull(i)?.gid == you)

    private fun command(what: String, pos: Long? = null) {
        if (!control) { Toast.show("${host ?: "The host"} decides what plays"); return }
        link?.send(JSONObject().put("t", DO).put("do", what).apply { pos?.let { put("pos", it) } })
    }

    fun toggle() { command(if (playing) "pause" else "play"); if (control) { pos = positionMs(); posAt = SystemClock.uptimeMillis(); playing = !playing } }
    fun skip(forward: Boolean) = command(if (forward) "next" else "prev")
    fun seek(ms: Long) = command("seek", ms)

    /** A song of the Jam as the player and lists show it, with the cover the host sent. */
    fun itemOf(s: Song): Item = Item(
        Track("${SPEAKER_SONG}jam:${s.id}", s.ti, (s.d / 1000).toInt(), s.ar, 0, "", path = s.p),
        Album("sonos-album:${s.al}|${s.ar}", s.al, s.ar, "", covers[s.id], emptyList(), local = false),
    )

    /** The host's id of a Jam song, or null for a song of your own. */
    fun jamId(item: Item): String? = item.key.removePrefix(SPEAKER_SONG).takeIf { it.startsWith("jam:") && item.key.startsWith(SPEAKER_SONG) }?.removePrefix("jam:")

    val items: List<Item> get() = queue.map(::itemOf)
    val item: Item? get() = song?.let(::itemOf)

    internal fun deviceName() = android.provider.Settings.Global.getString(app.contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL.orEmpty()
    private lateinit var app: android.content.Context
    fun init(context: android.content.Context) { app = context.applicationContext }

    const val NAME = "jam.name"
    const val APP = "spotcopy-android"
    const val PING_MS = 2_000L
    const val SILENT_MS = 12_000L
    const val HELLO = "jam_hello"
    const val WAIT = "jam_wait"
    const val WELCOME = "jam_welcome"
    const val INVITE = "jam_invite"
    const val STATE = "jam_state"
    const val QUEUE = "jam_queue"
    const val SEARCH = "jam_search"
    const val BROWSE = "jam_browse"
    const val RESULTS = "jam_results"
    const val ADD = "jam_add"
    const val DO = "jam_do"
    const val NOPE = "jam_nope"
    const val COVER_GET = "jam_cover_get"
    const val COVER = "jam_cover"
    const val PING = "ping"
    const val BYE = "bye"
}
