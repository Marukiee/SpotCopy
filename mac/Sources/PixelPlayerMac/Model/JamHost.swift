import AppKit
import Observation
import PixelPlayerKit

/// The Jam this Mac hosts (SPOTCOPY-JAM-VOORSTEL.md; Mark, 2026-12-10: friends may join, everyone adds, the host decides
/// the rest). Its queue is SpotCopy's own, wherever it plays (this Mac, Sonos, a phone taken over). It says nothing to
/// anyone before letting them in, each guest has limits (search 4 a second, add 20 a minute, covers 4 a second, lines
/// 64 KB), and it never sends a server address, user, token or stream URL. Following someone else's music ends it.
@MainActor @Observable
final class JamHost {
    static let shared = JamHost()

    /// Someone in the Jam, or asking to come in.
    final class Guest: Identifiable {
        let gid: String
        let who: String
        let name: String
        let app: String
        let link: JamLink
        var search = JamBucket(count: 4, window: 1)
        var add = JamBucket(count: 20, window: 60)
        var cover = JamBucket(count: 4, window: 1)
        var id: String { gid }

        init(gid: String, who: String, name: String, app: String, link: JamLink) {
            self.gid = gid
            self.who = who
            self.name = name
            self.app = app
            self.link = link
        }
    }

    /// Where a song the guests see is in SpotCopy's queue.
    enum Place: Equatable {
        case current, user(Int), next(Int)
    }

    private(set) var on = false
    private(set) var jam = ""
    /// Guests may also play, pause, skip and take out any song (off unless the host turns it on).
    private(set) var control = false
    private(set) var guests: [Guest] = []
    /// People asking to come in, oldest first: a card asks about the first.
    private(set) var asking: [Guest] = []
    /// Who added which song of Next in queue, by its place there, for the letters in the queue.
    private(set) var addedBy: [Int: JamBy] = [:]
    private(set) var currentBy: JamBy?
    /// People invited in the last two minutes, by their device id.
    private(set) var invitedNow: Set<String> = []

    /// A line that has said nothing yet or belongs to someone: kept here while it is open.
    @ObservationIgnored private var sessions: [ObjectIdentifier: (link: JamLink, guest: Guest?)] = [:]
    @ObservationIgnored private var tokens: [String: Date] = [:]
    @ObservationIgnored private var nextGid = 2
    @ObservationIgnored private var rev = 0
    @ObservationIgnored private var sentSignature: String?
    @ObservationIgnored private var sentOrder: [Place] = []
    @ObservationIgnored private var sentIDs: [String] = []
    @ObservationIgnored private var sentBy: [Int: JamBy] = [:]
    /// Songs guests added, oldest first: matched to Next in queue in order, so the same song twice keeps who added each.
    @ObservationIgnored private var attributions: [(id: String, by: JamBy)] = []
    @ObservationIgnored private var tickTimer: Timer?
    @ObservationIgnored private var pingTimer: Timer?
    @ObservationIgnored private var activity: NSObjectProtocol?

    private var model: PlayerModel { .shared }

    // MARK: The Jam

    /// Starts a Jam with SpotCopy's own queue. Not while following someone else's music: that queue isn't yours.
    func start() {
        guard !on else { return }
        if JamGuest.shared.active { model.notice = "You're in \(JamWire.title(JamGuest.shared.host ?? ""))"; return }
        if let followed = Following.current { model.notice = "Not while you follow \(followed.followedName)"; return }
        jam = JamWire.randomID(8)
        on = true
        control = false
        JamNearby.shared.update()
        // The pings and the state on time, also when the window is hidden (App Nap).
        activity = ProcessInfo.processInfo.beginActivity(options: .userInitiatedAllowingIdleSystemSleep, reason: "Hosting a SpotCopy Jam")
        tickTimer?.invalidate()
        tickTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { _ in MainActor.assumeIsolated { JamHost.shared.tick() } }
        tick(force: true)
    }

    /// Ends the Jam for everyone; the music plays on.
    func end() {
        guard on else { return }
        for guest in guests + asking { guest.link.finish(JamOut.bye("ended")) }
        guests = []
        asking = []
        on = false
        tokens = [:]
        attributions = []
        addedBy = [:]
        currentBy = nil
        invitedNow = []
        sentSignature = nil
        tickTimer?.invalidate()
        tickTimer = nil
        if let activity { ProcessInfo.processInfo.endActivity(activity) }
        activity = nil
        JamNearby.shared.update()
    }

    func setControl(_ value: Bool) {
        control = value
        tick(force: true)
    }

    func letIn(_ guest: Guest) {
        asking.removeAll { $0 === guest }
        welcome(guest)
    }

    func refuse(_ guest: Guest) {
        asking.removeAll { $0 === guest }
        guest.link.finish(JamOut.bye("declined"))
    }

    func kick(_ guest: Guest) {
        guests.removeAll { $0 === guest }
        guest.link.finish(JamOut.bye("removed"))
        tick(force: true)
    }

    /// A one-time token for an invite: it lets someone in without asking, for about two minutes.
    private func token() -> String {
        tokens = tokens.filter { Date.now.timeIntervalSince($0.value) < JamWire.inviteLife }
        let token = JamWire.randomID(16)
        tokens[token] = .now
        return token
    }

    /// Invites an app nearby: a short line to its Jam listener with a one-time token, closed after.
    func invite(_ device: JamNearby.Device) {
        guard on else { return }
        invitedNow.insert(device.id)
        DispatchQueue.main.asyncAfter(deadline: .now() + JamWire.inviteLife) { JamHost.shared.invitedNow.remove(device.id) }
        let link = JamLink(to: device.endpoint)
        let line = JamOut.invite(jam: jam, host: JamNearby.me, name: JamNearby.deviceName, port: JamNearby.shared.port, token: token())
        link.start { ok in
            guard ok else {
                JamHost.shared.invitedNow.remove(device.id)
                PlayerModel.shared.notice = "Can't reach \(device.who)"
                return
            }
            link.send(line)
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { link.close() }
        }
    }

    // MARK: Lines

    /// A line came in on the Jam listener: a guest, someone asking, or an invite to someone else's Jam.
    func accept(_ link: JamLink) {
        let key = ObjectIdentifier(link)
        sessions[key] = (link, nil)
        link.onMessage = { [weak link] message in
            MainActor.assumeIsolated { if let link { JamHost.shared.received(message, on: link) } }
        }
        link.onClose = { [weak link] in
            MainActor.assumeIsolated { if let link { JamHost.shared.closed(link) } }
        }
        link.start()
        if pingTimer == nil {
            pingTimer = Timer.scheduledTimer(withTimeInterval: JamWire.ping, repeats: true) { _ in MainActor.assumeIsolated { JamHost.shared.ping() } }
        }
    }

    private func ping() {
        for (key, session) in sessions {
            if Date.now.timeIntervalSince(session.link.heard) > JamWire.silence {
                session.link.close()
                sessions[key] = nil
                continue
            }
            if session.guest != nil { session.link.send(JamOut.pingLine) }
        }
        if sessions.isEmpty {
            pingTimer?.invalidate()
            pingTimer = nil
        }
    }

    private func closed(_ link: JamLink) {
        let key = ObjectIdentifier(link)
        guard let session = sessions.removeValue(forKey: key) else { return }
        if let guest = session.guest, guests.contains(where: { $0 === guest }) || asking.contains(where: { $0 === guest }) {
            guests.removeAll { $0 === guest }
            asking.removeAll { $0 === guest }
            tick(force: true)
        }
    }

    private func received(_ message: JamMessage, on link: JamLink) {
        let key = ObjectIdentifier(link)
        guard let session = sessions[key] else { return }
        switch message {
        case .ping:
            return
        case .bye:
            link.close()
            return
        case .invite(let invite):
            JamGuest.shared.invited(invite, from: link.address)
            link.close()
            return
        case .hello(let hello) where session.guest == nil:
            sessions[key]?.guest = self.hello(hello, on: link)
            return
        default:
            break
        }
        // Nothing before letting someone in.
        guard let guest = session.guest, guests.contains(where: { $0 === guest }) else { return }
        let now = ProcessInfo.processInfo.systemUptime
        switch message {
        case .search(let req, let query):
            if guest.search.take(now: now) { guest.link.send(JamOut.results(search(query, req: req))) } else { nope(guest, "slow") }
        case .browse(let req, let kind, let id):
            if guest.search.take(now: now) { guest.link.send(JamOut.results(browse(kind, id: id, req: req))) } else { nope(guest, "slow") }
        case .add(let id, let match):
            if guest.add.take(now: now) { add(id: id, match: match, by: guest) } else { nope(guest, "slow") }
        case .coverGet(let id):
            if guest.cover.take(now: now) { cover(id, to: guest) }
        case .command(let what, let posMs, let at, let id):
            command(what, posMs: posMs, at: at, id: id, by: guest)
        default:
            break
        }
    }

    private func hello(_ hello: JamHello, on link: JamLink) -> Guest? {
        guard hello.v == JamWire.version else { link.finish(JamOut.bye("version")); return nil }
        guard on else { link.finish(JamOut.bye("nojam")); return nil }
        guard guests.count < JamWire.guestsMax else { link.finish(JamOut.bye("full")); return nil }
        let guest = Guest(gid: "g\(nextGid)", who: hello.who.isEmpty ? "Guest" : hello.who, name: hello.name, app: hello.app, link: link)
        nextGid += 1
        // Invited: in at once, with a token that works once and for about two minutes.
        if let token = hello.invite, let at = tokens.removeValue(forKey: token), Date.now.timeIntervalSince(at) < JamWire.inviteLife {
            welcome(guest)
            return guest
        }
        asking.append(guest)
        link.send(JamOut.waitLine)
        return guest
    }

    private func welcome(_ guest: Guest) {
        guard on, guest.link.open else { return }
        guests.append(guest)
        guest.link.send(JamOut.welcome(jam: jam, host: JamNearby.me, you: guest.gid, control: control))
        sentSignature = nil
        tick(force: true)
    }

    private func nope(_ guest: Guest, _ why: String, title: String? = nil) {
        guest.link.send(JamOut.nope(why, title: title))
    }

    // MARK: What guests see

    private func song(at place: Place) -> Song? {
        switch place {
        case .current: model.current.id.isEmpty ? nil : model.current
        case .user(let index): model.userQueue.indices.contains(index) ? model.userQueue[index] : nil
        case .next(let index): model.upNext.indices.contains(index) ? model.upNext[index] : nil
        }
    }

    static func track(_ song: Song) -> RemoteTrack {
        let path = song.source.localURL?.path ?? song.source.serverPath
        return RemoteTrack(id: song.id, path: path, title: song.title, artist: song.artist, album: song.album.title, durationMs: song.seconds * 1000)
    }

    /// Who added the song that plays and each song of Next in queue: the oldest guest's add of the same song first.
    private func matchAttributions() {
        var unused = attributions
        var kept: [(id: String, by: JamBy)] = []
        var byUser: [Int: JamBy] = [:]
        var current: JamBy?
        func take(_ id: String) -> JamBy? {
            guard let index = unused.firstIndex(where: { $0.id == id }) else { return nil }
            let found = unused.remove(at: index)
            kept.append(found)
            return found.by
        }
        if !model.current.id.isEmpty { current = take(model.current.id) }
        for (index, song) in model.userQueue.enumerated() { if let by = take(song.id) { byUser[index] = by } }
        // An add that left the queue (played, or taken out) is forgotten.
        attributions = kept
        if byUser != addedBy { addedBy = byUser }
        if current != currentBy { currentBy = current }
    }

    private func tick(force: Bool = false) {
        guard on else { return }
        // Following someone else's music ends the Jam: that queue isn't yours to share.
        if Following.active { end(); return }
        matchAttributions()
        var order: [Place] = model.current.id.isEmpty ? [] : [.current]
        order += model.userQueue.indices.map { Place.user($0) }
        order += model.upNext.indices.map { Place.next($0) }
        order = Array(order.prefix(1 + JamWire.queueAhead))
        let songs = order.compactMap(song(at:))
        var byPlace: [Int: JamBy] = [:]
        for (index, place) in order.enumerated() {
            switch place {
            case .current: byPlace[index] = currentBy
            case .user(let at): byPlace[index] = addedBy[at]
            case .next: break
            }
        }
        let signature = songs.enumerated().map { "\($0.element.id)@\($0.offset):\(byPlace[$0.offset]?.gid ?? "")" }.joined(separator: ",")
        let changed = signature != sentSignature
        if changed { rev += 1 }
        let people = [JamPerson(gid: "h", who: JamNearby.me, name: JamNearby.deviceName, app: JamWire.app)]
            + guests.map { JamPerson(gid: $0.gid, who: $0.who, name: $0.name, app: $0.app) }
        let state = JamOut.state(JamState(rev: rev, playing: model.isPlaying, positionMs: Int(model.position * 1000),
                                              song: model.current.id.isEmpty ? nil : Self.track(model.current), control: control, people: people))
        var queue: Data?
        if changed || force {
            sentSignature = signature
            sentOrder = order
            sentIDs = songs.map(\.id)
            sentBy = byPlace
            let items = songs.enumerated().map { JamItem(track: Self.track($0.element), by: byPlace[$0.offset]) }
            queue = JamOut.queue(JamQueue(rev: rev, index: 0, offset: 0, total: items.count, items: items))
        }
        for guest in guests {
            guest.link.send(state)
            if let queue { guest.link.send(queue) }
        }
    }

    // MARK: Guests' requests

    private func search(_ query: String, req: Int) -> JamResults {
        let words = jamFold(query).trimmingCharacters(in: .whitespaces)
        guard !words.isEmpty else { return JamResults(req: req, songs: []) }
        let library = Library.shared
        var songs: [RemoteTrack] = []
        for song in library.songs where !song.isSpotify {
            if jamFold("\(song.title) \(song.artist) \(song.album.title)").contains(words) { songs.append(Self.track(song)) }
            if songs.count == 50 { break }
        }
        let albums = library.albums.filter { jamFold("\($0.title) \($0.artist)").contains(words) }.prefix(20)
            .map { JamAlbum(id: $0.id, title: $0.title, artist: $0.artist) }
        var seen = Set<String>()
        var artists: [JamArtist] = []
        for song in library.songs where artists.count < 20 && !seen.contains(song.artist) {
            seen.insert(song.artist)
            if jamFold(song.artist).contains(words) { artists.append(JamArtist(id: song.artist, name: song.artist)) }
        }
        return JamResults(req: req, songs: songs, albums: Array(albums), artists: artists)
    }

    private func browse(_ kind: String, id: String, req: Int) -> JamResults {
        let songs: [Song] = switch kind {
        case "album": Library.shared.songs(for: .album(id))
        case "artist": Library.shared.songs(for: .artist(id))
        default: []
        }
        return JamResults(req: req, songs: songs.filter { !$0.isSpotify }.prefix(50).map(Self.track))
    }

    /// A guest's song goes at the end of Next in queue, as Add to queue, with who added it.
    private func add(id: String?, match: RemoteTrack?, by guest: Guest) {
        let song: Song? = if let id { Library.shared.song(id: id) } else if let match { Self.find(match) } else { nil }
        guard let song, !song.isSpotify else { nope(guest, "missing", title: match?.ti); return }
        model.addToQueue([song])
        attributions.append((song.id, JamBy(gid: guest.gid, who: guest.who)))
        tick()
    }

    /// One of this Mac's songs for a guest's own: by the end of its path, then by title and artist (as PixelPlayer's
    /// matcher).
    static func find(_ track: RemoteTrack) -> Song? {
        let songs = Library.shared.songs
        let tail = track.p.lowercased()
        if !tail.isEmpty, let found = songs.first(where: { song in
            let path = song.source.localURL?.path ?? song.source.serverPath ?? ""
            return !path.isEmpty && path.lowercased().hasSuffix(tail)
        }) { return found }
        let title = jamFold(track.ti), artist = jamFold(track.ar)
        return songs.first { jamFold($0.title) == title && (artist.isEmpty || jamFold($0.artist) == artist) }
    }

    private func command(_ what: String, posMs: Int?, at: Int?, id: String?, by guest: Guest) {
        if what == "remove" {
            // The song at that place when the queue was sent, still there and still the same song.
            guard let at, sentOrder.indices.contains(at), at < sentIDs.count, let id, sentIDs[at] == id else { return }
            let place = sentOrder[at]
            guard place != .current, song(at: place)?.id == id else { return }
            guard control || sentBy[at]?.gid == guest.gid else { nope(guest, "control"); return }
            switch place {
            case .user(let index):
                model.userQueue.remove(at: index)
                if let gone = attributions.firstIndex(where: { $0.id == id && $0.by.gid == (sentBy[at]?.gid ?? "") }) { attributions.remove(at: gone) }
            case .next(let index):
                model.upNext.remove(at: index)
            case .current:
                break
            }
        } else {
            guard control else { nope(guest, "control"); return }
            switch what {
            case "play": if !model.isPlaying { model.setPlaying(true) }
            case "pause": if model.isPlaying { model.setPlaying(false) }
            case "next": Playback.shared.next()
            case "prev": Playback.shared.previous()
            case "seek": if let posMs { model.seek(to: Double(max(0, posMs)) / 1000) }
            default: return
            }
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { JamHost.shared.tick() }
    }

    /// A cover of at most 160 px from what this Mac has (the file's own, or the one loaded already): never an address.
    private func cover(_ id: String, to guest: Guest) {
        let song = Library.shared.song(id: id) ?? ([model.current] + model.userQueue + model.upNext).first { $0.id == id }
        guard let song else { guest.link.send(JamOut.cover(id: id, jpg: nil)); return }
        Task { @MainActor in
            let image = await CoverCache.shared.image(for: song.album)
            guest.link.send(JamOut.cover(id: id, jpg: image.flatMap { Self.jpeg($0, side: 160) }))
        }
    }

    static func jpeg(_ image: NSImage, side: CGFloat) -> Data? {
        guard let cg = image.cgImage(forProposedRect: nil, context: nil, hints: nil) else { return nil }
        let scale = min(1, side / CGFloat(max(cg.width, cg.height)))
        let width = max(1, Int(CGFloat(cg.width) * scale)), height = max(1, Int(CGFloat(cg.height) * scale))
        guard let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        context.interpolationQuality = .high
        context.draw(cg, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let small = context.makeImage() else { return nil }
        return NSBitmapImageRep(cgImage: small).representation(using: .jpeg, properties: [.compressionFactor: 0.8])
    }
}
