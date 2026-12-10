import AppKit
import Network
import Observation
import PixelPlayerKit

/// In someone else's Jam (SPOTCOPY-JAM-VOORSTEL.md): the player shows what the host plays and the queue is the host's,
/// with who added each song. Everyone adds; play, pause, skip and taking out other people's songs only when the host
/// lets guests control playback. Picking or queueing a song of your own adds it to the Jam. SpotCopy's own song and
/// queue wait meanwhile, and come back on leaving, as when following a speaker.
@MainActor @Observable
final class JamGuest {
    static let shared = JamGuest()

    /// A Jam to join: one found nearby, or the one an invite came from.
    struct Target: Equatable {
        let key: String
        let who: String
        let name: String
        let app: String
        let endpoint: NWEndpoint
    }

    struct Invite: Equatable {
        let who: String
        let name: String
        let app: String
        let target: Target
        let token: String
    }

    /// The host's name once let in; nil when not in a Jam.
    private(set) var host: String?
    /// The Jam asked to join, while its host decides.
    private(set) var waiting: Target?
    private(set) var you = ""
    private(set) var control = false
    private(set) var people: [JamPerson] = []
    /// One invite card at a time.
    private(set) var invited: Invite?
    /// Who added each song after the one that plays, as the queue here shows them.
    private(set) var aheadBy: [JamBy?] = []
    private(set) var currentBy: JamBy?

    var active: Bool { host != nil }

    @ObservationIgnored private var link: JamLink?
    @ObservationIgnored private var saved: (current: Song, position: Double, userQueue: [Song], upNext: [Song])?
    /// The songs after the one that plays: their places in the host's queue and the host's ids, as the queue here shows them.
    @ObservationIgnored private var ahead: [(at: Int, id: String)] = []
    @ObservationIgnored private var lastQueue: JamQueue?
    @ObservationIgnored private var lastState: JamState?
    @ObservationIgnored private var anchor: (ms: Int, at: Date, running: Bool) = (0, .now, false)
    @ObservationIgnored private var commandAt = Date.distantPast
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var req = 0
    @ObservationIgnored private var answers: [Int: CheckedContinuation<JamResults?, Never>] = [:]
    /// Hosts whose invites were put off with Not now, until SpotCopy starts again.
    @ObservationIgnored private var muted = Set<String>()
    /// Covers the host sent, by its song id; asked for once each.
    @ObservationIgnored private var covers = Set<String>()
    @ObservationIgnored private var asked = Set<String>()

    private var model: PlayerModel { .shared }

    // MARK: Joining

    func join(_ target: Target, invite: String? = nil) {
        if active || waiting != nil { leave() }
        if JamHost.shared.on { model.notice = "End your own Jam first"; return }
        waiting = target
        let line = JamLink(to: target.endpoint)
        link = line
        line.onMessage = { [weak line] message in MainActor.assumeIsolated { if let line { JamGuest.shared.received(message, on: line) } } }
        line.onClose = { [weak line] in MainActor.assumeIsolated { if let line, JamGuest.shared.link === line { JamGuest.shared.ended(nil) } } }
        line.start { ok in
            guard JamGuest.shared.link === line else { return }
            guard ok else {
                JamGuest.shared.reset()
                PlayerModel.shared.notice = "Can't reach \(JamWire.title(target.who))"
                return
            }
            line.send(JamOut.hello(name: JamNearby.deviceName, who: JamNearby.me, invite: invite))
        }
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { _ in MainActor.assumeIsolated { JamGuest.shared.tick() } }
    }

    /// Out of the Jam, or no longer asking: the host's music plays on there, SpotCopy's own comes back here.
    func leave() {
        link?.finish(JamOut.bye())
        reset()
    }

    private func reset() {
        timer?.invalidate()
        timer = nil
        link = nil
        waiting = nil
        let wasIn = active
        host = nil
        you = ""
        control = false
        people = []
        ahead = []
        aheadBy = []
        currentBy = nil
        lastQueue = nil
        lastState = nil
        for answer in answers.values { answer.resume(returning: nil) }
        answers = [:]
        if wasIn { restore() }
    }

    private func ended(_ why: String?) {
        let was = host ?? waiting?.who
        reset()
        let name = was ?? "The host"
        switch why {
        case "declined": model.notice = "\(name) didn't let you in"
        case "removed": model.notice = "You're no longer in \(JamWire.title(name))"
        case "ended": model.notice = "\(JamWire.title(name)) has ended"
        case "full": model.notice = "\(JamWire.title(name)) is full"
        case "version": model.notice = "\(name) has another version of SpotCopy"
        case "nojam": model.notice = "\(name) has no Jam now"
        default: if was != nil { model.notice = "Lost \(JamWire.title(name))" }
        }
    }

    // MARK: Invites

    /// An invite came in on the Jam listener: one card at a time, none from a host put off with Not now.
    func invited(_ invite: JamInvite, from address: String) {
        let key = invite.host + "|" + invite.name
        guard !active, waiting == nil, invited == nil, !muted.contains(key), invite.v == JamWire.version,
              (1...65_535).contains(invite.port), let port = NWEndpoint.Port(rawValue: UInt16(invite.port)), !address.isEmpty else { return }
        let target = Target(key: "invite", who: invite.host, name: invite.name, app: invite.app,
                            endpoint: .hostPort(host: NWEndpoint.Host(address), port: port))
        let card = Invite(who: invite.host, name: invite.name, app: invite.app, target: target, token: invite.token)
        invited = card
        // An invite nobody answers goes again with its token.
        DispatchQueue.main.asyncAfter(deadline: .now() + JamWire.inviteLife) {
            if JamGuest.shared.invited == card { JamGuest.shared.invited = nil }
        }
    }

    func acceptInvite() {
        guard let invite = invited else { return }
        invited = nil
        join(invite.target, invite: invite.token)
    }

    func declineInvite() {
        guard let invite = invited else { return }
        invited = nil
        muted.insert(invite.who + "|" + invite.name)
    }

    // MARK: What the host sends

    private func received(_ message: JamMessage, on line: JamLink) {
        guard line === link else { return }
        switch message {
        case .ping:
            break
        case .wait:
            break
        case .welcome(let v, _, let hostName, let gid, let control):
            guard v == JamWire.version, let target = waiting else { line.close(); return }
            begin()
            host = hostName.isEmpty ? target.who : hostName
            waiting = nil
            you = gid
            self.control = control
        case .bye(let why):
            link = nil
            line.close()
            ended(why)
        case .state(let state):
            guard active else { return }
            apply(state)
        case .queue(let queue):
            guard active else { return }
            apply(queue)
        case .results(let results):
            answers.removeValue(forKey: results.req)?.resume(returning: results)
        case .cover(let id, let jpg):
            covers.insert(id)
            if let jpg, let image = NSImage(data: jpg) {
                CoverCache.shared.put(image, for: Self.album(id: id, title: "", artist: "", cover: true))
                refreshSongs()
            }
        case .nope(let why, let title):
            switch why {
            case "control": model.notice = "\(host ?? "The host") decides what plays"
            case "missing": model.notice = "\(host ?? "The host") doesn't have \(title.map { "\u{201C}\($0)\u{201D}" } ?? "this song")"
            case "slow": model.notice = "A little slower, please"
            default: break
            }
        default:
            break
        }
    }

    /// Let in: SpotCopy's own music waits, paused, as when following a speaker.
    private func begin() {
        SonosFollower.shared.stop(restore: true)
        PhoneFollower.shared.stop(restore: true)
        if saved == nil { saved = (model.current, model.position, model.userQueue, model.upNext) }
        if RemoteController.shared.isActive { RemoteController.shared.disconnect() }
        SonosOutput.shared.stopForOtherOutput()
        Playback.shared.handOff()
        model.userQueue = []
        model.upNext = []
    }

    private func restore() {
        guard let saved else { return }
        self.saved = nil
        model.current = saved.current
        model.position = saved.position
        model.userQueue = saved.userQueue
        model.upNext = saved.upNext
        model.isPlaying = false
    }

    private func apply(_ state: JamState) {
        lastState = state
        people = state.people
        control = state.control
        let song = state.song.map { Self.song(for: $0, place: -1, cover: covers.contains($0.id)) }
        if let song, song.id != model.current.id { model.current = song; want(state.song!.id) }
        guard Date.now.timeIntervalSince(commandAt) > 2 else { return }
        if model.isPlaying != state.playing { model.isPlaying = state.playing }
        if anchor.running != state.playing || abs(nowMs - state.positionMs) > 1500 {
            anchor = (state.positionMs, .now, state.playing)
            model.position = Double(state.positionMs) / 1000
        }
    }

    private func apply(_ queue: JamQueue) {
        lastQueue = queue
        let playing = queue.index - queue.offset
        let after = queue.items.enumerated().filter { $0.offset > playing }
        ahead = after.map { (queue.offset + $0.offset, $0.element.track.id) }
        aheadBy = after.map { $0.element.by }
        currentBy = queue.items.indices.contains(playing) ? queue.items[playing].by : nil
        let songs = after.map { Self.song(for: $0.element.track, place: queue.offset + $0.offset, cover: covers.contains($0.element.track.id)) }
        if songs.map(\.id) != model.upNext.map(\.id) { model.upNext = songs }
        for item in after.prefix(12) { want(item.element.track.id) }
    }

    /// The songs again, now that a cover came in: its album key changes, so the cover shows.
    private func refreshSongs() {
        if let state = lastState { lastState = nil; apply(state) }
        if let queue = lastQueue { apply(queue) }
    }

    private var nowMs: Int { anchor.ms + (anchor.running ? Int(Date.now.timeIntervalSince(anchor.at) * 1000) : 0) }

    @ObservationIgnored private var ticks = 0

    private func tick() {
        guard let link else { return }
        if Date.now.timeIntervalSince(link.heard) > JamWire.silence { link.close(); return }
        ticks += 1
        if ticks % 8 == 0 { link.send(JamOut.pingLine) }
        guard active, anchor.running else { return }
        let seconds = Double(nowMs) / 1000
        model.position = model.current.seconds > 0 ? min(seconds, Double(model.current.seconds)) : seconds
        // A few covers a second at most.
        if let id = wanted.first {
            wanted.removeFirst()
            link.send(JamOut.coverGet(id: id))
        }
    }

    @ObservationIgnored private var wanted: [String] = []

    private func want(_ id: String) {
        guard !id.isEmpty, !covers.contains(id), !asked.contains(id), Library.shared.song(id: id) == nil else { return }
        asked.insert(id)
        wanted.append(id)
    }

    // MARK: Adding and searching

    /// Songs picked or queued here go to the Jam: the host's own by id, yours found there by path or title.
    func add(_ songs: [Song]) {
        guard let link, active else { return }
        for song in songs.prefix(20) {
            if let id = Self.hostID(of: song) { link.send(JamOut.add(id: id)) } else if !song.isSpotify { link.send(JamOut.add(match: JamHost.track(song))) }
        }
        model.notice = songs.count == 1 ? "Added to \(JamWire.title(host ?? ""))" : "Added \(min(songs.count, 20)) songs to \(JamWire.title(host ?? ""))"
    }

    /// Searches the host's library, for the search page while in a Jam.
    func search(_ query: String) async -> JamResults? {
        guard let link, active else { return nil }
        req += 1
        let id = req
        link.send(JamOut.search(req: id, query: query))
        return await withCheckedContinuation { continuation in
            answers[id] = continuation
            DispatchQueue.main.asyncAfter(deadline: .now() + 5) {
                JamGuest.shared.answers.removeValue(forKey: id)?.resume(returning: nil)
            }
        }
    }

    /// A song of the host's as a song here: the library's copy when this Mac has it, so its cover and lyrics come along.
    /// Search results keep the host's id (`library` false), so a click adds exactly that song.
    static func song(for track: RemoteTrack, place: Int, cover: Bool = false, library: Bool = true) -> Song {
        if library, let mine = JamHost.find(track) { return mine }
        let album = album(id: track.id, title: track.al, artist: track.ar, cover: cover)
        return Song(id: "jam:\(place)|\(track.id)", title: track.ti, album: album, seconds: track.d / 1000, artistName: track.ar.isEmpty ? nil : track.ar)
    }

    /// The album a song of the host's shows: keyed by its song id, and keyed again once its cover came in.
    static func album(id: String, title: String, artist: String, cover: Bool) -> Album {
        Album(id: "jam-album:\(id)\(cover ? "#cover" : "")", title: title, artist: artist, year: 0, genre: "", coverURL: nil, tint: 0x1F1F1F)
    }

    /// The host's id of a song shown here from the Jam (search results, the queue).
    static func hostID(of song: Song) -> String? {
        guard song.id.hasPrefix("jam:"), let bar = song.id.firstIndex(of: "|") else { return nil }
        return String(song.id[song.id.index(after: bar)...])
    }
}

extension JamGuest: Followed {
    var followedName: String { JamWire.title(host ?? "") }
    var playMode: SonosPlayMode? { nil }
    var emptyQueue: (title: String, text: String) {
        ("Nothing next in \(followedName)", "Search, or pick a song of your own, to add it to the Jam.")
    }

    private func command(_ what: String, posMs: Int? = nil) -> Bool {
        guard control else {
            model.notice = "\(host ?? "The host") decides what plays"
            return false
        }
        commandAt = .now
        link?.send(JamOut.command(what, posMs: posMs))
        return true
    }

    func setPlaying(_ playing: Bool) {
        guard command(playing ? "play" : "pause") else { return }
        anchor = (nowMs, .now, playing)
        model.isPlaying = playing
    }

    func seek(toMs ms: Int) {
        guard command("seek", posMs: ms) else { return }
        anchor = (ms, .now, anchor.running)
        model.position = Double(ms) / 1000
    }

    /// The volume is the host's.
    func setVolume(_ value: Double) {}

    func next() { _ = command("next") }
    func previous() { _ = command("prev") }

    func playQueued(_ id: String) { model.notice = "\(host ?? "The host") decides what plays" }

    func move(_ id: String, before targetID: String?) { model.notice = "\(host ?? "The host") decides the order" }

    /// Your own adds always; anyone's while the host lets guests control playback.
    func remove(_ id: String) {
        guard let offset = model.upNext.firstIndex(where: { $0.id == id }), ahead.indices.contains(offset) else { return }
        let mine = aheadBy.indices.contains(offset) && aheadBy[offset]?.gid == you
        guard control || mine else { model.notice = "Only songs you added can go"; return }
        let gone = ahead[offset]
        link?.send(JamOut.command("remove", at: gone.at, id: gone.id))
        ahead.remove(at: offset)
        if aheadBy.indices.contains(offset) { aheadBy.remove(at: offset) }
        model.upNext.remove(at: offset)
    }

    func clear() { model.notice = "\(host ?? "The host") decides what plays" }
}
