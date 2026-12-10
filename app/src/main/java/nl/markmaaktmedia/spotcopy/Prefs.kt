package nl.markmaaktmedia.spotcopy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The settings Spotify has that change how SpotCopy works: Data Saver, Offline mode, Private session, streaming quality
 * on Wi-Fi and on mobile data, and showing the music on this phone. Each one really does what its row says.
 */
object Prefs {
    /** Only the music on this phone: no Navidrome and nothing looked up online. */
    var offline by mutableStateOf(false)
        private set
    /** Until when (ms) what you open and play isn't remembered; Spotify's private session lasts 6 hours. */
    var privateUntil by mutableLongStateOf(0L)
        private set
    /** Data Saver: 0 always on, 1 automatic (Android's Data Saver), 2 always off. */
    var dataSaver by mutableIntStateOf(1)
        private set
    /** Streaming quality for server music in kbps; 0 is the file as it is, -1 automatic. */
    var wifi by mutableIntStateOf(0)
        private set
    var cell by mutableIntStateOf(-1)
        private set
    /** Spotify's "Local audio files": the music on this phone in Your Library. */
    var local by mutableStateOf(true)
        private set
    /** Spotify's Autoplay: when the queue ends, songs like the last one carry on. */
    var autoplay by mutableStateOf(true)
        private set
    /** Spotify's Mono audio. */
    var mono by mutableStateOf(false)
        private set

    /** Spotify's Volume normalisation, and its Volume level: 0 Quiet, 1 Normal, 2 Loud. */
    var normalise by mutableStateOf(true)
        private set
    var level by mutableIntStateOf(1)
        private set

    /** Spotify's "Reduce animations": what moves by itself stands still (the playing bars, the lyric line, gliding lyrics). */
    var reduce by mutableStateOf(false)
        private set

    /** Your Daily Mixes as playlists on Navidrome, the same in every app (asked once, in the onboarding). */
    var mixSync by mutableStateOf(false)
        private set
    var mixAsked by mutableStateOf(false)
        private set

    /**
     * Sonos: the home address (how the speakers reach Navidrome, when this phone uses another one such as Tailscale) and
     * the cover address (https, as the Sonos app shows covers only over https). Empty when not set; see [SonosAddresses].
     */
    var sonosHome by mutableStateOf("")
        private set
    var sonosCover by mutableStateOf("")
        private set

    /** Shuffle style: 0 "Fewer repeats" (Spotify's default), 1 "Standard". */
    var shuffleStyle by mutableIntStateOf(0)
        private set

    /** On mobile data (or another metered network) now, and whether Android's Data Saver is on. */
    var metered by mutableStateOf(false)
        private set
    var androidSaver by mutableStateOf(false)
        private set
    private var cm: ConnectivityManager? = null
    private val main = Handler(Looper.getMainLooper())

    const val PRIVATE_MS = 6 * 60 * 60 * 1000L

    fun init(context: Context) {
        offline = Store.flag("offline", false)
        privateUntil = Store.number("private", 0)
        dataSaver = Store.number("saver", 1).toInt()
        // The old single streaming quality becomes the Wi-Fi one.
        wifi = Store.number("q.wifi", Store.number("nd.quality", 0)).toInt()
        cell = Store.number("q.cell", -1).toInt()
        local = Store.flag("local", true)
        shuffleStyle = Store.number("shuffleStyle", 0).toInt()
        sonosHome = Store.text("sonos.home")
        sonosCover = Store.text("sonos.cover")
        autoplay = Store.flag("autoplay", true)
        mono = Store.flag("mono", false)
        normalise = Store.flag("normalise", true)
        reduce = Store.flag("reduce", false)
        level = Store.number("level", 1).toInt()
        mixSync = Store.flag("mixSync", false)
        mixAsked = Store.flag("mixAsked", false)
        Mono.on = mono
        cm = context.getSystemService(ConnectivityManager::class.java)
        read()
        cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { main.post { read() } }
            override fun onLost(network: Network) { main.post { read() } }
        })
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { read() }
        }, IntentFilter(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED))
    }

    private fun read() {
        val c = cm ?: return
        metered = c.isActiveNetworkMetered
        androidSaver = c.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        Navidrome.requality()
    }

    val privateOn get() = System.currentTimeMillis() < privateUntil
    /** Whether Data Saver is working now. */
    val saving get() = when (dataSaver) { 0 -> true; 1 -> androidSaver; else -> false }

    /** The bit rate server music streams at now: Data Saver plays Low, Automatic is Very high on Wi-Fi, High on mobile data. */
    fun kbps(): Int = if (saving) 24 else (if (metered) cell else wifi).let { if (it == -1) (if (metered) 160 else 320) else it }

    fun changeOffline(on: Boolean) {
        offline = on; Store.setFlag("offline", on)
        if (!on) Navidrome.wake()
    }
    fun changePrivate(on: Boolean) {
        privateUntil = if (on) System.currentTimeMillis() + PRIVATE_MS else 0L
        Store.setNumber("private", privateUntil)
    }
    fun changeSaver(v: Int) { dataSaver = v; Store.setNumber("saver", v.toLong()); Navidrome.requality() }
    fun changeWifi(v: Int) { wifi = v; Store.setNumber("q.wifi", v.toLong()); Navidrome.requality() }
    fun changeCell(v: Int) { cell = v; Store.setNumber("q.cell", v.toLong()); Navidrome.requality() }
    fun changeLocal(on: Boolean) { local = on; Store.setFlag("local", on) }
    fun changeAutoplay(on: Boolean) { autoplay = on; Store.setFlag("autoplay", on) }
    fun changeMono(on: Boolean) { mono = on; Mono.on = on; Store.setFlag("mono", on) }
    fun changeNormalise(on: Boolean) { normalise = on; Store.setFlag("normalise", on); PlaybackService.relevel(); if (on) Now.measureAhead() }
    fun changeLevel(v: Int) { level = v; Store.setNumber("level", v.toLong()); PlaybackService.relevel() }
    fun changeReduce(on: Boolean) { reduce = on; Store.setFlag("reduce", on) }
    fun changeMixSync(on: Boolean) {
        mixSync = on; mixAsked = true
        Store.setFlag("mixSync", on); Store.setFlag("mixAsked", true)
        if (on) MixSync.soon()
    }
    fun changeSonosHome(v: String) { sonosHome = v.trim(); Store.setText("sonos.home", sonosHome) }
    fun changeSonosCover(v: String) { sonosCover = v.trim(); Store.setText("sonos.cover", sonosCover) }
    fun changeShuffleStyle(v: Int) { shuffleStyle = v; Store.setNumber("shuffleStyle", v.toLong()); Now.reshuffle() }
}
