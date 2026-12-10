package nl.markmaaktmedia.spotcopy

/**
 * Keep playing this, on a Sonos group ([Sonos]) or on another phone that plays its own music ([Remote], Mark
 * 2026-12-10): what plays there and its queue, the same for every screen. Your own song and queue wait here, paused.
 */
object Follow {
    val on: Boolean get() = Sonos.following || Remote.following
    private val phone: Boolean get() = Remote.following

    val item: Item? get() = if (phone) Remote.followItem else Sonos.followItem
    /** Where the music comes from, after "Playing from": the Sonos queue, Spotify, the radio, or the phone's name. */
    val source: String get() = if (phone) Remote.active?.name.orEmpty() else Sonos.followSource.label
    val queue: List<Item> get() = if (phone) Remote.followQueue else Sonos.followQueue
    /** Where it plays in [queue], from 0; -1 when not known. */
    val at: Int get() = if (phone) Remote.followAt else Sonos.followAt
    /** The songs that come next, as positions in [queue]. */
    val next: List<Int> get() = if (phone) Remote.followNext else Sonos.followNext
    val playsOn: String? get() = if (phone) null else Sonos.playsOn
    val shuffle: Boolean get() = if (phone) false else Sonos.followShuffle
    val repeat: Int get() = if (phone) 0 else Sonos.followRepeat

    fun jump(i: Int) = if (phone) Remote.followJump(i) else Sonos.followJump(i)
    fun move(from: Int, to: Int) = if (phone) Remote.followMove(from, to) else Sonos.followMove(from, to)
    fun remove(i: Int) = if (phone) Remote.followRemove(i) else Sonos.followRemove(i)
    fun playNext(i: Int) = if (phone) Remote.followPlayNext(i) else Sonos.followPlayNext(i)
    fun clear() = if (phone) Remote.followClear() else Sonos.followClear()
    /** Next, or the one before (back to the start when it has played a few seconds). */
    fun skip(forward: Boolean, always: Boolean = false) = if (phone) Remote.followSkip(forward) else Sonos.skip(forward, always)
    // PixelPlayer has no shuffle or repeat to set from here: it shuffles by putting its queue in another order.
    fun toggleShuffle() = if (phone) Toast.show("Shuffle and repeat for $source are set there") else Sonos.followToggleShuffle()
    fun cycleRepeat() = if (phone) Toast.show("Shuffle and repeat for $source are set there") else Sonos.followCycleRepeat()

    /** A song of your own while something else was taken over: it plays there, as Play my music here would. */
    fun mine() { Sonos.mine(); Remote.mine() }
}
