import Foundation

/// What the controller needs from the Mac's own player, which keeps running silently while the speakers play (spec 5.11).
///
/// The local player stays in charge of the queue, like the phone. Changes made through these methods come from the
/// controller following the speaker, so the player must not report them back through the `local...` event methods.
public protocol SonosLocalPlayer: AnyObject, Sendable {
    /// The current item, the upcoming ones in play order (shuffle aware, repeat off), position and play state.
    func sonosSnapshot() async -> SonosLocalSnapshot?
    func sonosSetPlaying(_ playing: Bool) async
    func sonosSeek(toMs positionMs: Int) async
    /// Moves to the item with this id nearest to the current one, at the given position.
    func sonosMove(toItemID id: String, positionMs: Int) async
    /// False when there is no next item.
    func sonosSkipToNext() async -> Bool
    /// True when it moved to another item, false when it restarted the current one.
    func sonosSkipToPrevious() async -> Bool
    func sonosReplaceQueue(_ tracks: [SonosTrackInput], startAt index: Int, positionMs: Int, playing: Bool) async
    /// Another app moved or removed songs on the speaker's queue: `sent` the ids of the upcoming songs that were on it,
    /// `order` those still there, in the speaker's order. The player puts its upcoming songs that way.
    func sonosAdoptUpcoming(sent: [String], order: [String]) async
}

extension SonosLocalPlayer {
    public func sonosAdoptUpcoming(sent: [String], order: [String]) async {}
}

public struct SonosLocalSnapshot: Sendable, Equatable {
    public var current: SonosTrackInput
    /// At most `SonosTiming.maxUpcoming` are used.
    public var upcoming: [SonosTrackInput]
    public var positionMs: Int
    /// The user wants it to play.
    public var playWhenReady: Bool
    /// It really plays at this moment.
    public var isPlaying: Bool

    public init(current: SonosTrackInput, upcoming: [SonosTrackInput], positionMs: Int, playWhenReady: Bool, isPlaying: Bool) {
        self.current = current
        self.upcoming = upcoming
        self.positionMs = positionMs
        self.playWhenReady = playWhenReady
        self.isPlaying = isPlaying
    }
}

public struct SonosSessionState: Sendable, Equatable {
    public var group: SonosGroup
    public var isConnecting = true
    /// PLAYING or TRANSITIONING.
    public var isPlaying = false
    public var transportState = ""
    /// 1-based track on the speaker's queue, 0 when unknown.
    public var track = 0
    /// The speaker's time in the song at the last poll.
    public var positionMs = 0
    public var groupVolume: Int?
    /// Per room, only filled when the group has more than one room.
    public var speakerVolumes: [String: Int] = [:]
    public var isMuted = false

    public init(group: SonosGroup) { self.group = group }
}

/// What the app shows as a short note (a toast on the phone).
public enum SonosMessage: Sendable, Equatable {
    case problem(SonosSourceProblem)
    case takenOver(room: String)
    case lost(room: String)
    case skipped(title: String)
    case stopped(title: String)
    /// The speaker would not take a Spotify song: no Premium, or Spotify not linked in the Sonos app.
    case spotifyRefused(title: String)
    case serverUnreachable
    case stalled
    case favoriteGone
    /// "UPnP 701" or the error text.
    case failed(String)
}

public enum SonosEvent: Sendable, Equatable {
    case groups([SonosGroup])
    /// Nil when the session ended. The app mutes its own player while a session exists and unmutes when it ends;
    /// when it ended with a pause, unmute `SonosTiming.unmuteAfterPause` later so the pause reaches the sink.
    case session(SonosSessionState?)
    case message(SonosMessage)
    /// For the log only.
    case note(String)
}

/// How far the speaker is ahead of the local player. The speaker only reports whole seconds, so one reading puts the
/// true difference in a window of a second; readings at different moments overlap in an ever smaller window.
public struct SonosSpeakerOffsetEstimate: Sendable {
    private var low = Int.min
    private var high = Int.max
    static let windowMs = 999
    static let maxWidthMs = 400

    public init() {}

    /// Takes one reading; returns the difference once it is known well enough.
    public mutating func add(speakerWholeSecondsMs: Int, localMs: Int) -> Int? {
        let sample = speakerWholeSecondsMs - localMs
        let newLow = max(low, sample)
        let newHigh = min(high, sample + Self.windowMs)
        // No overlap: one of the two clocks jumped, so what we had says nothing any more.
        if newLow > newHigh {
            low = sample
            high = sample + Self.windowMs
        } else {
            low = newLow
            high = newHigh
        }
        return high - low <= Self.maxWidthMs ? (low + high) / 2 : nil
    }

    public mutating func reset() {
        low = Int.min
        high = Int.max
    }
}

/// Plays the local queue on a Sonos group, the way the Android `SonosController` does (spec 5.5 to 5.13).
///
/// The local player stays in charge and runs muted; every user action goes to the speakers, which stream from Navidrome.
/// The speaker leads on timing: the local player is moved to the speaker's position and follows changes made in the
/// Sonos app. The Sonos queue holds the upcoming songs, so the music keeps going when the Mac sleeps.
public actor SonosController {
    public nonisolated let discovery: SonosDiscovery
    private let soap: SonosSoapClient
    private let local: any SonosLocalPlayer
    private var settings: SonosAddressSettings
    private var skipUnavailableSongs = true
    private var handler: (@Sendable (SonosEvent) -> Void)?

    public private(set) var groups: [SonosGroup] {
        didSet { if groups != oldValue { handler?(.groups(groups)) } }
    }
    public private(set) var session: SonosSessionState? {
        didSet { if session != oldValue { handler?(.session(session)) } }
    }
    public private(set) var isScanning = false

    private var lastRefreshAt = 0
    private var active: ActiveSession?
    private var groupWatch: Task<Void, Never>?

    // One command at a time, in arrival order, across awaits (an actor alone is reentrant).
    private var lockHeld = false
    private var lockWaiters: [CheckedContinuation<Void, Never>] = []

    private var pendingVolume: (@Sendable () async throws -> Void)?
    private var volumeSending = false
    private var lastVolumeChangeAt = 0
    /// Each room's volume at the start of the current group volume change.
    private var volumeShares: [String: Int]?

    private final class ActiveSession {
        var group: SonosGroup
        /// Mirror of the Sonos queue: track number = index + 1.
        var queue: [SonosQueuedTrack] = []
        var lastTrackCommandAt = 0
        var lastPlayPauseCommandAt = 0
        var lastResetAt = 0
        var lastLocalAutoTransitionAt = 0
        /// Bumped by every sync request, so a sync that waited its turn can see a newer one behind it.
        var syncGeneration = 0
        /// A sync is waiting or running.
        var syncBusy = false
        var lastSkipAt = 0
        /// The speaker went quiet during a run of skips and starts again on the song they end on.
        var quietForSkips = false
        var skipStreak = 0
        /// The speaker could not seek while paused; put it on the local spot when it starts playing.
        var alignOnPlay = false
        var pendingJump = false
        var speakerOffset = SonosSpeakerOffsetEstimate()
        /// A speaker that says it plays but stands still has a problem.
        var lastSpeakerMs = -1
        var speakerMovedAt = 0
        var stallHandled = false
        var pollTask: Task<Void, Never>?
        var syncTask: Task<Void, Never>?
        var appendTask: Task<Void, Never>?
        /// Songs still go onto the speaker one by one: its queue is not ours to compare yet.
        var appending = false
        /// The speaker put a song at the end although another place was asked.
        var ignoresPlaces = false
        var lastQueueEditAt = 0
        /// A song put in front of the next one near the end of `current`: the speaker may have loaded the one after it.
        var lateNext: (current: String, next: String)?
        /// The last poll saw it play.
        var wasPlaying = false
        var lastRescueAt = 0

        init(group: SonosGroup) { self.group = group }
    }

    public init(local: any SonosLocalPlayer, discovery: SonosDiscovery, settings: SonosAddressSettings = SonosAddressSettings(),
                soap: SonosSoapClient = SonosSoapClient(), cachedGroups: [SonosGroup] = []) {
        self.local = local
        self.discovery = discovery
        self.settings = settings
        self.soap = soap
        self.groups = cachedGroups
    }

    public func setEventHandler(_ handler: (@Sendable (SonosEvent) -> Void)?) { self.handler = handler }
    /// Read on each track build, so a change applies to the next sync.
    public func setSettings(_ settings: SonosAddressSettings) { self.settings = settings }
    /// "Skip songs not on Navidrome" (default on).
    public func setSkipUnavailableSongs(_ on: Bool) { skipUnavailableSongs = on }

    // MARK: Discovery and groups

    /// Searches when the last search is older than a minute, so Connect opens with rooms.
    public func warmUp() async {
        if now() - lastRefreshAt < SonosTiming.warmUpInterval { return }
        await refresh()
    }

    @discardableResult
    public func refresh() async -> [SonosGroup] {
        if isScanning { return groups }
        lastRefreshAt = now()
        isScanning = true
        let found = await discovery.discoverGroups()
        // An empty answer on a flaky network should not wipe the rooms we know.
        if !found.isEmpty || groups.isEmpty { await applyGroups(found) }
        isScanning = false
        return groups
    }

    /// While Connect is open and nothing plays, reads the groups every 3 s from a known speaker (no network search).
    public func watchGroups(_ on: Bool) {
        groupWatch?.cancel()
        groupWatch = nil
        guard on else { return }
        groupWatch = Task {
            while !Task.isCancelled {
                guard (try? await sleep(SonosTiming.groupWatch)) != nil else { return }
                // During a session the poll already reads them.
                if active != nil { continue }
                guard let host = groups.first?.coordinator.host else { continue }
                if let fresh = try? await discovery.readGroups(host: host), !fresh.isEmpty { await applyGroups(fresh) }
            }
        }
    }

    private func applyGroups(_ fresh: [SonosGroup]) async {
        groups = fresh
        guard let s = active else { return }
        if let updated = fresh.first(where: { $0.coordinatorUUID == s.group.coordinatorUUID }) {
            s.group = updated
            session?.group = updated
        } else if !fresh.isEmpty {
            // Our speaker joined another group in the Sonos app.
            await endSession(.takenOver(room: s.group.coordinator.name), pauseLocal: true)
        }
    }

    /// What a group plays now, whoever started it, for Connect. Only reads; nil when the speaker does not answer.
    public func nowPlaying(_ group: SonosGroup) async -> SonosNowPlaying? {
        let host = group.coordinator.host
        let instance = [("InstanceID", "0")]
        guard let transport = try? await soap.callQuick(host, .avTransport, "GetTransportInfo", instance) else { return nil }
        let position = (try? await soap.callQuick(host, .avTransport, "GetPositionInfo", instance)) ?? [:]
        let media = (try? await soap.callQuick(host, .avTransport, "GetMediaInfo", instance)) ?? [:]
        return SonosNowPlaying.parse(transport: transport, position: position, media: media, host: host)
    }

    /// Keep playing this: a group outside the session worked as it plays. An answer that fails is left: a source that
    /// can't skip (the radio, the TV) simply stays where it is.
    public func remote(_ group: SonosGroup, _ command: SonosRemoteCommand) async {
        let call = command.call
        _ = try? await soap.callQuick(group.coordinator.host, call.service, call.action, call.args)
    }

    /// Keep playing this: the Sonos queue of a group another app filled, read in pages, 500 songs at most. Nil when the
    /// speaker does not answer. Only reads.
    public func queue(_ group: SonosGroup) async -> [SonosQueueItem]? {
        let host = group.coordinator.host
        var items: [SonosQueueItem] = []
        while items.count < SonosQueue.most {
            guard let reply = try? await soap.callQuick(host, .contentDirectory, "Browse", SonosQueue.browseArgs(start: items.count)) else {
                return items.isEmpty ? nil : items
            }
            let page = SonosQueue.parse(reply["Result"] ?? "", host: host)
            items += page
            if page.isEmpty || items.count >= Int(reply["TotalMatches"] ?? "") ?? items.count { break }
        }
        return Array(items.prefix(SonosQueue.most))
    }

    /// Shuffle and repeat as a group has them. Nil when the speaker does not answer.
    public func playMode(_ group: SonosGroup) async -> SonosPlayMode? {
        let reply = try? await soap.callQuick(group.coordinator.host, .avTransport, "GetTransportSettings", [("InstanceID", "0")])
        return SonosPlayMode(reply?["PlayMode"])
    }

    /// Keep playing this: moves or removes songs on the group's own queue. True when the speaker took it.
    public func editQueue(_ group: SonosGroup, _ edit: SonosQueueEdit) async -> Bool {
        let call = edit.call
        return (try? await soap.call(group.coordinator.host, .avTransport, call.action, call.args)) != nil
    }

    /// Keep playing this: a song of the group's own queue picked, by its place counted from 1. The speaker goes there and
    /// plays; the queue stays as it was.
    public func playTrack(_ group: SonosGroup, number: Int) async {
        let host = group.coordinator.host
        let instance = [("InstanceID", "0")]
        guard number >= 1 else { return }
        _ = try? await soap.callQuick(host, .avTransport, "Seek", instance + [("Unit", "TRACK_NR"), ("Target", String(number))])
        _ = try? await soap.callQuick(host, .avTransport, "Play", instance + [("Speed", "1")])
    }

    /// A group's volume, 0 to 100, as the Sonos app shows it.
    public func groupVolume(_ group: SonosGroup) async -> Int? {
        let reply = try? await soap.callQuick(group.coordinator.host, .groupRenderingControl, "GetGroupVolume", [("InstanceID", "0")])
        return reply?["CurrentVolume"].flatMap { Int($0) }
    }

    /// Puts exactly `memberUUIDs` (plus the coordinator) in the group, like the Sonos app's Group screen.
    public func setGroupMembers(groupID: String, memberUUIDs: Set<String>) async {
        guard let group = groups.first(where: { $0.id == groupID }) else { return }
        let everyone = groups.flatMap(\.members)
        let coordinator = group.coordinator
        await withLock {
            do {
                for speaker in everyone where speaker.uuid != coordinator.uuid {
                    let inGroup = group.members.contains { $0.uuid == speaker.uuid }
                    let wanted = memberUUIDs.contains(speaker.uuid)
                    if wanted && !inGroup {
                        try await join(speaker, to: coordinator.uuid)
                    } else if !wanted && inGroup {
                        try await makeStandalone(speaker)
                    }
                }
            } catch {
                report(error)
            }
        }
        try? await sleep(SonosTiming.groupSettle)
        if let fresh = try? await discovery.readGroups(host: coordinator.host) { await applyGroups(fresh) }
        if let s = active { await refreshVolumes(s) }
    }

    /// Every room of the group plays on its own again.
    public func ungroup(groupID: String) async { await setGroupMembers(groupID: groupID, memberUUIDs: []) }

    /// Takes the room that leads the group out of it, as the Sonos app does: another room of the group takes over the
    /// music with its queue and place, and the session follows it. Speakers that cannot hand over get the local queue
    /// again on the rooms that are left.
    public func removeCoordinator(groupID: String) async {
        guard let group = groups.first(where: { $0.id == groupID }), group.members.count > 1 else { return }
        let old = group.coordinator
        let rest = group.members.filter { $0.uuid != old.uuid }
        guard let heir = rest.sorted(by: { $0.name < $1.name }).first else { return }
        let wasActive = active?.group.coordinatorUUID == old.uuid
        // All in one turn of the lock, so no poll reads the old leader in between and takes it for a takeover.
        let handed = await withLock { () -> Bool in
            do {
                try await soap.call(old.host, .avTransport, "DelegateGroupCoordinationTo",
                                    [("InstanceID", "0"), ("NewCoordinator", heir.uuid), ("RejoinGroup", "0")])
            } catch {
                return false
            }
            for _ in 0..<8 {
                try? await sleep(SonosTiming.groupSettle)
                guard let fresh = try? await discovery.readGroups(host: heir.host),
                      let updated = fresh.first(where: { $0.coordinatorUUID == heir.uuid }) else { continue }
                groups = fresh
                if let s = active, s.group.coordinatorUUID == old.uuid {
                    s.group = updated
                    session?.group = updated
                    s.speakerOffset.reset()
                    s.lastTrackCommandAt = now()
                }
                return true
            }
            return true
        }
        if handed {
            if let s = active { await refreshVolumes(s) }
            return
        }
        // No handover on these speakers: the old leader goes on its own and the rooms left play the local queue.
        await withLock {
            do { try await makeStandalone(old) } catch { report(error) }
        }
        try? await sleep(SonosTiming.groupSettle)
        guard let fresh = try? await discovery.readGroups(host: heir.host) else { return }
        groups = fresh
        guard var target = fresh.first(where: { $0.members.contains { $0.uuid == heir.uuid } }) else { return }
        let missing = rest.filter { speaker in !target.members.contains { $0.uuid == speaker.uuid } }
        if !missing.isEmpty {
            await withLock {
                do { for speaker in missing { try await join(speaker, to: target.coordinatorUUID) } } catch { report(error) }
            }
            try? await sleep(SonosTiming.groupSettle)
            if let again = try? await discovery.readGroups(host: heir.host) {
                groups = again
                if let regrouped = again.first(where: { $0.coordinatorUUID == target.coordinatorUUID }) { target = regrouped }
            }
        }
        if wasActive { await connect(groupID: target.id) }
    }

    /// Adds the rooms of `groupID` to the group that is playing now.
    public func addToActiveGroup(groupID: String) async {
        guard let s = active,
              let playing = groups.first(where: { $0.coordinatorUUID == s.group.coordinatorUUID }),
              let extra = groups.first(where: { $0.id == groupID }) else { return }
        await setGroupMembers(groupID: playing.id, memberUUIDs: Set((playing.members + extra.members).map(\.uuid)))
    }

    /// Plays on a favorite set of rooms: an existing group with exactly those rooms just connects; otherwise they are
    /// grouped first around a room that already leads a group, so the fewest speakers change.
    @discardableResult
    public func playFavorite(memberUUIDs: Set<String>) async -> Bool {
        if let existing = groups.first(where: { Set($0.members.map(\.uuid)) == memberUUIDs }) {
            return await connect(groupID: existing.id)
        }
        var everyone: [String: SonosSpeaker] = [:]
        for speaker in groups.flatMap(\.members) where everyone[speaker.uuid] == nil { everyone[speaker.uuid] = speaker }
        // A Set has no order, so pick by name to keep "the first" stable.
        let wanted = memberUUIDs.compactMap { everyone[$0] }.sorted { $0.name < $1.name }.map(\.uuid)
        guard let first = wanted.first else {
            emit(.message(.favoriteGone))
            return false
        }
        let coordinatorUUID = wanted.first { uuid in groups.contains { $0.coordinatorUUID == uuid } } ?? first
        guard let coordinator = everyone[coordinatorUUID] else { return false }
        let ownGroup = groups.first { $0.coordinatorUUID == coordinatorUUID }
        await withLock {
            do {
                // In someone else's group now: on its own first, so it can lead.
                if ownGroup == nil { try await makeStandalone(coordinator) }
                // Rooms of its group that are not in the favorite go on their own.
                for speaker in ownGroup?.members ?? [] where speaker.uuid != coordinatorUUID && !memberUUIDs.contains(speaker.uuid) {
                    try await makeStandalone(speaker)
                }
                for uuid in wanted where uuid != coordinatorUUID && !(ownGroup?.members.contains { $0.uuid == uuid } ?? false) {
                    if let speaker = everyone[uuid] { try await join(speaker, to: coordinatorUUID) }
                }
            } catch {
                report(error)
            }
        }
        try? await sleep(SonosTiming.groupSettle)
        guard let fresh = try? await discovery.readGroups(host: coordinator.host) else { return false }
        await applyGroups(fresh)
        guard let group = fresh.first(where: { $0.coordinatorUUID == coordinatorUUID }) else { return false }
        return await connect(groupID: group.id)
    }

    private func join(_ speaker: SonosSpeaker, to coordinatorUUID: String) async throws {
        try await soap.call(speaker.host, .avTransport, "SetAVTransportURI",
                            [("InstanceID", "0"), ("CurrentURI", "x-rincon:\(coordinatorUUID)"), ("CurrentURIMetaData", "")])
    }

    private func makeStandalone(_ speaker: SonosSpeaker) async throws {
        try await soap.call(speaker.host, .avTransport, "BecomeCoordinatorOfStandaloneGroup", [("InstanceID", "0")])
    }

    // MARK: Session

    /// Connects to a group and makes it play the local queue (full reset). True when the session runs.
    @discardableResult
    public func connect(groupID: String) async -> Bool {
        guard let group = groups.first(where: { $0.id == groupID }) else { return false }
        let previous = active
        if previous?.group.coordinatorUUID == group.coordinatorUUID { return true }
        // Not cancellable by the caller, like the NonCancellable block on the phone: a half reset leaves a mess.
        return await Task { await self.runConnect(group, previous: previous) }.value
    }

    private func runConnect(_ group: SonosGroup, previous: ActiveSession?) async -> Bool {
        if let previous {
            stopJobs(previous)
            active = nil
            await withLock { _ = try? await avt(previous, "Pause") }
        }
        session = SonosSessionState(group: group)
        if let problem = SonosAddresses.sourceProblem(settings) {
            if previous != nil { await local.sonosSetPlaying(false) }
            session = nil
            emit(.message(.problem(problem)))
            return false
        }
        let s = ActiveSession(group: group)
        active = s
        let ok = await withLock { () -> Bool in
            do {
                try await avt(s, "SetPlayMode", [("NewPlayMode", "NORMAL")])
                try await syncNow(s, jump: true, forceReset: true)
                return true
            } catch {
                report(error)
                return false
            }
        }
        guard ok, active === s else {
            if active === s { await endSession(nil, pauseLocal: false) }
            return false
        }
        session?.isConnecting = false
        await refreshVolumes(s)
        startPolling(s)
        return true
    }

    /// Back to the Mac: the speakers pause and the local player plays on from the same spot.
    public func switchToLocal() async {
        guard let s = active else { return }
        stopJobs(s)
        await withLock { _ = try? await avt(s, "Pause") }
        await endSession(nil, pauseLocal: false)
    }

    private func endSession(_ message: SonosMessage?, pauseLocal: Bool) async {
        guard let s = active else { return }
        stopJobs(s)
        active = nil
        // Pause before the session goes, so the app does not unmute a player that still runs.
        if pauseLocal { await local.sonosSetPlaying(false) }
        session = nil
        if let message { emit(.message(message)) }
    }

    private func stopJobs(_ s: ActiveSession) {
        s.pollTask?.cancel()
        s.syncTask?.cancel()
        s.appendTask?.cancel()
    }

    // MARK: Transport, for an app that drives the local player through the controller

    /// Replaces the local queue and plays it on the speakers (a new queue counts as a user skip, as on the phone).
    public func playTracks(_ tracks: [SonosTrackInput], startAt index: Int = 0, positionMs: Int = 0, playing: Bool = true) async {
        await local.sonosReplaceQueue(tracks, startAt: index, positionMs: positionMs, playing: playing)
        await localItemChanged(automatic: false)
    }

    public func play() async { await setLocalPlaying(true) }
    public func pause() async { await setLocalPlaying(false) }

    public func togglePlayPause() async {
        let playing = await local.sonosSnapshot()?.playWhenReady ?? false
        await setLocalPlaying(!playing)
    }

    public func next() async {
        if await local.sonosSkipToNext() { await localItemChanged(automatic: false) }
    }

    public func previous() async {
        if await local.sonosSkipToPrevious() {
            await localItemChanged(automatic: false)
        } else {
            localSeeked(toMs: 0)
        }
    }

    public func seek(toMs positionMs: Int) async {
        await local.sonosSeek(toMs: positionMs)
        localSeeked(toMs: positionMs)
    }

    private func setLocalPlaying(_ playing: Bool) async {
        guard let snapshot = await local.sonosSnapshot(), snapshot.playWhenReady != playing else { return }
        await local.sonosSetPlaying(playing)
        localPlayStateChanged(playing: playing)
    }

    // MARK: Events from the local player (spec 5.7)

    /// The local player moved to another item. `automatic`: the song ended by itself (or repeat); else a user skip.
    public func localItemChanged(automatic: Bool) async {
        guard let s = active else { return }
        if automatic {
            s.lastLocalAutoTransitionAt = now()
            return
        }
        let inRun = now() - s.lastSkipAt < SonosTiming.skipRunWindow
        s.lastSkipAt = now()
        if inRun && !s.quietForSkips, await local.sonosSnapshot()?.playWhenReady == true, active === s {
            // The speaker should not start every song that is being skipped past.
            s.quietForSkips = true
            s.lastPlayPauseCommandAt = now()
            command(s) { try await self.pauseSonos(s) }
        }
        guard active === s else { return }
        if inRun { s.lastPlayPauseCommandAt = now() }
        scheduleSync(s, jump: true, waitMs: inRun ? SonosTiming.skipRunDebounce : SonosTiming.syncDebounce)
    }

    /// Songs were added, removed or moved in the local queue.
    public func localQueueChanged() {
        guard let s = active else { return }
        scheduleSync(s, jump: false)
    }

    /// The user pressed play or pause on the local player.
    public func localPlayStateChanged(playing: Bool) {
        guard let s = active else { return }
        s.lastPlayPauseCommandAt = now()
        // Starting waits for the queue to be right, or the old song plays for a moment. A sync that is already running
        // may have passed the play state, so this asks for one more after it.
        if playing && s.syncBusy {
            scheduleSync(s, jump: false)
            return
        }
        // A pause goes out right away, also in the middle of a sync: the order of the lock keeps it last.
        command(s) { try await self.applyPlayState(s) }
    }

    /// The user moved within the same song.
    public func localSeeked(toMs positionMs: Int) {
        guard let s = active else { return }
        s.lastTrackCommandAt = now()
        command(s) { try await self.seekSonos(s, positionMs) }
    }

    // MARK: Volume (spec 5.13), outside the command lock

    /// Sets the group volume as on the phone (see `groupVolumeTargets`): every room reaches 0 and 100 at the same time. The rooms' volumes are taken at the start of a drag or run of key presses (held 1.5 s), so down and
    /// back up ends where it started; a room set by hand starts the next one afresh.
    public func setGroupVolume(_ volume: Int) {
        guard let s = active, let state = session else { return }
        let v = min(max(volume, 0), 100)
        if state.isMuted { setGroupMuted(false) }
        let members = s.group.members
        let soap = self.soap
        if members.count < 2 || members.contains(where: { state.speakerVolumes[$0.uuid] == nil }) {
            let host = s.group.coordinator.host
            session?.groupVolume = v
            sendVolume {
                try await soap.call(host, .groupRenderingControl, "SetGroupVolume", [("InstanceID", "0"), ("DesiredVolume", "\(v)")])
            }
            return
        }
        let ids = Set(members.map(\.uuid))
        let base: [String: Int]
        if let shares = volumeShares, now() - lastVolumeChangeAt < SonosTiming.volumeGesture, Set(shares.keys) == ids {
            base = shares
        } else {
            base = Dictionary(uniqueKeysWithValues: members.map { ($0.uuid, state.speakerVolumes[$0.uuid] ?? 0) })
        }
        volumeShares = base
        let targets = Self.groupVolumeTargets(base, groupVolume: v)
        session?.groupVolume = v
        session?.speakerVolumes.merge(targets) { $1 }
        let rooms = members.map { ($0.host, targets[$0.uuid] ?? v) }
        sendVolume {
            try await withThrowingTaskGroup(of: Void.self) { group in
                for (host, value) in rooms {
                    group.addTask {
                        try await soap.call(host, .renderingControl, "SetVolume",
                                            [("InstanceID", "0"), ("Channel", "Master"), ("DesiredVolume", "\(value)")])
                    }
                }
                try await group.waitForAll()
            }
        }
    }

    public func setGroupMuted(_ muted: Bool) {
        guard let s = active else { return }
        lastVolumeChangeAt = now()
        session?.isMuted = muted
        let host = s.group.coordinator.host
        Task {
            do {
                try await soap.call(host, .groupRenderingControl, "SetGroupMute", [("InstanceID", "0"), ("DesiredMute", muted ? "1" : "0")])
            } catch {
                report(error)
            }
        }
    }

    public func setSpeakerVolume(uuid: String, _ volume: Int) {
        guard let s = active, let speaker = s.group.members.first(where: { $0.uuid == uuid }) else { return }
        let v = min(max(volume, 0), 100)
        // A room set by hand gets a new share for the next group change.
        volumeShares = nil
        if var state = session {
            state.speakerVolumes[uuid] = v
            state.groupVolume = Int((Double(state.speakerVolumes.values.reduce(0, +)) / Double(state.speakerVolumes.count)).rounded())
            session = state
        }
        let soap = self.soap
        sendVolume {
            try await soap.call(speaker.host, .renderingControl, "SetVolume", [("InstanceID", "0"), ("Channel", "Master"), ("DesiredVolume", "\(v)")])
        }
    }

    /// For volume keys (step `SonosTiming.volumeKeyStep`). False when no session runs.
    @discardableResult
    public func adjustGroupVolume(by delta: Int) -> Bool {
        guard let state = session else { return false }
        if state.isConnecting { return true }
        setGroupVolume((state.groupVolume ?? 20) + delta)
        return true
    }

    /// Sends only the newest volume, one at a time: a call on its way cannot be taken back, so sending the next one
    /// alongside it could let the older value win.
    private func sendVolume(_ block: @escaping @Sendable () async throws -> Void) {
        lastVolumeChangeAt = now()
        pendingVolume = block
        if volumeSending { return }
        volumeSending = true
        Task {
            try? await sleep(SonosTiming.volumeSendDelay)
            while let next = pendingVolume {
                pendingVolume = nil
                do { try await next() } catch { report(error) }
            }
            volumeSending = false
        }
    }

    private func refreshVolumes(_ s: ActiveSession) async {
        if now() - lastVolumeChangeAt < SonosTiming.volumeRefreshQuiet { return }
        let host = s.group.coordinator.host
        do {
            let group = SonosSoapClient.volume(try await soap.call(host, .groupRenderingControl, "GetGroupVolume", [("InstanceID", "0")])["CurrentVolume"])
            let muted = (try? await soap.call(host, .groupRenderingControl, "GetGroupMute", [("InstanceID", "0")]))?["CurrentMute"] == "1"
            var speakers: [String: Int] = [:]
            if s.group.members.count > 1 {
                for speaker in s.group.members {
                    let answer = try await soap.call(speaker.host, .renderingControl, "GetVolume", [("InstanceID", "0"), ("Channel", "Master")])
                    speakers[speaker.uuid] = SonosSoapClient.volume(answer["CurrentVolume"]) ?? 0
                }
            }
            // Drop the answer if the user moved a volume while it was on its way.
            let stale = now() - lastVolumeChangeAt < SonosTiming.volumeRefreshQuiet
            if active === s && !stale, var state = session {
                state.groupVolume = group
                state.speakerVolumes = speakers
                state.isMuted = muted
                session = state
            }
        } catch {}
    }

    // MARK: Keeping the speaker in step with the local player (spec 5.5, 5.6)

    private func command(_ s: ActiveSession, _ block: @escaping () async throws -> Void) {
        Task {
            await withLock {
                guard active === s else { return }
                do { try await block() } catch { report(error) }
            }
        }
    }

    private func scheduleSync(_ s: ActiveSession, jump: Bool, waitMs: Int = SonosTiming.syncDebounce) {
        s.pendingJump = s.pendingJump || jump
        s.syncTask?.cancel()
        s.syncGeneration += 1
        let generation = s.syncGeneration
        s.syncBusy = true
        s.syncTask = Task {
            if (try? await sleep(waitMs)) != nil {
                // From here on not cancellable, like the NonCancellable block on the phone.
                await Task { await self.runScheduledSync(s, generation: generation) }.value
            }
            if s.syncGeneration == generation { s.syncBusy = false }
        }
    }

    private func runScheduledSync(_ s: ActiveSession, generation: Int) async {
        await withLock {
            // A newer request behind this one reads the local player when it is its turn.
            guard active === s, generation == s.syncGeneration else { return }
            let jump = s.pendingJump
            s.pendingJump = false
            do { try await syncNow(s, jump: jump, forceReset: false) } catch { report(error) }
        }
    }

    private func queued(_ input: SonosTrackInput) -> SonosQueuedTrack? { SonosTracks.queued(input, settings: settings) }

    /// Makes the speaker play what the local player plays. Reuses what is on the Sonos queue where possible, so editing
    /// the upcoming songs never interrupts the current one.
    private func syncNow(_ s: ActiveSession, jump: Bool, forceReset: Bool) async throws {
        s.appendTask?.cancel()
        let generation = s.syncGeneration
        guard let localState = await local.sonosSnapshot() else { return }
        // The local player moved on meanwhile; the sync that caused is next in line.
        if generation != s.syncGeneration || active !== s { return }
        guard let current = queued(localState.current) else {
            try await handleUnplayable(s, localState)
            return
        }
        s.skipStreak = 0
        let upcoming = localState.upcoming.prefix(SonosTiming.maxUpcoming).compactMap(queued)

        if !forceReset && !s.queue.isEmpty {
            let media = try await avt(s, "GetMediaInfo")["CurrentURI"] ?? ""
            let position = try await avt(s, "GetPositionInfo")
            var index = SonosSoapClient.trackIndex(position["Track"])
            if media == s.group.queueURI && s.queue.indices.contains(index) {
                if s.queue[index].mediaID != current.mediaID {
                    let found = Self.nearestIndex(of: current.mediaID, in: s.queue.map(\.mediaID), around: index)
                    if !jump, found >= 0, index == found + 1, Self.left(localState) <= SonosTiming.driftLimit,
                       now() - s.lastTrackCommandAt > SonosTiming.trackCommandGrace {
                        // The speaker went on by itself a moment ago and the poll hasn't seen it yet. Going back would
                        // play the end of the old song again: the local player goes along instead.
                        if localState.upcoming.first?.id == s.queue[index].mediaID {
                            await local.sonosMove(toItemID: s.queue[index].mediaID, positionMs: SonosSoapClient.hmsToMs(position["RelTime"]))
                            scheduleSync(s, jump: false)
                        } else if await local.sonosSkipToNext() {
                            scheduleSync(s, jump: true)
                        }
                        return
                    }
                    if found >= 0 {
                        s.lastTrackCommandAt = now()
                        try await avt(s, "Seek", [("Unit", "TRACK_NR"), ("Target", "\(found + 1)")])
                        index = found
                        if localState.positionMs > SonosTiming.seekMinimum {
                            // Some speakers refuse a time seek while stopped; it follows on the next play then.
                            do { try await seekSonos(s, localState.positionMs) } catch let error as SonosError where error.upnpCode != nil { s.alignOnPlay = true }
                        }
                    } else {
                        index = -1
                    }
                } else if jump && abs(SonosSoapClient.hmsToMs(position["RelTime"]) - localState.positionMs) > SonosTiming.driftLimit {
                    s.lastTrackCommandAt = now()
                    try await seekSonos(s, localState.positionMs)
                }
                if index >= 0 {
                    try await applyPlayState(s)
                    try await replaceUpcoming(s, index: index, wanted: upcoming, localState: localState)
                    return
                }
            }
        }
        try await fullReset(s, current: current, upcoming: upcoming, localState: localState)
    }

    private func fullReset(_ s: ActiveSession, current: SonosQueuedTrack, upcoming: [SonosQueuedTrack], localState: SonosLocalSnapshot) async throws {
        s.lastResetAt = now()
        s.lastTrackCommandAt = now()
        let hadOtherSource = try await releaseOtherSource(s)
        try await avt(s, "RemoveAllTracksFromQueue")
        s.queue.removeAll()
        do {
            try await addToQueue(s, current, at: 0)
        } catch is SonosError where SonosTracks.isSpotify(current.uri) {
            // Like the phone: say why, and go on with the next song instead of stopping.
            emit(.message(.spotifyRefused(title: localState.current.title)))
            if await local.sonosSkipToNext() { scheduleSync(s, jump: false) } else { await local.sonosSetPlaying(false) }
            return
        }
        // A fresh queue starts at its first track, so no TRACK_NR seek is needed.
        try await avt(s, "SetAVTransportURI", [("CurrentURI", s.group.queueURI), ("CurrentURIMetaData", "")])
        if hadOtherSource { try await holdSpeaker(s) }
        // Jump ahead by the time the speaker needs to start; the exact alignment follows once it plays.
        let fresh = await local.sonosSnapshot()
        let localAt = fresh?.positionMs ?? localState.positionMs
        var preSeeked = false
        if localAt > SonosTiming.seekMinimum {
            // A quick call: if the speaker is slow to answer, alignWithLocal fixes the spot once it plays.
            let target = SonosSoapClient.msToHms(localAt + (localState.playWhenReady ? SonosTiming.startLead : 0))
            preSeeked = (try? await soap.callQuick(s.group.coordinator.host, .avTransport, "Seek",
                                                    [("InstanceID", "0"), ("Unit", "REL_TIME"), ("Target", target)])) != nil
        }
        s.quietForSkips = false
        if fresh?.playWhenReady ?? localState.playWhenReady {
            s.lastPlayPauseCommandAt = now()
            try await avt(s, "Play", [("Speed", "1")])
            try await alignWithLocal(s)
        } else {
            // Some speakers refuse a time seek before playing; align on the next play then.
            s.alignOnPlay = localAt > SonosTiming.seekMinimum && !preSeeked
        }
        try await run(s, upcoming.indices.map { .insert(at: $0) }, base: s.queue.count, wanted: upcoming)
    }

    /// Spotify Connect grabs a speaker back half a second after losing it, also when it was on pause, unless it got a
    /// Pause first (measured on real speakers). Returns whether something else was on the speaker.
    private func releaseOtherSource(_ s: ActiveSession) async throws -> Bool {
        let media = try await avt(s, "GetMediaInfo")["CurrentURI"] ?? ""
        if media.isEmpty || media == s.group.queueURI { return false }
        _ = try? await avt(s, "Pause")
        try await sleep(SonosTiming.releaseSourceWait)
        return true
    }

    /// Makes sure the other source really let go: a Play or Seek that lands on it would resume Spotify or hang.
    private func holdSpeaker(_ s: ActiveSession) async throws {
        for _ in 0..<SonosTiming.holdAttempts {
            var retaken = false
            for _ in 0..<SonosTiming.holdChecks {
                try await sleep(SonosTiming.holdCheckInterval)
                if try await avt(s, "GetMediaInfo")["CurrentURI"] != s.group.queueURI {
                    retaken = true
                    break
                }
            }
            if !retaken { return }
            _ = try? await avt(s, "Pause")
            try await sleep(SonosTiming.releaseSourceWait)
            try await avt(s, "SetAVTransportURI", [("CurrentURI", s.group.queueURI), ("CurrentURIMetaData", "")])
        }
    }

    /// Waits until the speaker really plays, then puts it where the local player is now. The local player kept going
    /// (muted) while the speaker buffered, so the music continues from the same spot.
    private func alignWithLocal(_ s: ActiveSession) async throws {
        s.alignOnPlay = false
        let mediaID = await local.sonosSnapshot()?.current.id
        let deadline = now() + SonosTiming.playStartTimeout
        while now() < deadline {
            let snapshot = await local.sonosSnapshot()
            // Paused or skipped while the speaker was starting: do not hold up what comes next.
            if snapshot?.playWhenReady != true {
                s.alignOnPlay = true
                return
            }
            if snapshot?.current.id != mediaID { return }
            if try await avt(s, "GetTransportInfo")["CurrentTransportState"] == "PLAYING" { break }
            try await sleep(SonosTiming.playStartCheck)
        }
        guard let localAt = await local.sonosSnapshot()?.positionMs, localAt >= SonosTiming.seekMinimum else { return }
        let speakerAt = SonosSoapClient.hmsToMs(try await avt(s, "GetPositionInfo")["RelTime"])
        if abs(speakerAt - localAt) < SonosTiming.alignTolerance { return }
        _ = try? await seekSonos(s, localAt + SonosTiming.seekLead)
        s.lastTrackCommandAt = now()
    }

    /// Changes only what differs in the songs after the current one, so the speaker always has a song to go on with.
    private func replaceUpcoming(_ s: ActiveSession, index: Int, wanted: [SonosQueuedTrack], localState: SonosLocalSnapshot) async throws {
        let existing = s.queue[(index + 1)...].map(\.mediaID), ids = wanted.map(\.mediaID)
        let steps = s.ignoresPlaces ? SonosQueue.tailSteps(from: existing, to: ids) : SonosQueue.steps(from: existing, to: ids)
        if steps.isEmpty { return }
        let left = Self.left(localState)
        if steps.contains(.insert(at: 0)), !existing.isEmpty, left <= SonosTiming.lateInsert {
            s.lateNext = (localState.current.id, ids[0])
        }
        let added = steps.count { if case .insert = $0 { true } else { false } }
        emit(.note("queue on the speaker: \(added) added, \(existing.count + added - ids.count) taken off, "
                   + "at \(localState.positionMs / 1000) of \(localState.current.durationMs / 1000) s"))
        s.lastQueueEditAt = now()
        try await run(s, steps, base: index + 1, wanted: wanted)
        s.lastQueueEditAt = now()
    }

    /// Carries out the steps: what goes off and the first two songs right away, the rest in the background, one per turn
    /// of the lock. `base` is where the upcoming songs start in our copy of the queue.
    private func run(_ s: ActiveSession, _ steps: [SonosQueueStep], base: Int, wanted: [SonosQueuedTrack]) async throws {
        // Songs the speaker refused: everything after them sits one place earlier.
        var refused = 0
        var added = 0
        for (number, step) in steps.enumerated() {
            switch step {
            case let .remove(at, count):
                let place = base + at - refused
                try await avt(s, "RemoveTrackRangeFromQueue",
                              [("UpdateID", "0"), ("StartingIndex", "\(place + 1)"), ("NumberOfTracks", "\(count)")])
                s.queue.removeSubrange(place..<(place + count))
            case let .insert(at):
                // What goes off always comes before the second song that goes on, so only songs to add are left here.
                if added == 2 { return addLater(s, Array(steps[number...]), base: base - refused, wanted: wanted) }
                added += 1
                if try await !addOrLeaveOut(s, wanted[at], at: base + at - refused) { refused += 1 }
            }
        }
    }

    private func addLater(_ s: ActiveSession, _ steps: [SonosQueueStep], base: Int, wanted: [SonosQueuedTrack]) {
        s.appending = true
        s.appendTask = Task {
            defer { s.appending = false }
            var refused = 0
            for case let .insert(at) in steps {
                if Task.isCancelled || active !== s { break }
                let place = base + at - refused
                let taken = await withLock { () -> Bool? in
                    // A sync that ran meanwhile cancelled this; on the phone the lock wait itself would throw.
                    if Task.isCancelled || active !== s || place > s.queue.count { return nil }
                    do {
                        return try await addOrLeaveOut(s, wanted[at], at: place)
                    } catch {
                        report(error)
                        return nil
                    }
                }
                guard let taken else { break }
                if !taken { refused += 1 }
            }
        }
    }

    /// A Spotify song the speaker refuses stays out of its queue, so the songs after it still go on (as on the phone).
    /// When the Mac gets to it, the sync finds it missing and moves on. False when it was refused.
    private func addOrLeaveOut(_ s: ActiveSession, _ track: SonosQueuedTrack, at place: Int) async throws -> Bool {
        do {
            try await addToQueue(s, track, at: place)
            return true
        } catch is SonosError where SonosTracks.isSpotify(track.uri) {
            return false
        }
    }

    /// Puts a song at a place in the speaker's queue (counted from 0). At the end Sonos wants 0, else the track number.
    private func addToQueue(_ s: ActiveSession, _ track: SonosQueuedTrack, at place: Int) async throws {
        let answer = try await avt(s, "AddURIToQueue", [("EnqueuedURI", track.uri), ("EnqueuedURIMetaData", track.metadata),
                                                        ("DesiredFirstTrackNumberEnqueued", "\(place < s.queue.count ? place + 1 : 0)"), ("EnqueueAsNext", "0")])
        let landed = SonosSoapClient.trackIndex(answer["FirstTrackNumberEnqueued"])
        guard landed != place, (0...s.queue.count).contains(landed) else {
            s.queue.insert(track, at: place)
            return
        }
        // Somewhere else than asked: our copy follows the speaker, and a new sync goes about it the old way.
        s.queue.insert(track, at: landed)
        s.ignoresPlaces = true
        emit(.note("the speaker put a song at \(landed + 1) instead of \(place + 1)"))
        scheduleSync(s, jump: false)
        throw CancellationError()
    }

    /// Puts the speaker in the play state the local player is in now, not the one it had when a sync started.
    private func applyPlayState(_ s: ActiveSession) async throws {
        let state = try await avt(s, "GetTransportInfo")["CurrentTransportState"] ?? ""
        s.lastPlayPauseCommandAt = now()
        s.quietForSkips = false
        let localState = await local.sonosSnapshot()
        switch Self.playStateCommand(wantPlaying: localState?.playWhenReady ?? false, transport: state) {
        case "Play"?:
            try await avt(s, "Play", [("Speed", "1")])
            // A stopped speaker starts the song from the beginning.
            if s.alignOnPlay || (state == "STOPPED" && (localState?.positionMs ?? 0) >= SonosTiming.seekMinimum) { try await alignWithLocal(s) }
        case "Pause"?:
            try await pauseSonos(s)
        default:
            break
        }
    }

    /// Spec 5.8: skip a song that is not on Navidrome without restarting the speaker, or stop after too many.
    private func handleUnplayable(_ s: ActiveSession, _ localState: SonosLocalSnapshot) async throws {
        let title = localState.current.title
        if skipUnavailableSongs && s.skipStreak < SonosTiming.maxSkipStreak && !localState.upcoming.isEmpty {
            if s.skipStreak == 0 { emit(.message(.skipped(title: title))) }
            s.skipStreak += 1
            if await local.sonosSkipToNext() { scheduleSync(s, jump: false) }
        } else {
            s.skipStreak = 0
            await local.sonosSetPlaying(false)
            _ = try? await pauseSonos(s)
            emit(.message(.stopped(title: title)))
        }
    }

    private func pauseSonos(_ s: ActiveSession) async throws {
        // Pausing an already stopped speaker returns UPnP 701; that is fine.
        do { try await avt(s, "Pause") } catch let error as SonosError where error.upnpCode == 701 {}
    }

    private func seekSonos(_ s: ActiveSession, _ positionMs: Int) async throws {
        try await avt(s, "Seek", [("Unit", "REL_TIME"), ("Target", SonosSoapClient.msToHms(positionMs))])
    }

    // MARK: Following the speaker (spec 5.9, 5.10)

    private func startPolling(_ s: ActiveSession) {
        s.pollTask = Task {
            var tick = 0
            var failures = 0
            while !Task.isCancelled && active === s {
                let ok = await withLock { () -> Bool in
                    if active !== s || Task.isCancelled { return true }
                    do {
                        try await pollOnce(s, tick: tick)
                        return true
                    } catch {
                        return false
                    }
                }
                if Task.isCancelled { break }
                failures = ok ? 0 : failures + 1
                if failures >= SonosTiming.maxPollFailures {
                    await endSession(.lost(room: s.group.coordinator.name), pauseLocal: true)
                    break
                }
                tick += 1
                guard (try? await sleep(SonosTiming.pollInterval)) != nil else { break }
            }
        }
    }

    private func pollOnce(_ s: ActiveSession, tick: Int) async throws {
        let transport = try await avt(s, "GetTransportInfo")["CurrentTransportState"] ?? ""
        let position = try await avt(s, "GetPositionInfo")
        // Read right away: every further call to the speaker would make the comparison less exact.
        let localAtSample = await local.sonosSnapshot()?.positionMs ?? 0
        let index = SonosSoapClient.trackIndex(position["Track"])
        let trackURI = position["TrackURI"] ?? ""
        let relMs = SonosSoapClient.hmsToMs(position["RelTime"])
        if var state = session {
            state.transportState = transport
            state.isPlaying = transport == "PLAYING" || transport == "TRANSITIONING"
            state.track = index + 1
            state.positionMs = relMs
            session = state
        }

        // Only once our queue is on the speaker can someone else take it over.
        let settled = s.lastResetAt > 0 && now() - s.lastResetAt > SonosTiming.takeoverGrace
        // A track outside our queue usually means the TV or another app took over: check right away.
        if settled && (tick % SonosTiming.takeoverPollTicks == 0 || !s.queue.indices.contains(index)) {
            let media = try await avt(s, "GetMediaInfo")["CurrentURI"] ?? ""
            if media != s.group.queueURI {
                await endSession(.takenOver(room: s.group.coordinator.name), pauseLocal: true)
                return
            }
        }
        if tick % SonosTiming.volumePollTicks == 0 { await refreshVolumes(s) }
        // Grouping or ungrouping in the Sonos app shows here within a few seconds.
        if tick % SonosTiming.groupPollTicks == SonosTiming.groupPollTicks - 1,
           let fresh = try? await discovery.readGroups(host: s.group.coordinator.host) {
            await applyGroups(fresh)
        }
        guard active === s else { return }
        let stallBusy = now() - s.lastTrackCommandAt < SonosTiming.trackCommandGrace || s.syncBusy
        if await handleStalledSpeaker(s, transport: transport, relMs: relMs, index: index, busy: stallBusy) { return }
        let stopped = s.wasPlaying && transport == "STOPPED"
        s.wasPlaying = transport == "PLAYING" || transport == "TRANSITIONING"
        if stopped, await goOnAfterStop(s) { return }

        guard s.queue.indices.contains(index) else { return }
        let busy = now() - s.lastTrackCommandAt < SonosTiming.trackCommandGrace || s.syncBusy
        if settled && !busy && !SonosTracks.sameStream(s.queue[index].uri, trackURI) {
            // The queue was edited in the Sonos app (or by another controller), so our copy is off: rebuild it.
            s.queue.removeAll()
            scheduleSync(s, jump: false)
            return
        }
        // Another app that follows this speaker (PixelPlayer, SpotCopy on the phone) may move or remove songs on its queue:
        // take that over, so the next sync doesn't put the speaker back in our order. Only while nothing of ours is going on.
        if settled && !busy && !s.appending && tick % SonosTiming.adoptPollTicks == SonosTiming.adoptPollTicks - 1,
           try await adoptSpeakerQueue(s, index: index) {
            return
        }
        guard let localState = await local.sonosSnapshot(), active === s else { return }
        let speakerID = s.queue[index].mediaID
        if localState.current.id != speakerID {
            if busy { return }
            if let late = s.lateNext, late.current == localState.current.id, late.next == localState.upcoming.first?.id,
               index > 0, s.queue[index - 1].mediaID == late.next {
                // The speaker had already loaded the song after the one put in front of it, and passed that one by.
                s.lateNext = nil
                emit(.note("the speaker passed by the song added last, going back to it"))
                if await local.sonosSkipToNext() { scheduleSync(s, jump: true) }
                return
            }
            let localIndex = s.queue.firstIndex { $0.mediaID == localState.current.id } ?? -1
            let autoAdvancedRecently = now() - s.lastLocalAutoTransitionAt < SonosTiming.autoAdvanceGrace
            if autoAdvancedRecently && localIndex == index + 1 && transport == "PLAYING" {
                // The local player finished the song a moment before the speakers did.
            } else if autoAdvancedRecently {
                // The local player moved on by itself (end of queue, repeat): bring the speaker along.
                scheduleSync(s, jump: true)
            } else {
                // Changed on the Sonos side (Sonos app, buttons on the speaker): follow it.
                await local.sonosMove(toItemID: speakerID, positionMs: relMs)
            }
            return
        }

        let playPauseRecent = now() - s.lastPlayPauseCommandAt < SonosTiming.playPauseGrace
        if !playPauseRecent {
            if transport == "PLAYING" && !localState.playWhenReady { await local.sonosSetPlaying(true) }
            if (transport == "PAUSED_PLAYBACK" || transport == "STOPPED") && localState.playWhenReady { await local.sonosSetPlaying(false) }
        }
        if transport != "PLAYING" || !localState.isPlaying || busy {
            s.speakerOffset.reset()
            return
        }
        // The local player keeps the speaker's time closely, because the lyrics and the progress bar run on it.
        let offset = s.speakerOffset.add(speakerWholeSecondsMs: relMs, localMs: localAtSample)
        if abs(relMs - localAtSample) > SonosTiming.driftLimit {
            await local.sonosSeek(toMs: relMs)
            s.speakerOffset.reset()
        } else if let offset, abs(offset) > SonosTiming.fineSyncLimit {
            let now = await local.sonosSnapshot()?.positionMs ?? localAtSample
            await local.sonosSeek(toMs: now + offset)
            s.speakerOffset.reset()
        }
    }

    /// Reads the speaker's queue and, when another app changed the order of our songs or took some out, puts our copy and
    /// the player's upcoming songs the same way. A song on the speaker we never sent: nothing here, the rebuild check
    /// sees to it. True when something was taken over.
    private func adoptSpeakerQueue(_ s: ActiveSession, index: Int) async throws -> Bool {
        guard let items = await queue(s.group), active === s else { return false }
        let speaker = items.map(\.uri)
        let ours = s.queue
        if speaker.count == ours.count && zip(speaker, ours).allSatisfy({ SonosQueue.sameSong($0, $1.uri) }) { return false }
        guard let adopted = SonosQueue.adopt(speaker: speaker, ours: ours, address: \.uri), adopted.indices.contains(index),
              let localState = await local.sonosSnapshot(), active === s, adopted[index].mediaID == localState.current.id else { return false }
        let was = Self.nearestIndex(of: localState.current.id, in: ours.map(\.mediaID), around: index)
        guard was >= 0 else { return false }
        let sent = ours[(was + 1)...].map(\.mediaID)
        let order = adopted[(index + 1)...].map(\.mediaID)
        s.queue = adopted
        await local.sonosAdoptUpcoming(sent: sent, order: order)
        return true
    }

    /// The speaker stopped while nobody asked for it: near the end of a song, or just after a change to its queue, it lost
    /// the song it was about to play and went to the start of its queue. Without this the app followed it there and stopped
    /// too. True when the music goes on.
    private func goOnAfterStop(_ s: ActiveSession) async -> Bool {
        guard now() - s.lastRescueAt > SonosTiming.rescueInterval, let localState = await local.sonosSnapshot(), active === s,
              localState.playWhenReady else { return false }
        let left = Self.left(localState)
        let edited = now() - s.lastQueueEditAt < SonosTiming.queueEditGrace
        guard edited || (left <= SonosTiming.songEnd && !localState.upcoming.isEmpty) else { return false }
        if left <= SonosTiming.songEndNext {
            // The end of the queue is just that.
            guard await local.sonosSkipToNext() else { return false }
            scheduleSync(s, jump: true)
        } else {
            s.alignOnPlay = true
            scheduleSync(s, jump: false)
        }
        s.lastRescueAt = now()
        emit(.note("the speaker stopped by itself with \(left / 1000) s to go\(edited ? ", just after a queue change" : ""): going on"))
        return true
    }

    /// The speaker says it plays, but its time stands still: it cannot fetch the song, mostly because Navidrome is out
    /// of reach. The local player then stops too and the app says why. True when it stopped.
    private func handleStalledSpeaker(_ s: ActiveSession, transport: String, relMs: Int, index: Int, busy: Bool) async -> Bool {
        let saysPlaying = transport == "PLAYING" || transport == "TRANSITIONING"
        if !saysPlaying || busy || relMs != s.lastSpeakerMs {
            if relMs != s.lastSpeakerMs || !saysPlaying { s.stallHandled = false }
            s.lastSpeakerMs = relMs
            s.speakerMovedAt = now()
            return false
        }
        if s.stallHandled || now() - s.speakerMovedAt < SonosTiming.stall { return false }
        guard let localState = await local.sonosSnapshot(), localState.playWhenReady else { return false }
        s.stallHandled = true
        let uri = s.queue.indices.contains(index) ? s.queue[index].uri : nil
        var serverDown = false
        if let uri, uri.hasPrefix("http") { serverDown = !(await soap.canReach(uri)) }
        s.lastPlayPauseCommandAt = now()
        await local.sonosSetPlaying(false)
        _ = try? await avt(s, "Pause")
        emit(.message(serverDown ? .serverUnreachable : .stalled))
        return true
    }

    // MARK: Helpers

    @discardableResult
    private func avt(_ s: ActiveSession, _ action: String, _ args: [(String, String)] = []) async throws -> [String: String] {
        try await soap.call(s.group.coordinator.host, .avTransport, action, [("InstanceID", "0")] + args)
    }

    private func withLock<T>(_ body: () async -> T) async -> T {
        if lockHeld {
            await withCheckedContinuation { lockWaiters.append($0) }
        } else {
            lockHeld = true
        }
        let result = await body()
        // Hands the lock straight to the next waiter, so the order of arrival holds.
        if lockWaiters.isEmpty { lockHeld = false } else { lockWaiters.removeFirst().resume() }
        return result
    }

    private func emit(_ event: SonosEvent) { handler?(event) }

    private func report(_ error: Error) {
        // A newer volume or sync request replaced this one; that is not a failure.
        if error is CancellationError { return }
        let detail = (error as? SonosError)?.upnpCode.map { "UPnP \($0)" } ?? error.localizedDescription
        emit(.message(.failed(detail)))
    }

    private func sleep(_ ms: Int) async throws { try await Task.sleep(for: .milliseconds(ms)) }

    /// Milliseconds on a clock that keeps running in sleep, like Android's elapsedRealtime; large from the start, so
    /// "last command at 0" never counts as recent.
    private func now() -> Int { Int(clock_gettime_nsec_np(CLOCK_MONOTONIC) / 1_000_000) }

    // MARK: Pure parts

    /// What the speaker needs to match the local player, or nil. A starting speaker reports TRANSITIONING: it counts as
    /// playing, and takes a Pause at once.
    public static func playStateCommand(wantPlaying: Bool, transport: String) -> String? {
        let going = transport == "PLAYING" || transport == "TRANSITIONING"
        if wantPlaying && !going { return "Play" }
        if !wantPlaying && going { return "Pause" }
        return nil
    }

    /// Spreads a group volume over the rooms, the same as SpotCopy on the phone. Mark (2026-11-29): "als de een op 50 staat
    /// en de ander op 25 dat ze dan tegelijk bij de 0 en de 100 komen". Below the mean of `base` every room goes to 0 in
    /// proportion (room = start * group / mean), above it to 100 in proportion (room = start + (100 - start) * (group -
    /// mean) / (100 - mean)): all rooms reach 0 and 100 together, and the slider stays the mean. Rooms that were all
    /// silent move together.
    public static func groupVolumeTargets(_ base: [String: Int], groupVolume: Int) -> [String: Int] {
        let target = Double(min(max(groupVolume, 0), 100))
        let start = Double(base.values.reduce(0, +)) / Double(max(base.count, 1))
        guard start > 0 else { return base.mapValues { _ in Int(target.rounded()) } }
        return base.mapValues { room in
            let begin = Double(room)
            let value: Double
            if target <= start {
                value = begin * target / start
            } else if start >= 100 {
                value = 100
            } else {
                value = begin + (100 - begin) * (target - start) / (100 - start)
            }
            return Int(min(max(value, 0), 100).rounded())
        }
    }

    /// How much of the current song is left; a lot when its length isn't known.
    static func left(_ state: SonosLocalSnapshot) -> Int {
        state.current.durationMs > 0 ? max(state.current.durationMs - state.positionMs, 0) : .max
    }

    /// Index of `id` in `ids` closest to `around`, or -1.
    public static func nearestIndex(of id: String, in ids: [String], around: Int) -> Int {
        ids.indices.filter { ids[$0] == id }.min { abs($0 - around) < abs($1 - around) } ?? -1
    }
}
