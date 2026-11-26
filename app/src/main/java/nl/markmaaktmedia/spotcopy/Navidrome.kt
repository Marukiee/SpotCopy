package nl.markmaaktmedia.spotcopy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
 * A Navidrome (or any Subsonic) server: log in, read the whole library, stream, covers and lyrics.
 * Only reads: no stars, no scrobbles, no playlists are written to the server. The password is never stored,
 * only a salted token, and urls with that token are never logged.
 */
object Navidrome {
    var albums by mutableStateOf<List<Album>>(emptyList())
    var server by mutableStateOf<String?>(null)
    var user by mutableStateOf("")
    var loading by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)

    private var token = ""
    private var salt = ""
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    val connected get() = server != null

    fun restore(scope: CoroutineScope) {
        if (connected) return
        val (url, u, ts) = Store.navidrome() ?: return
        server = url; user = u; token = ts.first; salt = ts.second
        scope.launch { refresh() }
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
        Store.saveNavidrome(base, username, t, s)
        refresh()
        return null
    }

    fun logout() {
        Store.forgetNavidrome()
        server = null; user = ""; token = ""; salt = ""
        albums = emptyList()
        problem = null
    }

    /** Read every song, 500 at a time, and group them into albums. Album dates and genres come from the album list. */
    suspend fun refresh() {
        val base = server ?: return
        loading = true
        problem = null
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
                songs.groupBy { it.optString("albumId") }.map { (albumId, list) ->
                    val first = list.first()
                    val a = info[albumId]
                    Album(
                        id = "nd:$albumId",
                        title = a?.optString("name")?.ifBlank { null } ?: first.optString("album"),
                        artist = a?.optString("artist")?.ifBlank { null } ?: first.optString("artist"),
                        year = (a?.optInt("year") ?: first.optInt("year")).takeIf { it > 0 }?.toString() ?: "",
                        cover = (a?.optString("coverArt") ?: first.optString("coverArt")).ifBlank { null }?.let { cover(it) },
                        tracks = list.map { s ->
                            Track("nd:" + s.getString("id"), s.optString("title"), s.optInt("duration"), s.optString("artist"), s.optInt("track"), stream(s.getString("id")), s.optInt("playCount"))
                        }.sortedWith(compareBy({ it.number }, { it.title })),
                        local = false,
                        genre = a?.optString("genre")?.ifBlank { null } ?: first.optString("genre"),
                        added = (a?.optString("created") ?: first.optString("created")).let { runCatching { Instant.parse(it).epochSecond }.getOrDefault(0) },
                    )
                }
            }
        }
        result.onSuccess { albums = it; Now.sync(); Now.restore() }.onFailure { problem = "Can't reach your Navidrome server right now." }
        loading = false
    }

    fun stream(id: String) = url(server!!, user, token, salt, "stream", "id" to id).toString()
    fun cover(id: String) = url(server!!, user, token, salt, "getCoverArt", "id" to id, "size" to "600").toString()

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

    /** One call; the "subsonic-response" object, or null when the answer is not Subsonic at all. */
    private fun get(base: String, user: String, token: String, salt: String, endpoint: String, vararg params: Pair<String, String>): JSONObject? {
        http.newCall(Request.Builder().url(url(base, user, token, salt, endpoint, *params)).build()).execute().use { r ->
            val text = r.body.string()
            return runCatching { JSONObject(text).optJSONObject("subsonic-response") }.getOrNull()
        }
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
