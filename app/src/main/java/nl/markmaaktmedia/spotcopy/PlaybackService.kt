package nl.markmaaktmedia.spotcopy

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Plays the music, also with the app closed: one ExoPlayer in a media session, which gives the notification,
 * the lock screen controls, headphone buttons and Bluetooth for free.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        // The audio goes through Mono (Settings > Playback > Mono audio) on its way out.
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(Mono()))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
        }
        val routed = androidx.media3.datasource.ResolvingDataSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(this)) { spec ->
            val asked = spec.uri.toString()
            val to = Navidrome.reach(asked)
            if (to == asked) spec else spec.withUri(android.net.Uri.parse(to))
        }
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val player = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(attributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Server songs keep their login address and go out where the server is reached now (home or Tailscale).
            // A Spotify song is silence of its length here (SpotifySilence) while the Spotify app plays it (SpotifyBridge).
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(SpotifySilence.Factory(routed)))
            .build()
        spotify = SpotifyBridge(this, player, attributes)
        // The equalizer in Settings opens Android's own for this player's audio.
        Companion.session = player.audioSessionId
        // Volume normalisation: each song's level is set when it starts, and again once its loudness is found.
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = level(player)
            // A shuffled order the app sent before its songs were here: done now that they are.
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) ready(player)
            }
        })
        Loudness.ready = { key -> main.post { if (player.currentMediaItem?.mediaId == key) level(player) } }
        relevel = { main.post { level(player) } }
        level(player)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Android sees the music where it plays: on a speaker or another phone too (SessionPlayer).
        val shown = SessionPlayer(player, packageName)
        session = MediaSession.Builder(this, shown)
            .setSessionActivity(open)
            // The cover on the lock screen and in the notification goes the same way as the songs.
            .setBitmapLoader(androidx.media3.session.CacheBitmapLoader(androidx.media3.datasource.DataSourceBitmapLoader.Builder(this).setDataSourceFactory(routed).build()))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(
                            MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(SessionCommand(ORDER, Bundle.EMPTY)).add(SessionCommand(FRONT, Bundle.EMPTY)).build(),
                        ).build()

                override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                    when (command.customAction) {
                        ORDER -> args.getIntArray("order")?.let { o -> whenReady(player, args.getInt(LIST)) { order(player, o) } }
                        FRONT -> args.getInt("start").let { start -> val count = args.getInt("count"); whenReady(player, args.getInt(LIST)) { front(player, start, count) } }
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                // Songs handed over by the app carry where they play from in their request metadata.
                override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
                    Futures.immediateFuture(items.map { it.buildUpon().setUri(it.requestMetadata.mediaUri ?: it.localConfiguration?.uri).build() }.toMutableList())
            })
            .build()
        shown.session = session
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_stat) })
        // A speaker or phone doesn't tell the player here what it does, so it is looked at a few times a second.
        watch = object : Runnable {
            override fun run() { shown.check(); main.postDelayed(this, 400) }
        }.also { main.post(it) }
    }

    private var watch: Runnable? = null
    private var spotify: SpotifyBridge? = null

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    /** A change of the shuffled order, waiting for the songs it is for: their [fingerprint], when it came, the change. */
    private var waiting: Triple<Int, Long, () -> Unit>? = null

    /**
     * A change of the shuffled order is for one list of songs, [list] being its [fingerprint] as the app had it: done now
     * when the player has that list, and again when it gets it. New songs reach the player a moment after the app
     * hands them over, so an order sent right after them came too early and was dropped: after opening the app again
     * its shuffled queue lost its order, a list started with Shuffle didn't get "Fewer repeats", and Add to queue with
     * Shuffle on didn't put the song next (Mark, 2026-12-09). Given up after a few seconds.
     */
    private fun whenReady(player: ExoPlayer, list: Int, change: () -> Unit) {
        if (fingerprint(player) == list) change()
        waiting = Triple(list, android.os.SystemClock.uptimeMillis(), change)
    }

    private fun ready(player: ExoPlayer) {
        val (list, at, change) = waiting ?: return
        if (android.os.SystemClock.uptimeMillis() - at > 3000) { waiting = null; return }
        if (fingerprint(player) == list) { waiting = null; change() }
    }

    private fun fingerprint(player: Player) = fingerprint(List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId })

    /** The play order with shuffle on, as the app wants it: every song once. */
    private fun order(player: ExoPlayer, order: IntArray) {
        if (order.size != player.mediaItemCount || order.sorted() != List(order.size) { it }) return
        player.setShuffleOrder(DefaultShuffleOrder(order, System.nanoTime()))
    }

    /**
     * With shuffle on, songs just added to the queue go right after the song playing now (after the songs queued
     * before them), as Spotify plays them: next, not somewhere random in the shuffled order.
     */
    private fun front(player: ExoPlayer, start: Int, count: Int) {
        if (!player.shuffleModeEnabled || count <= 0) return
        val t = player.currentTimeline
        if (t.isEmpty) return
        val all = mutableListOf<Int>()
        var i = t.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET) { all += i; i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true) }
        val added = (start until start + count).toSet()
        all.removeAll(added)
        var at = all.indexOf(player.currentMediaItemIndex) + 1
        while (at < all.size && player.getMediaItemAt(all[at]).mediaMetadata.extras?.getBoolean(QUEUED) == true) at++
        all.addAll(at, (start until start + count).toList())
        order(player, all.toIntArray())
    }

    private var enhancer: android.media.audiofx.LoudnessEnhancer? = null

    /**
     * Sets the song's level for Volume normalisation: softer through the player's volume, louder through Android's
     * LoudnessEnhancer on this player's audio (it limits the peaks). Both work on the sound going out, so the change
     * lands where the song starts. Unknown loudness, or normalisation off: the song plays as it is.
     */
    private fun level(player: ExoPlayer) {
        val key = player.currentMediaItem?.mediaId
        val g = if (Prefs.normalise && key != null) Loudness.gain(key, Prefs.level) else null
        val up = (g ?: 0f).coerceAtLeast(0f)
        player.volume = if (g != null && g < 0f) Math.pow(10.0, g / 20.0).toFloat() else 1f
        runCatching {
            if (up > 0f) {
                val e = enhancer ?: android.media.audiofx.LoudnessEnhancer(player.audioSessionId).also { enhancer = it }
                e.setTargetGain((up * 100).toInt())
                e.enabled = true
            } else enhancer?.enabled = false
        }
    }

    companion object {
        /** Sets the level of the song playing again (the normalisation settings changed). */
        @Volatile var relevel: () -> Unit = {}
        /** The player's audio session, for Android's equalizer. */
        @Volatile var session = 0
        const val ORDER = "spotcopy.order"
        const val FRONT = "spotcopy.front"
        /** With [ORDER] and [FRONT]: the [fingerprint] of the songs the change is for. */
        const val LIST = "list"
        /** The songs of a queue in one number, to tell whether the player has the same ones in the same order. */
        fun fingerprint(ids: List<String>) = ids.joinToString("\n").hashCode()
        /** Marks a song added with Add to queue; those play before the rest of the list. */
        const val QUEUED = "queued"
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        watch?.let { android.os.Handler(android.os.Looper.getMainLooper()).removeCallbacks(it) }
        watch = null
        spotify?.release()
        spotify = null
        runCatching { enhancer?.release() }
        enhancer = null
        relevel = {}
        Loudness.ready = {}
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
