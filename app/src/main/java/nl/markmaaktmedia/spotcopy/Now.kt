package nl.markmaaktmedia.spotcopy

import androidx.media3.session.SessionCommand
import android.os.Bundle
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken

/**
 * What plays, where and how: the screens' side of the player in [PlaybackService]. Every change in the player
 * comes back here through the media controller, so the app shows the truth also after it was closed and reopened.
 */
object Now {
    private var controller: MediaController? = null

    var queue by mutableStateOf<List<Item>>(emptyList())
    var index by mutableIntStateOf(0)
    /** What plays: the queue's song, or what a taken-over speaker plays (Keep playing this) while the queue waits. */
    val item: Item? get() = if (Follow.on) Follow.item else queue.getOrNull(index)
    var playing by mutableStateOf(false)
    /** How far into the song, as a share of it, and in milliseconds. */
    var position by mutableFloatStateOf(0f)
    var millis by mutableLongStateOf(0L)
    var shuffle by mutableStateOf(false)
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    /** The queue positions that play after this one, in the order they will play (shuffle included). */
    var upNext by mutableStateOf<List<Int>>(emptyList())
    /** Queue positions of songs you added yourself (Add to queue, swipe right): Spotify marks those. */
    var queued by mutableStateOf<Set<Int>>(emptySet())
    /** Who added the song at each place of the queue, when you host a Jam (by place, so the same song twice is told apart). */
    var addedBy by mutableStateOf<Map<Int, String>>(emptyMap())
        private set
    /** The queue position that plays before this one (shuffle counted), or -1. */
    var prevIndex by mutableIntStateOf(-1)
    private var fromList by mutableStateOf<Ref?>(null)
    /** The list the queue plays from; none while a taken-over speaker plays its own queue, so no page shows itself playing. */
    var from: Ref?
        get() = if (Follow.on) null else fromList
        set(v) { fromList = v }
    /** True while a finger drags the position line, so the player's own position does not pull it back. */
    var dragging = false
    private var counted: String? = null

    val onPhone get() = Sonos.active == null && Remote.active == null && !Jam.guest
    // A Sonos group as Spotify names it: the lead room and how many play along ("Marks kamer 2 + 1").
    val device: String get() = Jam.host?.let(Jam::title) ?: Remote.active?.name ?: Sonos.active?.let { s -> Sonos.members.size.takeIf { it > 1 }?.let { "${s.name} + ${it - 1}" } ?: s.name } ?: PHONE
    /** The player here, for [Remote], which moves it along with the phone that plays. */
    val player: Player? get() = controller

    /** Quiet the phone's own player (the queue stays), when a speaker takes over. */
    fun localPause() { controller?.pause() }

    /** Back to the phone: the speaker stops and the song continues here from where it was. */
    fun backToPhone() {
        // Out of a Jam: the host's music plays on there, yours waits here, paused.
        if (Jam.guest) return Jam.leave()
        if (Remote.active != null) return Remote.release()
        // From a taken-over speaker: it plays on, and your own song is back here, paused (as on the Mac).
        if (Sonos.following) return Sonos.letGo()
        val at = Sonos.positionMs
        val wasPlaying = Sonos.playing
        Sonos.stopHere()
        controller?.let { c -> c.seekTo(at); if (wasPlaying) c.play() }
    }

    fun connect(context: Context) {
        if (controller != null) { sync(); return }
        from = from ?: Store.lastFrom
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = sync()
            })
            sync()
            if (Lib.scanned) restore()
        }, ContextCompat.getMainExecutor(context))
    }

    fun disconnect() {
        controller?.release()
        controller = null
    }

    /** Read everything back from the player. Also after the library loaded, so placeholders become real songs. */
    fun sync() {
        val c = controller ?: return
        val media = List(c.mediaItemCount) { c.getMediaItemAt(it) }
        if (media.map { it.mediaId } != queue.map { it.key } || queue.any { it.album.id == "?" }) {
            queue = media.map { m -> Lib.item(m.mediaId) ?: placeholder(m) }
        }
        index = c.currentMediaItemIndex.coerceIn(0, (media.size - 1).coerceAtLeast(0))
        playing = if (Jam.guest) Jam.playing else if (Sonos.active != null) Sonos.playing else if (Remote.active != null) Remote.playing else c.playWhenReady && c.playbackState != Player.STATE_ENDED && c.playbackState != Player.STATE_IDLE
        // Taken over, shuffle and repeat are the speaker's own (its PlayMode), not those of your queue that waits.
        shuffle = if (Follow.on) Follow.shuffle else c.shuffleModeEnabled
        repeat = if (Follow.on) Follow.repeat else c.repeatMode
        // Taken over, the speaker's own queue plays next, not yours: yours waits, out of sight (as on the Mac).
        upNext = if (Follow.on) emptyList() else order(c)
        prevIndex = c.previousMediaItemIndex
        queued = if (Follow.on) emptySet() else media.indices.filter { media[it].mediaMetadata.extras?.getBoolean(PlaybackService.QUEUED) == true }.toSet()
        addedBy = if (Follow.on) emptyMap() else media.indices.mapNotNull { i -> media[i].mediaMetadata.extras?.getString(JamHost.EXTRA_BY)?.let { i to it.substringAfter('\t') } }.toMap()
        autoplay(c)
        measureAhead()
        // A new song goes to the speaker first, so the position read next is already the new song's start.
        if (Sonos.active != null) Sonos.follow(item)
        tick()
        Remote.follow()
        item?.album?.cover?.let(Tints::warm)
        item?.takeIf { it.album.id != "?" }?.let { Lyrics.of(it) }
        upNext.firstOrNull()?.let { queue.getOrNull(it) }?.album?.cover?.let(Tints::warm)
        // What a taken-over speaker plays is counted by the app that put it there, not here; a song of the library still
        // shows in Recents, on its own (Mark, 2026-12-06).
        if (!Follow.on) item?.let { now -> if (playing && now.key != counted && now.album.id != "?") { counted = now.key; Store.countPlay(now.key, now.album.artist) } }
        else item?.takeIf { playing && !it.fromSpeaker && it.key != counted }?.let { now -> counted = now.key; Store.heardElsewhere(now.key) }
        // How long it has been heard, for the listening history on the server.
        if (!Follow.on) heard(item?.track?.seconds?.times(1000L) ?: 0L)
        if (media.isNotEmpty()) Store.saveQueue(Store.SavedQueue(media.map { it.mediaId }, index, c.currentPosition, c.shuffleModeEnabled,
            if (c.shuffleModeEnabled) playOrder(c) else emptyList(), c.repeatMode,
            media.indices.filter { media[it].mediaMetadata.extras?.getBoolean(PlaybackService.QUEUED) == true }.toSet()))
    }

    /** After the library has loaded: when the player is empty, put back the queue from last time (paused). */
    fun restore() {
        val c = controller ?: return
        if (c.mediaItemCount > 0) return
        val saved = Store.savedQueue() ?: return
        // Songs no longer in the library drop out; the rest keep where they were, by their place in the saved queue.
        val kept = saved.keys.withIndex().mapNotNull { (i, k) -> Lib.item(k)?.let { i to it } }
        if (kept.isEmpty()) return
        val place = kept.withIndex().associate { (n, p) -> p.first to n }
        val start = place[saved.index] ?: kept.indexOfFirst { it.first > saved.index }.coerceAtLeast(0)
        c.setMediaItems(kept.map { (i, item) -> media(item, queued = i in saved.queued) }, start, if (place[saved.index] != null) saved.ms else 0)
        c.repeatMode = saved.repeat
        if (saved.shuffle) {
            c.shuffleModeEnabled = true
            // The same shuffled order as before; when songs dropped out, a new one.
            val order = saved.order.mapNotNull(place::get)
            if (order.size == kept.size && order.toSet().size == kept.size) shuffleCommand(c, PlaybackService.ORDER, Bundle().apply { putIntArray("order", order.toIntArray()) })
            else reshuffle()
        }
        c.prepare()
    }

    /** A change of the shuffled order, for the songs the player here has now (the service waits for them when needed). */
    private fun shuffleCommand(c: MediaController, action: String, args: Bundle) {
        args.putInt(PlaybackService.LIST, PlaybackService.fingerprint(List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }))
        c.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)
    }

    /** Every queue position in the order they play with shuffle on. */
    private fun playOrder(c: Player): List<Int> {
        val t = c.currentTimeline
        val out = ArrayList<Int>(t.windowCount)
        var i = t.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET && out.size < t.windowCount) { out += i; i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true) }
        return out
    }

    /**
     * How long this song has been heard, for the listening history, and what plays now, for the server's Now playing.
     * Not a Spotify song: Navidrome doesn't know it.
     */
    private fun heard(durationMs: Long) {
        val key = item?.takeIf { it.album.id != "?" && !Spotify.isSpotify(it.key) }?.key
        Listening.update(key, playing, durationMs)
        PlayingReport.update(key, playing, millis)
    }

    /** Called a few times a second while the player shows, for the position line. */
    fun tick() {
        val c = controller ?: return
        if (dragging) return
        // In a Jam the host plays and counts the listens; here only where it is.
        if (Jam.guest) {
            playing = Jam.playing
            millis = Jam.positionMs()
            val d = Jam.song?.d ?: 0L
            position = if (d > 0) (millis.toFloat() / d).coerceIn(0f, 1f) else 0f
            return
        }
        if (Remote.active != null) {
            playing = Remote.playing
            millis = Remote.positionMs
            val d = Remote.durationMs.takeIf { it > 0 } ?: (item?.track?.seconds?.times(1000L) ?: 0L)
            position = if (d > 0) (millis.toFloat() / d).coerceIn(0f, 1f) else 0f
            // A phone followed as it plays its own music counts that itself.
            if (!Remote.following) heard(d)
            return
        }
        if (Sonos.active != null) {
            playing = Sonos.playing
            millis = Sonos.positionMs
            val d = Sonos.durationMs.takeIf { it > 0 } ?: (item?.track?.seconds?.times(1000L) ?: 0L)
            position = if (d > 0) (millis.toFloat() / d).coerceIn(0f, 1f) else 0f
            // A speaker's play and pause arrive here, not as the player's own events: the time heard follows them.
            if (!Follow.on) heard(d)
            return
        }
        val d = c.duration
        millis = c.currentPosition.coerceAtLeast(0)
        position = if (d > 0) (millis.toFloat() / d).coerceIn(0f, 1f) else 0f
        // While it plays the listen counts as soon as it passes the rule, not only at the next song or a pause.
        heard(d.coerceAtLeast(0))
    }

    private fun order(c: Player): List<Int> {
        val t = c.currentTimeline
        if (t.isEmpty) return emptyList()
        val out = mutableListOf<Int>()
        var i = c.currentMediaItemIndex
        while (out.size < 50) {
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
            if (i == C.INDEX_UNSET) break
            out += i
        }
        return out
    }

    fun play(c: Collection, at: Int, shuffled: Boolean = false) {
        // In a Jam a song you tap goes into the Jam's queue, as Spotify's.
        if (Jam.guest) { c.items.getOrNull(at.coerceAtLeast(0))?.let(Jam::add); return }
        val ctl = controller ?: return
        if (c.items.isEmpty()) return
        // Your own music while a speaker was taken over: it plays on that speaker (Mark).
        Follow.mine()
        ctl.shuffleModeEnabled = shuffled || (ctl.shuffleModeEnabled && at < 0)
        val start = if (at < 0) c.items.indices.random() else at
        ctl.setMediaItems(c.items.map(::media), start, 0)
        if (ctl.shuffleModeEnabled) reshuffle()
        ctl.prepare()
        if (Remote.active != null) Remote.startPlaying() else if (Sonos.active == null) ctl.play() else Sonos.follow(c.items[start])
        from = c.ref
        Store.played(c.ref)
        Store.opened(c.ref)
    }

    fun toggle() {
        // A speaker or the other phone shows the tap at once (the button doesn't wait for their answer).
        if (Jam.guest) { Jam.toggle(); playing = Jam.playing; return }
        if (Sonos.active != null) { Sonos.toggle(); playing = Sonos.playing; return }
        if (Remote.active != null) { Remote.toggle(); playing = Remote.playing; return }
        val c = controller ?: return
        if (c.playWhenReady) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.playbackState == Player.STATE_ENDED) c.seekTo(c.currentMediaItemIndex, 0)
            c.play()
        }
    }

    fun next() { if (Follow.on) Follow.skip(true) else controller?.seekToNext() }
    fun previous() {
        if (Follow.on) return Follow.skip(false)
        // The player here stands still too while a speaker plays: the speaker's position decides.
        if (Sonos.active != null) { if (Sonos.positionMs > 3000) Sonos.seek(0) else controller?.seekToPreviousMediaItem(); return }
        // The player here stands still, so the other phone's position decides between the start of this song and the one before.
        if (Remote.active != null) { if (Remote.positionMs > 3000) Remote.seek(0) else controller?.seekToPreviousMediaItem(); return }
        controller?.seekToPrevious()
    }
    /** The song before, always (a swipe on the cover), not the start of this one. */
    fun previousTrack() { if (Follow.on) Follow.skip(false, always = true) else controller?.seekToPreviousMediaItem() }
    fun seek(share: Float) {
        if (Jam.guest) { Jam.song?.let { Jam.seek((share * it.d).toLong()) }; return }
        if (Remote.active != null) { item?.let { Remote.seek((share * (Remote.durationMs.takeIf { d -> d > 0 } ?: it.track.seconds * 1000L)).toLong()) }; return }
        if (Sonos.active != null) { item?.let { Sonos.seek((share * (Sonos.durationMs.takeIf { d -> d > 0 } ?: it.track.seconds * 1000L)).toLong()) }; return }
        controller?.let { if (it.duration > 0) it.seekTo((share * it.duration).toLong()) }
    }
    fun seekMs(ms: Long) { if (Jam.guest) Jam.seek(ms) else if (Remote.active != null) Remote.seek(ms) else if (Sonos.active != null) Sonos.seek(ms) else controller?.seekTo(ms) }
    /**
     * The speaker went on to another song of its queue by itself: the paused player here goes to that song too (the
     * first time it comes next, else the nearest), so the screens and Back to phone are right. False when it isn't here.
     */
    fun moveTo(key: String): Boolean {
        val c = controller ?: return false
        val i = upNext.firstOrNull { queue.getOrNull(it)?.key == key }
            ?: queue.indices.filter { queue[it].key == key }.minByOrNull { kotlin.math.abs(it - index) } ?: return false
        c.seekTo(i, 0)
        return true
    }
    fun jump(i: Int) { if (Follow.on) return; controller?.let { it.seekTo(i, 0); if (Remote.active != null) Remote.startPlaying() else if (Sonos.active == null) it.play() } }
    /** With Volume normalisation on: find the loudness of the song playing and the next two before they play. */
    fun measureAhead() {
        if (!Prefs.normalise) return
        Loudness.ahead(listOfNotNull(item) + upNext.take(2).mapNotNull { queue.getOrNull(it) })
    }

    private var autoFor: String? = null

    /**
     * Spotify's Autoplay: when the song playing is the last one the queue will play (shuffle and repeat counted), songs
     * like it (its radio, without what is already in the queue) are added after it, so the music doesn't stop.
     */
    private fun autoplay(c: MediaController) {
        if (!Prefs.autoplay || c.mediaItemCount == 0 || c.hasNextMediaItem() || !c.playWhenReady) return
        val key = c.currentMediaItem?.mediaId ?: return
        if (autoFor == key) return
        autoFor = key
        val have = List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }.toSet()
        val more = Lib.open(Ref.Radio(key, song = true)).items.filter { it.key !in have }.take(20)
        if (more.isEmpty()) return
        val start = c.mediaItemCount
        c.addMediaItems(more.map(::media))
        if (c.shuffleModeEnabled) shuffleCommand(c, PlaybackService.FRONT, Bundle().apply { putInt("start", start); putInt("count", more.size) })
    }

    fun toggleShuffle() { if (Follow.on) return Follow.toggleShuffle(); controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled; if (it.shuffleModeEnabled) reshuffle() } }

    /**
     * A new shuffled order in the chosen Shuffle style, the song playing now first and songs added to the queue right
     * after it. "Standard": every order as likely. "Fewer repeats": each song is drawn with a weight that grows with
     * how long ago it last played (a song from the last hour 0.01, today about 0.05, two weeks or never 1) and shrinks
     * with how often you play it, so what you just or often heard ends up late (weighted random order, Efraimidis and
     * Spirakis).
     */
    fun reshuffle() {
        val c = controller ?: return
        if (!c.shuffleModeEnabled || c.mediaItemCount < 2) return
        val cur = c.currentMediaItemIndex.coerceAtLeast(0)
        val now = System.currentTimeMillis() / 1000
        val rest = (0 until c.mediaItemCount).filter { it != cur }
        val queued = rest.filter { c.getMediaItemAt(it).mediaMetadata.extras?.getBoolean(PlaybackService.QUEUED) == true }
        val others = rest - queued.toSet()
        val drawn = if (Prefs.shuffleStyle == 1) others.shuffled() else Shuffle.weighted(others, { i ->
            val key = c.getMediaItemAt(i).mediaId
            Shuffle.weight(Store.lastPlayed[key], Store.songPlays[key] ?: 0, now)
        })
        val order = (listOf(cur) + queued + drawn).toIntArray()
        shuffleCommand(c, PlaybackService.ORDER, Bundle().apply { putIntArray("order", order) })
    }

    /** Off, then the whole list, then this one song, as Spotify's repeat button goes round. */
    fun cycleRepeat() {
        if (Follow.on) return Follow.cycleRepeat()
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    /** Right after the song that plays, as "Play next"; "Add to queue" goes after what was queued before. */
    fun playNext(items: List<Item>) { controller?.let { c -> if (c.mediaItemCount == 0) return play(listCollection(items), 0); c.addMediaItems(c.currentMediaItemIndex + 1, items.map(::media)) } }
    /**
     * Add to queue as Spotify does it: the songs play right after this one, after what was queued before them, and
     * before the rest of the list. With shuffle on the player is told to keep them there.
     */
    /** A song a guest added to the Jam you host: after the songs already queued, with who added it (gid and name). */
    fun addFromJam(item: Item, gid: String, who: String) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(listCollection(listOf(item)), 0)
        var at = c.currentMediaItemIndex + 1
        while (at < c.mediaItemCount && c.getMediaItemAt(at).mediaMetadata.extras?.getBoolean(PlaybackService.QUEUED) == true) at++
        c.addMediaItems(at, listOf(media(item, queued = true, by = "$gid\t$who")))
        if (c.shuffleModeEnabled) shuffleCommand(c, PlaybackService.FRONT, Bundle().apply { putInt("start", at); putInt("count", 1) })
    }

    fun addToQueue(items: List<Item>) {
        if (Jam.guest) { items.forEach(Jam::add); return }
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(listCollection(items), 0)
        var at = c.currentMediaItemIndex + 1
        while (at < c.mediaItemCount && c.getMediaItemAt(at).mediaMetadata.extras?.getBoolean(PlaybackService.QUEUED) == true) at++
        c.addMediaItems(at, items.map { media(it, queued = true) })
        if (c.shuffleModeEnabled) shuffleCommand(c, PlaybackService.FRONT, Bundle().apply { putInt("start", at); putInt("count", items.size) })
    }

    /**
     * Puts the songs after this one in a new order ([next] holds queue positions, in the order they should play).
     * Without shuffle the songs move; with shuffle the player gets a new shuffled order.
     */
    fun reorder(next: List<Int>) {
        val c = controller ?: return
        if (next == upNext) return
        if (!c.shuffleModeEnabled) {
            val cur = c.currentMediaItemIndex
            val now = upNext.toMutableList()
            for (k in next.indices) {
                val j = now.indexOf(next[k])
                if (j < 0 || j == k) continue
                c.moveMediaItem(cur + 1 + j, cur + 1 + k)
                now.add(k, now.removeAt(j))
            }
        } else {
            val t = c.currentTimeline
            val all = mutableListOf<Int>()
            var i = t.getFirstWindowIndex(true)
            while (i != C.INDEX_UNSET) { all += i; i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true) }
            val at = all.indexOf(c.currentMediaItemIndex) + 1
            if (at <= 0 || at + next.size > all.size) return
            for (k in next.indices) all[at + k] = next[k]
            shuffleCommand(c, PlaybackService.ORDER, Bundle().apply { putIntArray("order", all.toIntArray()) })
        }
    }
    /**
     * Someone else changed the speaker's queue this phone plays on (another app that follows it, the Sonos app): the
     * songs after this one go in the speaker's order ([after], by key), and those taken out there ([gone]) leave the
     * queue here. Songs the speaker doesn't have (further than it was given, or it can't get them) keep their order after.
     */
    fun takeOrder(after: List<String>, gone: List<String>) {
        val c = controller ?: return
        val drop = HashSet<Int>()
        gone.forEach { k -> upNext.firstOrNull { it !in drop && queue.getOrNull(it)?.key == k }?.let(drop::add) }
        drop.sortedDescending().forEach(c::removeMediaItem)
        if (drop.isNotEmpty()) sync()
        val used = HashSet<Int>()
        val wanted = after.mapNotNull { k -> upNext.firstOrNull { it !in used && queue.getOrNull(it)?.key == k }?.also(used::add) }
        reorder(wanted + upNext.filter { it !in used })
    }
    fun remove(i: Int) { controller?.removeMediaItem(i) }
    fun move(from: Int, to: Int) { controller?.moveMediaItem(from, to) }

    private fun listCollection(items: List<Item>) = Collection(Ref.Liked, Kind.Playlist, "Queue", "", "", Art.Blank, 0, items)

    fun liked(i: Item) = Lib.isLiked(i)
    fun toggleLike(i: Item) = Lists.like(i, !liked(i))

    private fun media(i: Item, queued: Boolean = false, by: String? = null): MediaItem {
        val art: Uri? = when (val c = i.album.cover) { is Uri -> c; is String -> c.toUri(); else -> null }
        return MediaItem.Builder()
            .setMediaId(i.key)
            .setUri(i.track.uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(i.track.uri.toUri()).build())
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(i.track.title).setArtist(i.track.artistLine()).setAlbumTitle(i.album.title)
                    .setAlbumArtist(i.album.artist).setArtworkUri(art).setTrackNumber(i.track.number).setIsPlayable(true)
                    .apply { if (queued) setExtras(Bundle().apply { putBoolean(PlaybackService.QUEUED, true); by?.let { putString(JamHost.EXTRA_BY, it) } }) }.build(),
            )
            .build()
    }

    private fun placeholder(m: MediaItem): Item {
        val md = m.mediaMetadata
        val artist = md.artist?.toString() ?: ""
        return Item(Track(m.mediaId, md.title?.toString() ?: "", 0, artist, md.trackNumber ?: 0, ""), Album("?", md.albumTitle?.toString() ?: "", md.albumArtist?.toString() ?: artist, "", md.artworkUri, emptyList()))
    }
}

/** The name for playing on the phone itself. */
const val PHONE = "This phone"
