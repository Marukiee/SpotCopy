import AppKit
import MediaPlayer

/// The queue in macOS Now Playing (Mark, 2026-12-10: the notch app shows "up next" for players that give their queue).
/// The public Now Playing info only has the queue's length and place; the songs themselves go through the playback queue
/// data source of MPNowPlayingInfoCenter, which macOS asks for the songs around the one that plays. That hook is not in
/// Apple's documentation, so everything here asks first whether macOS has it, and does nothing when it doesn't. macOS
/// may ask from any thread: the queue is kept behind a lock.
final class NowPlayingQueueSource: NSObject, @unchecked Sendable {
    static let shared = NowPlayingQueueSource()

    /// One song as macOS sees it, by its offset from the one that plays: before it negative, after it positive.
    struct Entry {
        let id: String
        let title: String
        let artist: String
        let album: String
        let seconds: Int
        let artwork: MPMediaItemArtwork?
    }

    private let lock = NSLock()
    private var entries: [Int: Entry] = [:]
    private var byID: [String: Int] = [:]
    private var installed = false
    private var invalidatePending = false
    /// A song of the queue picked in the notch or Control Center, by its offset from the one that plays.
    var onPlayOffset: (@Sendable (Int) -> Void)?

    /// Whether macOS has the hook and it is in place.
    var isInstalled: Bool { lock.withLock { installed } }

    /// Puts the hook in place, once: from then on macOS asks this object for the queue.
    @MainActor func install() {
        guard !isInstalled else { return }
        let center = MPNowPlayingInfoCenter.default()
        let setter = NSSelectorFromString("setPlaybackQueueDataSource:")
        guard center.responds(to: setter) else { return }
        center.perform(setter, with: self)
        lock.withLock { installed = true }
        let commands = MPRemoteCommandCenter.shared()
        let playItem = NSSelectorFromString("playItemInQueueCommand")
        if commands.responds(to: playItem), let command = commands.perform(playItem)?.takeUnretainedValue() as? MPRemoteCommand {
            command.isEnabled = true
            command.addTarget { [weak self] event in self?.playItem(event) ?? .commandFailed }
        }
    }

    /// The queue as it is now, by offset. macOS is told to read it again when the songs changed.
    @MainActor func set(_ queue: [Int: Entry]) {
        install()
        let changed = lock.withLock { () -> Bool in
            let changed = queue.mapValues(\.id) != entries.mapValues(\.id)
            entries = queue
            byID = Dictionary(queue.map { ($0.value.id, $0.key) }, uniquingKeysWith: { first, _ in first })
            return changed
        }
        if changed && isInstalled { invalidateSoon() }
    }

    /// Asks macOS to read the queue again, once for a run of changes.
    @MainActor private func invalidateSoon() {
        guard !invalidatePending else { return }
        invalidatePending = true
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(150))
            invalidatePending = false
            let center = MPNowPlayingInfoCenter.default()
            let invalidate = NSSelectorFromString("invalidatePlaybackQueue")
            if center.responds(to: invalidate) { center.perform(invalidate) }
        }
    }

    private func playItem(_ event: MPRemoteCommandEvent) -> MPRemoteCommandHandlerStatus {
        // The song is named in the command's options: by its content item id, or by its offset.
        let optionsKey = NSSelectorFromString("mediaRemoteOptions")
        guard event.responds(to: optionsKey), let options = event.perform(optionsKey)?.takeUnretainedValue() as? [AnyHashable: Any] else {
            return .commandFailed
        }
        let id = options.first { "\($0.key)".contains("ContentItemID") }?.value as? String
        let byOffset = options.first { "\($0.key)".contains("PlaybackQueueOffset") }?.value as? Int
        guard let offset = id.flatMap({ id in lock.withLock { byID[id] } }) ?? byOffset, offset != 0 else { return .noSuchContent }
        onPlayOffset?(offset)
        return .success
    }

    // MARK: What macOS asks

    @objc(nowPlayingInfoCenter:contentItemIDForOffset:)
    func contentItemID(_ center: AnyObject, offset: Int) -> String? {
        lock.withLock { entries[offset]?.id }
    }

    @objc(nowPlayingInfoCenter:contentItemIDsFromOffset:toOffset:nowPlayingIndex:)
    func contentItemIDs(_ center: AnyObject, from: Int, to: Int, nowPlayingIndex: UnsafeMutablePointer<Int>?) -> [String] {
        lock.withLock {
            guard from <= to else { return [] }
            var ids: [String] = []
            for offset in from...to {
                guard let id = entries[offset]?.id else { continue }
                if offset == 0 { nowPlayingIndex?.pointee = ids.count }
                ids.append(id)
            }
            return ids
        }
    }

    @objc(nowPlayingInfoCenter:contentItemForID:)
    func contentItem(_ center: AnyObject, id: String) -> AnyObject? {
        guard let entry = lock.withLock({ byID[id].flatMap { entries[$0] } }) else { return nil }
        return Self.item(entry)
    }

    /// A song as macOS shows it in a queue: Now Playing's own content item, with title, artist, album, length and cover.
    static func item(_ entry: Entry) -> AnyObject? {
        guard let type = NSClassFromString("MPNowPlayingContentItem") as? MPContentItem.Type else { return nil }
        let item = type.init(identifier: entry.id)
        item.title = entry.title
        item.artwork = entry.artwork
        for (setter, value) in [("setTrackArtistName:", entry.artist), ("setAlbumName:", entry.album)] {
            let selector = NSSelectorFromString(setter)
            if item.responds(to: selector) { item.perform(selector, with: value) }
        }
        if item.responds(to: NSSelectorFromString("setDuration:")) { item.setValue(Double(entry.seconds), forKey: "duration") }
        return item
    }
}
