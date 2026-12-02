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

    private var model: PlayerModel { .shared }

    func follows(_ block: SonosOutput.Block) -> Bool { active && (block.id == groupID || block.lead.id == leadID) }

    /// Takes the group over with what it plays now. `live`: read the speaker every second (not for the sample).
    func start(_ block: SonosOutput.Block, now: SonosNowPlaying?, live: Bool) {
        if saved == nil { saved = (model.current, model.position, model.userQueue, model.upNext, model.volume) }
        stopReading()
        groupID = block.id
        leadID = block.lead.id
        shown = ""
        // The queue here is not what plays next on the speaker: it waits, empty, until you pick your own music.
        model.userQueue = []
        model.upNext = []
        if let now { apply(now) }
        guard live else { return }
        reader = Task { [weak self] in
            if let volume = await SonosOutput.shared.followedVolume() { self?.showVolume(volume) }
            while !Task.isCancelled {
                if let now = await SonosOutput.shared.followedNowPlaying(), self?.active == true { self?.apply(now) }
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
        } else if model.userQueue.isEmpty {
            model.userQueue = saved.userQueue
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

    private func stopReading() {
        reader?.cancel()
        reader = nil
        clock?.invalidate()
        clock = nil
    }

    /// The library's own copy when it has the song, so its cover, lyrics and chords come along; else the song as the
    /// speaker names it, with the speaker's cover.
    private func song(for now: SonosNowPlaying) -> Song {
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

extension Song {
    /// A song a taken-over speaker plays that is not in the library: nothing to like, save or go to, and never sent to
    /// Navidrome.
    var isFromSpeaker: Bool { id.hasPrefix("sonos:") }
}
