package nl.markmaaktmedia.spotcopy

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.roundToInt

/**
 * The player Android sees in the media session. While a Sonos speaker or another phone plays, the player here stands
 * still with the queue, so on its own the quick settings, lock screen and notification would say paused. This one tells
 * Android what you actually hear instead: playing or paused, where in the song, and a remote device with that volume,
 * so the volume keys, Android's volume bar and Drip's island work on the speaker or phone (as PixelPlayer does, in the
 * other phone's own volume steps). Play, pause and seeks from Android go there; the app's own screens still drive the
 * player here as before.
 */
@OptIn(UnstableApi::class)
class SessionPlayer(player: Player, private val ownPackage: String) : ForwardingPlayer(player) {
    var session: MediaSession? = null
    private val listeners = CopyOnWriteArraySet<Player.Listener>()

    init {
        // The player here passes on its own (local) device and volume now and then; while the music plays elsewhere the
        // session would take that and the volume keys would go back to this phone. Right after, the remote one is told again.
        player.addListener(object : Player.Listener {
            override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) = again()
            override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) = again()
            override fun onAudioAttributesChanged(audioAttributes: androidx.media3.common.AudioAttributes) = again()
        })
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private fun again() {
        if (!elsewhere) return
        main.post { told = emptyList(); check() }
    }

    override fun addListener(listener: Player.Listener) {
        super.addListener(listener)
        listeners += listener
    }

    override fun removeListener(listener: Player.Listener) {
        super.removeListener(listener)
        listeners -= listener
    }

    private val elsewhere: Boolean get() = Sonos.active != null || Remote.active != null
    private val there: Boolean get() = if (Sonos.active != null) Sonos.playing else Remote.playing
    private val thereMs: Long get() = if (Sonos.active != null) Sonos.positionMs else Remote.positionMs
    private val thereDuration: Long get() = if (Sonos.active != null) Sonos.durationMs else Remote.durationMs

    /** The call comes from Android (quick settings, lock screen, headphones, Drip), not from the app's own screens. */
    private val fromOutside: Boolean
        get() {
            val s = session ?: return true
            val c = s.controllerForCurrentRequest ?: return true
            return c.packageName != ownPackage || s.isMediaNotificationController(c)
        }
    private val steer: Boolean get() = elsewhere && fromOutside

    /** A taken-over speaker's song, for the notification, lock screen and Drip, while your own queue waits underneath. */
    private fun followed(): androidx.media3.common.MediaMetadata? {
        val item = Sonos.followItem?.takeIf { Sonos.following } ?: return null
        val art = when (val c = item.album.cover) { is android.net.Uri -> c; is String -> android.net.Uri.parse(c); else -> null }
        return androidx.media3.common.MediaMetadata.Builder().setTitle(item.track.title).setArtist(item.track.artistLine())
            .setAlbumTitle(item.album.title).setArtworkUri(art).setIsPlayable(true).build()
    }

    override fun getMediaMetadata(): androidx.media3.common.MediaMetadata = followed() ?: super.getMediaMetadata()

    override fun getPlayWhenReady() = if (elsewhere) there else super.getPlayWhenReady()
    override fun isPlaying() = if (elsewhere) there else super.isPlaying()
    override fun getPlaybackState() = if (elsewhere && mediaItemCount > 0) Player.STATE_READY else super.getPlaybackState()
    override fun getPlaybackSuppressionReason() = if (elsewhere) Player.PLAYBACK_SUPPRESSION_REASON_NONE else super.getPlaybackSuppressionReason()
    override fun getCurrentPosition() = if (elsewhere) thereMs else super.getCurrentPosition()
    override fun getContentPosition() = if (elsewhere) thereMs else super.getContentPosition()
    override fun getBufferedPosition() = if (elsewhere) thereMs else super.getBufferedPosition()
    override fun getContentBufferedPosition() = if (elsewhere) thereMs else super.getContentBufferedPosition()
    override fun getTotalBufferedDuration() = if (elsewhere) 0L else super.getTotalBufferedDuration()
    override fun getDuration() = if (elsewhere && thereDuration > 0) thereDuration else super.getDuration()
    override fun getContentDuration() = if (elsewhere && thereDuration > 0) thereDuration else super.getContentDuration()

    override fun play() { if (steer) { if (!there) Now.toggle() } else super.play() }
    override fun pause() { if (steer) { if (there) Now.toggle() } else super.pause() }
    override fun setPlayWhenReady(playWhenReady: Boolean) { if (steer) { if (playWhenReady != there) Now.toggle() } else super.setPlayWhenReady(playWhenReady) }
    override fun seekTo(positionMs: Long) { if (steer) Now.seekMs(positionMs) else super.seekTo(positionMs) }
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (steer && mediaItemIndex == currentMediaItemIndex) Now.seekMs(positionMs) else super.seekTo(mediaItemIndex, positionMs)
    }
    override fun seekForward() { if (steer) Now.seekMs(thereMs + seekForwardIncrement) else super.seekForward() }
    override fun seekBack() { if (steer) Now.seekMs((thereMs - seekBackIncrement).coerceAtLeast(0)) else super.seekBack() }
    // The position here stands still, so the speaker's or phone's decides between the start of the song and the one before.
    override fun seekToPrevious() { if (steer) Now.previous() else super.seekToPrevious() }

    // Volume: the other phone in its own steps, a speaker (or the whole group) from 0 to 100.

    private val phoneSteps: Int get() = Remote.steps.takeIf { it > 0 } ?: 15
    private val grouped: Boolean get() = Sonos.members.size > 1

    override fun getDeviceInfo(): DeviceInfo = when {
        Remote.active != null -> DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(phoneSteps).build()
        Sonos.active != null -> DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(100).build()
        else -> super.getDeviceInfo()
    }

    override fun getDeviceVolume(): Int = when {
        Remote.active != null -> (Remote.volume * phoneSteps / 100f).roundToInt()
        Sonos.active != null -> if (grouped) Sonos.groupVolume else Sonos.volume
        else -> super.getDeviceVolume()
    }

    override fun isDeviceMuted() = if (elsewhere) false else super.isDeviceMuted()

    private fun setThere(volume: Int) {
        when {
            Remote.active != null -> Remote.changeVolume((volume.coerceIn(0, phoneSteps) * 100f / phoneSteps).roundToInt())
            grouped -> Sonos.setGroupVolume(volume.coerceIn(0, 100))
            else -> Sonos.changeVolume(volume.coerceIn(0, 100))
        }
    }

    private fun stepThere(up: Boolean) {
        if (Remote.active != null) Remote.adjustVolume(up) else setThere(deviceVolume + if (up) SONOS_STEP else -SONOS_STEP)
    }

    override fun setDeviceVolume(volume: Int, flags: Int) { if (elsewhere) setThere(volume) else super.setDeviceVolume(volume, flags) }
    @Deprecated("Deprecated in Java")
    override fun setDeviceVolume(volume: Int) { if (elsewhere) setThere(volume) else @Suppress("DEPRECATION") super.setDeviceVolume(volume) }
    override fun increaseDeviceVolume(flags: Int) { if (elsewhere) stepThere(true) else super.increaseDeviceVolume(flags) }
    @Deprecated("Deprecated in Java")
    override fun increaseDeviceVolume() { if (elsewhere) stepThere(true) else @Suppress("DEPRECATION") super.increaseDeviceVolume() }
    override fun decreaseDeviceVolume(flags: Int) { if (elsewhere) stepThere(false) else super.decreaseDeviceVolume(flags) }
    @Deprecated("Deprecated in Java")
    override fun decreaseDeviceVolume() { if (elsewhere) stepThere(false) else @Suppress("DEPRECATION") super.decreaseDeviceVolume() }
    override fun setDeviceMuted(muted: Boolean, flags: Int) { if (elsewhere) { if (muted) setThere(0) } else super.setDeviceMuted(muted, flags) }

    override fun getAvailableCommands(): Player.Commands {
        val commands = super.getAvailableCommands()
        return if (elsewhere) commands.buildUpon().addAll(*VOLUME_COMMANDS).build() else commands
    }

    override fun isCommandAvailable(command: Int) = (elsewhere && command in VOLUME_COMMANDS) || super.isCommandAvailable(command)

    // Telling Android: the player here doesn't hear what happens on the speaker or phone, so changes are looked for.

    private var told: List<Any?> = listOf(false)

    /**
     * Called a few times a second: when where or how it plays elsewhere changed, the session and with it Android hear of
     * it. Playing here, the player tells Android itself; only the moment it comes back here is passed on once.
     */
    fun check() {
        if (!elsewhere && told.firstOrNull() == false) return
        val name = Remote.active?.name ?: Sonos.active?.name
        val now = listOf(elsewhere, playWhenReady, playbackState, deviceVolume, deviceInfo.maxVolume, name, if (elsewhere) thereDuration else 0L, Sonos.followItem?.key)
        val moved = elsewhere && there && kotlin.math.abs(thereMs - expectedMs()) > 2500
        if (now == told && !moved) return
        val nameChanged = told.getOrNull(5) != name || told.size < 2
        val songChanged = told.getOrNull(7) != now[7]
        told = now
        toldMs = thereMs; toldAt = android.os.SystemClock.elapsedRealtime(); toldPlaying = elsewhere && there
        val commands = availableCommands
        val info = deviceInfo
        val volume = deviceVolume
        val state = playbackState
        val pwr = playWhenReady
        val playing = isPlaying
        // The new spot, so the quick settings' bar jumps along with a seek or a new song over there.
        val i = currentMediaItemIndex
        val spot = Player.PositionInfo(null, i, currentMediaItem, null, i, currentPosition, contentPosition, androidx.media3.common.C.INDEX_UNSET, androidx.media3.common.C.INDEX_UNSET)
        listeners.forEach {
            it.onAvailableCommandsChanged(commands)
            it.onDeviceInfoChanged(info)
            it.onDeviceVolumeChanged(volume, false)
            it.onPlaybackStateChanged(state)
            it.onPlayWhenReadyChanged(pwr, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            it.onIsPlayingChanged(playing)
            it.onPositionDiscontinuity(spot, spot, Player.DISCONTINUITY_REASON_SEEK)
            if (songChanged) it.onMediaMetadataChanged(mediaMetadata)
        }
        // Drip shows the speaker's or phone's name with the volume in its island, as with PixelPlayer.
        if (nameChanged) session?.setSessionExtras(Bundle().apply { name?.let { putString(DRIP_REMOTE_NAME, it) } })
    }

    // Where Android thinks the song is, since it was last told: it runs on by the clock while playing.
    private var toldMs = 0L
    private var toldAt = 0L
    private var toldPlaying = false
    private fun expectedMs() = if (toldPlaying) toldMs + (android.os.SystemClock.elapsedRealtime() - toldAt) else toldMs

    private companion object {
        const val SONOS_STEP = 2
        const val DRIP_REMOTE_NAME = "nl.markmaaktmedia.drip.REMOTE_NAME"
        val VOLUME_COMMANDS = intArrayOf(Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)
    }
}
