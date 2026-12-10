import Foundation
import Observation
import PixelPlayerKit

/// Keep playing this, for a phone (Mark, 2026-12-10): the phone goes on with its own music in PixelPlayer, and the Mac
/// shows it and works it, as for a Sonos speaker taken over. The player shows the phone's song, its buttons go to the
/// phone, and the queue is the phone's own: songs after the one that plays can be moved, removed or cleared, a click
/// plays one. Picking a song of your own ends it: then the Mac takes the phone over to play your music, as before.
/// SpotCopy's own song and queue wait meanwhile, and come back when you go back to this Mac or to a speaker.
@MainActor @Observable
final class PhoneFollower {
    static let shared = PhoneFollower()

    private(set) var phone: RemotePhone?
    var active: Bool { phone != nil }

    /// What SpotCopy had before, for when it is given back.
    @ObservationIgnored private var saved: (current: Song, position: Double, userQueue: [Song], upNext: [Song], volume: Double)?
    /// The phone's songs after the one that plays, with their places in its whole queue, in the order the queue here shows.
    @ObservationIgnored private var ahead: [(index: Int, id: String)] = []
    @ObservationIgnored private var playingIndex = 0
    /// The ids of the songs put in the queue here from the phone, to take out again when a song of your own is picked.
    @ObservationIgnored private var shownNext: [String] = []
    @ObservationIgnored private var queueRev: Int64 = -1
    /// A change made here waits for the phone's next queue: older windows don't undo it meanwhile.
    @ObservationIgnored private var editedAt = Date.distantPast
    @ObservationIgnored private var editRev: Int64 = -1
    @ObservationIgnored private var shownSong = ""
    @ObservationIgnored private var commandAt = Date.distantPast
    @ObservationIgnored private var volumeAt = Date.distantPast
    @ObservationIgnored private var anchor: (ms: Int, at: Date, running: Bool) = (0, .now, false)
    @ObservationIgnored private var clock: Timer?
    @ObservationIgnored private var lastVolume: Double?
    /// The phone's own volume shown here: it doesn't go back to the phone.
    @ObservationIgnored private var showingVolume = false

    private var model: PlayerModel { .shared }

    private init() {
        PhoneWatch.shared.onState = { id, state in MainActor.assumeIsolated { PhoneFollower.shared.received(state, from: id) } }
        PhoneWatch.shared.onQueue = { id, queue in MainActor.assumeIsolated { PhoneFollower.shared.received(queue, from: id) } }
    }

    /// Takes the phone over as it plays: its own song and queue show here.
    func start(_ phone: RemotePhone) {
        SonosFollower.shared.stop(restore: true)
        if saved == nil { saved = (model.current, model.position, model.userQueue, model.upNext, model.volume) }
        if RemoteController.shared.isActive { RemoteController.shared.disconnect() }
        SonosOutput.shared.stopForOtherOutput()
        Playback.shared.handOff()
        self.phone = phone
        shownSong = ""
        ahead = []
        queueRev = -1
        model.userQueue = []
        model.upNext = []
        let seen = PhoneWatch.shared.seen[phone.id]
        if let state = seen?.state { received(state, from: phone.id) }
        if let queue = seen?.queue { received(queue, from: phone.id) }
        PhoneWatch.shared.update()
        PhoneWatch.shared.send(RemoteMessage.simple("own_get"), to: phone)
        clock?.invalidate()
        clock = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { _ in
            MainActor.assumeIsolated { PhoneFollower.shared.tick() }
        }
    }

    /// Lets the phone go. `restore`: SpotCopy's own song and queue come back; without it a song you just picked stays,
    /// and only what you had queued yourself comes back.
    func stop(restore: Bool) {
        guard active else { return }
        let phoneNext = shownNext
        phone = nil
        clock?.invalidate()
        clock = nil
        ahead = []
        PhoneWatch.shared.update()
        guard let saved else { return }
        self.saved = nil
        lastVolume = saved.volume
        if restore {
            model.current = saved.current
            model.position = saved.position
            model.userQueue = saved.userQueue
            model.upNext = saved.upNext
            model.isPlaying = false
            model.volume = saved.volume
        } else {
            // What came next on the phone doesn't follow a song you picked on its own.
            if !phoneNext.isEmpty, model.upNext.map(\.id) == phoneNext { model.upNext = [] }
            if model.userQueue.isEmpty { model.userQueue = saved.userQueue }
        }
    }

    /// You picked a song of your own: the phone it goes to, after letting go.
    func handBack() -> RemotePhone? {
        let phone = phone
        stop(restore: false)
        return phone
    }

    // MARK: Following the phone

    private func received(_ state: RemoteState, from id: String) {
        guard let phone, phone.id == id else { return }
        guard let own = state.own, let song = own.song else { return }
        playingIndex = own.index
        let key = "\(own.index)|\(song.id)"
        if key != shownSong {
            shownSong = key
            model.current = Self.song(for: song, at: own.index, in: OwnSongs())
            anchor = (state.positionMs, .now, state.playWhenReady)
            model.position = Double(state.positionMs) / 1000
        }
        if Date.now.timeIntervalSince(volumeAt) > 1.5, Double(state.volume) != model.volume {
            showingVolume = true
            model.volume = Double(state.volume)
            showingVolume = false
        }
        guard Date.now.timeIntervalSince(commandAt) > 2 else { return }
        if model.isPlaying != state.playWhenReady { model.isPlaying = state.playWhenReady }
        if anchor.running != state.playWhenReady || abs(nowMs - state.positionMs) > 1500 {
            anchor = (state.positionMs, .now, state.playWhenReady)
            model.position = Double(state.positionMs) / 1000
        }
        // A newer queue than shown: ask for it.
        if own.rev > queueRev, Date.now.timeIntervalSince(editedAt) > 4 { PhoneWatch.shared.send(RemoteMessage.simple("own_get"), to: phone) }
    }

    private func received(_ queue: RemoteOwnQueue, from id: String) {
        guard let phone, phone.id == id else { return }
        // A window from before a change made here may come in after it: only a newer one replaces what shows.
        if Date.now.timeIntervalSince(editedAt) < 4, queue.rev <= editRev { return }
        queueRev = queue.rev
        playingIndex = queue.index
        let own = OwnSongs()
        let next = queue.ahead
        ahead = next.map { ($0.index, $0.track.id) }
        let songs = next.map { Self.song(for: $0.track, at: $0.index, in: own) }
        shownNext = songs.map(\.id)
        if shownNext != model.upNext.map(\.id) { model.upNext = songs }
    }

    private var nowMs: Int { anchor.ms + (anchor.running ? Int(Date.now.timeIntervalSince(anchor.at) * 1000) : 0) }

    private func tick() {
        guard active, anchor.running else { return }
        let seconds = Double(nowMs) / 1000
        model.position = model.current.seconds > 0 ? min(seconds, Double(model.current.seconds)) : seconds
    }

    private func send(_ data: Data) {
        guard let phone else { return }
        PhoneWatch.shared.send(data, to: phone)
    }

    // MARK: Songs as the library has them

    /// The library looked up once for a whole queue: by the end of the file's path, as the phone's matcher does, and by
    /// title and artist.
    private struct OwnSongs {
        let byTail: [String: Song]
        let byTitle: [String: [Song]]

        @MainActor init() {
            let songs = Library.shared.songs
            var tails: [String: Song] = [:]
            for song in songs {
                let path = song.id.hasPrefix("local:") ? String(song.id.dropFirst(6)) : song.source.serverPath
                let tail = RemoteProtocol.pathTail(path).lowercased()
                if !tail.isEmpty, tails[tail] == nil { tails[tail] = song }
            }
            byTail = tails
            byTitle = Dictionary(grouping: songs) { TextMatch.loose($0.title) }
        }

        func find(_ track: RemoteTrack) -> Song? {
            if !track.p.isEmpty, let own = byTail[track.p.lowercased()] { return own }
            return byTitle[TextMatch.loose(track.ti)]?.first { track.ar.isEmpty || TextMatch.contains($0.artist, track.ar) }
        }
    }

    /// The library's copy when it has the song, so its cover, lyrics and chords come along; else the song as the phone
    /// names it. Its place is in the id, so the same song twice stays two rows.
    private static func song(for track: RemoteTrack, at index: Int, in own: OwnSongs) -> Song {
        if let mine = own.find(track) { return mine }
        let album = Album(id: "phone-album:" + track.al + "|" + track.ar, title: track.al, artist: track.ar, year: 0, genre: "",
                          coverURL: nil, tint: 0x1F1F1F)
        return Song(id: "phone:\(index)|\(track.id)", title: track.ti, album: album, seconds: track.d / 1000,
                    artistName: track.ar.isEmpty ? nil : track.ar)
    }
}

extension PhoneFollower: Followed {
    var followedName: String { phone?.name ?? "The phone" }
    /// PixelPlayer shuffles by putting the queue in another order, so there is no mode to show.
    var playMode: SonosPlayMode? { nil }
    var emptyQueue: (title: String, text: String) {
        ("Nothing next on \(followedName)", "PixelPlayer on the phone has no more songs in its queue.")
    }

    func setPlaying(_ playing: Bool) {
        commandAt = .now
        anchor = (nowMs, .now, playing)
        model.isPlaying = playing
        send(RemoteMessage.simple(playing ? "play" : "pause"))
    }

    func seek(toMs ms: Int) {
        commandAt = .now
        anchor = (ms, .now, anchor.running)
        model.position = Double(ms) / 1000
        send(RemoteMessage.seek(ms))
    }

    func setVolume(_ value: Double) {
        guard !showingVolume else { return }
        volumeAt = .now
        send(RemoteMessage.volume(Int(value.rounded())))
    }

    func next() { commandAt = .now; send(RemoteMessage.own("next")) }
    func previous() { commandAt = .now; send(RemoteMessage.own("prev")) }

    func playQueued(_ id: String) {
        guard let offset = model.upNext.firstIndex(where: { $0.id == id }), ahead.indices.contains(offset) else { return }
        commandAt = .now
        send(RemoteMessage.own("jump", id: ahead[offset].id, index: ahead[offset].index))
    }

    /// Before another song of the queue, or to its end (`before` nil). The phone's place `to` is where the song ends up.
    func move(_ id: String, before targetID: String?) {
        guard let from = model.upNext.firstIndex(where: { $0.id == id }), ahead.indices.contains(from) else { return }
        let target = targetID.flatMap { target in model.upNext.firstIndex { $0.id == target } }
        let position = target ?? model.upNext.count
        guard position != from, position != from + 1 else { return }
        // Where it lands among the songs ahead, then that place in the phone's whole queue.
        let landing = position > from ? position - 1 : position
        let to = playingIndex + 1 + landing
        let moved = ahead[from]
        edited()
        send(RemoteMessage.own("move", id: moved.id, index: moved.index, to: to))
        var songs = model.upNext
        let song = songs.remove(at: from)
        songs.insert(song, at: landing)
        var places = ahead
        let place = places.remove(at: from)
        places.insert(place, at: landing)
        // The places after the change, as the phone will number them.
        ahead = places.enumerated().map { (playingIndex + 1 + $0.offset, $0.element.id) }
        shownNext = songs.map(\.id)
        model.upNext = songs
    }

    func remove(_ id: String) {
        guard let offset = model.upNext.firstIndex(where: { $0.id == id }), ahead.indices.contains(offset) else { return }
        let gone = ahead[offset]
        edited()
        send(RemoteMessage.own("remove", id: gone.id, index: gone.index))
        ahead.remove(at: offset)
        ahead = ahead.enumerated().map { (playingIndex + 1 + $0.offset, $0.element.id) }
        model.upNext.remove(at: offset)
        shownNext = model.upNext.map(\.id)
    }

    func clear() {
        guard !ahead.isEmpty else { return }
        edited()
        send(RemoteMessage.own("clear"))
        ahead = []
        shownNext = []
        model.upNext = []
    }

    private func edited() {
        editedAt = .now
        editRev = queueRev
    }
}
