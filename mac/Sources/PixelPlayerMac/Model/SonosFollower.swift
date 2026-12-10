import Foundation
import Observation
import PixelPlayerKit

/// Keep playing this (Mark, 2026-12-02): SpotCopy takes over a Sonos group that plays something else, without changing
/// it. The player shows what the speaker plays and its buttons work the speaker; the speaker's own queue goes on as it
/// was. Picking a song of your own ends it, and that song plays there as usual. SpotCopy's own song and queue wait
/// meanwhile, and come back when you go back to this Mac or to another speaker.
@MainActor @Observable
final class SonosFollower {
    static let shared = SonosFollower()

    /// The group taken over: its Sonos id, and the room that leads it (the id changes when Sonos regroups, the room not).
    private(set) var groupID: String?
    private(set) var leadID: String?
    var active: Bool { groupID != nil }

    /// What SpotCopy had before, for when it is given back.
    @ObservationIgnored private var saved: (current: Song, position: Double, userQueue: [Song], upNext: [Song], volume: Double)?
    @ObservationIgnored private var reader: Task<Void, Never>?
    @ObservationIgnored private var clock: Timer?
    /// The place in the song at a moment, and whether it ran from there: the bar moves on between two readings.
    @ObservationIgnored private var anchor: (ms: Int, at: Date, running: Bool) = (0, .now, false)
    /// The song shown, so a reading of the same song only moves the bar.
    @ObservationIgnored private var shown = ""
    /// A button pressed here: for a moment the speaker's older answer does not flip the button back.
    @ObservationIgnored private var commandAt = Date.distantPast
    @ObservationIgnored private var settingVolume = false
    /// The Mac's own volume from before, for a song that plays here after all.
    @ObservationIgnored private var lastVolume: Double?

    /// What the speaker plays from: its own queue, the radio, Spotify, the TV. Nil until read.
    private(set) var source: SonosNowPlaying.Source?
    /// The speaker's own queue as the app that filled it left it (Mark, 2026-12-06: the queue here stayed empty while
    /// PixelPlayer had its whole queue on the speaker), with the library's copies of your songs, and where the speaker is
    /// in it, counted from 1. What comes after shows as the queue here; songs moved or removed here change on the speaker,
    /// and the app that filled it follows (it reads the queue back).
    private(set) var queue: [Song] = []
    private(set) var track = 0
    /// Shuffle and repeat as the speaker has them: the player's buttons show them while it is followed.
    private(set) var playMode: SonosPlayMode?
    @ObservationIgnored private var queueKey: [String] = []
    @ObservationIgnored private var queueReadAt = Date.distantPast
    @ObservationIgnored private var queueTrack = -1
    @ObservationIgnored private var queueSource: SonosNowPlaying.Source?
    /// When a song was last moved or removed here: a reading that may be from before it is not shown for a few seconds,
    /// so the change doesn't flick back.
    @ObservationIgnored private var editedAt = Date.distantPast

    private var model: PlayerModel { .shared }

    func follows(_ block: SonosOutput.Block) -> Bool { active && (block.id == groupID || block.lead.id == leadID) }

    /// Takes the group over with what it plays now. `live`: read the speaker every second (not for the sample).
    func start(_ block: SonosOutput.Block, now: SonosNowPlaying?, live: Bool) {
        if saved == nil { saved = (model.current, model.position, model.userQueue, model.upNext, model.volume) }
        stopReading()
        groupID = block.id
        leadID = block.lead.id
        shown = ""
        forgetQueue()
        source = now?.source
        // The queue here is not what plays next on the speaker: it waits, empty, until you pick your own music.
        model.userQueue = []
        model.upNext = []
        if let now { apply(now) }
        guard live else { return }
        reader = Task { [weak self] in
            if let volume = await SonosOutput.shared.followedVolume() { self?.showVolume(volume) }
            while !Task.isCancelled {
                if let now = await SonosOutput.shared.followedNowPlaying(), self?.active == true {
                    self?.apply(now)
                    // The queue again when the speaker moved on or changed source, and every few seconds: the app that
                    // filled it adds the rest of its songs in the background.
                    if let self, now.source != queueSource || now.track != queueTrack || Date.now.timeIntervalSince(queueReadAt) > 5 {
                        await readQueue(now)
                    }
                }
                try? await Task.sleep(for: .seconds(1))
            }
        }
        clock = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { _ in
            MainActor.assumeIsolated { SonosFollower.shared.tick() }
        }
    }

    /// Lets the group go. `restore`: SpotCopy's own song and queue come back (to this Mac or another speaker); without it
    /// a song you just picked stays, and only what you had queued yourself comes back.
    func stop(restore: Bool) {
        guard active else { return }
        groupID = nil
        leadID = nil
        stopReading()
        // What still shows of the speaker's queue, to take out below; a song picked with its list has replaced it already.
        let speakerNext = track >= 1 && track <= queue.count ? queue[track...].map(\.id) : []
        forgetQueue()
        guard let saved else { return }
        self.saved = nil
        lastVolume = saved.volume
        if restore {
            model.current = saved.current
            model.position = saved.position
            model.userQueue = saved.userQueue
            model.upNext = saved.upNext
            model.isPlaying = false
            // The speaker's volume was shown meanwhile: the Mac goes on at its own.
            model.volume = saved.volume
        } else {
            // What came next on the speaker is not yours: it doesn't follow a song you picked on its own.
            if !speakerNext.isEmpty, model.upNext.map(\.id) == speakerNext { model.upNext = [] }
            if model.userQueue.isEmpty { model.userQueue = saved.userQueue }
        }
    }

    /// You picked a song of your own: the group it goes to, after letting go. Nil for a song the speaker can't play
    /// (only on this Mac): that one plays here, and the speaker keeps its own music.
    func handBack(_ song: Song) -> SonosOutput.Block? {
        let block = SonosOutput.shared.blocks.first { follows($0) }
        let speakerCan = song.isSpotify || (Library.shared.fresh(song).source.serverID != nil && Library.shared.client != nil)
        stop(restore: false)
        if !speakerCan, let saved = lastVolume { model.volume = saved }
        return speakerCan ? block : nil
    }

    // MARK: The buttons

    func setPlaying(_ playing: Bool) {
        commandAt = .now
        anchor = (nowMs, .now, playing)
        model.isPlaying = playing
        SonosOutput.shared.followCommand(playing ? .play : .pause)
    }

    func seek(toMs ms: Int) {
        commandAt = .now
        anchor = (ms, .now, anchor.running)
        model.position = Double(ms) / 1000
        SonosOutput.shared.followCommand(.seek(ms: ms))
    }

    func next() {
        commandAt = .now
        SonosOutput.shared.followCommand(.next)
    }

    /// Back to the start of the song, or to the one before when it has only just begun, as the player does.
    func previous() {
        if model.position > 3 { seek(toMs: 0); return }
        commandAt = .now
        SonosOutput.shared.followCommand(.previous)
    }

    // MARK: Changing the speaker's queue

    /// A song dragged before another of the queue, or to its end (`before` nil). Only songs after the one that plays.
    func move(_ id: String, before targetID: String?) {
        guard let from = model.upNext.firstIndex(where: { $0.id == id }) else { return }
        let before = targetID.flatMap { target in model.upNext.firstIndex { $0.id == target } }.map { track + $0 + 1 } ?? queue.count + 1
        edit(.move(from: track + from + 1, before: before))
    }

    func remove(_ id: String) {
        guard let offset = model.upNext.firstIndex(where: { $0.id == id }) else { return }
        edit(.remove(track + offset + 1))
    }

    /// Clear queue: everything after the song that plays.
    func clear() {
        guard track >= 1, queue.count > track else { return }
        edit(.removeRange(from: track + 1, count: queue.count - track))
    }

    /// The change shows at once, goes to the speaker, and the queue is read again right after.
    private func edit(_ change: SonosQueueEdit) {
        let changed = change.applied(to: queue)
        guard changed.map(\.id) != queue.map(\.id) || changed.count != queue.count else { return }
        editedAt = .now
        queue = changed
        // Read in full again next time: the songs' places, and so the ids of songs not in the library, have changed.
        queueKey = []
        let next = track >= 1 && track <= queue.count ? Array(queue[track...]) : []
        model.upNext = next
        Task { [weak self] in
            _ = await SonosOutput.shared.followEdit(change)
            guard let self, active, let now = await SonosOutput.shared.followedNowPlaying() else { return }
            await readQueue(now, fresh: true)
        }
    }

    /// A song of the speaker's queue clicked: the speaker plays it, its queue left as it is.
    func playQueued(_ id: String) {
        guard let offset = model.upNext.firstIndex(where: { $0.id == id }) else { return }
        commandAt = .now
        queueReadAt = .distantPast
        SonosOutput.shared.followPlayTrack(track + offset + 1)
    }

    func setVolume(_ value: Double) {
        guard !settingVolume else { return }
        SonosOutput.shared.followCommand(.volume(Int(value.rounded())))
    }

    // MARK: Following the speaker

    private func apply(_ now: SonosNowPlaying) {
        let key = [now.title, now.artist, now.album].joined(separator: "|")
        let playing = now.state == .playing
        if key != shown {
            // Another song on the speaker (its queue went on, or someone used the Sonos app).
            shown = key
            model.current = song(for: now)
            anchor = (now.positionMs, .now, playing)
            model.position = Double(now.positionMs) / 1000
        }
        guard Date.now.timeIntervalSince(commandAt) > 2 else { return }
        if model.isPlaying != playing { model.isPlaying = playing }
        // The speaker tells whole seconds: the bar follows it only when it is really off, so it glides instead of jumps.
        if anchor.running != playing || abs(nowMs - now.positionMs) > 1500 {
            anchor = (now.positionMs, .now, playing)
            model.position = Double(now.positionMs) / 1000
        }
    }

    private var nowMs: Int { anchor.ms + (anchor.running ? Int(Date.now.timeIntervalSince(anchor.at) * 1000) : 0) }

    private func tick() {
        guard active, anchor.running else { return }
        let seconds = Double(nowMs) / 1000
        model.position = model.current.seconds > 0 ? min(seconds, Double(model.current.seconds)) : seconds
    }

    private func showVolume(_ volume: Int) {
        settingVolume = true
        model.volume = Double(volume)
        settingVolume = false
    }

    // MARK: The speaker's queue

    private func readQueue(_ now: SonosNowPlaying, fresh: Bool = false) async {
        let started = Date.now
        queueReadAt = .now
        queueTrack = now.track
        queueSource = now.source
        source = now.source
        if let mode = await SonosOutput.shared.followedPlayMode(), active { playMode = mode }
        // Only a Sonos queue has songs to come: the radio, Spotify and the TV keep theirs elsewhere, or have none.
        guard now.source == .queue else { showQueue([], track: 0); return }
        guard let items = await SonosOutput.shared.followedQueue(), active else { return }
        // A reading from before a change made here, or a few seconds after it, may not have it yet.
        if !fresh, editedAt > started || Date.now.timeIntervalSince(editedAt) < 4 { return }
        showQueue(items, track: now.track)
    }

    private func showQueue(_ items: [SonosQueueItem], track: Int) {
        let key = items.map { $0.uri + "|" + $0.title }
        if key != queueKey {
            queueKey = key
            let match = OwnSongs()
            queue = items.enumerated().map { index, item in song(for: item, at: index, in: match) }
        }
        self.track = track
        let next = track >= 1 && track <= queue.count ? Array(queue[track...]) : []
        if model.upNext.map(\.id) != next.map(\.id) { model.upNext = next }
    }

    private func forgetQueue() {
        queue = []
        track = 0
        playMode = nil
        source = nil
        queueKey = []
        queueReadAt = .distantPast
        queueTrack = -1
        queueSource = nil
    }

    /// The library looked up once for a whole queue: by Navidrome id, and by title.
    private struct OwnSongs {
        let byServer: [String: Song]
        let byTitle: [String: [Song]]

        @MainActor init() {
            let songs = Library.shared.songs
            var server: [String: Song] = [:]
            for song in songs { if let id = song.source.serverID, server[id] == nil { server[id] = song } }
            byServer = server
            byTitle = Dictionary(grouping: songs) { TextMatch.loose($0.title) }
        }

        func find(streamID: String?, title: String, artist: String) -> Song? {
            if let streamID, let own = byServer[streamID] { return own }
            return byTitle[TextMatch.loose(title)]?.first { artist.isEmpty || TextMatch.contains($0.artist, artist) }
        }
    }

    /// A song of the speaker's queue: the library's copy when it has it, else the song as the speaker names it. Its place
    /// is in the id, so the same song twice stays two rows.
    private func song(for item: SonosQueueItem, at index: Int, in own: OwnSongs) -> Song {
        if let mine = own.find(streamID: item.streamID, title: item.title, artist: item.artist) { return mine }
        let album = Album(id: "sonos-album:" + item.album + "|" + item.artist, title: item.album, artist: item.artist, year: 0, genre: "",
                          coverURL: item.artURL, tint: 0x1F1F1F)
        return Song(id: "sonos:q\(index)|" + item.title + "|" + item.artist, title: item.title, album: album, seconds: item.durationMs / 1000,
                    artistName: item.artist.isEmpty ? nil : item.artist)
    }

    private func stopReading() {
        reader?.cancel()
        reader = nil
        clock?.invalidate()
        clock = nil
    }

    /// The library's own copy when it has the song, so its cover, lyrics and chords come along; else the song as the
    /// speaker names it, with the speaker's cover.
    private func song(for now: SonosNowPlaying) -> Song {
        // A Navidrome stream names the song exactly, as PixelPlayer and SpotCopy put them on the queue.
        if let id = SonosQueue.streamID(in: now.trackURI), let own = Library.shared.songs.first(where: { $0.source.serverID == id }) {
            return own
        }
        let title = TextMatch.loose(now.title)
        if let own = Library.shared.songs.first(where: {
            TextMatch.loose($0.title) == title && (now.artist.isEmpty || TextMatch.contains($0.artist, now.artist))
        }) {
            return own
        }
        let album = Album(id: "sonos-album:" + now.album + "|" + now.artist, title: now.album, artist: now.artist, year: 0, genre: "",
                          coverURL: now.artURL, tint: 0x1F1F1F)
        return Song(id: "sonos:" + shown, title: now.title, album: album, seconds: now.durationMs / 1000,
                    artistName: now.artist.isEmpty ? nil : now.artist)
    }
}

extension SonosFollower: Followed {
    var followedName: String { SonosOutput.shared.followedName ?? "The speaker" }

    var emptyQueue: (title: String, text: String) {
        let room = followedName
        switch source {
        case .spotify?: return ("\(room) plays Spotify", "Spotify keeps its queue in the Spotify app.")
        case .radio?, .tv?, .lineIn?, .other?: return ("No queue on \(room)", "\(source?.name ?? "This") plays here without a queue.")
        case .queue?, nil: return ("Nothing next on \(room)", "The app that plays here has no more songs in its queue.")
        }
    }
}
