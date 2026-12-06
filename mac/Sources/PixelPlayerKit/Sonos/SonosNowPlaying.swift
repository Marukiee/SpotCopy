import Foundation

/// What a Sonos group plays now, whoever started it: SpotCopy on another device, the Sonos app, Spotify, the radio or
/// the TV. Read from the coordinator's GetTransportInfo, GetPositionInfo and GetMediaInfo, only reading: Connect shows
/// it under the room, and a tap asks whether to keep that playing or to play your own music there.
public struct SonosNowPlaying: Sendable, Equatable {
    public enum State: Sendable, Equatable { case playing, paused, stopped }
    /// Where the music comes from, by the address Sonos plays.
    public enum Source: Sendable, Equatable {
        /// The Sonos queue: SpotCopy, PixelPlayer or the Sonos app put songs on it.
        case queue
        case spotify
        case radio
        case tv
        case lineIn
        case other
    }

    public var state: State
    public var source: Source
    public var title: String
    public var artist: String
    public var album: String
    /// The cover, made absolute against the speaker when Sonos gives a path on itself.
    public var artURL: URL?
    public var durationMs: Int
    public var positionMs: Int
    /// Where the speaker is in its queue, counted from 1 (GetPositionInfo Track); 0 when it plays no queue.
    public var track: Int
    /// The address of the song that plays: a Navidrome stream of a song in your library carries its id.
    public var trackURI: String

    public init(state: State, source: Source, title: String, artist: String = "", album: String = "", artURL: URL? = nil,
                durationMs: Int = 0, positionMs: Int = 0, track: Int = 0, trackURI: String = "") {
        self.state = state
        self.source = source
        self.title = title
        self.artist = artist
        self.album = album
        self.artURL = artURL
        self.durationMs = durationMs
        self.positionMs = positionMs
        self.track = track
        self.trackURI = trackURI
    }

    /// Something to show: a song or a source, playing or paused. A stopped speaker with nothing on it is idle.
    public var hasContent: Bool { state != .stopped || !title.isEmpty }

    /// The line under the room in Connect, without dashes: "Title · Artist", "Paused · Title", or the source.
    public var line: String {
        let song = [title, artist].filter { !$0.isEmpty }.joined(separator: " · ")
        let what = song.isEmpty ? source.name : song
        return state == .paused ? "Paused · " + (title.isEmpty ? source.name : title) : what
    }

    /// Reads the three answers. `host` is the coordinator's "ip:port", for covers given as a path on the speaker.
    /// Nil when the transport answer is missing (the speaker did not answer).
    public static func parse(transport: [String: String], position: [String: String], media: [String: String], host: String) -> SonosNowPlaying? {
        guard let raw = transport["CurrentTransportState"] else { return nil }
        let state: State = switch raw {
        case "PLAYING", "TRANSITIONING": .playing
        case "PAUSED_PLAYBACK": .paused
        default: .stopped
        }
        let uri = media["CurrentURI"] ?? ""
        let trackURI = position["TrackURI"] ?? ""
        let meta = DIDL.read(position["TrackMetaData"] ?? "")
        var title = meta["title"] ?? ""
        var artist = meta["creator"] ?? ""
        // Radio puts the song in streamContent as "Artist - Title", and the station in the title.
        if let stream = meta["streamContent"], !stream.isEmpty, !stream.hasPrefix("ZPSTR_") {
            let parts = stream.components(separatedBy: " - ")
            if parts.count >= 2 {
                artist = parts[0]
                title = parts.dropFirst().joined(separator: " - ")
            } else {
                title = stream
            }
        }
        if title == "NOT_IMPLEMENTED" { title = "" }
        return SonosNowPlaying(state: state, source: source(media: uri, track: trackURI), title: title, artist: artist,
                               album: meta["album"] ?? "", artURL: art(meta["albumArtURI"], host: host),
                               durationMs: SonosSoapClient.hmsToMs(position["TrackDuration"]),
                               positionMs: SonosSoapClient.hmsToMs(position["RelTime"]),
                               track: max(0, SonosSoapClient.trackIndex(position["Track"]) + 1), trackURI: trackURI)
    }

    static func source(media: String, track: String) -> Source {
        let address = media.isEmpty ? track : media
        if address.hasPrefix("x-sonos-htastream:") { return .tv }
        if address.hasPrefix("x-rincon-stream:") { return .lineIn }
        if address.hasPrefix("x-sonos-vli:") || address.hasPrefix("x-sonos-spotify:") || address.contains("spotify") { return .spotify }
        if address.hasPrefix("x-rincon-queue:") { return .queue }
        if address.hasPrefix("x-sonosapi-stream:") || address.hasPrefix("x-sonosapi-radio:") || address.hasPrefix("x-rincon-mp3radio:")
            || address.hasPrefix("aac:") || address.hasPrefix("hls-radio:") { return .radio }
        return .other
    }

    public static func art(_ value: String?, host: String) -> URL? {
        guard let value, !value.isEmpty else { return nil }
        if value.hasPrefix("/") { return URL(string: "http://\(host)\(value)") }
        guard let url = URL(string: value), let scheme = url.scheme, ["http", "https"].contains(scheme) else { return nil }
        return url
    }
}

extension SonosNowPlaying.Source {
    /// The name of the source when there is no song to name.
    public var name: String {
        switch self {
        case .queue: "Sonos queue"
        case .spotify: "Spotify"
        case .radio: "Radio"
        case .tv: "TV"
        case .lineIn: "Line-in"
        case .other: "Playing"
        }
    }
}

/// The few fields of a DIDL-Lite item that Connect needs, by their local names.
private final class DIDL: NSObject, XMLParserDelegate {
    private var fields: [String: String] = [:]
    private var current: String?
    private var text = ""
    private static let wanted: Set<String> = ["title", "creator", "album", "albumArtURI", "streamContent"]

    static func read(_ xml: String) -> [String: String] {
        guard !xml.isEmpty, xml != "NOT_IMPLEMENTED" else { return [:] }
        let reader = DIDL()
        let parser = XMLParser(data: Data(xml.utf8))
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.delegate = reader
        parser.parse()
        return reader.fields
    }

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
        current = Self.wanted.contains(name) && fields[name] == nil ? name : nil
        text = ""
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if current != nil { text += string }
    }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        if let field = current, field == name {
            fields[field] = text.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        current = nil
    }
}

/// Keep playing this (Mark, 2026-12-02): what SpotCopy's buttons do on a group it took over as it was, its queue left
/// alone. Each is one call on the group's coordinator.
public enum SonosRemoteCommand: Sendable, Equatable {
    case play, pause, next, previous
    case seek(ms: Int)
    case volume(Int)

    /// The service, the action and its arguments.
    public var call: (service: SonosService, action: String, args: [(String, String)]) {
        let instance = [("InstanceID", "0")]
        switch self {
        case .play: return (.avTransport, "Play", instance + [("Speed", "1")])
        case .pause: return (.avTransport, "Pause", instance)
        case .next: return (.avTransport, "Next", instance)
        case .previous: return (.avTransport, "Previous", instance)
        case .seek(let ms): return (.avTransport, "Seek", instance + [("Unit", "REL_TIME"), ("Target", SonosSoapClient.msToHms(max(0, ms)))])
        case .volume(let value): return (.groupRenderingControl, "SetGroupVolume", instance + [("DesiredVolume", "\(min(max(value, 0), 100))")])
        }
    }
}
