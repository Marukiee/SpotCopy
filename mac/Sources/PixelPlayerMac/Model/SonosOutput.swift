import AppKit
import Observation
import PixelPlayerKit

/// Plays on Sonos speakers through the kit's controller (spec section 5). The Mac's own queue stays the one that counts:
/// the controller reads it and moves it to follow the speaker. While the speakers play, the Mac plays nothing itself;
/// a clock moves the position, and it waits at the end of a song until the speaker has moved on.
@MainActor @Observable
final class SonosOutput {
    static let shared = SonosOutput()

    struct Room: Identifiable, Hashable {
        let id: String
        let name: String
    }

    private(set) var groups: [SonosGroup] = []
    private(set) var session: SonosSessionState?
    /// A short line in Connect about what just happened (a takeover, a skipped song, an unreachable server).
    private(set) var note: String? { didSet { noteAt = .now } }
    @ObservationIgnored private var noteAt = Date.distantPast
    /// The line while it is news: after ten minutes it goes (Mark, 2026-12-04: "TV kamer is playing something else now"
    /// still stood the next day, as if a speaker were still in play).
    var freshNote: String? { Date.now.timeIntervalSince(noteAt) < 600 ? note : nil }
    private(set) var connecting = false
    /// Rooms just tapped in Connect that are not where they were asked to be yet, with whether they should play along:
    /// Connect shows a spinner in place of the round until the speaker really plays (or has really left the group).
    private(set) var pending: [String: Bool] = [:]

    var controlsPlayback: Bool { connecting || session != nil }

    @ObservationIgnored private var controller: SonosController?
    @ObservationIgnored private var discovery: SonosDiscovery?
    @ObservationIgnored private var applying = false
    /// The place in the song at a moment, and whether the clock ran from there. The clock keeps its own running flag:
    /// the player's play state can change a moment before the anchor is moved, and must not change the time already counted.
    @ObservationIgnored private var anchor: (ms: Int, at: Date, running: Bool) = (0, .now, false)
    /// A small correction from the speaker still to be eased in, so the bar and the lyrics glide instead of jump.
    @ObservationIgnored private var slewMs = 0
    @ObservationIgnored private var clock: Timer?
    @ObservationIgnored private var tracks: [String: SonosTrackInput] = [:]
    @ObservationIgnored private var tracksClient: SubsonicClient?
    /// Tickets from Navidrome for songs a speaker can't play as they are (FLAC above 48 kHz and the like): with one the
    /// speaker gets them converted to FLAC 48 kHz, so they stay lossless. Never MP3. A ticket runs out after two days.
    @ObservationIgnored private var conversions: [String: (ticket: String, until: Date)] = [:]
    /// Whether the server can convert like that (OpenSubsonic `transcoding`); nil until asked.
    @ObservationIgnored private var serverConverts: Bool?
    @ObservationIgnored private var lastLoggedSession = ""
    /// What the groups outside our session play, by group id, read every 3 s while Connect is open (only reading).
    private(set) var polled: [String: SonosNowPlaying] = [:]
    @ObservationIgnored private var nowPlayingTask: Task<Void, Never>?

    private var model: PlayerModel { .shared }
    private var sample: Bool { Library.shared.isSample }

    private init() {
        if let data = UserDefaults.standard.data(forKey: "sonos.groups"), let saved = try? JSONDecoder().decode([SonosGroup].self, from: data) {
            groups = saved
        }
    }

    // MARK: Settings

    static var manualHosts: [String] {
        if Debug.active { return (ProcessInfo.processInfo.environment["PP_SONOS_HOSTS"] ?? "").split(separator: ",").map(String.init) }
        return (UserDefaults.standard.string(forKey: "sonos.hosts") ?? "").split(whereSeparator: { $0 == "," || $0 == "\n" || $0 == " " }).map(String.init)
    }

    private var addressSettings: SonosAddressSettings {
        let login = Library.shared.client?.config.server.absoluteString
        if Debug.active { return SonosAddressSettings(loginAddress: login) }
        return SonosAddressSettings(loginAddress: login, homeAddress: UserDefaults.standard.string(forKey: "sonos.home") ?? "",
                                    coverAddress: UserDefaults.standard.string(forKey: "sonos.cover") ?? "")
    }

    /// The controller, made the first time Connect opens: no network traffic before anyone asks for speakers.
    private func ensureController() -> SonosController? {
        if let controller { return controller }
        guard !sample else { return nil }
        // Scripted runs never search the network: only the hosts they were given.
        let ssdp = !Debug.active && UserDefaults.standard.object(forKey: "sonos.search") as? Bool ?? true
        let known = Debug.active ? [] : UserDefaults.standard.stringArray(forKey: "sonos.known") ?? []
        let discovery = SonosDiscovery(manualHosts: Self.manualHosts, knownHosts: known, allowSSDP: ssdp)
        let controller = SonosController(local: SonosBridge(), discovery: discovery, settings: addressSettings, cachedGroups: groups)
        self.discovery = discovery
        self.controller = controller
        Task {
            await controller.setEventHandler { event in Task { @MainActor in SonosOutput.shared.handle(event) } }
        }
        return controller
    }

    // MARK: Rooms

    var rooms: [Room] {
        if sample { return Sample.rooms.map { Room(id: $0.id, name: $0.name) } }
        var seen = Set<String>()
        return groups.flatMap(\.members).filter { seen.insert($0.uuid).inserted }.sorted { $0.name < $1.name }
            .map { Room(id: $0.uuid, name: $0.name) }
    }

    func isOn(_ room: Room) -> Bool {
        if sample { return model.group.contains(room.id) }
        if let followed = followedGroup { return followed.members.contains { $0.uuid == room.id } }
        return session?.group.members.contains { $0.uuid == room.id } ?? false
    }

    /// The room that leads the playing group cannot leave it while other rooms play along.
    /// No room is locked: the room that leads can be unticked too, and another room of the group takes over.
    func isLocked(_ room: Room) -> Bool { false }

    var groupName: String? {
        if sample { return nil }
        return session?.group.displayName ?? followedGroup?.displayName
    }

    /// Connect opened or closed: rooms are looked up while it is open.
    func connectShown(_ shown: Bool) {
        guard let controller = ensureController() else { return }
        Task {
            if shown {
                await controller.setSettings(addressSettings)
                await controller.warmUp()
                _ = await controller.refresh()
            }
            await controller.watchGroups(shown)
        }
        nowPlayingTask?.cancel()
        nowPlayingTask = nil
        guard shown, !sample else { return }
        nowPlayingTask = Task { [weak self] in
            while !Task.isCancelled {
                await self?.readNowPlaying(controller)
                try? await Task.sleep(for: .seconds(3))
            }
        }
    }

    /// What every group outside our session plays, all at once. The position is left out, so Connect only redraws when
    /// the song or its state changes.
    private func readNowPlaying(_ controller: SonosController) async {
        let ours = session?.group.coordinatorUUID
        let others = groups.filter { $0.coordinatorUUID != ours }
        let found = await withTaskGroup(of: (String, SonosNowPlaying?).self) { tasks in
            for group in others { tasks.addTask { (group.id, await controller.nowPlaying(group)) } }
            var found: [String: SonosNowPlaying] = [:]
            for await (id, now) in tasks {
                guard var now else { continue }
                now.positionMs = 0
                found[id] = now
            }
            return found
        }
        if found != polled { polled = found }
    }

    /// What plays on a group that is not ours, when there is something on it: Connect shows it under the room, and a tap
    /// asks whether to keep that playing or to play your own music there.
    func foreign(_ block: Block) -> SonosNowPlaying? {
        guard !plays(block) else { return nil }
        let now = sample ? Self.sampleNowPlaying[block.id] : polled[block.id]
        return now?.hasContent == true ? now : nil
    }

    /// The made-up sample: Bedroom and Study play a song of the sample library, Kitchen has one paused.
    private static let sampleNowPlaying: [String: SonosNowPlaying] = [
        "sample-linked": SonosNowPlaying(state: .playing, source: .queue, title: "Night Signal", artist: "Kestrel Bay"),
        "sample-kitchen": SonosNowPlaying(state: .paused, source: .spotify, title: "Copper Moon", artist: "Ruby Ash"),
    ]

    /// Keep playing what a group plays, and take it over (Mark, 2026-12-02): the player follows and works that speaker
    /// without changing its queue, until you pick your own music. As Spotify's Connect, what played here or on our other
    /// speakers stops.
    func keepPlaying(_ block: Block) {
        // A phone followed lets go first, so the Mac's own music is what waits.
        PhoneFollower.shared.stop(restore: true)
        if sample {
            model.group = Set(block.rooms.map(\.id))
            SonosFollower.shared.start(block, now: Self.sampleNowPlaying[block.id], live: false)
            return
        }
        if RemoteController.shared.isActive { RemoteController.shared.disconnect() }
        stopForOtherOutput()
        Playback.shared.handOff()
        SonosFollower.shared.start(block, now: polled[block.id], live: true)
    }

    /// The group taken over, found again by its id or else by the room that leads it.
    private var followedGroup: SonosGroup? {
        let follower = SonosFollower.shared
        guard follower.active else { return nil }
        return groups.first { $0.id == follower.groupID } ?? groups.first { $0.coordinatorUUID == follower.leadID }
    }

    func followedNowPlaying() async -> SonosNowPlaying? {
        guard let controller = ensureController(), let group = followedGroup else { return nil }
        return await controller.nowPlaying(group)
    }

    func followedVolume() async -> Int? {
        guard let controller = ensureController(), let group = followedGroup else { return nil }
        return await controller.groupVolume(group)
    }

    func followCommand(_ command: SonosRemoteCommand) {
        guard let controller = ensureController(), let group = followedGroup else { return }
        Task { await controller.remote(group, command) }
    }

    /// The followed group's own Sonos queue, as the app that filled it left it.
    func followedQueue() async -> [SonosQueueItem]? {
        guard let controller = ensureController(), let group = followedGroup else { return nil }
        return await controller.queue(group)
    }

    func followedPlayMode() async -> SonosPlayMode? {
        guard let controller = ensureController(), let group = followedGroup else { return nil }
        return await controller.playMode(group)
    }

    /// A song moved or removed on the followed group's queue. True when the speaker took it.
    func followEdit(_ edit: SonosQueueEdit) async -> Bool {
        guard let controller = ensureController(), let group = followedGroup else { return false }
        return await controller.editQueue(group, edit)
    }

    /// A song of the followed group's queue picked: the speaker plays it, by its place counted from 1.
    func followPlayTrack(_ number: Int) {
        guard let controller = ensureController(), let group = followedGroup else { return }
        Task { await controller.playTrack(group, number: number) }
    }

    /// The name of the group taken over, for the queue's headings and notices.
    var followedName: String? { followedGroup?.displayName ?? blocks.first { SonosFollower.shared.follows($0) }?.title }

    /// You picked a song while a group was taken over: it plays there, as Play my music here would.
    func playMine(on block: Block) { tap(block) }

    /// The group of a room that is on its own, for its now-playing line.
    func soloBlock(of room: Room) -> Block? {
        blocks.first { $0.rooms.count == 1 && $0.lead.id == room.id }
    }

    func isPending(_ room: Room) -> Bool { pending[room.id] != nil }

    // MARK: Rooms as Sonos groups them (Connect, variant B: the group's row, its rooms set in under it)

    struct Block: Identifiable, Hashable {
        let id: String
        /// The room that leads the group (its name is in the group's row).
        let lead: Room
        /// Every room of the group by name, the one that leads too: so rooms never pass each other when the group
        /// changes (on the phone the names ran over each other while the leader stood first, 2026-11-29).
        let rooms: [Room]

        init(id: String, rooms: [Room], lead: Room? = nil) {
            self.id = id
            self.rooms = rooms.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
            self.lead = lead ?? self.rooms[0]
        }
        /// As Spotify names a group: "Marks kamer 2 + 1".
        var title: String { rooms.count > 1 ? "\(lead.name) + \(rooms.count - 1)" : lead.name }
    }

    var blocks: [Block] {
        if sample { return sampleBlocks }
        var seen = Set<String>()
        return groups.compactMap { group -> Block? in
            let lead = group.coordinator
            let rooms = group.members.filter { seen.insert($0.uuid).inserted }.map { Room(id: $0.uuid, name: $0.name) }
            guard !rooms.isEmpty else { return nil }
            return Block(id: group.id, rooms: rooms, lead: rooms.first { $0.id == lead.uuid })
        }
        .sorted { $0.lead.name < $1.lead.name }
    }

    /// The sample speakers: what plays as one group, Bedroom and Study grouped in "the Sonos app", the rest on their own.
    private var sampleBlocks: [Block] {
        let all = Sample.rooms.map { Room(id: $0.id, name: $0.name) }
        let playing = all.filter { model.group.contains($0.id) }
        let linked = all.filter { ["bedroom", "study"].contains($0.id) && !model.group.contains($0.id) }
        var blocks: [Block] = []
        if !playing.isEmpty { blocks.append(Block(id: "sample-playing", rooms: playing)) }
        if linked.count > 1 { blocks.append(Block(id: "sample-linked", rooms: linked)) }
        let used = Set(blocks.flatMap(\.rooms).map(\.id))
        blocks += all.filter { !used.contains($0.id) }.map { Block(id: "sample-" + $0.id, rooms: [$0]) }
        return blocks.sorted { $0.lead.name < $1.lead.name }
    }

    /// Whether the music plays on this group now.
    func plays(_ block: Block) -> Bool {
        if sample { return block.id == "sample-playing" }
        return session?.group.coordinatorUUID == block.lead.id || SonosFollower.shared.follows(block)
    }

    func isPending(_ block: Block) -> Bool { pending["group:" + block.id] != nil }

    private var playingSomewhere: Bool { sample ? !model.group.isEmpty : session != nil }

    /// A room: a room under a group always plays there alone, out of the group first, also when that group plays (the rest
    /// stops, the music goes on from the same moment); the group's row is for the whole group (Mark, 2026-11-29). A room on
    /// its own joins the group that plays, or leaves it, and with nothing on the speakers plays there.
    func tap(_ room: Room) {
        if isGrouped(room) { playHere(room); return }
        if playingSomewhere { setRoom(room, on: !isOn(room)); return }
        if sample {
            markPending(room.id, on: true)
            Task {
                try? await Task.sleep(for: .milliseconds(Debug.active ? 2500 : 1200))
                model.group = [room.id]
                pending[room.id] = nil
            }
            return
        }
        guard let controller = ensureController() else { return }
        markPending(room.id, on: true)
        start(.only(room.id), controller: controller)
    }

    // MARK: The three dots of a room or a group, as on the phone

    /// Whether Sonos has this room grouped with others now.
    func isGrouped(_ room: Room) -> Bool { blocks.contains { $0.rooms.count > 1 && $0.rooms.contains(room) } }

    /// Plays on this room alone, also while another group plays: it comes out of its group first.
    func playHere(_ room: Room) {
        if sample {
            markPending(room.id, on: true)
            Task {
                try? await Task.sleep(for: .milliseconds(Debug.active ? 2500 : 1200))
                model.group = [room.id]
                pending[room.id] = nil
            }
            return
        }
        guard let controller = ensureController() else { return }
        markPending(room.id, on: true)
        start(.only(room.id), controller: controller)
    }

    /// Plays on the whole group as Sonos has it, also while another group plays.
    func playHere(_ block: Block) {
        guard !plays(block) else { return }
        if sample || session == nil { tap(block); return }
        guard let controller = ensureController() else { return }
        markPending("group:" + block.id, on: true)
        start(.group(block.id), controller: controller)
    }

    /// Takes a room out of its Sonos group, also when nothing plays on that group.
    func takeOut(_ room: Room) {
        if sample || isOn(room) { setRoom(room, on: false); return }
        guard let controller = ensureController(), let group = groups.first(where: { $0.members.contains { $0.uuid == room.id } }),
              group.members.count > 1 else { return }
        markPending(room.id, on: false)
        if group.coordinatorUUID == room.id {
            // The room that leads hands the group to another room, as the Sonos app does.
            Task { await controller.removeCoordinator(groupID: group.id) }
        } else {
            let rest = Set(group.members.map(\.uuid)).subtracting([room.id, group.coordinatorUUID])
            Task { await controller.setGroupMembers(groupID: group.id, memberUUIDs: rest) }
        }
    }

    /// Every room of the group on its own again; the room that leads keeps playing when the music was there.
    func ungroup(_ block: Block) {
        if sample {
            if plays(block) { model.group = [block.lead.id] }
            return
        }
        guard let controller = ensureController() else { return }
        for room in block.rooms where room != block.lead { markPending(room.id, on: false) }
        Task { await controller.ungroup(groupID: block.id) }
    }

    /// A group's row: with nothing on the speakers the music goes to the whole group; while another group plays, its
    /// rooms join that one.
    func tap(_ block: Block) {
        guard !plays(block) else { return }
        let key = "group:" + block.id
        if sample {
            markPending(key, on: true)
            Task {
                try? await Task.sleep(for: .milliseconds(Debug.active ? 2500 : 1200))
                model.group.formUnion(block.rooms.map(\.id))
                pending[key] = nil
            }
            return
        }
        guard let controller = ensureController() else { return }
        markPending(key, on: true)
        if session != nil {
            Task { await controller.addToActiveGroup(groupID: block.id) }
        } else {
            start(.group(block.id), controller: controller)
        }
    }

    func setRoom(_ room: Room, on: Bool) {
        if sample {
            // The sample speakers take a moment too, as real ones do, so the spinner can be seen.
            markPending(room.id, on: on)
            Task {
                try? await Task.sleep(for: .milliseconds(Debug.active ? 2500 : 1200))
                if on { model.group.insert(room.id) } else { model.group.remove(room.id) }
                pending[room.id] = nil
            }
            return
        }
        guard let controller = ensureController() else { return }
        markPending(room.id, on: on)
        if let group = session?.group {
            var others = Set(group.members.map(\.uuid)).subtracting([group.coordinatorUUID])
            if on {
                others.insert(room.id)
            } else if room.id == group.coordinatorUUID {
                // The last room goes back to the Mac; a leading room hands the music to another room of the group.
                if group.members.count == 1 { backToMac() } else { Task { await controller.removeCoordinator(groupID: group.id) } }
                return
            } else {
                others.remove(room.id)
            }
            Task { await controller.setGroupMembers(groupID: group.id, memberUUIDs: others) }
        } else if on {
            // Only this room, also when Sonos has it grouped with others: it comes out of that group first, so the
            // others don't start playing along unseen (Mark, 2026-11-29).
            start(.only(room.id), controller: controller)
        }
    }

    /// Where a connect goes: a group as Sonos has it, or one room on its own.
    enum Target: CustomStringConvertible {
        case group(String)
        case only(String)
        var description: String {
            switch self {
            case .group(let id): "group \(id)"
            case .only(let uuid): "only \(uuid)"
            }
        }
    }

    private func start(_ target: Target, controller: SonosController) {
        // Another speaker while one was taken over (or a phone followed): your own music goes there.
        SonosFollower.shared.stop(restore: true)
        PhoneFollower.shared.stop(restore: true)
        guard !model.current.id.isEmpty else { note = "Play a song first."; pending = [:]; return }
        model.refreshFromLibrary()
        // The speaker fetches the music from Navidrome. Without the server's copy of the song that plays it would skip
        // song after song (as it did through 25 songs on 2026-11-26), so it does not take over: the Mac plays on.
        // A Spotify song the speaker fetches itself, with the account linked in the Sonos app.
        if (Library.shared.fresh(model.current).source.serverID == nil && !model.current.isSpotify) || Library.shared.client == nil {
            if case .loading = Library.shared.status {
                waitForLibrary(target, controller: controller)
            } else {
                SonosLog.write("connect refused: \(model.current.title) has no server copy, library=\(Library.shared.status)")
                note = Library.shared.client == nil ? "Sign in to Navidrome first: the speaker plays from your server."
                    : "\(model.current.title) is only on this Mac, so the speaker can't play it. Pick a song from your server."
                pending = [:]
            }
            return
        }
        // The Spotify song picked a moment ago, waiting for a speaker: it plays now.
        if model.playOnSpeaker, model.current.isSpotify { model.isPlaying = true }
        model.playOnSpeaker = false
        // One place at a time: a phone that played lets go first, and the music carries on here.
        let wasPlaying = model.isPlaying
        RemoteController.shared.disconnect()
        model.isPlaying = wasPlaying
        note = nil
        connecting = true
        setAnchor(Int(model.position * 1000), running: model.isPlaying)
        Playback.shared.handOff()
        startClock()
        let withoutServer = ([model.current] + model.userQueue + model.upNext).prefix(50).filter { Library.shared.fresh($0).source.serverID == nil }.count
        let first = Library.shared.fresh(model.current)
        SonosLog.write("connect \(target) current=\(model.current.title) server=\(first.source.serverID ?? "none") notOnServerInNext50=\(withoutServer) login=\(Library.shared.client != nil) library=\(Library.shared.status) at=\(Int(model.position))s playing=\(model.isPlaying) format=\(first.source.suffix ?? "?")/\(first.source.sampleRate ?? 0) converts=\(Self.needsConverting(first))")
        Task {
            await prepareConversions()
            await controller.setSettings(addressSettings)
            var ok: Bool
            switch target {
            case .group(let id): ok = await controller.connect(groupID: id)
            case .only(let uuid):
                ok = await controller.playFavorite(memberUUIDs: [uuid])
                // A room just taken out of its group may need a moment before it takes the queue: try twice more.
                for _ in 0..<2 where !ok && session == nil {
                    try? await Task.sleep(for: .seconds(1))
                    _ = await controller.refresh()
                    ok = await controller.playFavorite(memberUUIDs: [uuid])
                }
            }
            SonosLog.write("connect result \(ok)")
            connecting = false
            // The speakers did not take it: the Mac plays on from the same spot.
            if !ok, session == nil {
                pending = [:]
                ended()
                if model.isPlaying { Playback.shared.setPlaying(true) }
            }
        }
    }

    /// Right after a launch the server's list may still be coming: wait for it (at most half a minute), then connect.
    private func waitForLibrary(_ target: Target, controller: SonosController) {
        connecting = true
        note = "Loading your library…"
        SonosLog.write("connect waits for the library")
        Task {
            for _ in 0..<60 {
                guard case .loading = Library.shared.status else { break }
                try? await Task.sleep(for: .milliseconds(500))
            }
            connecting = false
            note = nil
            if case .loading = Library.shared.status {
                note = "Your library is still loading. Try again in a moment."
                pending = [:]
                return
            }
            start(target, controller: controller)
        }
    }

    /// Back to this Mac: the speakers pause and the Mac plays on from the same spot.
    func backToMac() {
        SonosFollower.shared.stop(restore: true)
        PhoneFollower.shared.stop(restore: true)
        guard let controller, controlsPlayback else { return }
        let playing = model.isPlaying
        Task {
            await controller.switchToLocal()
            session = nil
            connecting = false
            ended()
            settlePending()
            if playing { Playback.shared.setPlaying(true) }
        }
    }

    /// Another output takes over (a phone): the speakers pause, the Mac stays quiet.
    func stopForOtherOutput() {
        SonosFollower.shared.stop(restore: true)
        guard let controller, controlsPlayback else { return }
        Task { await controller.switchToLocal() }
        session = nil
        connecting = false
        pending = [:]
        ended()
    }

    /// Waits for a tapped room. A speaker that never gets there lets go of the spinner after 20 seconds.
    private func markPending(_ id: String, on: Bool) {
        pending[id] = on
        Task {
            try? await Task.sleep(for: .seconds(20))
            if pending[id] == on { pending[id] = nil }
        }
    }

    /// A tapped room is there once it is in the group, the group took over and, while the music plays, the speaker
    /// plays it too; or once it is out of the group.
    private func settlePending() {
        guard !pending.isEmpty else { return }
        let ready = !connecting && session?.isConnecting == false && (!model.isPlaying || session?.transportState == "PLAYING")
        for (id, on) in pending {
            let there: Bool
            if id.hasPrefix("group:") {
                // A group is there once it plays, or once its rooms joined the group that plays (its own id is gone then).
                let groupID = String(id.dropFirst(6))
                there = ready && (session?.group.id == groupID || !groups.contains { $0.id == groupID })
            } else {
                let inGroup = session?.group.members.contains { $0.uuid == id } ?? false
                // Taken out: done once the room stands on its own, also when nothing plays.
                let alone = !groups.contains { group in group.members.count > 1 && group.members.contains { $0.uuid == id } }
                there = on ? inGroup && ready : !inGroup && alone
            }
            if there { pending[id] = nil }
        }
    }

    private func ended() {
        clock?.invalidate()
        clock = nil
        tracks = [:]
    }

    /// The search and the speaker list in Settings changed: the next look for rooms uses them.
    /// The home or cover address changed in Settings: used from the next song that goes to a speaker, also mid-session.
    func addressesChanged() {
        guard let controller else { return }
        let settings = addressSettings
        Task { await controller.setSettings(settings) }
    }

    func settingsChanged() {
        guard !controlsPlayback else { return }
        if let controller { Task { await controller.watchGroups(false) } }
        controller = nil
        discovery = nil
    }

    // MARK: Volume

    var groupVolume: Double {
        get { Double(session?.groupVolume ?? 0) }
        set {
            session?.groupVolume = Int(newValue.rounded())
            guard let controller else { return }
            Task { await controller.setGroupVolume(Int(newValue.rounded())) }
        }
    }

    func volume(of room: Room) -> Double { Double(session?.speakerVolumes[room.id] ?? 0) }

    func setVolume(of room: Room, _ value: Double) {
        session?.speakerVolumes[room.id] = Int(value.rounded())
        guard let controller else { return }
        Task { await controller.setSpeakerVolume(uuid: room.id, Int(value.rounded())) }
    }

    // MARK: Events from the controller

    private func handle(_ event: SonosEvent) {
        switch event {
        case .session(let state):
            // Only when something changes, not every poll.
            let key = state.map { "\($0.group.id)|\($0.isConnecting)|\($0.transportState)|\($0.track)" } ?? "none"
            if key != lastLoggedSession {
                lastLoggedSession = key
                SonosLog.write(state.map { "session \($0.group.displayName) connecting=\($0.isConnecting) state=\($0.transportState) track=\($0.track) pos=\($0.positionMs)" } ?? "session ended")
            }
        case .message(let message):
            SonosLog.write("message \(message)")
        case .groups(let found):
            SonosLog.write("groups \(found.count)")
        case .note(let text):
            SonosLog.write(text)
        }
        switch event {
        case .groups(let found):
            // Only a real change redraws Connect: the groups are read every 3 s while it is open.
            if found != groups { groups = found }
            if let data = try? JSONEncoder().encode(found), !Debug.active { UserDefaults.standard.set(data, forKey: "sonos.groups") }
            if let discovery, !Debug.active {
                Task { UserDefaults.standard.set(await discovery.knownHosts, forKey: "sonos.known") }
            }
        case .session(let state):
            let had = session != nil
            session = state
            if state != nil { connecting = false }
            if state == nil, had { ended() }
            settlePending()
        case .message(let message):
            note = Self.text(message)
        case .note:
            break
        }
        if case .groups = event { settlePending() }
    }

    private static func text(_ message: SonosMessage) -> String {
        switch message {
        case .problem(.notLoggedIn): "Connect to Navidrome first: the speakers play from the server."
        case .problem(.tailscaleAddress): "The speakers can't reach a Tailscale address. Set a home address in Settings › Sources."
        case .problem(.noSongs): "The server has no songs yet."
        case .takenOver(let room): "\(room) is playing something else now."
        case .lost(let room): "Lost the connection to \(room)."
        case .skipped(let title): "\(title) is not on the server, so it was skipped."
        case .stopped(let title): "\(title) is not on the server."
        case .spotifyRefused(let title): "The speakers won't play \(title) from Spotify. Is Spotify added in the Sonos app?"
        case .serverUnreachable: "The speakers can't reach the server."
        case .stalled: "The speakers stopped: they can't load the song."
        case .favoriteGone: "Some of these rooms are gone."
        case .failed(let reason): "The speakers said no (\(reason))."
        }
    }

    // MARK: What the listener does here

    func userChangedTrack() {
        SonosLog.write("user picked \(model.current.title) server=\(model.current.source.serverID ?? "none") rate=\(model.current.source.sampleRate.map(String.init) ?? "?")")
        model.isPlaying = true
        setAnchor(0, running: true)
        guard let controller else { return }
        Task {
            await prepareConversions()
            await controller.localItemChanged(automatic: false)
        }
    }

    func setPlaying(_ playing: Bool) {
        // The time so far is counted with the clock as it was, before it stops or starts.
        setAnchor(currentMs, running: playing)
        model.isPlaying = playing
        guard let controller else { return }
        Task { await controller.localPlayStateChanged(playing: playing) }
    }

    func seek(toMs ms: Int) {
        setAnchor(ms, running: model.isPlaying)
        guard let controller else { return }
        Task { await controller.localSeeked(toMs: ms) }
    }

    func queueChanged() {
        guard controlsPlayback, !applying, let controller else { return }
        Task {
            await prepareConversions()
            await controller.localQueueChanged()
        }
    }

    func setMacVolume(_ value: Double) {
        groupVolume = value
    }

    // MARK: The clock

    private var currentMs: Int {
        var ms = anchor.ms
        if anchor.running { ms += max(0, Int(Date.now.timeIntervalSince(anchor.at) * 1000)) }
        return min(ms, max(model.current.seconds * 1000, 0))
    }

    private func setAnchor(_ ms: Int, running: Bool) {
        anchor = (ms, .now, running)
        slewMs = 0
    }

    private func startClock() {
        clock?.invalidate()
        // Ten times a second, so lyrics change on the beat rather than up to half a second late.
        clock = Timer.scheduledTimer(withTimeInterval: 0.1, repeats: true) { _ in
            MainActor.assumeIsolated {
                let output = SonosOutput.shared
                guard output.controlsPlayback else { return }
                // A correction is eased in at most 50 ms per tick: the clock runs a little faster or slower for a moment,
                // and never backwards.
                if output.slewMs != 0, output.anchor.running {
                    let step = max(-50, min(50, output.slewMs))
                    output.anchor.ms += step
                    output.slewMs -= step
                }
                output.model.position = Double(output.currentMs) / 1000
            }
        }
    }

    // MARK: The Mac's queue as the controller sees it (SonosLocalPlayer, through SonosBridge)

    private func track(_ queued: Song) -> SonosTrackInput {
        if tracksClient?.config != Library.shared.client?.config { tracks = [:]; tracksClient = Library.shared.client }
        if let spotify = queued.source.spotifyURI {
            SpotifyAccount.shared.remember(queued)
            return SonosTrackInput(id: queued.id, title: queued.title, artist: queued.artist, album: queued.album.title,
                                   durationMs: queued.seconds * 1000, streamURL: nil, coverURL: queued.album.coverURL, spotifyURI: spotify)
        }
        // Always the library's newest copy: one kept in the queue from before the server's list came in has no server id.
        let song = Library.shared.fresh(queued)
        // A song without a stream is looked up again next time, once the server's list may be in.
        if let known = tracks[song.id], known.streamURL != nil { return known }
        // Built once per song: the stream URL has a fresh salt each time, and the speaker compares it.
        let client = Library.shared.client
        let converts = Self.needsConverting(song)
        let ticket = song.source.serverID.flatMap { conversions[$0]?.ticket }
        let stream: URL? = song.source.serverID.flatMap { id in
            if converts, let ticket { return client?.transcodeStreamURL(id: id, ticket: ticket) }
            return client?.streamURL(id: id)
        }
        let input = SonosTrackInput(id: song.id, title: song.title, artist: song.artist, album: song.album.title, durationMs: song.seconds * 1000,
                                    streamURL: stream, coverURL: Library.shared.coverURL(for: song.album, size: 500),
                                    mimeType: converts && ticket != nil ? "audio/flac" : song.source.suffix.map { SonosTracks.mimeType(suffix: $0) })
        // Without its ticket a song is built again next time, once the ticket may be there.
        if !converts || ticket != nil { tracks[song.id] = input }
        return input
    }

    /// Gets the tickets for the songs in the queue that a speaker can't play as they are, before the speaker sees them.
    /// Only those songs (31 of 970 in a library with some 96 kHz albums), a few at a time; a ticket is kept until it nearly runs out.
    private func prepareConversions() async {
        guard let client = Library.shared.client else { return }
        let soon = Date().addingTimeInterval(3600)
        var seen = Set<String>()
        let wanted = ([model.current] + model.userQueue + model.upNext).map(Library.shared.fresh).filter(Self.needsConverting)
            .compactMap(\.source.serverID).filter { (conversions[$0]?.until ?? .distantPast) < soon && seen.insert($0).inserted }
        guard !wanted.isEmpty else { return }
        if serverConverts == nil {
            serverConverts = (try? await client.openSubsonicExtensions())?.contains("transcoding")
        }
        guard serverConverts == true else {
            SonosLog.write("server can't convert: \(wanted.count) songs above 48 kHz go as they are and may be skipped (Navidrome too old for transcoding)")
            return
        }
        let profile = SonosTracks.speakerProfile
        let found = await withTaskGroup(of: (String, String?).self) { group in
            var results: [(String, String?)] = []
            for (index, id) in wanted.enumerated() {
                if index >= 4, let done = await group.next() { results.append(done) }
                group.addTask { (id, try? await client.transcodeDecision(id: id, clientInfo: profile).transcodeParams) }
            }
            for await done in group { results.append(done) }
            return results
        }
        for case let (id, ticket?) in found {
            conversions[id] = (ticket, SubsonicTranscodeDecision.expiry(ofTicket: ticket) ?? Date().addingTimeInterval(86_400))
        }
        SonosLog.write("converted to FLAC 48 kHz: \(found.filter { $0.1 != nil }.count) of \(wanted.count) songs")
    }

    /// Whether a song needs converting before a speaker can play it: FLAC above 48 kHz, Opus, DSD and the like.
    private static func needsConverting(_ song: Song) -> Bool {
        SonosTracks.needsTranscode(suffix: song.source.suffix, sampleRate: song.source.sampleRate)
    }

    fileprivate func snapshot() -> SonosLocalSnapshot? {
        guard !model.current.id.isEmpty else { return nil }
        let upcoming = (model.userQueue + model.upNext).prefix(SonosTiming.maxUpcoming).map(track)
        let ms = currentMs
        return SonosLocalSnapshot(current: track(model.current), upcoming: Array(upcoming), positionMs: ms, playWhenReady: model.isPlaying,
                                  isPlaying: model.isPlaying && ms < model.current.seconds * 1000)
    }

    fileprivate func applyPlaying(_ playing: Bool) {
        SonosLog.write("speaker says play=\(playing)")
        setAnchor(currentMs, running: playing)
        model.isPlaying = playing
    }

    fileprivate func applySeek(_ ms: Int) {
        setAnchor(ms, running: model.isPlaying)
        model.position = Double(ms) / 1000
    }

    /// The speaker's time, from the controller keeping the clock in step: a small difference is eased in, a large one jumps.
    fileprivate func applySync(_ ms: Int) {
        let delta = ms - currentMs
        if anchor.running && abs(delta) <= 1500 {
            slewMs = delta
        } else {
            applySeek(ms)
        }
    }

    /// Another app that follows the speaker moved or removed songs on its queue (Mark, 2026-12-06): the queue here goes
    /// the same way, so the speaker keeps what was done there. `sent`: the upcoming songs that were on the speaker, by the
    /// id the controller knows them by; `order`: those still there, in the speaker's order.
    fileprivate func applyAdopt(sent: [String], order: [String]) {
        // The id a song goes to the speaker by (the library's newest copy; a Spotify song as it is).
        func sentID(_ song: Song) -> String { song.source.spotifyURI != nil ? song.id : Library.shared.fresh(song).id }
        let places = model.userQueue.map { ($0, true) } + model.upNext.map { ($0, false) }
        var byID: [String: Song] = [:]
        for (song, _) in places where byID[sentID(song)] == nil { byID[sentID(song)] = song }
        let placed = SonosQueue.adoptOrder(local: places.map { sentID($0.0) }, sent: Set(sent), speaker: order)
        var user: [Song] = [], next: [Song] = []
        for (place, id) in zip(places, placed) {
            guard let id, let song = byID[id] else { continue }
            if place.1 { user.append(song) } else { next.append(song) }
        }
        SonosLog.write("speaker queue changed by another app: \(sent.count) upcoming songs became \(order.count), in its order")
        applying = true
        defer { applying = false }
        if user.map(\.id) != model.userQueue.map(\.id) { model.userQueue = user }
        if next.map(\.id) != model.upNext.map(\.id) { model.upNext = next }
    }

    fileprivate func applyMove(to id: String, positionMs: Int) {
        SonosLog.write("speaker moved to \(Library.shared.song(id: id)?.title ?? id) at \(positionMs)")
        applying = true
        defer { applying = false }
        Playback.shared.follow(to: id)
        applySeek(positionMs)
    }

    fileprivate func applyNext() -> Bool {
        SonosLog.write("skip to next (from \(model.current.title), server=\(model.current.source.serverID ?? "none"))")
        guard let next = model.userQueue.first ?? model.upNext.first else { return false }
        applyMove(to: next.id, positionMs: 0)
        return true
    }

    fileprivate func applyPrevious() -> Bool {
        SonosLog.write("back to previous")
        guard currentMs <= 3000, let last = Playback.shared.history.last else { applySeek(0); return false }
        applyMove(to: last.id, positionMs: 0)
        return true
    }

    fileprivate func applyReplace(_ inputs: [SonosTrackInput], startAt index: Int, positionMs: Int, playing: Bool) {
        SonosLog.write("queue replaced, \(inputs.count) songs, start \(index)")
        let songs = inputs.compactMap { Library.shared.song(id: $0.id) }
        guard songs.indices.contains(index) else { return }
        applying = true
        defer { applying = false }
        model.current = songs[index]
        model.userQueue = []
        model.upNext = Array(songs[(index + 1)...])
        model.isPlaying = playing
        applySeek(positionMs)
    }
}

/// The controller's view of the Mac's player. Every call hops to the main actor, where the queue lives.
final class SonosBridge: SonosLocalPlayer, @unchecked Sendable {
    func sonosSnapshot() async -> SonosLocalSnapshot? { await MainActor.run { SonosOutput.shared.snapshot() } }
    func sonosSetPlaying(_ playing: Bool) async { await MainActor.run { SonosOutput.shared.applyPlaying(playing) } }
    func sonosSeek(toMs positionMs: Int) async { await MainActor.run { SonosOutput.shared.applySync(positionMs) } }
    func sonosMove(toItemID id: String, positionMs: Int) async { await MainActor.run { SonosOutput.shared.applyMove(to: id, positionMs: positionMs) } }
    func sonosSkipToNext() async -> Bool { await MainActor.run { SonosOutput.shared.applyNext() } }
    func sonosSkipToPrevious() async -> Bool { await MainActor.run { SonosOutput.shared.applyPrevious() } }
    func sonosReplaceQueue(_ tracks: [SonosTrackInput], startAt index: Int, positionMs: Int, playing: Bool) async {
        await MainActor.run { SonosOutput.shared.applyReplace(tracks, startAt: index, positionMs: positionMs, playing: playing) }
    }
    func sonosAdoptUpcoming(sent: [String], order: [String]) async {
        await MainActor.run { SonosOutput.shared.applyAdopt(sent: sent, order: order) }
    }
}

/// What happens with the speakers, for finding out why something went wrong: ~/Library/Logs/PixelPlayer/sonos.log
/// (in a scripted run, sonos.log in its folder). No passwords: song titles, ids and what the speaker reports.
@MainActor
enum SonosLog {
    /// Where the log is, for Settings › Developer.
    static var fileURL: URL { url }

    private static let url: URL = {
        if let dir = Debug.directory { return dir.appendingPathComponent("sonos.log") }
        let logs = FileManager.default.urls(for: .libraryDirectory, in: .userDomainMask)[0].appendingPathComponent("Logs/PixelPlayer")
        try? FileManager.default.createDirectory(at: logs, withIntermediateDirectories: true)
        return logs.appendingPathComponent("sonos.log")
    }()

    static func write(_ line: String) {
        let text = "\(Date.now.formatted(.iso8601)) \(line)\n"
        // Kept small: past half a megabyte the older half goes.
        if let size = (try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? Int, size > 512_000,
           let data = try? Data(contentsOf: url) {
            try? data.suffix(256_000).write(to: url)
        }
        if let handle = try? FileHandle(forWritingTo: url) {
            handle.seekToEndOfFile(); handle.write(Data(text.utf8)); try? handle.close()
        } else {
            try? text.write(to: url, atomically: true, encoding: .utf8)
        }
    }
}
