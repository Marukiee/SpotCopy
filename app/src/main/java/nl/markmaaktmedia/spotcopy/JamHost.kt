package nl.markmaaktmedia.spotcopy

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * The Jam you host (SPOTCOPY-JAM-VOORSTEL.md): your own queue, wherever it plays, with friends on the same Wi-Fi adding to
 * it. Its own listener and port, not the remote-player line: it only knows jam_* messages, says nothing before it lets
 * someone in, and each guest has limits (search 4/s, add 20/min, covers 4/s, lines 64 KB). The same listener takes
 * invites when you are not hosting: [Jam.invited].
 */
object JamHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var context: android.content.Context

    /** Who added a song, in the queue item's extras: "gid\twho". */
    const val EXTRA_BY = "jam.by"
    private const val GUESTS_MAX = 8
    private const val DEFAULT_PORT = 7766

    /** A person in your Jam, or asking to come in. */
    class Guest(val gid: String, val who: String, val name: String, val app: String, val link: JamLink) {
        internal val search = Bucket(4, 1_000)
        internal val add = Bucket(20, 60_000)
        internal val cover = Bucket(4, 1_000)
    }

    internal class Bucket(private val n: Int, private val ms: Long) {
        private val times = ArrayDeque<Long>()
        fun take(): Boolean {
            val now = SystemClock.uptimeMillis()
            while (times.isNotEmpty() && now - times.first() >= ms) times.removeFirst()
            if (times.size >= n) return false
            times.addLast(now); return true
        }
    }

    var on by mutableStateOf(false)
        private set
    var jam = ""
        private set
    /** Guests may also play, pause, skip and take out any song (off unless you turn it on). */
    var control by mutableStateOf(false)
        private set
    var guests by mutableStateOf<List<Guest>>(emptyList())
        private set
    /** People asking to come in, oldest first: a card asks you about the first. */
    var asking by mutableStateOf<List<Guest>>(emptyList())
        private set
    /** The port the listener has, once it listens. */
    var port by mutableStateOf(0)
        private set

    private var server: ServerSocket? = null
    private var nextGid = 2
    private val tokens = HashMap<String, Long>()
    private var loop: Job? = null
    private var rev = 0
    private var sentQueue: String? = null
    /** The queue's places in the order sent (what plays now first), so a guest's "at" finds the song again. */
    private var sentOrder: List<Int> = emptyList()

    fun init(c: android.content.Context) { context = c.applicationContext }

    /** Listens for guests and invites: while the app is in front, or while you host. */
    fun listen(want: Boolean, wanted: Int = DEFAULT_PORT) {
        if (want && server == null) scope.launch {
            val s = withContext(Dispatchers.IO) {
                runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(wanted)) } }.getOrNull()
                    ?: runCatching { ServerSocket(0) }.getOrNull()
            } ?: return@launch
            server = s
            port = s.localPort
            JamNearby.offer()
            launch(Dispatchers.IO) {
                while (isActive && !s.isClosed) {
                    val socket = runCatching { s.accept() }.getOrNull() ?: break
                    socket.tcpNoDelay = true
                    val link = JamLink(socket)
                    launch(Dispatchers.Main) { serve(link) }
                }
            }
        }
        if (!want && server != null && !on) {
            JamNearby.withdraw()
            runCatching { server?.close() }
            server = null; port = 0
        }
    }

    /** Start a Jam, with your queue as its queue. Not while you follow someone else's music: that queue isn't yours. */
    fun start() {
        if (Follow.on) { Toast.show(if (Jam.guest) "You're in ${Jam.title(Jam.host.orEmpty())}" else "Not while you follow ${Follow.source}"); return }
        if (on) return
        jam = List(8) { "abcdefghijklmnopqrstuvwxyz0123456789".random() }.joinToString("")
        on = true
        control = false
        listen(true)
        JamNearby.offer()
        loop = scope.launch { while (isActive && on) { tick(); delay(1000) } }
    }

    /** Ends the Jam for everyone; your music plays on. */
    fun end() {
        if (!on) return
        (guests + asking).forEach { it.link.send(JSONObject().put("t", Jam.BYE).put("why", "ended")); it.link.close() }
        guests = emptyList(); asking = emptyList()
        on = false
        loop?.cancel(); loop = null
        tokens.clear(); sentQueue = null
        JamNearby.offer()
    }

    fun changeControl(v: Boolean) { control = v; tick(force = true) }

    fun let(g: Guest) { asking = asking - g; welcome(g) }
    fun refuse(g: Guest) { asking = asking - g; g.link.send(JSONObject().put("t", Jam.BYE).put("why", "declined")); g.link.close() }
    fun kick(g: Guest) {
        guests = guests - g
        g.link.send(JSONObject().put("t", Jam.BYE).put("why", "removed")); g.link.close()
        tick(force = true)
    }

    /** A one-time token for inviting someone: it lets them in without asking, for about two minutes. */
    fun token(): String {
        val now = SystemClock.uptimeMillis()
        tokens.entries.removeAll { now - it.value > 120_000 }
        return List(16) { "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".random() }.joinToString("").also { tokens[it] = now }
    }

    private suspend fun serve(link: JamLink) {
        var me: Guest? = null
        val pinger = scope.launch {
            while (isActive && link.open) {
                delay(Jam.PING_MS)
                if (SystemClock.uptimeMillis() - link.heardAt > Jam.SILENT_MS) { link.close(); break }
                link.send(JSONObject().put("t", Jam.PING))
            }
        }
        for (m in link.messages) {
            val t = m.optString("t")
            if (t == Jam.PING) continue
            if (t == Jam.BYE) break
            if (!t.startsWith("jam_")) continue
            val g = me?.takeIf { it in guests }
            when {
                t == Jam.INVITE -> { Jam.invitedBy(m, link.address); break }
                t == Jam.HELLO && me == null -> me = hello(link, m)
                g == null -> Unit // nothing before it lets you in
                t == Jam.SEARCH -> if (g.search.take()) search(g, m) else nope(g, "slow")
                t == Jam.BROWSE -> if (g.search.take()) browse(g, m) else nope(g, "slow")
                t == Jam.ADD -> if (g.add.take()) add(g, m) else nope(g, "slow")
                t == Jam.COVER_GET -> if (g.cover.take()) cover(g, m.optString("id"))
                t == Jam.DO -> command(g, m)
            }
        }
        pinger.cancel()
        link.close()
        me?.let { gone -> if (gone in guests || gone in asking) { guests = guests - gone; asking = asking - gone; tick(force = true) } }
    }

    private fun hello(link: JamLink, m: JSONObject): Guest? {
        fun bye(why: String): Guest? { link.send(JSONObject().put("t", Jam.BYE).put("why", why)); link.close(); return null }
        if (m.optInt("v") != 1) return bye("version")
        if (!on) return bye("nojam")
        if (guests.size >= GUESTS_MAX) return bye("full")
        val g = Guest("g${nextGid++}", m.optString("who").take(40).ifBlank { "Guest" }, m.optString("name").take(60), m.optString("app").take(30), link)
        val token = m.optString("invite")
        val at = tokens.remove(token)
        if (token.isNotEmpty() && at != null && SystemClock.uptimeMillis() - at < 120_000) { welcome(g); return g }
        asking = asking + g
        link.send(JSONObject().put("t", Jam.WAIT))
        return g
    }

    private fun welcome(g: Guest) {
        if (!on || !g.link.open) return
        guests = guests + g
        g.link.send(JSONObject().put("t", Jam.WELCOME).put("v", 1).put("jam", jam).put("host", Jam.me()).put("you", g.gid).put("control", control))
        sentQueue = null
        tick(force = true)
    }

    private fun nope(g: Guest, why: String, title: String? = null) =
        g.link.send(JSONObject().put("t", Jam.NOPE).put("why", why).apply { title?.let { put("ti", it) } })

    // What guests see

    private fun songOf(i: Item) = Jam.Song(i.key, i.track.path.split('/').takeLast(3).joinToString("/"), i.track.title, i.track.artistLine(), i.album.title, i.track.seconds * 1000L)

    private fun positionMs(): Long = when {
        Sonos.active != null -> Sonos.positionMs
        Remote.active != null -> Remote.positionMs
        else -> Now.player?.currentPosition ?: Now.millis
    }

    private fun byAt(place: Int): Pair<String, String>? =
        Now.player?.takeIf { place in 0 until it.mediaItemCount }?.getMediaItemAt(place)?.mediaMetadata?.extras?.getString(EXTRA_BY)
            ?.let { it.substringBefore('\t') to it.substringAfter('\t') }

    private fun tick(force: Boolean = false) {
        if (!on) return
        // Following someone else's music ends the Jam: that queue isn't yours to share.
        if (Follow.on) { end(); return }
        val now = Now.item
        val people = JSONArray().put(JSONObject().put("gid", "h").put("who", Jam.me()).put("name", android.os.Build.MODEL).put("app", Jam.APP))
        guests.forEach { people.put(JSONObject().put("gid", it.gid).put("who", it.who).put("name", it.name).put("app", it.app)) }
        val order = listOfNotNull(Now.index.takeIf { now != null }) + Now.upNext.take(200)
        val signature = order.joinToString(",") { "${Now.queue.getOrNull(it)?.key}@$it:${byAt(it)?.first}" }
        val changed = signature != sentQueue
        if (changed) rev++
        val state = JSONObject().put("t", Jam.STATE).put("rev", rev).put("playing", Now.playing).put("pos", positionMs())
            .put("control", control).put("people", people).apply { now?.let { put("song", songOf(it).json()) } }
        val queue = if (changed || force) {
            sentQueue = signature
            sentOrder = order
            val items = JSONArray()
            order.forEach { place ->
                val i = Now.queue.getOrNull(place) ?: return@forEach
                items.put(songOf(i).json().apply { byAt(place)?.let { (gid, who) -> put("by", JSONObject().put("gid", gid).put("who", who)) } })
            }
            JSONObject().put("t", Jam.QUEUE).put("rev", rev).put("index", 0).put("offset", 0).put("total", order.size).put("items", items)
        } else null
        guests.forEach { g -> g.link.send(state); queue?.let(g.link::send) }
    }

    private fun search(g: Guest, m: JSONObject) {
        val q = fold(m.optString("q")).trim()
        val songs = JSONArray(); val albums = JSONArray(); val artists = JSONArray()
        if (q.isNotEmpty()) {
            Lib.albums.forEach { a ->
                if (albums.length() < 20 && fold(a.title + " " + a.artist).contains(q)) albums.put(JSONObject().put("id", a.id).put("ti", a.title).put("ar", a.artist))
                if (songs.length() < 50) Lib.items(a).forEach { i ->
                    if (songs.length() < 50 && fold(i.track.title + " " + i.track.artist + " " + a.title).contains(q)) songs.put(songOf(i).json())
                }
            }
            Lib.artists.asSequence().filter { fold(it).contains(q) }.take(20).forEach { artists.put(JSONObject().put("id", it).put("name", it)) }
        }
        g.link.send(JSONObject().put("t", Jam.RESULTS).put("req", m.optInt("req")).put("songs", songs).put("albums", albums).put("artists", artists))
    }

    private fun browse(g: Guest, m: JSONObject) {
        val id = m.optString("id")
        val found = when (m.optString("kind")) {
            "album" -> Lib.albums.firstOrNull { it.id == id }?.let(Lib::items).orEmpty()
            "artist" -> Lib.albums.filter { it.artist == id }.flatMap(Lib::items)
            else -> emptyList()
        }
        g.link.send(JSONObject().put("t", Jam.RESULTS).put("req", m.optInt("req")).put("songs", JSONArray().apply { found.take(50).forEach { put(songOf(it).json()) } }))
    }

    private fun add(g: Guest, m: JSONObject) {
        val item = if (m.has("id")) Lib.item(m.optString("id")) else match(m.optJSONObject("match") ?: JSONObject())
        if (item == null) { nope(g, "missing", m.optJSONObject("match")?.optString("ti")); return }
        Now.addFromJam(item, g.gid, g.who)
    }

    /** One of your songs for a guest's song: by the end of its path, then by title and artist (as RemoteTrackMatcher). */
    private fun match(w: JSONObject): Item? {
        val all = Lib.albums.asSequence().flatMap { Lib.items(it).asSequence() }
        val p = w.optString("p").trim('/').lowercase()
        if (p.isNotEmpty()) all.firstOrNull { it.track.path.isNotEmpty() && it.track.path.lowercase().endsWith(p) }?.let { return it }
        val ti = fold(w.optString("ti")); val ar = fold(w.optString("ar"))
        return all.firstOrNull { fold(it.track.title) == ti && (ar.isEmpty() || fold(it.track.artist) == ar) }
    }

    private fun command(g: Guest, m: JSONObject) {
        when (val what = m.optString("do")) {
            "remove" -> {
                val at = m.optInt("at", -1)
                val place = sentOrder.getOrNull(at) ?: return
                if (at == 0 || Now.queue.getOrNull(place)?.key != m.optString("id")) return
                if (!control && byAt(place)?.first != g.gid) { nope(g, "control"); return }
                Now.remove(place)
            }
            else -> {
                if (!control) { nope(g, "control"); return }
                when (what) {
                    "play" -> if (!Now.playing) Now.toggle()
                    "pause" -> if (Now.playing) Now.toggle()
                    "next" -> Now.next()
                    "prev" -> Now.previousTrack()
                    "seek" -> Now.seekMs(m.optLong("pos"))
                }
            }
        }
        scope.launch { delay(300); tick() }
    }

    /** A cover of at most 160 px from what this phone has (the file's own, or the one already loaded): never an address. */
    private fun cover(g: Guest, id: String) {
        val item = Lib.item(id) ?: Now.queue.firstOrNull { it.key == id } ?: return
        val model = item.album.cover ?: run { g.link.send(JSONObject().put("t", Jam.COVER).put("id", id)); return }
        scope.launch {
            val jpg = withContext(Dispatchers.IO) {
                runCatching {
                    val r = coil.Coil.imageLoader(context).execute(coil.request.ImageRequest.Builder(context).data(model).size(160).allowHardware(false).build())
                    val bmp = (r.drawable as? BitmapDrawable)?.bitmap ?: return@runCatching null
                    val out = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
                }.getOrNull()
            }
            g.link.send(JSONObject().put("t", Jam.COVER).put("id", id).apply { jpg?.let { put("jpg", it) } })
        }
    }
}
