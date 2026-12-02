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
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        // A Spotify song is silence of its length here (SpotifySilence) while the Spotify app plays it (SpotifyBridge).
        val sources = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(SpotifySilence.Factory(androidx.media3.datasource.DefaultDataSource.Factory(this)))
        val player = ExoPlayer.Builder(this, renderers, sources)
            .setAudioAttributes(attributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        spotify = SpotifyBridge(this, player, attributes)
        // The equalizer in Settings opens Android's own for this player's audio.
        Companion.session = player.audioSessionId
        // Volume normalisation: each song's level is set when it starts, and again once its loudness is found.
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = level(player)
        })
        Loudness.ready = { key -> main.post { if (player.currentMediaItem?.mediaId == key) level(player) } }
        relevel = { main.post { level(player) } }
        level(player)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Android sees the music where it plays: on a speaker or another phone too (SessionPlayer).
        val shown = SessionPlayer(player, packageName)
        session = MediaSession.Builder(this, shown)
            .setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(
                            MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(SessionCommand(ORDER, Bundle.EMPTY)).add(SessionCommand(FRONT, Bundle.EMPTY)).build(),
                        ).build()

                override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                    when (command.customAction) {
                        ORDER -> args.getIntArray("order")?.let { order(player, it) }
                        FRONT -> front(player, args.getInt("start"), args.getInt("count"))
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
