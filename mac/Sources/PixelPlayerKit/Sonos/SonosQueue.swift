import Foundation

/// A song on the Sonos queue of a group that another app filled (PixelPlayer, SpotCopy on the phone, the Sonos app).
public struct SonosQueueItem: Sendable, Equatable {
    public var title: String
    public var artist: String
    public var album: String
    /// The cover, made absolute against the speaker when Sonos gives a path on itself.
    public var artURL: URL?
    public var durationMs: Int
    /// The address the speaker plays. A Navidrome stream of a song in your library carries its id.
    public var uri: String

    public init(title: String, artist: String = "", album: String = "", artURL: URL? = nil, durationMs: Int = 0, uri: String = "") {
        self.title = title
        self.artist = artist
        self.album = album
        self.artURL = artURL
        self.durationMs = durationMs
        self.uri = uri
    }

    /// The Navidrome song id in the address, when the song streams from Navidrome.
    public var streamID: String? { SonosQueue.streamID(in: uri) }
}

/// The Sonos queue of a group, as Keep playing this shows it (Mark, 2026-12-06: the queue stayed empty while PixelPlayer
/// had its whole queue on the speaker). Read with a ContentDirectory Browse of Q:0, a hundred songs a page, as PixelPlayer
/// reads it. Only read, never changed: the queue belongs to the app that filled it.
public enum SonosQueue {
    public static let pageSize = 100
    /// More is never shown: a queue that long has its next songs in the first pages.
    public static let most = 500

    /// The Browse arguments for the page that starts at `start`, in the order UPnP gives them.
    public static func browseArgs(start: Int, count: Int = pageSize) -> [(String, String)] {
        [("ObjectID", "Q:0"), ("BrowseFlag", "BrowseDirectChildren"), ("Filter", "dc:title,res,dc:creator,upnp:album,upnp:albumArtURI"),
         ("StartingIndex", String(start)), ("RequestedCount", String(count)), ("SortCriteria", "")]
    }

    /// The songs of one page of DIDL-Lite, in order. `host` is the speaker's "ip:port", for covers given as a path on it.
    public static func parse(_ didl: String, host: String) -> [SonosQueueItem] {
        guard !didl.isEmpty, didl != "NOT_IMPLEMENTED" else { return [] }
        let reader = QueueReader()
        let parser = XMLParser(data: Data(didl.utf8))
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.delegate = reader
        parser.parse()
        return reader.items.map { raw in
            SonosQueueItem(title: raw["title"] ?? "", artist: raw["creator"] ?? "", album: raw["album"] ?? "",
                           artURL: SonosNowPlaying.art(raw["albumArtURI"], host: host),
                           durationMs: SonosSoapClient.hmsToMs(raw["duration"]), uri: raw["res"] ?? "")
        }
    }

    /// The song id of a Navidrome stream address (`/rest/stream?id=`), as PixelPlayer and SpotCopy put them on the queue.
    public static func streamID(in uri: String) -> String? {
        guard uri.contains("/rest/stream"), let components = URLComponents(string: uri),
              let id = components.queryItems?.first(where: { $0.name == "id" })?.value, !id.isEmpty else { return nil }
        return id
    }
}

/// A change to a group's queue from Keep playing this (Mark, 2026-12-06: moving and removing songs there as well, as
/// PixelPlayer does since mod.53). Track numbers count from 1, as numbered before the change; only songs after the one
/// that plays are changed.
public enum SonosQueueEdit: Sendable, Equatable {
    /// The song at `from` goes before the song at `before` (one past the last: to the end).
    case move(from: Int, before: Int)
    case remove(Int)
    /// `count` songs from `from` on: Clear queue takes everything after the song that plays.
    case removeRange(from: Int, count: Int)

    /// The AVTransport action and its arguments.
    public var call: (action: String, args: [(String, String)]) {
        let instance = [("InstanceID", "0")]
        switch self {
        case let .move(from, before):
            return ("ReorderTracksInQueue", instance + [("StartingIndex", "\(from)"), ("NumberOfTracks", "1"), ("InsertBefore", "\(before)"), ("UpdateID", "0")])
        case let .remove(number):
            return ("RemoveTrackFromQueue", instance + [("ObjectID", "Q:0/\(number)"), ("UpdateID", "0")])
        case let .removeRange(from, count):
            return ("RemoveTrackRangeFromQueue", instance + [("UpdateID", "0"), ("StartingIndex", "\(from)"), ("NumberOfTracks", "\(count)")])
        }
    }

    /// The same change on a list kept here, so it shows at once (indices from 0 in `list`, numbers from 1 in the edit).
    public func applied<T>(to list: [T]) -> [T] {
        var out = list
        switch self {
        case let .move(from, before):
            guard out.indices.contains(from - 1), (1...(out.count + 1)).contains(before), before != from, before != from + 1 else { return list }
            let item = out.remove(at: from - 1)
            out.insert(item, at: before > from ? before - 2 : before - 1)
        case let .remove(number):
            guard out.indices.contains(number - 1) else { return list }
            out.remove(at: number - 1)
        case let .removeRange(from, count):
            guard out.indices.contains(from - 1), count > 0 else { return list }
            out.removeSubrange((from - 1)..<min(out.count, from - 1 + count))
        }
        return out
    }
}

extension SonosQueue {
    /// Whether a song on the speaker's queue is one we sent: the same address, the same Navidrome song, or one address
    /// inside the other (a Spotify song comes back wrapped in Sonos's own prefix).
    public static func sameSong(_ speaker: String, _ ours: String) -> Bool {
        if speaker == ours { return true }
        if let a = SonosTracks.subsonicID(speaker), let b = SonosTracks.subsonicID(ours) { return a == b }
        guard !speaker.isEmpty, !ours.isEmpty else { return false }
        return speaker.contains(ours) || ours.contains(speaker) || speaker.removingPercentEncoding?.contains(ours) == true
    }

    /// Our own songs in the order the speaker has them now, after another app moved or removed songs there. Nil when the
    /// speaker has a song we never sent: then it is left to the check that rebuilds the queue, so it never goes round.
    public static func adopt<T>(speaker: [String], ours: [T], address: (T) -> String) -> [T]? {
        var left = Array(ours.indices)
        var out: [T] = []
        for uri in speaker {
            guard let at = left.firstIndex(where: { sameSong(uri, address(ours[$0])) }) else { return nil }
            out.append(ours[left.remove(at: at)])
        }
        return out
    }

    /// The upcoming songs here after the speaker's order is taken over: `local` the ids in play order, `sent` those that
    /// are on the speaker, `speaker` those of them in the speaker's new order. The sent songs take the speaker's order in
    /// the places they had, removed ones leave their place, the rest (beyond what was sent) stays. Per place in `local`,
    /// the id that goes there, nil for a place that goes.
    public static func adoptOrder(local: [String], sent: Set<String>, speaker: [String]) -> [String?] {
        var next = speaker.makeIterator()
        return local.map { sent.contains($0) ? next.next() : $0 }
    }
}

/// One change to the songs that follow on the speaker's queue. Places count from 0, the first song after the one that plays.
public enum SonosQueueStep: Sendable, Equatable {
    case remove(at: Int, count: Int)
    /// The wanted song of that place goes there.
    case insert(at: Int)
}

extension SonosQueue {
    /// The fewest changes that turn the upcoming songs `old` into `new`, in the order they have to happen. A song that
    /// stays is never taken off, not even for a moment: a speaker loads the next song in the last seconds of the current
    /// one, and stops when that song goes (Mark, 2026-12-31: the music stopped after adding a song to the queue). Is the
    /// next song itself replaced, then the new one goes on before the old one goes off. More than `scattered` separate
    /// pieces to take off (a shuffle, say) go in one go, and the rest is added again.
    public static func steps(from old: [String], to new: [String], scattered: Int = 8) -> [SonosQueueStep] {
        var gone: [Int] = [], added: [Int] = []
        for change in new.difference(from: old) {
            switch change {
            case let .remove(offset, _, _): gone.append(offset)
            case let .insert(offset, _, _): added.append(offset)
            }
        }
        var pieces = runs(gone.sorted())
        added.sort()
        if pieces.count > scattered {
            let first = old.first == new.first ? 1 : 0
            pieces = [first..<old.count]
            added = Array(min(first, new.count)..<new.count)
        }
        let swap = pieces.first?.lowerBound == 0 && added.first == 0 ? 1 : 0
        return (swap == 1 ? [.insert(at: 0)] : [])
            + pieces.reversed().map { .remove(at: $0.lowerBound + swap, count: $0.count) }
            + added.dropFirst(swap).map { .insert(at: $0) }
    }

    /// For a speaker that puts every song at the end, whatever place is asked: all from the first difference on goes off
    /// and on again.
    public static func tailSteps(from old: [String], to new: [String]) -> [SonosQueueStep] {
        let same = zip(old, new).prefix { $0 == $1 }.count
        return (same < old.count ? [.remove(at: same, count: old.count - same)] : []) + (same..<new.count).map { .insert(at: $0) }
    }

    private static func runs(_ sorted: [Int]) -> [Range<Int>] {
        sorted.reduce(into: []) { out, at in
            if let last = out.last, last.upperBound == at { out[out.count - 1] = last.lowerBound..<(at + 1) } else { out.append(at..<(at + 1)) }
        }
    }
}

/// Shuffle and repeat as a speaker has them (GetTransportSettings, PlayMode).
public struct SonosPlayMode: Sendable, Equatable {
    public enum Repeat: Sendable, Equatable { case off, all, one }
    public var shuffle: Bool
    public var repeatMode: Repeat

    public init(shuffle: Bool, repeatMode: Repeat) {
        self.shuffle = shuffle
        self.repeatMode = repeatMode
    }

    /// Nil for a play mode Sonos doesn't name.
    public init?(_ raw: String?) {
        switch raw {
        case "NORMAL": self.init(shuffle: false, repeatMode: .off)
        case "REPEAT_ALL": self.init(shuffle: false, repeatMode: .all)
        case "REPEAT_ONE": self.init(shuffle: false, repeatMode: .one)
        case "SHUFFLE_NOREPEAT": self.init(shuffle: true, repeatMode: .off)
        case "SHUFFLE": self.init(shuffle: true, repeatMode: .all)
        case "SHUFFLE_REPEAT_ONE": self.init(shuffle: true, repeatMode: .one)
        default: return nil
        }
    }
}

/// The items of a DIDL-Lite list: per item its title, creator, album, cover, address and length.
private final class QueueReader: NSObject, XMLParserDelegate {
    var items: [[String: String]] = []
    private var item: [String: String]?
    private var field: String?
    private var text = ""
    private static let wanted: Set<String> = ["title", "creator", "album", "albumArtURI", "res"]

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
        if name == "item" {
            item = [:]
        } else if item != nil, Self.wanted.contains(name), item?[name] == nil {
            field = name
            text = ""
            if name == "res", let duration = attributes["duration"] { item?["duration"] = duration }
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if field != nil { text += string }
    }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        if name == "item", let done = item {
            items.append(done)
            item = nil
        } else if let open = field, open == name {
            item?[open] = text.trimmingCharacters(in: .whitespacesAndNewlines)
            field = nil
        }
    }
}
