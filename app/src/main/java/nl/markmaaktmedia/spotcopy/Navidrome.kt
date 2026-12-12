package nl.markmaaktmedia.spotcopy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * A Navidrome (or any Subsonic) server: log in, read the whole library, stream, covers and lyrics, and keep your
 * playlists and stars (likes) in step with it, as PixelPlayer does. It writes when you change a playlist or a like
 * yourself, and the songs you listened to (Scrobbles, as PixelPlayer and the Mac do). The password is never stored,
 * only a salted token, and urls with that token are never logged.
 */
object Navidrome {
    var albums by mutableStateOf<List<Album>>(emptyList())
    /** Your stars on the server (your likes there), song key to when you starred it. */
    var starred by mutableStateOf<Map<String, Long>>(emptyMap())
    /** Your playlists on the server (and the ones shared with you), with their songs in order. */
    var playlists by mutableStateOf<List<NdPlaylist>>(emptyList())
    var server by mutableStateOf<String?>(null)
    var user by mutableStateOf("")
    var loading by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)

    private var token = ""
    private var starredFound: Map<String, Long> = emptyMap()
    private var playlistsFound: List<NdPlaylist> = emptyList()
    private var salt = ""
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    /** For asking quickly which address answers: an address that isn't there (home's, away from home) mostly just hangs. */
    private val probe = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build()

    val connected get() = server != null

    /**
     * A second address of the same server, such as its Tailscale one (Mark, 2026-12-12: away from home a like gave
     * "didn't take the change", as the app knew only the home address it logged in with). Requests go to the login
     * address, or to this one when that can't be reached. [server] stays the login address: the library kept on the
     * phone, the songs' and covers' addresses and the speakers' all go by it, and [reach] moves an address onto this
     * one as it goes out, so nothing has to load again when the route changes. Empty when not set.
     */
    var away by mutableStateOf("")
        private set
    /** Requests go to [away] now (the login address didn't answer). */
    var viaAway by mutableStateOf(false)
        private set
    /** Where requests go: null for the login address, else [away]. Read from the player's and image loader's threads too. */
    @Volatile private var route: String? = null

    private fun use(to: String?) {
        if (route == to) return
        route = to
        // Kept, so the next start goes straight to the address that worked (away from home, home's only hangs).
        Store.setText(VIA, to.orEmpty())
        main.launch { viaAway = to != null }
    }
    private const val VIA = "nd.via"

    /** An address built on the login address, moved to where the server is reached now. */
    fun reach(url: String): String {
        val to = route ?: return url
        val home = server ?: return url
        return SonosAddresses.rebase(url, home, to)
    }

    /** For the image loader: covers keep their login address (and their place in the cache) and go out over [reach]. */
    val routeCalls = okhttp3.Interceptor { chain ->
        val r = chain.request()
        val asked = r.url.toString()
        val to = reach(asked)
        try {
            chain.proceed(if (to == asked) r else r.newBuilder().url(to).build())
        } catch (e: java.io.IOException) {
            // No answer there: the other address once (a cover is only read), kept when it answers. The other one of
            // the address it went to, as the route may have changed while it waited.
            val home = server; val second = away
            if (home == null || second.isEmpty()) throw e
            val alt = if (to == asked) SonosAddresses.rebase(asked, home, second) else asked
            if (alt == to) throw e
            chain.proceed(r.newBuilder().url(alt).build()).also { if (it.isSuccessful) use(if (alt == asked) null else second) }
        }
    }

    /** Sets the second address; gives back what's wrong in words, or null. Empty clears it. */
    fun changeAway(typed: String): String? {
        val clean = if (typed.isBlank()) "" else awayAddress(typed, server) ?: return "That isn't an address"
        away = clean
        Store.setText(AWAY, clean)
        if (clean.isEmpty()) use(null)
        main.launch { if (problem != null && !loading) refresh() else pick() }
        return null
    }
    private const val AWAY = "nd.away"

    /** Asks both addresses at once and sends requests to the one that answers, the login address when both do. */
    private suspend fun pick() {
        val home = server ?: return
        val other = away
        if (other.isEmpty()) { use(null); return }
        if (Prefs.offline) return
        kotlinx.coroutines.coroutineScope {
            val h = async(Dispatchers.IO) { ping(home) }
            val o = async(Dispatchers.IO) { ping(other) }
            // The second address as soon as it answers while home hasn't yet (a home address that isn't there takes
            // seconds to give up); home takes over when it answers too.
            launch { if (o.await() && !h.isCompleted) use(other) }
            when {
                h.await() -> use(null)
                o.await() -> use(other)
            }
        }
    }

    /** Whether a Subsonic server answers at [base]. Reads only. */
    private fun ping(base: String) = runCatching {
        probe.newCall(Request.Builder().url(url(base, user, token, salt, "ping")).build()).execute().use { r ->
            JSONObject(r.body.string()).optJSONObject("subsonic-response") != null
        }
    }.getOrDefault(false)

    /** Settings, as PixelPlayer has them: server music mixed into the library, likes as stars, and streaming quality. */
    var library by mutableStateOf(true)
        private set
    var likes by mutableStateOf(true)
        private set
    /** Highest bitrate to stream in kbps, transcoded to mp3 by the server; 0 plays the files as they are (see [Prefs.kbps]). */
    val quality: Int get() = Prefs.kbps()
    /** The quality the songs' addresses were made for. */
    private var applied = -2
    /** When the library was last read from the server (milliseconds), 0 when never. */
    var lastRead by mutableStateOf(0L)
        private set
    private val main = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    /** Where the last library read is kept, so your server music and stars are there at once and when it can't be reached. */
    private var saved: java.io.File? = null
    /** A network came while a read was still trying: read again straight away if that one fails. */
    private var again = false
    private var retry: kotlinx.coroutines.Job? = null
    private var tries = 0

    fun init(context: android.content.Context) {
        library = Store.flag("nd.library", true)
        likes = Store.flag("nd.likes", true)
        lastRead = Store.number("nd.read", 0)
        away = Store.text(AWAY)
        Store.text(VIA).takeIf { it.isNotEmpty() && it == away }?.let { route = it; viaAway = true }
        saved = java.io.File(context.filesDir, "navidrome.json")
        // When the server couldn't be reached, try again as soon as there is a network (wifi after 5G, the VPN coming up);
        // one that comes while a read is still trying makes it try once more if that read fails. With a second address,
        // a new network also picks the address that answers there (home's on wifi at home, Tailscale away).
        context.getSystemService(android.net.ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                main.launch {
                    if (connected && away.isNotEmpty() && !loading) pick()
                    if (loading) again = true else wake()
                }
            }
        })
    }

    /** Try again when the server couldn't be reached: on a new network and when the app comes to the front. */
    fun wake() {
        if (connected && problem != null && !loading && !Prefs.offline) main.launch { refresh() }
    }

    fun showInLibrary(on: Boolean) { library = on; Store.setFlag("nd.library", on) }
    fun syncLikes(on: Boolean) { likes = on; Store.setFlag("nd.likes", on) }

    /** A new streaming quality (the setting, Data Saver, Wi-Fi or mobile data): songs get new addresses, no new read. */
    fun requality() {
        val k = quality
        if (k == applied || server == null) return
        applied = k
        if (albums.isNotEmpty()) albums = albums.map { a -> a.copy(tracks = a.tracks.map { t -> t.copy(uri = stream(t.key.removePrefix("nd:"))) }) }
    }

    fun restore(scope: CoroutineScope) {
        if (connected) return
        val (url, u, ts) = Store.navidrome() ?: return
        server = url; user = u; token = ts.first; salt = ts.second
        photo = Store.text(PHOTO).ifEmpty { null }
        scope.launch { load(); refresh() }
        scope.launch { keepPhoto() }
    }

    /** The account's photo (Gravatar through Navidrome), or null for the letter; kept, so it shows at once next time. */
    var photo by mutableStateOf<String?>(null)
        private set
    private const val PHOTO = "account.photo"

    /** Asks for the photo again; keeps the last one when the server can't be asked now. */
    private suspend fun keepPhoto() {
        if (Prefs.offline) return
        val asked = server
        val found = photo().getOrElse { return }
        // Not the photo of an account that was signed out meanwhile.
        if (server != asked) return
        photo = found
        Store.setText(PHOTO, found ?: "")
    }

    /** Log in; gives back what went wrong in words, or null when it worked. */
    suspend fun login(address: String, username: String, password: String): String? {
        val base = normalise(address) ?: return "That doesn't look like a web address."
        val s = List(12) { "0123456789abcdef".random() }.joinToString("")
        val t = md5(password + s)
        val answer = withContext(Dispatchers.IO) { runCatching { get(base, username, t, s, "ping") } }
        val failure = answer.exceptionOrNull()
        if (failure != null) return "Can't reach $base. Check the address and that the server is on."
        val body = answer.getOrNull()
        if (body == null) return "That server doesn't answer like Navidrome or Subsonic."
        if (body.optString("status") != "ok") {
            val error = body.optJSONObject("error")
            return if (error?.optInt("code") == 40) "Wrong username or password." else error?.optString("message")?.ifBlank { null } ?: "The server said no."
        }
        server = base; user = username; token = t; salt = s
        use(null)
        Store.saveNavidrome(base, username, t, s)
        keepPhoto()
        refresh()
        return null
    }

    fun logout() {
        Store.forgetNavidrome()
        retry?.cancel()
        saved?.delete()
        server = null; user = ""; token = ""; salt = ""
        away = ""; Store.setText(AWAY, ""); use(null)
        photo = null
        Store.setText(PHOTO, "")
        albums = emptyList()
        starred = emptyMap()
        playlists = emptyList()
        problem = null
    }

    /** Read every song, 500 at a time, and group them into albums. Album dates and genres come from the album list. */
    suspend fun refresh() {
        val base = server ?: return
        if (Prefs.offline) return
        loading = true
        problem = null
        if (away.isNotEmpty()) pick()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val info = HashMap<String, JSONObject>()
                var offset = 0
                while (true) {
                    val page = get(base, user, token, salt, "getAlbumList2", "type" to "newest", "size" to "500", "offset" to "$offset")
                        ?.optJSONObject("albumList2")?.optJSONArray("album") ?: break
                    for (i in 0 until page.length()) page.getJSONObject(i).let { info[it.getString("id")] = it }
                    if (page.length() < 500) break
                    offset += 500
                }
                val songs = mutableListOf<JSONObject>()
                offset = 0
                while (true) {
                    val page = get(base, user, token, salt, "search3", "query" to "", "songCount" to "500", "songOffset" to "$offset", "albumCount" to "0", "artistCount" to "0")
                        ?.optJSONObject("searchResult3")?.optJSONArray("song") ?: break
                    for (i in 0 until page.length()) songs += page.getJSONObject(i)
                    if (page.length() < 500) break
                    offset += 500
                }
                val stars = HashMap<String, Long>()
                get(base, user, token, salt, "getStarred2")?.optJSONObject("starred2")?.optJSONArray("song")?.let { list ->
                    for (i in 0 until list.length()) list.getJSONObject(i).let { s ->
                        stars["nd:" + s.getString("id")] = runCatching { Instant.parse(s.optString("starred")).epochSecond }.getOrDefault(0)
                    }
                }
                starredFound = stars
                val lists = mutableListOf<NdPlaylist>()
                get(base, user, token, salt, "getPlaylists")?.optJSONObject("playlists")?.optJSONArray("playlist")?.let { all ->
                    for (i in 0 until all.length()) {
                        val p = all.getJSONObject(i)
                        val entries = get(base, user, token, salt, "getPlaylist", "id" to p.getString("id"))?.optJSONObject("playlist")?.optJSONArray("entry")
                        val keys = if (entries == null) emptyList() else List(entries.length()) { "nd:" + entries.getJSONObject(it).getString("id") }
                        lists += NdPlaylist(p.getString("id"), p.optString("name"), p.optString("owner"), keys,
                            runCatching { Instant.parse(p.optString("changed")).epochSecond }.getOrDefault(0), p.optString("owner") == user,
                            p.optString("comment"), runCatching { Instant.parse(p.optString("created")).epochSecond }.getOrDefault(0))
                    }
                }
                playlistsFound = lists
                songs.groupBy { it.optString("albumId") }.map { (albumId, list) ->
                    val first = list.first()
                    val a = info[albumId]
                    // The cover inside the album's first song, as PixelPlayer does: for some albums Navidrome gives its own
                    // placeholder record at album level although every file has its cover (Mark, 2026-12-05). The album's
                    // own cover only when the songs have none.
                    val opener = list.minWithOrNull(compareBy({ it.optInt("discNumber") }, { it.optInt("track") })) ?: first
                    Album(
                        id = "nd:$albumId",
                        title = a?.optString("name")?.ifBlank { null } ?: first.optString("album"),
                        artist = a?.optString("artist")?.ifBlank { null } ?: first.optString("artist"),
                        year = (a?.optInt("year") ?: first.optInt("year")).takeIf { it > 0 }?.toString() ?: "",
                        cover = (opener.optString("coverArt").ifBlank { null } ?: a?.optString("coverArt")?.ifBlank { null } ?: first.optString("coverArt"))
                            .ifBlank { null }?.let { cover(it) },
                        tracks = list.map { s ->
                            Track(
                                "nd:" + s.getString("id"), s.optString("title"), s.optInt("duration"), s.optString("artist"), s.optInt("track"), stream(s.getString("id")), s.optInt("playCount"),
                                played = s.optString("played").takeIf { it.isNotBlank() }?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() } ?: 0,
                            )
                        }.sortedWith(compareBy({ it.number }, { it.title })),
                        local = false,
                        genre = a?.optString("genre")?.ifBlank { null } ?: first.optString("genre"),
                        added = (a?.optString("created") ?: first.optString("created")).let { runCatching { Instant.parse(it).epochSecond }.getOrDefault(0) },
                    )
                }
            }
        }
        loading = false
        result.onSuccess {
            albums = it; starred = starredFound; playlists = playlistsFound; applied = quality
            lastRead = System.currentTimeMillis(); Store.setNumber("nd.read", lastRead)
            again = false; tries = 0; retry?.cancel()
            Now.sync(); Now.restore()
            save()
        }.onFailure {
            problem = "Can't reach your Navidrome server right now."
            // Keep trying while the app runs: at once when a network came meanwhile, else after 15 s, 30 s, 1 and 2 min,
            // then every 5 min. Reads only.
            val wait = if (again) 1_000L else listOf(15_000L, 30_000L, 60_000L, 120_000L).getOrElse(tries) { 300_000L }
            again = false; tries++
            retry?.cancel()
            retry = main.launch { kotlinx.coroutines.delay(wait); wake() }
        }
    }

    /** The library as last read, kept on the phone without the login: covers and streams get their address on loading. */
    private fun save() {
        val file = saved ?: return
        val albums = albums; val starred = starred; val playlists = playlists; val who = server + "|" + user
        main.launch(Dispatchers.IO) {
            runCatching {
                val json = JSONObject().put("who", who)
                    .put("albums", org.json.JSONArray(albums.map { a ->
                        JSONObject().put("id", a.id).put("title", a.title).put("artist", a.artist).put("year", a.year)
                            .put("cover", (a.cover as? String)?.toHttpUrlOrNull()?.queryParameter("id").orEmpty()).put("genre", a.genre).put("added", a.added)
                            .put("tracks", org.json.JSONArray(a.tracks.map { t ->
                                JSONObject().put("key", t.key).put("title", t.title).put("seconds", t.seconds).put("artist", t.artist).put("number", t.number).put("plays", t.plays).put("played", t.played)
                            }))
                    }))
                    .put("starred", JSONObject(starred as Map<*, *>))
                    .put("playlists", org.json.JSONArray(playlists.map { p ->
                        JSONObject().put("id", p.id).put("name", p.name).put("owner", p.owner).put("songs", org.json.JSONArray(p.songs)).put("changed", p.changed).put("mine", p.mine).put("comment", p.comment).put("created", p.created)
                    }))
                val temp = java.io.File(file.path + ".new")
                temp.writeText(json.toString())
                temp.renameTo(file)
            }
        }
    }

    /** Puts back the library from the last read, so it is there before (or without) the server answering. */
    private suspend fun load() {
        val file = saved ?: return
        val who = server + "|" + user
        val json = withContext(Dispatchers.IO) { runCatching { JSONObject(file.readText()) }.getOrNull() } ?: return
        if (json.optString("who") != who || albums.isNotEmpty()) return
        runCatching {
            val list = json.getJSONArray("albums")
            albums = List(list.length()) { i ->
                val a = list.getJSONObject(i)
                val tracks = a.getJSONArray("tracks")
                Album(
                    id = a.getString("id"), title = a.optString("title"), artist = a.optString("artist"), year = a.optString("year"),
                    cover = a.optString("cover").ifBlank { null }?.let { cover(it) },
                    tracks = List(tracks.length()) { j ->
                        val t = tracks.getJSONObject(j)
                        Track(t.getString("key"), t.optString("title"), t.optInt("seconds"), t.optString("artist"), t.optInt("number"), stream(t.getString("key").removePrefix("nd:")), t.optInt("plays"), played = t.optLong("played"))
                    },
                    local = false, genre = a.optString("genre"), added = a.optLong("added"),
                )
            }
            val stars = json.getJSONObject("starred")
            starred = stars.keys().asSequence().associateWith { stars.getLong(it) }
            val lists = json.getJSONArray("playlists")
            playlists = List(lists.length()) { i ->
                val p = lists.getJSONObject(i)
                val songs = p.getJSONArray("songs")
                NdPlaylist(p.getString("id"), p.optString("name"), p.optString("owner"), List(songs.length()) { songs.getString(it) }, p.optLong("changed"), p.optBoolean("mine"), p.optString("comment"), p.optLong("created"))
            }
            applied = quality
            Now.sync(); Now.restore()
        }
    }

    // Changes you make, sent to the server. Each one says in words what went wrong, or gives back null.
    private suspend fun write(endpoint: String, vararg params: Pair<String, String>): String? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext "Not connected to Navidrome."
        val asked = runCatching { get(base, user, token, salt, endpoint, *params, repeat = false) }
        // No answer at all is a server out of reach, not one that said no (Mark, 2026-12-12).
        if (asked.isFailure) return@withContext "Can't reach your Navidrome server right now."
        val answer = asked.getOrNull()
        if (answer?.optString("status") == "ok") null else answer?.optJSONObject("error")?.optString("message")?.ifBlank { null } ?: "Navidrome didn't take the change."
    }

    private fun ids(keys: List<String>) = keys.filter { it.startsWith("nd:") }.map { it.removePrefix("nd:") }

    suspend fun createPlaylist(name: String, keys: List<String>): String? {
        val problem = write("createPlaylist", "name" to name, *ids(keys).map { "songId" to it }.toTypedArray())
        if (problem == null) refresh()
        return problem
    }

    suspend fun addToPlaylist(id: String, keys: List<String>): String? {
        val add = ids(keys)
        if (add.isEmpty()) return "These songs aren't on your Navidrome server."
        val problem = write("updatePlaylist", "playlistId" to id, *add.map { "songIdToAdd" to it }.toTypedArray())
        if (problem == null) playlists = playlists.map { if (it.id == id) it.copy(songs = it.songs + add.map { a -> "nd:$a" }) else it }
        return problem
    }

    suspend fun removeFromPlaylist(id: String, key: String): String? {
        val p = playlists.firstOrNull { it.id == id } ?: return "That playlist is gone."
        val at = p.songs.indexOf(key).takeIf { it >= 0 } ?: return null
        val problem = write("updatePlaylist", "playlistId" to id, "songIndexToRemove" to at.toString())
        if (problem == null) playlists = playlists.map { if (it.id == id) it.copy(songs = it.songs.filterIndexed { i, _ -> i != at }) else it }
        return problem
    }

    suspend fun renamePlaylist(id: String, name: String): String? {
        val problem = write("updatePlaylist", "playlistId" to id, "name" to name)
        if (problem == null) playlists = playlists.map { if (it.id == id) it.copy(name = name) else it }
        return problem
    }

    /**
     * An edited playlist (songs moved or taken out), saved when you tap Save: createPlaylist with the playlist's id puts
     * these songs in, in this order, and keeps its name, comment and who can see it.
     */
    suspend fun replacePlaylistSongs(id: String, keys: List<String>, was: List<String>): String? {
        // Only when the playlist is still as the edit started: changed meanwhile (on the Mac, in PixelPlayer), it isn't overwritten.
        val now = playlistSongs(id) ?: return "Can't reach your Navidrome server right now."
        if (now != was) {
            playlists = playlists.map { if (it.id == id) it.copy(songs = now) else it }
            return "This playlist changed on Navidrome meanwhile. Open Edit again to see it."
        }
        val problem = write("createPlaylist", "playlistId" to id, *ids(keys).map { "songId" to it }.toTypedArray())
        if (problem == null) playlists = playlists.map { if (it.id == id) it.copy(songs = keys.filter { k -> k.startsWith("nd:") }) else it }
        return problem
    }

    /** A playlist's songs as the server has them right now, or null when it can't be asked. Reads only. */
    private suspend fun playlistSongs(id: String): List<String>? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        runCatching {
            val answer = get(base, user, token, salt, "getPlaylist", "id" to id)
            if (answer?.optString("status") != "ok") return@runCatching null
            val entries = answer.optJSONObject("playlist")?.optJSONArray("entry")
            if (entries == null) emptyList() else List(entries.length()) { "nd:" + entries.getJSONObject(it).getString("id") }
        }.getOrNull()
    }

    /** What a scrobble came to: sent, refused for good (this listen only), or to try again later. */
    enum class Sent { Done, Refused, Later }

    /**
     * Tells the server a song was listened to, from [startedAtMs] (Subsonic "scrobble", submission). No connection or a
     * login that stopped working: try later; anything else the server refuses is about this one listen.
     */
    suspend fun scrobble(id: String, startedAtMs: Long): Sent = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext Sent.Later
        val answer = runCatching { get(base, user, token, salt, "scrobble", "id" to id, "time" to "$startedAtMs", "submission" to "true", repeat = false) }.getOrNull()
            ?: return@withContext Sent.Later
        if (answer.optString("status") == "ok") return@withContext Sent.Done
        val code = answer.optJSONObject("error")?.optInt("code") ?: 0
        if (code in 40..59) Sent.Later else Sent.Refused
    }

    /** One song as the server has it (its file type, bit rate, sample rate and path), or null. Reads only. */
    suspend fun song(id: String): JSONObject? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        runCatching { get(base, user, token, salt, "getSong", "id" to id)?.optJSONObject("song") }.getOrNull()
    }

    /** What telling the server what plays came to: taken, a call this server doesn't know (an older one), or no answer. */
    enum class Report { Done, Unknown, Later }

    /**
     * Tells the server what plays now and where (OpenSubsonic reportPlayback), for its Now playing list, as the Mac does.
     * Never counts a listen (ignoreScrobble): that stays the scrobble's job.
     */
    suspend fun reportPlayback(id: String, positionMs: Long, state: String): Report = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext Report.Later
        val answer = try {
            get(base, user, token, salt, "reportPlayback", "mediaId" to id, "mediaType" to "song", "positionMs" to "$positionMs",
                "state" to state, "playbackRate" to "1.0", "ignoreScrobble" to "true")
        } catch (e: Exception) { return@withContext Report.Later }
        when {
            answer?.optString("status") == "ok" -> Report.Done
            // A login that stopped working says nothing about the call itself.
            (answer?.optJSONObject("error")?.optInt("code") ?: 0) in 40..59 -> Report.Later
            else -> Report.Unknown
        }
    }

    /** The older way to show what plays now (a scrobble that is no submission), for servers without the report. */
    suspend fun nowPlaying(id: String) = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext
        runCatching { get(base, user, token, salt, "scrobble", "id" to id, "submission" to "false") }
    }

    /**
     * The account's photo, only a real one: Navidrome sends a stand-in of its own unless its admin turned on Gravatar, and
     * then sends you on to the Gravatar of the account's email. That address is asked again with d=404, so an email without
     * a picture gives none rather than Gravatar's logo (as the Mac). Null inside when there is none; a failure when there was
     * no answer. Reads only.
     */
    private suspend fun photo(): Result<String?> = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext Result.failure(IllegalStateException("signed out"))
        runCatching {
            val asked = url(base, user, token, salt, "getAvatar", "username" to user, "size" to "256")
            val final = http.newCall(Request.Builder().url(reach(asked.toString())).build()).execute().use { it.request.url }
            val picture = gravatarOf(final) ?: return@runCatching null
            http.newCall(Request.Builder().url(picture).build()).execute().use { r ->
                picture.toString().takeIf { r.code == 200 && r.body.contentType()?.type == "image" }
            }
        }
    }

    /**
     * The artists the server finds alike an artist (Navidrome asks Last.fm), only ones in the library, most alike first;
     * null when it can't be asked. Reads only.
     */
    suspend fun similarArtists(name: String): List<String>? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        runCatching {
            val found = get(base, user, token, salt, "search3", "query" to name, "artistCount" to "5", "albumCount" to "0", "songCount" to "0")
            if (found?.optString("status") != "ok") return@runCatching null
            val artists = found.optJSONObject("searchResult3")?.optJSONArray("artist") ?: return@runCatching emptyList<String>()
            val id = (0 until artists.length()).map { artists.getJSONObject(it) }.firstOrNull { it.optString("name").equals(name, ignoreCase = true) }?.optString("id")
                ?: return@runCatching emptyList<String>()
            val info = get(base, user, token, salt, "getArtistInfo2", "id" to id, "count" to "30", "includeNotPresent" to "false")
            if (info?.optString("status") != "ok") return@runCatching null
            val similar = info.optJSONObject("artistInfo2")?.optJSONArray("similarArtist") ?: return@runCatching emptyList<String>()
            (0 until similar.length()).map { similar.getJSONObject(it).optString("name") }.filter { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * An artist's most popular songs as the server knows them (getTopSongs: Navidrome asks Last.fm, and without an answer
     * there gives your own starred songs by play count), most popular first, as key and title; null when it can't be
     * asked. Reads only.
     */
    suspend fun topSongs(artist: String): List<Pair<String, String>>? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        runCatching {
            val found = get(base, user, token, salt, "getTopSongs", "artist" to artist, "count" to "50")
            if (found?.optString("status") != "ok") return@runCatching null
            val songs = found.optJSONObject("topSongs")?.optJSONArray("song") ?: return@runCatching emptyList<Pair<String, String>>()
            (0 until songs.length()).map { songs.getJSONObject(it) }.filter { it.optString("id").isNotEmpty() }
                .map { "nd:" + it.getString("id") to it.optString("title") }
        }.getOrNull()
    }

    /** Forget the copy of the library saved on this phone (Developer options); the next read starts from nothing. */
    fun forgetCache() { saved?.delete() }

    /** The playlists as the server has them right now (names, comments, owners; not their songs), or null when it can't be reached. */
    suspend fun playlistsNow(): List<NdPlaylist>? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        val answer = runCatching { get(base, user, token, salt, "getPlaylists") }.getOrNull()
        if (answer?.optString("status") != "ok") return@withContext null
        val all = answer.optJSONObject("playlists")?.optJSONArray("playlist") ?: return@withContext emptyList()
        fun time(s: String) = runCatching { Instant.parse(s).epochSecond }.getOrDefault(0)
        List(all.length()) { i ->
            all.getJSONObject(i).let { p ->
                NdPlaylist(p.getString("id"), p.optString("name"), p.optString("owner"), emptyList(), time(p.optString("changed")), p.optString("owner") == user, p.optString("comment"), time(p.optString("created")))
            }
        }
    }

    /**
     * Writes a mix as a playlist: a new one when [id] is null, else the same playlist with all its songs replaced
     * (createPlaylist with playlistId replaces them in one go). Then its comment with the mix mark, and private. Gives
     * back the playlist's id, or the problem in words.
     */
    suspend fun writeMix(id: String?, name: String, comment: String, keys: List<String>): Result<String> = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext Result.failure(Exception("Not connected to Navidrome."))
        val songs = ids(keys).map { "songId" to it }.toTypedArray()
        val made = runCatching { get(base, user, token, salt, "createPlaylist", *(if (id == null) arrayOf("name" to name) else arrayOf("playlistId" to id)), *songs, repeat = false) }.getOrNull()
        if (made?.optString("status") != "ok") return@withContext Result.failure(Exception(made?.optJSONObject("error")?.optString("message")?.ifBlank { null } ?: "Navidrome didn't take the mix."))
        val newId = id ?: made.optJSONObject("playlist")?.optString("id")?.ifBlank { null }
            ?: return@withContext Result.failure(Exception("Navidrome made the playlist but didn't say which."))
        val problem = write("updatePlaylist", "playlistId" to newId, "name" to name, "comment" to comment, "public" to "false")
        if (problem != null) return@withContext Result.failure(Exception(problem))
        val now = System.currentTimeMillis() / 1000
        val songKeys = songs.map { "nd:" + it.second }
        withContext(Dispatchers.Main) {
            val old = playlists.firstOrNull { it.id == newId }
            playlists = if (old != null) playlists.map { if (it.id == newId) it.copy(name = name, songs = songKeys, comment = comment, changed = now) else it }
            else playlists + NdPlaylist(newId, name, user, songKeys, now, true, comment, now)
        }
        Result.success(newId)
    }

    suspend fun deletePlaylist(id: String): String? {
        val problem = write("deletePlaylist", "id" to id)
        if (problem == null) playlists = playlists.filter { it.id != id }
        return problem
    }

    /** Star or unstar a song (your like on the server). */
    suspend fun star(key: String, on: Boolean): String? {
        val problem = write(if (on) "star" else "unstar", "id" to key.removePrefix("nd:"))
        if (problem == null) starred = if (on) starred + (key to System.currentTimeMillis() / 1000) else starred - key
        return problem
    }

    fun stream(id: String) = (if (quality > 0) url(server!!, user, token, salt, "stream", "id" to id, "maxBitRate" to "$quality", "format" to "mp3")
        else url(server!!, user, token, salt, "stream", "id" to id)).toString()
    fun cover(id: String) = url(server!!, user, token, salt, "getCoverArt", "id" to id, "size" to "600").toString()
    /**
     * A song as a Sonos speaker fetches it: the file as it is (so it stays lossless), or, for what a speaker can't play
     * (above 48 kHz, Opus, DSD and the like), an MP3 at 320 kbps, as PixelPlayer does. Reads only.
     */
    fun sonosUrl(id: String, mp3: Boolean): String? = server?.let {
        (if (mp3) url(it, user, token, salt, "stream", "id" to id, "maxBitRate" to "320", "format" to "mp3") else url(it, user, token, salt, "stream", "id" to id, "format" to "raw")).toString()
    }
    /** The song's own file as it is on the server (Subsonic "download": never transcoded), for a copy on this phone. Reads only. */
    fun downloadUrl(id: String): String? = server?.let { reach(url(it, user, token, salt, "download", "id" to id).toString()) }

    /** What the server knows about a song's file: format, bit rate, sample rate, bit depth and size. Reads only. */
    suspend fun fileInfo(item: Item): FileInfo? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        runCatching {
            get(base, user, token, salt, "getSong", "id" to item.key.removePrefix("nd:"))?.optJSONObject("song")?.let { s ->
                FileInfo(s.optString("suffix").uppercase(), s.optInt("bitRate"), s.optInt("samplingRate"), s.optInt("bitDepth"), s.optLong("size"))
            }
        }.getOrNull()
    }

    /** An album's release date (OpenSubsonic) as year, month and day (0 when not known), or null. Reads only. */
    suspend fun releaseDate(albumId: String): Triple<Int, Int, Int>? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        runCatching {
            get(base, user, token, salt, "getAlbum", "id" to albumId.removePrefix("nd:"))?.optJSONObject("album")?.optJSONObject("releaseDate")
                ?.let { d -> Triple(d.optInt("year"), d.optInt("month"), d.optInt("day")).takeIf { it.first > 0 } }
        }.getOrNull()
    }

    /** ReplayGain the server knows for a song (OpenSubsonic), as loudness (LUFS) and peak; null when it has none. Reads only. */
    suspend fun replayGain(item: Item): Pair<Float, Float>? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        runCatching {
            get(base, user, token, salt, "getSong", "id" to item.key.removePrefix("nd:"))?.optJSONObject("song")?.optJSONObject("replayGain")?.let { rg ->
                if (!rg.has("trackGain")) null else (-18f - rg.optDouble("trackGain").toFloat()) to rg.optDouble("trackPeak", 1.0).toFloat()
            }
        }.getOrNull()
    }

    /** A song as the server describes it (OpenSubsonic artists and contributors, for the credits in the player). Reads only. */
    suspend fun song(item: Item): JSONObject? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        runCatching { get(base, user, token, salt, "getSong", "id" to item.key.removePrefix("nd:"))?.optJSONObject("song") }.getOrNull()
    }

    /** Lyrics the server keeps for a song: synced (OpenSubsonic) when it has them, else plain. */
    suspend fun lyrics(item: Item): String? = withContext(Dispatchers.IO) {
        val base = server ?: return@withContext null
        val id = item.key.removePrefix("nd:")
        runCatching {
            get(base, user, token, salt, "getLyricsBySongId", "id" to id)?.optJSONObject("lyricsList")?.optJSONArray("structuredLyrics")?.let { list ->
                val pick = (0 until list.length()).map { list.getJSONObject(it) }.sortedByDescending { it.optBoolean("synced") }.firstOrNull()
                pick?.optJSONArray("line")?.let { lines ->
                    (0 until lines.length()).joinToString("\n") { i ->
                        val l = lines.getJSONObject(i)
                        if (pick.optBoolean("synced")) "[%02d:%05.2f]%s".format(l.optLong("start") / 60000, (l.optLong("start") % 60000) / 1000.0, l.optString("value")) else l.optString("value")
                    }
                }
            } ?: get(base, user, token, salt, "getLyrics", "artist" to item.track.artist, "title" to item.track.title)?.optJSONObject("lyrics")?.optString("value")?.ifBlank { null }
        }.getOrNull()
    }

    private fun normalise(address: String): String? {
        val a = address.trim().trimEnd('/')
        if (a.isEmpty()) return null
        val withScheme = if (a.startsWith("http://") || a.startsWith("https://")) a else "http://$a"
        return withScheme.toHttpUrlOrNull()?.toString()?.trimEnd('/')
    }

    private fun url(base: String, user: String, token: String, salt: String, endpoint: String, vararg params: Pair<String, String>): HttpUrl {
        val b = "$base/rest/$endpoint.view".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("u", user).addQueryParameter("t", token).addQueryParameter("s", salt)
            .addQueryParameter("v", "1.16.1").addQueryParameter("c", "SpotCopy").addQueryParameter("f", "json")
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build()
    }

    /**
     * One call; the "subsonic-response" object, or null when the answer is not Subsonic at all. A call for the login
     * address goes where the server is reached now; when that gives no answer and there is a second address, the other
     * one is asked once, and kept when it answers (a network change not seen yet). A change ([repeat] false) is only
     * asked again when it can't have reached the server, so a playlist never loses two songs or gets one twice.
     */
    private fun get(base: String, user: String, token: String, salt: String, endpoint: String, vararg params: Pair<String, String>, repeat: Boolean = true): JSONObject? {
        if (base != server) return ask(base, user, token, salt, endpoint, *params)
        val now = route ?: base
        val first = runCatching { ask(now, user, token, salt, endpoint, *params) }
        first.getOrNull()?.let { return it }
        if (!repeat) first.exceptionOrNull()?.let { if (!unsent(it)) throw it }
        val other = (if (now == base) away else base).ifEmpty { null } ?: return first.getOrThrow()
        val second = runCatching { ask(other, user, token, salt, endpoint, *params) }.getOrNull() ?: return first.getOrThrow()
        use(if (other == base) null else other)
        return second
    }

    private fun ask(base: String, user: String, token: String, salt: String, endpoint: String, vararg params: Pair<String, String>): JSONObject? {
        http.newCall(Request.Builder().url(url(base, user, token, salt, endpoint, *params)).build()).execute().use { r ->
            val text = r.body.string()
            return runCatching { JSONObject(text).optJSONObject("subsonic-response") }.getOrNull()
        }
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * Where getAvatar ended up, as the picture to ask for: null when the server answered itself (its own stand-in), else the
 * address it sent you on to (Gravatar) with d=404, so an email without a picture gives no picture at all.
 */
internal fun gravatarOf(final: HttpUrl): HttpUrl? {
    if (final.pathSegments.lastOrNull()?.removeSuffix(".view") == "getAvatar") return null
    return final.newBuilder().removeAllQueryParameters("d").addQueryParameter("d", "404").build()
}

/**
 * Whether a call that failed with [e] can't have reached the server: no connection was made (refused, no route, no such
 * name, or no answer while connecting). Only then is a change sent again to the other address.
 */
internal fun unsent(e: Throwable): Boolean {
    var c: Throwable? = e
    while (c != null) {
        when {
            c is java.net.ConnectException || c is java.net.NoRouteToHostException || c is java.net.UnknownHostException -> return true
            c is java.net.SocketTimeoutException && c.message.orEmpty().contains("connect", ignoreCase = true) -> return true
        }
        c = c.cause
    }
    return false
}

/**
 * A typed second address, cleaned up: http:// added when no scheme was typed, and the login address's port when no port
 * was typed either (Navidrome's 4533 usually), so "100.101.102.103" is enough. Null when it isn't an address.
 */
internal fun awayAddress(typed: String, login: String?): String? {
    val raw = typed.trim()
    val bare = "://" !in raw
    val host = raw.substringAfter("://").substringBefore('/')
    val port = login?.toHttpUrlOrNull()?.takeIf { it.port != HttpUrl.defaultPort(it.scheme) }?.port
    val withPort = if (bare && host.isNotEmpty() && ':' !in host && port != null) host + ":" + port + raw.removePrefix(host) else raw
    return SonosAddresses.normalize(withPort)
}

/** A playlist on the Navidrome server: its songs as keys ("nd:<id>"), in order. */
data class NdPlaylist(val id: String, val name: String, val owner: String, val songs: List<String>, val changed: Long, val mine: Boolean, val comment: String = "", val created: Long = 0)
