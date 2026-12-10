package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * The Spotify app on this phone, as SpotCopy drives it: start a song, pause, go on, jump, and tell what it plays.
 * [AppRemote] gives the real one (Spotify's App Remote SDK); a debug build can use [FakeEngine] instead, on the emulator.
 * Everything is called and answered on the main thread.
 */
interface SpotifyEngine {
    val connected: Boolean
    /**
     * Connects to the Spotify app. With [interactive] (from the app on screen) Spotify may show its own screen to allow
     * SpotCopy the first time; from the background it can't, and says [Problem.NotAllowed] instead.
     */
    fun connect(context: Context, interactive: Boolean, done: (Problem?) -> Unit)
    fun play(uri: String)
    fun pause()
    fun resume()
    fun seek(ms: Long)
    /** Asks what plays now; the answer comes through [onState]. */
    fun ask()
    fun disconnect()
    var onState: (EngineState) -> Unit
    /** The connection broke (the Spotify app closed or was stopped). */
    var onLost: () -> Unit

    enum class Problem { NoSdk, NotInstalled, NotLoggedIn, NotAllowed, Dashboard, Offline, TooOld, DidNotStart, Other }
}

/** What the Spotify app plays: its song's address, paused or not, where (ms), how long (ms) and how fast (0 while it waits). */
data class EngineState(val uri: String, val paused: Boolean, val positionMs: Long, val durationMs: Long, val speed: Float)

/** What SpotCopy shows about the Spotify app on this phone, in Settings. */
object SpotifyPhone {
    /** The last time the Spotify app could not play, in a short line; null once it played. */
    private var problemState = mutableStateOf<SpotifyEngine.Problem?>(null)
    private var connectedState = mutableStateOf(false)
    private var allowedState = mutableStateOf(Store.flag("spotifyApp", false))
    var problem: SpotifyEngine.Problem?
        get() = problemState.value
        set(value) {
            problemState.value = value
            // Spotify said no to this app: it isn't allowed (any more) until a connect works again.
            if (value == SpotifyEngine.Problem.NotAllowed || value == SpotifyEngine.Problem.Dashboard) allowed = false
        }
    var connected: Boolean
        get() = connectedState.value
        set(value) { connectedState.value = value; if (value) allowed = true }
    /** The Spotify app allowed SpotCopy once (kept between starts), for the last step of Set up Spotify. */
    var allowed: Boolean
        get() = allowedState.value
        set(value) { if (allowedState.value != value) { allowedState.value = value; Store.setFlag("spotifyApp", value) } }
    /** Only in a debug build: "on" uses [FakeEngine] instead of the Spotify app, "missing" pretends it isn't there. */
    var fake: String? = null
    /** The app's screen while it is in front, so the first-time permission screen of the Spotify app can open over it. */
    var front: WeakReference<android.app.Activity>? = null

    fun installed(context: Context) = fake == "on" || runCatching { context.packageManager.getPackageInfo(Spotify.APP, 0) }.isSuccess

    /** Connecting from Settings, which may show the Spotify app's screen to allow SpotCopy the first time. */
    var checking by mutableStateOf(false)

    fun tryConnect(activity: android.app.Activity) {
        if (checking) return
        val e = engine() ?: run { problem = SpotifyEngine.Problem.NoSdk; return }
        checking = true
        e.connect(activity, interactive = true) { p ->
            checking = false
            problem = p
            connected = p == null
            Toast.show(if (p == null) "Connected to the Spotify app" else text(p))
            e.disconnect()
        }
    }

    /** The Spotify app in the Play Store. */
    fun getApp(context: Context) {
        val store = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("market://details?id=${Spotify.APP}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(store) }.isFailure) {
            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${Spotify.APP}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    /** developer.spotify.com's dashboard, in the browser. */
    fun openDashboard(context: Context) {
        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(Spotify.DASHBOARD)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** The SHA-1 of the key this copy of the app is signed with, as Spotify's dashboard wants it (AA:BB:...). */
    fun sha1(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        val cert = info.signingInfo!!.apkContentsSigners.first().toByteArray()
        java.security.MessageDigest.getInstance("SHA-1").digest(cert).joinToString(":") { "%02X".format(it) }
    }.getOrDefault("")

    /** One short line, so it fits the toast. */
    fun text(p: SpotifyEngine.Problem): String = when (p) {
        SpotifyEngine.Problem.NoSdk -> "This copy can't play Spotify songs here"
        SpotifyEngine.Problem.NotInstalled -> "Install Spotify to play its songs here"
        SpotifyEngine.Problem.NotLoggedIn -> "Log in to Spotify to play its songs here"
        SpotifyEngine.Problem.NotAllowed -> "Allow SpotCopy: Settings › Spotify app"
        SpotifyEngine.Problem.Dashboard -> "Add SpotCopy to your Spotify app first"
        SpotifyEngine.Problem.Offline -> "The Spotify app is offline"
        SpotifyEngine.Problem.TooOld -> "Update Spotify to play its songs here"
        SpotifyEngine.Problem.DidNotStart -> "Spotify didn't start the song"
        SpotifyEngine.Problem.Other -> "Couldn't reach the Spotify app"
    }

    /** The engine to use: the pretend one in a debug test, else the Spotify app (none in a build without Spotify's SDK). */
    fun engine(): SpotifyEngine? = when (fake) {
        "on" -> FakeEngine(missing = false)
        "missing" -> FakeEngine(missing = true)
        else -> AppRemote.engine()
    }
}

/**
 * A Spotify song in the player here: silence exactly as long as the song, made up as it is read (a WAV, 8 kHz mono, so
 * seeking works as in any file). The player plays it while the Spotify app plays the music, so the queue, the position
 * line, the notification and the lock screen keep working as for any song, the next song comes at its own time, and
 * Android keeps SpotCopy running with the screen off. Every other address goes to the usual source.
 */
@OptIn(UnstableApi::class)
class SpotifySilence(private val upstream: DataSource) : DataSource {
    private var silent = false
    private var uri: Uri? = null
    private var at = 0L
    private var end = 0L
    private val header = ByteArray(HEADER)

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.uri.scheme != "spotify") { silent = false; return upstream.open(dataSpec) }
        silent = true
        uri = dataSpec.uri
        val ms = dataSpec.uri.getQueryParameter("ms")?.toLongOrNull()?.coerceIn(1_000L, 3_600_000L) ?: 180_000L
        val data = ms * RATE / 1000 * 2
        writeHeader(data)
        val total = HEADER + data
        at = dataSpec.position.coerceIn(0, total)
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) total else (at + dataSpec.length).coerceAtMost(total)
        return end - at
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!silent) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (at >= end) return C.RESULT_END_OF_INPUT
        val n = minOf(length.toLong(), end - at).toInt()
        for (i in 0 until n) {
            val p = at + i
            buffer[offset + i] = if (p < HEADER) header[p.toInt()] else 0
        }
        at += n
        return n
    }

    override fun getUri(): Uri? = if (silent) uri else upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = if (silent) emptyMap() else upstream.responseHeaders
    override fun close() { if (silent) { silent = false; uri = null } else upstream.close() }

    private fun writeHeader(data: Long) {
        fun put(at: Int, text: String) = text.forEachIndexed { i, c -> header[at + i] = c.code.toByte() }
        fun int(at: Int, v: Long, bytes: Int) { for (i in 0 until bytes) header[at + i] = (v shr (8 * i) and 0xFF).toByte() }
        put(0, "RIFF"); int(4, 36 + data, 4); put(8, "WAVE")
        put(12, "fmt "); int(16, 16, 4); int(20, 1, 2); int(22, 1, 2); int(24, RATE.toLong(), 4); int(28, RATE * 2L, 4); int(32, 2, 2); int(34, 16, 2)
        put(36, "data"); int(40, data, 4)
    }

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = SpotifySilence(upstream.createDataSource())
    }

    private companion object {
        const val HEADER = 44
        const val RATE = 8000
    }
}

/**
 * Plays the Spotify songs of the queue on this phone through the Spotify app, beside the player in [PlaybackService]
 * (Mark, 2026-12-02: own songs and Spotify's in one app). While a Spotify song is the one playing here, the player plays
 * its silence ([SpotifySilence]) and leaves the audio focus to the Spotify app; this tells the Spotify app to play, pause
 * and jump along, and brings the Spotify app's place back into the player. Just before the song ends the Spotify app is
 * paused, so it never starts a song of its own (its autoplay), and the player goes on with the queue by itself.
 */
@OptIn(UnstableApi::class)
class SpotifyBridge(private val context: Context, private val player: ExoPlayer, private val attributes: AudioAttributes) {
    private val main = Handler(Looper.getMainLooper())
    private var engine: SpotifyEngine? = null
    /** The Spotify song (its key) the Spotify app was told to play; null while it plays nothing of ours. */
    private var ours: String? = null
    /** Whether the Spotify app should play (true) or pause (false) our song, as last told or seen. */
    private var told: Boolean? = null
    /** Our song was handed to the Spotify app (its play order sent); before that, going on means starting it. */
    private var sent = false
    private var startedAt = 0L
    /** When something was last told to the Spotify app: its report of the old state doesn't count against it meanwhile. */
    private var commandAt = 0L
    /** The Spotify app played our song since it was started: from then on its pauses and its place count. */
    private var heard = false
    /** Where to jump once the Spotify app plays (a song picked up halfway, as after a speaker or a restart). */
    private var pendingSeek = -1L
    /** The end is near and the Spotify app was paused for it: the silence plays out and the queue goes on. */
    private var finishing = false
    private var connecting = false
    private var state: EngineState? = null
    private var stateAt = 0L
    private var lastAsk = 0L
    /** A jump of the player made here to follow the Spotify app, so it isn't told back to it. */
    private var alignedTo = -1L
    private var alignedAt = 0L
    private var focus = true

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = decide(restart = true)
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = decide()
        override fun onPlaybackStateChanged(playbackState: Int) = decide()
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason != Player.DISCONTINUITY_REASON_SEEK || ours == null || newPosition.mediaItem?.mediaId != ours) return
            // Our own step to follow the Spotify app goes nowhere.
            if (abs(newPosition.positionMs - alignedTo) < 80 && now() - alignedAt < 1500) return
            seekThere(newPosition.positionMs)
        }
    }

    private val ticker = object : Runnable {
        override fun run() { tick(); main.postDelayed(this, 250) }
    }

    init {
        player.addListener(listener)
        main.post(ticker)
    }

    fun release() {
        main.removeCallbacks(ticker)
        player.removeListener(listener)
        if (ours != null && told == true) engine?.pause()
        engine?.disconnect()
        engine = null
        SpotifyPhone.connected = false
    }

    private fun now() = SystemClock.elapsedRealtime()

    /** Looks at what the player does now and brings the Spotify app in line with it. */
    private fun decide(restart: Boolean = false) {
        val key = player.currentMediaItem?.mediaId
        val here = Spotify.isSpotify(key) && Now.onPhone
        if (!here) {
            if (ours != null) letGo()
            audioFocus(true)
            return
        }
        audioFocus(false)
        val wants = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE
        if (restart || ours != key) {
            // A Spotify song that waits paused: nothing goes to the Spotify app until it plays.
            if (!wants) { if (ours != null) letGo(); return }
            start(key!!)
        } else if (wants != told && !finishing) {
            told = wants
            commandAt = now()
            if (wants) go() else if (sent) engine?.pause()
        }
    }

    private fun start(key: String) {
        if (!Spotify.isId(key.removePrefix(Spotify.TRACK))) return fail(SpotifyEngine.Problem.Other)
        // One Spotify song after another: the new one simply takes the old one's place in the Spotify app.
        if (ours != null) letGo(pause = false)
        ours = key
        told = true
        engine ?: SpotifyPhone.engine()?.also { hook(it); engine = it } ?: return fail(SpotifyEngine.Problem.NoSdk)
        go()
    }

    /** Our song plays in the Spotify app: handed over the first time (from where the player is), else it goes on. */
    private fun go() {
        val e = engine ?: return
        val key = ours ?: return
        if (!e.connected) { connect(e) { if (told == true && ours == key) go() }; return }
        if (sent) { commandAt = now(); e.resume(); return }
        sent = true
        startedAt = now()
        commandAt = startedAt
        heard = false
        finishing = false
        state = null
        pendingSeek = player.currentPosition.takeIf { it > 1500 } ?: -1L
        e.play(key)
    }

    private fun hook(e: SpotifyEngine) {
        e.onState = ::onState
        e.onLost = {
            SpotifyPhone.connected = false
            // The Spotify app went away while our song played: the player stops here too. Going on hands the song over again.
            sent = false
            if (ours != null && told == true) { told = false; player.pause(); Toast.show("The Spotify app stopped") }
        }
    }

    /** Connects once, from the app's screen when it is in front (so Spotify can ask its permission the first time). */
    private fun connect(e: SpotifyEngine, then: () -> Unit) {
        if (connecting) return
        connecting = true
        val activity = SpotifyPhone.front?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
        e.connect(activity ?: context, interactive = activity != null) { problem ->
            connecting = false
            SpotifyPhone.connected = problem == null
            if (problem != null) {
                if (ours != null) fail(problem)
                return@connect
            }
            if (ours != null) then()
        }
    }

    private fun seekThere(ms: Long) {
        pendingSeek = -1L
        commandAt = now()
        engine?.seek(ms)
        // Jumped back from the very end: the Spotify app was paused for it and plays again.
        if (finishing) {
            finishing = false
            if (player.playWhenReady) { told = true; engine?.resume() }
        }
    }

    private fun onState(s: EngineState) {
        state = s
        stateAt = now()
        val key = ours ?: return
        if (s.uri != key) {
            // Right after the start the Spotify app may still tell of the song before.
            if (!heard && now() - startedAt < 8000) return
            // Spotify went on by itself (its autoplay, a skip on headphones or in its notification, a song picked in the
            // Spotify app): our song is over and the queue here takes over, as on the Mac.
            songOver()
            return
        }
        val playing = !s.paused && s.speed > 0f
        if (playing && !heard) {
            heard = true
            SpotifyPhone.problem = null
            if (pendingSeek >= 0) { val to = pendingSeek; pendingSeek = -1L; commandAt = now(); engine?.seek(to); return }
        }
        // Paused or played from the Spotify app's side (its notification, a call, headphones): the player here follows.
        if (heard && !finishing && now() - commandAt > 1500 && !s.paused != told) {
            told = !s.paused
            if (s.paused) player.pause() else player.play()
            return
        }
        align()
    }

    /** Puts the player here at the Spotify app's place when they drifted apart (the Spotify app starting late, a wait). */
    private fun align() {
        val s = state ?: return
        if (!heard || finishing || s.paused || s.uri != ours || player.currentMediaItem?.mediaId != ours) return
        val there = s.positionMs + ((now() - stateAt) * s.speed).toLong()
        if (abs(there - player.currentPosition) > 400 && there < player.duration - 1000) {
            alignedTo = there
            alignedAt = now()
            player.seekTo(there)
        }
    }

    private fun tick() {
        val key = ours
        if (key == null) {
            prepareAhead()
            return
        }
        val e = engine ?: return
        // A look at the Spotify app's place now and then, beside its own reports.
        if (e.connected && now() - lastAsk > 2000) { lastAsk = now(); e.ask() }
        // Time left by the player here and by the Spotify app itself (it may run a little ahead): the sooner counts.
        val s = state
        val there = if (s != null && s.uri == key && !s.paused && s.durationMs > 0) s.durationMs - (s.positionMs + ((now() - stateAt) * s.speed).toLong()) else Long.MAX_VALUE
        val left = minOf(player.duration - player.currentPosition, there)
        // Just before the end, so the Spotify app never starts a song of its own in between (its autoplay).
        if (!finishing && heard && player.isPlaying && player.duration > 0 && left in 0..450) {
            finishing = true
            told = false
            commandAt = now()
            e.pause()
        }
        // The Spotify app took the order but doesn't play.
        if (!heard && sent && told == true && !connecting && now() - startedAt > 12_000) fail(SpotifyEngine.Problem.DidNotStart)
    }

    /** With a Spotify song next and this one almost over, the line to the Spotify app is made already: a shorter wait. */
    private fun prepareAhead() {
        if (!Now.onPhone || !player.isPlaying || connecting || engine?.connected == true) return
        val next = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: return
        if (!Spotify.isSpotify(player.getMediaItemAt(next).mediaId)) return
        if (player.duration <= 0 || player.duration - player.currentPosition > 20_000) return
        val e = engine ?: SpotifyPhone.engine()?.also { hook(it); engine = it } ?: return
        connecting = true
        e.connect(context, interactive = false) { problem -> connecting = false; SpotifyPhone.connected = problem == null }
    }

    /** Our song ended in the Spotify app before here: on with the queue (the Spotify app is paused first). */
    private fun songOver() {
        letGo(pause = false)
        engine?.pause()
        if (player.hasNextMediaItem()) player.seekToNextMediaItem() else player.pause()
    }

    /** The Spotify app stops playing for us: paused (unless asked not to) and no longer followed. */
    private fun letGo(pause: Boolean = true) {
        val playing = sent && told == true
        // Let go first: the Spotify app's report of this pause is no longer ours to follow.
        ours = null
        told = null
        sent = false
        heard = false
        finishing = false
        pendingSeek = -1L
        state = null
        if (pause && playing) { commandAt = now(); engine?.pause() }
    }

    /**
     * The Spotify app can't play: one line why, then on to the next song that isn't Spotify's (in the order it will play),
     * or a pause when there is none, never running through a row of Spotify songs that all fail.
     */
    private fun fail(problem: SpotifyEngine.Problem) {
        letGo(pause = false)
        SpotifyPhone.problem = problem
        Toast.show(SpotifyPhone.text(problem))
        val t = player.currentTimeline
        var i = player.currentMediaItemIndex
        while (!t.isEmpty && i != C.INDEX_UNSET) {
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
            if (i != C.INDEX_UNSET && !Spotify.isSpotify(player.getMediaItemAt(i).mediaId)) { player.seekTo(i, 0); return }
        }
        player.pause()
    }

    /** The player here holds the audio focus for its own songs only; for a Spotify song the Spotify app holds it. */
    private fun audioFocus(on: Boolean) {
        if (focus == on) return
        focus = on
        player.setAudioAttributes(attributes, on)
    }
}

/**
 * A pretend Spotify app for the emulator (a debug build started with "spotifyfake"), so the hand-over between SpotCopy's
 * own songs and Spotify songs can be tested without a Spotify account: it "plays" by the clock after a short wait, tells
 * of it as the real one does, and at the end of a song starts one of its own, as Spotify's autoplay would. Every order it
 * gets is written to the log (tag SpotifyFake).
 */
class FakeEngine(private val missing: Boolean) : SpotifyEngine {
    init { last = this }
    private val main = Handler(Looper.getMainLooper())
    override var connected = false
    override var onState: (EngineState) -> Unit = {}
    override var onLost: () -> Unit = {}
    private var uri = ""
    private var paused = true
    private var duration = 0L
    private var position = 0L
    private var since = 0L
    private var waiting = false

    private fun log(s: String) = android.util.Log.i("SpotifyFake", s)
    private fun pos() = if (paused || waiting) position else position + (SystemClock.elapsedRealtime() - since)
    private fun report() { onState(EngineState(uri, paused || waiting, pos(), duration, if (paused || waiting) 0f else 1f)) }

    private val clock = object : Runnable {
        override fun run() {
            if (!paused && !waiting && uri.isNotEmpty() && pos() >= duration) {
                // Autoplay: a song of its own after ours.
                log("autoplay after $uri")
                uri = Spotify.TRACK + "0000000000000autoplay"
                duration = 200_000L; position = 0L; since = SystemClock.elapsedRealtime()
                report()
            }
            main.postDelayed(this, 200)
        }
    }

    override fun connect(context: Context, interactive: Boolean, done: (SpotifyEngine.Problem?) -> Unit) {
        log("connect interactive=$interactive")
        main.postDelayed({
            if (missing) { done(SpotifyEngine.Problem.NotInstalled); return@postDelayed }
            connected = true
            main.post(clock)
            done(null)
        }, 400)
    }

    override fun play(uri: String) {
        log("play $uri")
        position = pos(); paused = true; report()
        this.uri = uri
        duration = (Spotify.item(uri)?.track?.seconds ?: 180) * 1000L
        position = 0L
        paused = false
        waiting = true
        // The real app starts a moment later.
        main.postDelayed({ if (this.uri == uri) { waiting = false; since = SystemClock.elapsedRealtime(); report() } }, 900)
    }

    override fun pause() { log("pause at ${pos()}"); position = pos(); paused = true; report() }
    override fun resume() { log("resume at ${pos()}"); if (paused) { paused = false; since = SystemClock.elapsedRealtime() }; report() }
    override fun seek(ms: Long) { log("seek $ms"); position = ms; since = SystemClock.elapsedRealtime(); report() }
    override fun ask() = report()
    override fun disconnect() { log("disconnect"); connected = false; main.removeCallbacks(clock) }

    /** As if done in the Spotify app itself ("spotifyfakecmd"): pause, resume, next (a song of its own), lag (2 s behind), lost. */
    fun outside(command: String) {
        log("outside $command")
        when (command) {
            "pause" -> { position = pos(); paused = true; report() }
            "resume" -> { if (paused) { paused = false; since = SystemClock.elapsedRealtime() }; report() }
            "next" -> { uri = Spotify.TRACK + "00000000000000skipped"; duration = 200_000L; position = 0L; since = SystemClock.elapsedRealtime(); report() }
            "lag" -> { position = pos() - 2000; since = SystemClock.elapsedRealtime(); report() }
            "lost" -> { connected = false; main.removeCallbacks(clock); onLost() }
        }
    }

    companion object {
        var last: FakeEngine? = null
    }
}
