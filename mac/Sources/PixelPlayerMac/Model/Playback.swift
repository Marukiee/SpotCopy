import AVFoundation
import AppKit
import MediaPlayer
import PixelPlayerKit

/// Plays songs on this Mac: the local file when there is one, otherwise the stream from the server.
/// Songs the listener queued play first, then the rest of what was started. Media keys and Control Center
/// work through the system's now playing center.
@MainActor
final class Playback {
    static let shared = Playback()

    private let player = AVPlayer()
    private var timeObserver: Any?
    private var endObserver: NSObjectProtocol?
    /// Songs played before the current one, oldest first.
    private(set) var history: [Song] = []
    /// Real listening time of the song that plays, for counting the listen (spec section 4).
    private var listenedMs = 0
    private var lastTick: Double?
    private var lastReport = Date.distantPast
    private var lastSave = Date.distantPast
    /// Seeks on their way; the clock's reports are stale until they land.
    private var seeking = 0
    private var model: PlayerModel { PlayerModel.shared }

    private init() {
        player.automaticallyWaitsToMinimizeStalling = true
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.1, preferredTimescale: 600), queue: .main) { [weak self] time in
            MainActor.assumeIsolated { self?.tick(time.seconds) }
        }
        endObserver = NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main) { [weak self] note in
            MainActor.assumeIsolated {
                guard let self, (note.object as? AVPlayerItem) === self.player.currentItem else { return }
                self.next(automatic: true)
            }
        }
        setUpRemoteCommands()
        // macOS sends the media keys to the app that says it plays. That is said for every song and every play or pause,
        // wherever the sound comes from: this Mac, the speakers or a phone (before, only this Mac's own sound counted, so
        // with Sonos the keys went to Spotify; Mark, 2026-11-27). The song from last time counts from the start.
        if !Debug.active {
            // A song of the queue picked in the notch or Control Center plays, as a click on it in the queue does.
            NowPlayingQueueSource.shared.onPlayOffset = { offset in
                DispatchQueue.main.async { MainActor.assumeIsolated { Playback.shared.playQueued(offset: offset) } }
            }
            updateNowPlaying()
            watchNowPlaying()
        }
        NotificationCenter.default.addObserver(forName: NSApplication.willTerminateNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { PlayerModel.shared.saveNowPlaying() }
        }
    }

    /// Where a song plays from on the Mac: the local file wins over the server copy.
    func url(for song: Song) -> URL? {
        if let local = song.source.localURL, FileManager.default.fileExists(atPath: local.path) { return local }
        guard let id = song.source.serverID, let client = Library.shared.client else { return nil }
        // To the address that answers now (home or Tailscale); a speaker gets its own (see SonosOutput).
        return client.reach(client.streamURL(id: id))
    }

    /// Starts a song, with the rest of the list it came from as what plays after it.
    func play(_ song: Song, in context: [Song] = []) {
        if let index = context.firstIndex(of: song) {
            model.upNext = Array(context[(index + 1)...])
        }
        start(song)
    }

    /// `remember` puts the song that played into the history; going back does not, it goes to the front of the queue.
    private func start(_ song: Song, at seconds: Double = 0, remember: Bool = true, automatic: Bool = false) {
        endListen()
        model.playOnSpeaker = false
        if remember { model.songStep = 1 }
        // What a speaker or phone played while it was followed is not your history.
        let following = Following.active
        if remember, !following, model.current.id != "" && model.current.id != song.id { history.append(model.current) }
        model.current = song
        model.position = seconds
        // A song of your own while a speaker was taken over: it plays there (Mark, 2026-12-02). On a phone followed, the
        // Mac takes the phone over to play it, with your queue (Mark, 2026-12-10).
        let followed = SonosFollower.shared.active ? SonosFollower.shared.handBack(song) : nil
        let followedPhone = PhoneFollower.shared.active ? PhoneFollower.shared.handBack() : nil
        guard !Library.shared.isSample else { return }
        // To the top of Recently played (Mark, 2026-12-02).
        ListenHistory.shared.record(song, from: model.historySource(for: song))
        model.saveNowPlaying()
        // On a phone the phone plays; the Mac only tells it what.
        if let followed { SpotifyAppPlayer.shared.stop(); SonosOutput.shared.playMine(on: followed); return }
        if let followedPhone { SpotifyAppPlayer.shared.stop(); RemoteController.shared.connect(followedPhone); return }
        if RemoteController.shared.controlsPlayback { SpotifyAppPlayer.shared.stop(); RemoteController.shared.userChangedTrack(); return }
        if SonosOutput.shared.controlsPlayback { SpotifyAppPlayer.shared.stop(); SonosOutput.shared.userChangedTrack(); return }
        if song.isSpotify {
            // On this Mac a Spotify song plays through the Spotify app in the background (Mark, 2026-12-02); without the
            // app it can only play on Sonos.
            if SpotifyAppPlayer.shared.isInstalled { playThroughSpotify(song, at: seconds) } else { spotifyHere(song, automatic: automatic) }
            return
        }
        SpotifyAppPlayer.shared.stop()
        guard let url = url(for: song) else { return }
        player.replaceCurrentItem(with: AVPlayerItem(url: url))
        player.volume = Debug.active ? 0 : Float(model.volume / 100)
        if seconds > 0 {
            // Exactly to the saved spot, and the new item's first reports (still at 0:00) are ignored until it is there,
            // so the bar does not flash to the start and jump back.
            seeking += 1
            let tolerance = CMTime(seconds: 0.05, preferredTimescale: 600)
            player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600), toleranceBefore: tolerance, toleranceAfter: tolerance) { [weak self] _ in
                DispatchQueue.main.async { MainActor.assumeIsolated { self?.seeking -= 1; self?.lastTick = nil } }
            }
        }
        player.play()
        model.isPlaying = true
        updateNowPlaying()
        report("starting")
        report("playing")
    }

    /// A Spotify song on this Mac: the Spotify app plays it hidden, SpotCopy's own player stays silent meanwhile.
    private func playThroughSpotify(_ song: Song, at seconds: Double) {
        player.replaceCurrentItem(with: nil)
        SpotifyAppPlayer.shared.play(song, at: seconds)
        model.isPlaying = true
        updateNowPlaying()
    }

    /// A Spotify song on this Mac without the Spotify app: reached by itself it is passed (as on the phone); picked, it waits
    /// while Connect opens, and plays as soon as a speaker is chosen.
    private func spotifyHere(_ song: Song, automatic: Bool) {
        player.replaceCurrentItem(with: nil)
        if automatic, !model.userQueue.isEmpty || !model.upNext.isEmpty {
            model.notice = "\(song.title) is from Spotify, which plays on Sonos only. Skipped."
            next(automatic: true)
            return
        }
        model.isPlaying = false
        model.playOnSpeaker = true
        model.notice = "Spotify songs play on your Sonos speakers. Pick one in Connect."
        if !model.showDevices { model.showDevices = true }
        updateNowPlaying()
    }

    /// The listen of the song that played ends here: it goes into the queue when it was long enough.
    private func endListen() {
        if listenedMs > 0, !model.current.id.isEmpty { ScrobbleQueue.shared.record(song: model.current, listenedMs: listenedMs) }
        listenedMs = 0
        lastTick = nil
    }

    func setPlaying(_ playing: Bool) {
        guard !Library.shared.isSample else { return }
        if let followed = Following.current { followed.setPlaying(playing); updateNowPlaying(); return }
        if RemoteController.shared.controlsPlayback { RemoteController.shared.setPlaying(playing); return }
        if SonosOutput.shared.controlsPlayback { SonosOutput.shared.setPlaying(playing); return }
        if SpotifyAppPlayer.shared.active {
            SpotifyAppPlayer.shared.setPlaying(playing)
            model.isPlaying = playing
            if !playing { model.saveNowPlaying() }
            updateNowPlaying()
            return
        }
        if player.currentItem == nil, playing, model.current.id != "" { start(model.current, at: model.position); return }
        playing ? player.play() : player.pause()
        if !playing { model.saveNowPlaying() }
        lastTick = nil
        updateNowPlaying()
        report(playing ? "playing" : "paused")
    }

    func seek(to seconds: Double) {
        guard !Library.shared.isSample else { return }
        // The bar goes to the new place at once, also while paused: it follows the clock, which stands still in a pause,
        // so back to the start moved the dot only when playing went on (Mark, 2026-12-02).
        model.position = seconds
        // Control Center shows the new place too when the speakers or a phone play.
        defer { updateNowPlaying() }
        if let followed = Following.current { followed.seek(toMs: Int(seconds * 1000)); return }
        if RemoteController.shared.controlsPlayback { RemoteController.shared.seek(to: seconds); return }
        if SonosOutput.shared.controlsPlayback { SonosOutput.shared.seek(toMs: Int(seconds * 1000)); return }
        if SpotifyAppPlayer.shared.active { SpotifyAppPlayer.shared.seek(to: seconds); return }
        // While the seek is on its way the clock still reports the old place; those reports are ignored, so the lyrics and
        // the bar go straight to the new place instead of back and forth.
        seeking += 1
        let tolerance = CMTime(seconds: 0.05, preferredTimescale: 600)
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600), toleranceBefore: tolerance, toleranceAfter: tolerance) { [weak self] _ in
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.seeking -= 1; self?.lastTick = nil } }
        }
    }

    func setVolume(_ value: Double) {
        if let followed = Following.current { followed.setVolume(value); return }
        if RemoteController.shared.controlsPlayback { RemoteController.shared.setVolume(value); return }
        if SonosOutput.shared.controlsPlayback { SonosOutput.shared.setMacVolume(value); return }
        SpotifyAppPlayer.shared.setVolume(value)
        // Scripted runs stay silent: they play real audio, and nobody at the Mac asked for it.
        player.volume = Debug.active ? 0 : Float(value / 100)
    }

    /// The next song: one the listener queued first, then the rest of the list.
    func next(automatic: Bool = false) {
        // A speaker or phone followed goes on with its own queue.
        if let followed = Following.current { if !automatic { followed.next() }; return }
        // Repeat one: the song that ended starts again; a press on next still goes on.
        if automatic, model.repeatMode == .one, !model.current.id.isEmpty, !model.current.isSpotify {
            start(model.current)
            return
        }
        if !model.userQueue.isEmpty {
            start(model.userQueue.removeFirst(), automatic: automatic)
        } else if !model.upNext.isEmpty {
            start(model.upNext.removeFirst(), automatic: automatic)
        } else if automatic, model.repeatMode == .all, let first = history.first, !first.isSpotify {
            start(first)
        } else if automatic, model.fillAutoplay(), !model.upNext.isEmpty {
            // Nothing was waiting (the queue was cleared during the last song): Autoplay goes on now.
            start(model.upNext.removeFirst(), automatic: automatic)
        } else if automatic {
            report("stopped", positionMs: model.current.seconds * 1000)
            endListen()
            model.isPlaying = false
        }
    }

    /// Whether sound comes out of this Mac right now.
    var isPlayingHere: Bool { player.rate > 0 }

    /// A phone takes over: the Mac stops its own sound, and what it played so far counts as a listen.
    func handOff() {
        SpotifyAppPlayer.shared.stop()
        if player.rate > 0 { report("paused") }
        endListen()
        player.pause()
        player.replaceCurrentItem(with: nil)
        updateNowPlaying()
    }

    /// The phone moved to another song by itself (the song ended, or someone used the phone). The queue here follows,
    /// without starting anything: the phone plays, the Mac only shows it.
    func follow(to id: String) {
        if let i = model.userQueue.firstIndex(where: { $0.id == id }) {
            history.append(model.current)
            history += model.userQueue[..<i]
            model.current = model.userQueue[i]
            model.userQueue.removeFirst(i + 1)
        } else if let i = model.upNext.firstIndex(where: { $0.id == id }) {
            history.append(model.current)
            history += model.userQueue + model.upNext[..<i]
            model.userQueue = []
            model.current = model.upNext[i]
            model.upNext.removeFirst(i + 1)
        } else if let i = history.lastIndex(where: { $0.id == id }) {
            model.upNext.insert(contentsOf: Array(history[(i + 1)...]) + [model.current], at: 0)
            model.current = history[i]
            history.removeSubrange(i...)
        }
        updateNowPlaying()
    }

    /// The listener picked a song further on in the queue: it plays now, and the songs before it count as passed.
    func jump(to id: String) {
        // A speaker or phone followed: it plays that song of its own queue.
        if let followed = Following.current { followed.playQueued(id); return }
        endListen()
        follow(to: id)
        start(model.current)
    }

    /// Back to the start of the song, or to the one before when it has only just begun.
    func previous() {
        if let followed = Following.current { followed.previous(); return }
        if model.position > 3 || history.isEmpty {
            seek(to: 0)
        } else {
            // One step back: the song before plays, the one that played goes to the front of the queue. (It took two off
            // the history before, and crashed on an empty one after two quick presses, Mark 2026-11-27.)
            let last = history.removeLast()
            model.upNext.insert(model.current, at: 0)
            model.songStep = -1
            start(last, remember: false)
        }
    }

    private func tick(_ seconds: Double) {
        guard !Library.shared.isSample, seconds.isFinite, seeking == 0 else { return }
        model.position = seconds
        // Only time that really played counts: a seek is not listening.
        if player.rate > 0 {
            if let last = lastTick { listenedMs += Int(max(0, min(1, seconds - last)) * 1000) }
            lastTick = seconds
            if Date.now.timeIntervalSince(lastReport) >= 30 { report("playing") }
            if Date.now.timeIntervalSince(lastSave) >= 10 { lastSave = .now; model.saveNowPlaying() }
        }
    }

    /// What plays now, for the server's now playing list. Never counts a listen; that is the queue's job.
    private func report(_ state: String, positionMs: Int? = nil) {
        guard let id = model.current.source.serverID, let client = Library.shared.client, !PrivateSession.shared.active else { return }
        lastReport = .now
        let position = positionMs ?? Int(model.position * 1000)
        Task.detached {
            do {
                try await client.reportPlayback(id: id, positionMs: position, state: state)
            } catch {
                // Servers without the report fall back to the old now playing call.
                if "\(error)".contains("404") || (error as? SubsonicError) == .http(404), state == "playing" || state == "starting" {
                    try? await client.scrobble(id: id, time: .now, submission: false)
                }
            }
        }
    }

    // MARK: Media keys and Control Center

    private func setUpRemoteCommands() {
        OutsideControl.shared.start()
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.addTarget { _ in MainActor.assumeIsolated { PlayerModel.shared.setPlaying(true) }; return .success }
        center.pauseCommand.addTarget { _ in MainActor.assumeIsolated { PlayerModel.shared.setPlaying(false) }; return .success }
        center.togglePlayPauseCommand.addTarget { _ in
            MainActor.assumeIsolated { PlayerModel.shared.setPlaying(!PlayerModel.shared.isPlaying) }; return .success
        }
        center.nextTrackCommand.addTarget { _ in MainActor.assumeIsolated { Playback.shared.next() }; return .success }
        center.previousTrackCommand.addTarget { _ in MainActor.assumeIsolated { Playback.shared.previous() }; return .success }
        center.changePlaybackPositionCommand.addTarget { event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            MainActor.assumeIsolated { Playback.shared.seek(to: event.positionTime) }
            return .success
        }
    }

    /// Says it again whenever the song or play and pause change, from wherever that change came.
    private func watchNowPlaying() {
        withObservationTracking {
            _ = model.current.id
            _ = model.isPlaying
            // The queue goes to Now Playing too, for "up next" in the notch.
            _ = model.userQueue
            _ = model.upNext
        } onChange: {
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    Playback.shared.updateNowPlaying()
                    Playback.shared.watchNowPlaying()
                }
            }
        }
    }

    private func updateNowPlaying() {
        let song = model.current
        guard !song.id.isEmpty else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: song.title,
            MPMediaItemPropertyArtist: song.artist,
            MPMediaItemPropertyAlbumTitle: song.album.title,
            MPMediaItemPropertyPlaybackDuration: Double(song.seconds),
            MPNowPlayingInfoPropertyElapsedPlaybackTime: model.position,
            MPNowPlayingInfoPropertyPlaybackRate: model.isPlaying ? 1.0 : 0.0,
        ]
        // The cover in Control Center, the menu bar and the notch, as the song has it; without it macOS shows the app's
        // icon (Mark, 2026-12-02). Looked up once per album: from memory at once, otherwise loaded and then filled in.
        let key = CoverCache.key(for: song.album)
        if artwork?.key != key {
            artwork = (key, CoverCache.shared.cached(for: song.album).map(Self.artwork))
            if artwork?.item == nil {
                let album = song.album
                Task {
                    guard let image = await CoverCache.shared.image(for: album), Playback.shared.artwork?.key == key else { return }
                    Playback.shared.artwork = (key, Self.artwork(image))
                    Playback.shared.updateNowPlaying()
                }
            }
        }
        if let item = artwork?.item { info[MPMediaItemPropertyArtwork] = item }
        let queue = publishQueue(current: song)
        if queue.count > 1 {
            info[MPNowPlayingInfoPropertyPlaybackQueueIndex] = queue.index
            info[MPNowPlayingInfoPropertyPlaybackQueueCount] = queue.count
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        MPNowPlayingInfoCenter.default().playbackState = model.isPlaying ? .playing : .paused
        OutsideControl.shared.announce()
    }

    /// The queue for macOS Now Playing (Mark, 2026-12-10: "up next" in the notch): the last songs played, the one that
    /// plays and up to a hundred to come, with the covers already loaded. A speaker taken over gives its own queue, without
    /// the Mac's history. Returns the place of the song that plays and how many there are.
    private func publishQueue(current: Song) -> (index: Int, count: Int) {
        let earlier = Following.active ? [] : Array(history.suffix(10))
        let upcoming = Array((model.userQueue + model.upNext).prefix(100))
        var seen: [String: Int] = [:]
        var queue: [Int: NowPlayingQueueSource.Entry] = [:]
        func add(_ song: Song, at offset: Int) {
            // The same song twice stays two items; ids stay the same while the queue moves on.
            let copy = seen[song.id, default: 0]
            seen[song.id] = copy + 1
            queue[offset] = NowPlayingQueueSource.Entry(id: "\(song.id)#\(copy)", title: song.title, artist: song.artist, album: song.album.title,
                                                        seconds: song.seconds, artwork: CoverCache.shared.cached(for: song.album).map(Self.artwork))
        }
        for (index, song) in earlier.enumerated() { add(song, at: index - earlier.count) }
        add(current, at: 0)
        for (index, song) in upcoming.enumerated() { add(song, at: index + 1) }
        NowPlayingQueueSource.shared.set(queue)
        return (earlier.count, queue.count)
    }

    /// A song of the queue picked in the notch or Control Center, by its place after the one that plays.
    func playQueued(offset: Int) {
        let upcoming = model.userQueue + model.upNext
        guard offset >= 1, offset <= upcoming.count else { return }
        jump(to: upcoming[offset - 1].id)
    }

    /// The cover given to macOS for the song that plays, by its album's cover key.
    private var artwork: (key: String, item: MPMediaItemArtwork?)?

    private static func artwork(_ image: NSImage) -> MPMediaItemArtwork {
        nonisolated(unsafe) let image = image
        return MPMediaItemArtwork(boundsSize: image.size) { _ in image }
    }
}
