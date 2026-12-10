package nl.markmaaktmedia.spotcopy

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Spotify in SpotCopy, a beta as on the Mac: log in once with the Client ID of Mark's own Spotify app (PKCE, so there is
 * no secret in the app), find songs that are not in the library in Search, and play or queue them between your own. On
 * this phone the Spotify app plays them ([SpotifyBridge]): Spotify lets another app play its music only through its own
 * app. The login is the same as the Mac's and the PixelPlayer mod's, with SpotCopy's own redirect address.
 */
object Spotify {
    /** Has to be under Redirect URIs in the Spotify app on developer.spotify.com, exactly like this. */
    const val REDIRECT = "spotcopy://spotify-callback"
    const val DASHBOARD = "https://developer.spotify.com/dashboard"
    /** The Spotify app on Android. */
    const val APP = "com.spotify.music"
    /** A Spotify song's key in SpotCopy is its Spotify address, so the player and the Spotify app speak of the same song. */
    const val TRACK = "spotify:track:"
    /** The most a search may ask for in development mode (February 2026), as on the Mac. */
    private const val LIMIT = 10

    fun isSpotify(key: String?) = key != null && key.startsWith(TRACK)

    /** "Spotify songs in Search", the beta switch in Settings, off until switched on. */
    var enabled by mutableStateOf(false); private set
    /** The Client ID pasted in Settings; the one built in ([BuildConfig.SPOTIFY_CLIENT_ID]) when nothing was pasted. */
    var clientId by mutableStateOf(""); private set
    var loggedIn by mutableStateOf(false); private set
    var name by mutableStateOf<String?>(null); private set
    var loggingIn by mutableStateOf(false); private set
    /** A short line in Settings when something went wrong, in Spotify's own words where it gave some. */
    var problem by mutableStateOf<String?>(null); private set
    /** On and logged in: Spotify songs show up in Search. */
    val active get() = enabled && loggedIn
    val builtIn: String get() = BuildConfig.SPOTIFY_CLIENT_ID
    /** Every Spotify song seen, by key: the queue, Recents and Liked Songs find them here, as the library has none. */
    private val songs = mutableStateMapOf<String, Item>()
    /** What each search found (keys), by the search in lower case. */
    private val found = mutableStateMapOf<String, List<String>>()
    private val asking = androidx.compose.runtime.mutableStateListOf<String>()

    /** Spotify is being asked for this search right now. */
    fun asking(term: String) = term.trim().lowercase() in asking

    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    private val tokenLock = Mutex()

    /** Only in a debug build, for the emulator: a pretend Spotify on the computer (tools/fake_spotify.py) for both addresses. */
    var testBase: String? = null
        set(value) {
            field = value?.takeIf { it.startsWith("http://10.0.2.2:") || it.startsWith("http://127.0.0.1:") }
            if (::prefs.isInitialized) prefs.edit().putString("testBase", field).apply()
        }
    private val accounts get() = testBase ?: "https://accounts.spotify.com"
    private val api get() = testBase ?: "https://api.spotify.com"

    fun init(context: Context) {
        app = context.applicationContext
        prefs = app.getSharedPreferences("spotify", Context.MODE_PRIVATE)
        val debug = app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debug) testBase = prefs.getString("testBase", null)
        enabled = prefs.getBoolean("enabled", false)
        clientId = prefs.getString("clientId", null)?.takeIf { it.isNotBlank() } ?: builtIn
        name = prefs.getString("name", null)
        loggedIn = tokens()?.optString("refresh").orEmpty().isNotEmpty()
        readSongs()
    }

    fun item(key: String): Item? = if (isSpotify(key)) songs[key] else null

    /** What Spotify found for this search, best first, leaving out what the library has itself. */
    fun results(term: String): List<Item> = found[term.trim().lowercase()]?.mapNotNull { songs[it] } ?: emptyList()

    fun switchOn(on: Boolean) {
        enabled = on
        prefs.edit().putBoolean("enabled", on).apply()
    }

    fun setClient(id: String) {
        val cleaned = id.trim().filter { it.isLetterOrDigit() }
        if (cleaned == clientId) return
        prefs.edit().putString("clientId", cleaned).apply()
        clientId = cleaned.ifEmpty { builtIn }
        logOut()
    }

    // Logging in

    /** Opens Spotify's login page for this app in the browser; its answer comes back in [SpotifyLogin]. */
    fun logIn(context: Context) {
        if (clientId.isBlank()) { problem = "Paste the Client ID of your Spotify app first."; return }
        val verifier = random(64)
        val state = random(24)
        prefs.edit().putString("verifier", verifier).putString("state", state).apply()
        val page = Uri.parse("$accounts/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge(verifier))
            .appendQueryParameter("state", state)
            .build()
        problem = null
        loggingIn = true
        if (runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) {
            loggingIn = false
            problem = "No browser on this phone to log in with."
        }
    }

    /** Finishes the login with Spotify's answer; only an answer to the login started here counts. */
    suspend fun complete(answer: Uri): Boolean = withContext(Dispatchers.IO) {
        val expected = prefs.getString("state", null)
        val verifier = prefs.getString("verifier", null)
        prefs.edit().remove("state").remove("verifier").apply()
        val code = answer.getQueryParameter("code")
        val ok = if (expected == null || verifier == null || answer.getQueryParameter("state") != expected) {
            false
        } else if (code.isNullOrBlank()) {
            withContext(Dispatchers.Main) { problem = if (answer.getQueryParameter("error") == "access_denied") "Login cancelled." else "Spotify refused the login." }
            false
        } else {
            val tokens = postToken(FormBody.Builder().add("grant_type", "authorization_code").add("code", code).add("redirect_uri", REDIRECT)
                .add("client_id", clientId).add("code_verifier", verifier).build())
            if (tokens != null) {
                saveTokens(tokens, keepRefresh = null)
                val who = runCatching { get("$api/v1/me", tokens.getString("access_token")).optString("display_name").takeIf { it.isNotBlank() } }.getOrNull()
                prefs.edit().putString("name", who).apply()
                // Set up to use it: Spotify songs show up in Search from now on (the switch in Account turns it off).
                withContext(Dispatchers.Main) { name = who; loggedIn = true; problem = null; switchOn(true) }
            }
            tokens != null
        }
        withContext(Dispatchers.Main) { loggingIn = false }
        ok
    }

    fun logOut() {
        tokenFile().delete()
        prefs.edit().remove("name").apply()
        loggedIn = false
        name = null
        found.clear()
    }

    /** Back in the app without an answer (the browser closed): the login is no longer waited for. */
    fun loginAbandoned() { if (loggingIn) loggingIn = false }

    // Searching

    /** Asks Spotify for songs once per search (in lower case), when on, logged in and online. */
    fun search(term: String) {
        val q = term.trim().lowercase()
        if (!active || Prefs.offline || q.length < 2 || q in found || q in asking) return
        asking.add(q)
        scope.launch {
            val keys = runCatching {
                withContext(Dispatchers.IO) {
                    val url = "$api/v1/search".toHttpUrl().newBuilder().addQueryParameter("q", term.trim()).addQueryParameter("type", "track")
                        .addQueryParameter("limit", LIMIT.toString()).build().toString()
                    val items = authorized(url).optJSONObject("tracks")?.optJSONArray("items") ?: JSONArray()
                    (0 until items.length()).mapNotNull { song(items.optJSONObject(it)) }
                }
            }.onFailure { problem = (it as? Refused)?.reason ?: "Spotify didn't answer." }.getOrNull()
            asking.remove(q)
            if (keys != null) {
                keys.forEach { songs[it.key] = it }
                // A song the library has itself shows once, as your own copy, as with Navidrome and the phone.
                found[q] = keys.filter { Lib.findOwn(it) == null }.map { it.key }
                problem = null
                writeSongs()
            }
        }
    }

    /** One song of Spotify's answer, or null when it can't be played or isn't a Spotify song. */
    fun song(t: JSONObject?): Item? {
        t ?: return null
        val id = t.optString("id")
        if (!isId(id) || !t.optBoolean("is_playable", true)) return null
        val album = t.optJSONObject("album") ?: JSONObject()
        val images = album.optJSONArray("images") ?: JSONArray()
        // The biggest picture comes first; one of about 300 is plenty for a row and the player.
        val cover = (0 until images.length()).mapNotNull { images.optJSONObject(it) }
            .minByOrNull { kotlin.math.abs(it.optInt("width", 640) - 300) }?.optString("url")?.takeIf { it.startsWith("https://") || it.startsWith("http://10.0.2.2") }
        fun names(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) }
        val artists = names(t.optJSONArray("artists"))
        val ms = t.optLong("duration_ms")
        val track = Track(
            key = TRACK + id, title = t.optString("name"), seconds = (ms / 1000).toInt(), artist = artists.joinToString(";"),
            number = t.optInt("track_number"), uri = playUri(id, ms),
        )
        val albumId = album.optString("id").takeIf(::isId) ?: id
        return Item(track, Album(
            id = "spotify:album:$albumId", title = album.optString("name"), artist = names(album.optJSONArray("artists")).firstOrNull() ?: artists.firstOrNull().orEmpty(),
            year = album.optString("release_date").take(4), cover = cover, tracks = listOf(track), local = false,
        ))
    }

    /**
     * What the player here plays for a Spotify song: silence as long as the song ([SpotifySilence]), while the Spotify app
     * plays the music itself. The length rides along, so the silence knows it without asking anyone.
     */
    fun playUri(id: String, ms: Long) = "spotify://track/$id?ms=$ms"

    /** A Spotify id: 22 letters and digits. Nothing else goes into a request or to the Spotify app. */
    fun isId(id: String) = id.length == 22 && id.all { it.isLetterOrDigit() }

    // Spotify's Web API

    class Refused(val status: Int, val reason: String) : Exception(reason)

    /** A GET with a valid token, tried once more with a new one when Spotify says the old one is no longer good. */
    private suspend fun authorized(url: String): JSONObject {
        val token = accessToken() ?: throw Refused(401, "Log in to Spotify again.")
        return try { get(url, token) } catch (e: Refused) {
            if (e.status != 401) throw e
            get(url, accessToken(force = true) ?: throw Refused(401, "Log in to Spotify again."))
        }
    }

    private fun get(url: String, token: String): JSONObject {
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        http.newCall(request).execute().use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) {
                val reason = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull()?.takeIf { it.isNotBlank() }
                throw Refused(r.code, if (r.code == 429) "Spotify asks to wait a moment." else reason ?: "Spotify answered ${r.code}.")
            }
            return JSONObject(text)
        }
    }

    /** A valid access token, refreshed when it ran out; null when only a new login helps. */
    private suspend fun accessToken(force: Boolean = false): String? = tokenLock.withLock {
        withContext(Dispatchers.IO) {
            val saved = tokens() ?: return@withContext null
            val access = saved.optString("access")
            if (!force && access.isNotEmpty() && System.currentTimeMillis() < saved.optLong("expires") - 60_000L) return@withContext access
            val refresh = saved.optString("refresh").takeIf { it.isNotEmpty() } ?: return@withContext null
            val fresh = postToken(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh).add("client_id", clientId).build())
            if (fresh == null) {
                // A refresh token lasts a long time; once Spotify says it's gone, only a new login helps.
                if (lastError == "invalid_grant") withContext(Dispatchers.Main) { logOut(); problem = "Log in to Spotify again." }
                return@withContext null
            }
            saveTokens(fresh, keepRefresh = refresh)
            fresh.getString("access_token")
        }
    }

    private var lastError: String? = null

    private fun postToken(body: FormBody): JSONObject? = runCatching {
        http.newCall(Request.Builder().url("$accounts/api/token").post(body).build()).execute().use { r ->
            val json = runCatching { JSONObject(r.body.string()) }.getOrNull()
            if (!r.isSuccessful || json == null || !json.has("access_token")) { lastError = json?.optString("error"); null } else { lastError = null; json }
        }
    }.getOrNull()

    // The login is kept outside the backups (the no-backup folder), and never logged.
    private fun tokenFile() = File(app.noBackupFilesDir, "spotify-login.json")
    private fun tokens(): JSONObject? = runCatching { JSONObject(tokenFile().readText()) }.getOrNull()
    private fun saveTokens(answer: JSONObject, keepRefresh: String?) {
        // Spotify doesn't always send a new refresh token; the old one stays good then.
        val refresh = answer.optString("refresh_token").takeIf { it.isNotBlank() } ?: keepRefresh ?: return
        val saved = JSONObject().put("access", answer.getString("access_token")).put("refresh", refresh)
            .put("expires", System.currentTimeMillis() + answer.optLong("expires_in", 3600L) * 1000L)
        tokenFile().writeText(saved.toString())
    }

    // The songs seen, kept so a queue with Spotify songs comes back after a restart

    private fun songsFile() = File(app.filesDir, "spotify-songs.json")

    private fun readSongs() {
        val all = runCatching { JSONArray(songsFile().readText()) }.getOrNull() ?: return
        for (i in 0 until all.length()) {
            val o = all.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf(::isId) ?: continue
            val ms = o.optLong("ms")
            val track = Track(TRACK + id, o.optString("title"), (ms / 1000).toInt(), o.optString("artist"), o.optInt("n"), playUri(id, ms))
            songs[track.key] = Item(track, Album(o.optString("album"), o.optString("albumTitle"), o.optString("albumArtist"), o.optString("year"),
                o.optString("cover").takeIf { it.isNotEmpty() }, listOf(track), local = false))
        }
    }

    private fun writeSongs() {
        // The newest 2000 are plenty for queues, recents and likes.
        val all = JSONArray()
        songs.values.toList().takeLast(2000).forEach { s ->
            all.put(JSONObject().put("id", s.key.removePrefix(TRACK)).put("ms", s.track.seconds * 1000L).put("title", s.track.title).put("artist", s.track.artist)
                .put("n", s.track.number).put("album", s.album.id).put("albumTitle", s.album.title).put("albumArtist", s.album.artist).put("year", s.album.year)
                .put("cover", s.album.cover as? String ?: ""))
        }
        val text = all.toString()
        scope.launch(Dispatchers.IO) { runCatching { songsFile().writeText(text) } }
    }

    private fun random(n: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        val r = SecureRandom()
        return buildString(n) { repeat(n) { append(chars[r.nextInt(chars.length)]) } }
    }

    /** The PKCE challenge: base64url of the SHA-256 of the verifier, without padding. */
    fun challenge(verifier: String): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
}

/**
 * Catches Spotify's answer after the login page (the redirect address) and goes back to the app, where Settings shows
 * the result. Shows nothing itself.
 */
class SpotifyLogin : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val answer = intent?.data
        if (answer == null) { finish(); return }
        CoroutineScope(Dispatchers.Main).launch {
            val ok = Spotify.complete(answer)
            Toast.show(if (ok) "Logged in to Spotify" else Spotify.problem ?: "Couldn't log in to Spotify")
            // The answer arrives in the browser's task: bring the app's own task forward, back on Settings.
            packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)) }
            finish()
        }
    }
}
