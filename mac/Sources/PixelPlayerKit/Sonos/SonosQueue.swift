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
