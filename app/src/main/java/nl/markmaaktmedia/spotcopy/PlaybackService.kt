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

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        // The equalizer in Settings opens Android's own for this player's audio.
        Companion.session = player.audioSessionId
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player)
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
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_stat) })
    }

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

    companion object {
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
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
