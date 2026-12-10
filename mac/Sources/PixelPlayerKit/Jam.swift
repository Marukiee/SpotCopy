import Foundation

/// SpotCopy Jam (SPOTCOPY-JAM-VOORSTEL.md, agreed on 2026-12-10 with SpotCopy for Android and PixelPlayer; Mark chose
/// that friends may join and that everyone adds while the host decides the rest). Friends on the same Wi-Fi add songs to
/// the queue of whoever plays. Its own Bonjour service and port, not the remote-player line: one JSON object per line, at
/// most 64 KB, a ping every 2 s and closed after 12 s of silence. The host says nothing before jam_welcome, and never
/// sends a server address, user, token or stream URL.
public enum JamWire {
    public static let service = "_spotcopy-jam._tcp"
    public static let app = "spotcopy-mac"
    public static let version = 1
    public static let maxLine = 64 * 1024
    public static let ping: TimeInterval = 2
    public static let silence: TimeInterval = 12
    public static let guestsMax = 8
    /// An invite's token works once, for about two minutes.
    public static let inviteLife: TimeInterval = 120
    public static let defaultPort: UInt16 = 7766
    /// The queue window, as own_queue: the song that plays and at most 200 after it.
    public static let queueAhead = 200

    /// "Mark's Jam", "James' Jam".
    public static func title(_ who: String) -> String { who.hasSuffix("s") ? "\(who)' Jam" : "\(who)'s Jam" }

    /// The app as people see it in a Jam, from what it says it is.
    public static func appName(_ app: String) -> String {
        if app.hasPrefix("spotcopy-mac") { return "SpotCopy for Mac" }
        if app.hasPrefix("spotcopy") { return "SpotCopy" }
        if app.hasPrefix("pixelplayer") { return "PixelPlayer" }
        return app
    }

    /// A random id of `length` letters and digits (a Jam's id, an invite's token).
    public static func randomID(_ length: Int) -> String {
        let letters = Array("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789")
        return String((0..<length).map { _ in letters.randomElement()! })
    }
}

/// Who added a song: the guest id the host gave out, and the name shown.
public struct JamBy: Sendable, Hashable {
    public var gid: String
    public var who: String
    public init(gid: String, who: String) { self.gid = gid; self.who = who }
}

/// Someone in a Jam; gid "h" is the host.
public struct JamPerson: Sendable, Hashable {
    public var gid: String
    public var who: String
    public var name: String
    public var app: String
    public init(gid: String, who: String, name: String, app: String) { self.gid = gid; self.who = who; self.name = name; self.app = app }
}

public struct JamItem: Sendable, Hashable {
    public var track: RemoteTrack
    public var by: JamBy?
    public init(track: RemoteTrack, by: JamBy? = nil) { self.track = track; self.by = by }
}

public struct JamState: Sendable, Equatable {
    public var rev: Int
    public var playing: Bool
    public var positionMs: Int
    public var song: RemoteTrack?
    public var control: Bool
    public var people: [JamPerson]
    public init(rev: Int, playing: Bool, positionMs: Int, song: RemoteTrack?, control: Bool, people: [JamPerson]) {
        self.rev = rev; self.playing = playing; self.positionMs = positionMs; self.song = song; self.control = control; self.people = people
    }
}

/// The window on the host's queue: `items[0]` is at place `offset`, the song at `index` plays.
public struct JamQueue: Sendable, Equatable {
    public var rev: Int
    public var index: Int
    public var offset: Int
    public var total: Int
    public var items: [JamItem]
    public init(rev: Int, index: Int, offset: Int, total: Int, items: [JamItem]) {
        self.rev = rev; self.index = index; self.offset = offset; self.total = total; self.items = items
    }
}

public struct JamAlbum: Sendable, Hashable {
    public var id: String
    public var title: String
    public var artist: String
    public init(id: String, title: String, artist: String) { self.id = id; self.title = title; self.artist = artist }
}

public struct JamArtist: Sendable, Hashable {
    public var id: String
    public var name: String
    public init(id: String, name: String) { self.id = id; self.name = name }
}

public struct JamResults: Sendable, Equatable {
    public var req: Int
    public var songs: [RemoteTrack]
    public var albums: [JamAlbum]
    public var artists: [JamArtist]
    public init(req: Int, songs: [RemoteTrack], albums: [JamAlbum] = [], artists: [JamArtist] = []) {
        self.req = req; self.songs = songs; self.albums = albums; self.artists = artists
    }
}

public struct JamHello: Sendable, Equatable {
    public var v: Int
    public var name: String
    public var who: String
    public var app: String
    public var invite: String?
    public init(v: Int, name: String, who: String, app: String, invite: String?) {
        self.v = v; self.name = name; self.who = who; self.app = app; self.invite = invite
    }
}

public struct JamInvite: Sendable, Equatable {
    public var v: Int
    public var jam: String
    public var host: String
    public var name: String
    public var app: String
    public var port: Int
    public var token: String
    public init(v: Int, jam: String, host: String, name: String, app: String, port: Int, token: String) {
        self.v = v; self.jam = jam; self.host = host; self.name = name; self.app = app; self.port = port; self.token = token
    }
}

public enum JamMessage: Sendable, Equatable {
    case ping
    case bye(why: String?)
    case hello(JamHello)
    case wait
    case welcome(v: Int, jam: String, host: String, you: String, control: Bool)
    case invite(JamInvite)
    case state(JamState)
    case queue(JamQueue)
    case coverGet(id: String)
    case cover(id: String, jpg: Data?)
    case search(req: Int, query: String)
    case results(JamResults)
    case browse(req: Int, kind: String, id: String)
    /// A song of the host's by its id, or one of the guest's own to find there (path tail, then title and artist).
    case add(id: String?, match: RemoteTrack?)
    case nope(why: String, title: String?)
    /// play, pause, next, prev, seek (`posMs`), or remove (`at` and `id`).
    case command(what: String, posMs: Int?, at: Int?, id: String?)
    case other(String)

    /// Reads one line; nil for one too long, unreadable, or without a type. Names are cut to 40 (who), 60 (device) and 30
    /// (app) characters, lists to the agreed sizes.
    public static func parse(_ line: Data) -> JamMessage? {
        guard line.count <= JamWire.maxLine, let json = try? JSONSerialization.jsonObject(with: line) as? [String: Any],
              let type = json["t"] as? String else { return nil }
        func string(_ key: String, _ limit: Int = 200) -> String { String((json[key] as? String ?? "").prefix(limit)) }
        func int(_ key: String) -> Int? { (json[key] as? NSNumber).map { min(max($0.intValue, -Int(Int32.max)), Int(Int32.max)) } }
        func bool(_ key: String) -> Bool { (json[key] as? NSNumber)?.boolValue ?? false }
        switch type {
        case "ping": return .ping
        case "bye": return .bye(why: json["why"] as? String)
        case "jam_hello":
            return .hello(JamHello(v: int("v") ?? 0, name: string("name", 60), who: string("who", 40), app: string("app", 30),
                                   invite: (json["invite"] as? String).flatMap { $0.isEmpty ? nil : String($0.prefix(64)) }))
        case "jam_wait": return .wait
        case "jam_welcome":
            return .welcome(v: int("v") ?? 1, jam: string("jam", 64), host: string("host", 40), you: string("you", 16), control: bool("control"))
        case "jam_invite":
            return .invite(JamInvite(v: int("v") ?? 0, jam: string("jam", 64), host: string("host", 40), name: string("name", 60),
                                     app: string("app", 30), port: int("port") ?? 0, token: string("invite", 64)))
        case "jam_state":
            let people = ((json["people"] as? [[String: Any]]) ?? []).prefix(20).map(person)
            return .state(JamState(rev: int("rev") ?? 0, playing: bool("playing"), positionMs: max(0, int("pos") ?? 0),
                                   song: (json["song"] as? [String: Any]).flatMap(RemoteMessage.track), control: bool("control"), people: people))
        case "jam_queue":
            let items = ((json["items"] as? [[String: Any]]) ?? []).prefix(1000).compactMap { raw -> JamItem? in
                guard let track = RemoteMessage.track(raw) else { return nil }
                return JamItem(track: track, by: (raw["by"] as? [String: Any]).map(by))
            }
            return .queue(JamQueue(rev: int("rev") ?? 0, index: max(0, int("index") ?? 0), offset: max(0, int("offset") ?? 0),
                                   total: max(0, int("total") ?? 0), items: Array(items)))
        case "jam_cover_get": return .coverGet(id: string("id"))
        case "jam_cover":
            return .cover(id: string("id"), jpg: (json["jpg"] as? String).flatMap { Data(base64Encoded: $0) })
        case "jam_search": return .search(req: int("req") ?? 0, query: string("q", 100))
        case "jam_results":
            let songs = ((json["songs"] as? [[String: Any]]) ?? []).prefix(50).compactMap(RemoteMessage.track)
            let albums = ((json["albums"] as? [[String: Any]]) ?? []).prefix(20).compactMap { raw -> JamAlbum? in
                guard let id = raw["id"] as? String else { return nil }
                return JamAlbum(id: id, title: raw["ti"] as? String ?? "", artist: raw["ar"] as? String ?? "")
            }
            let artists = ((json["artists"] as? [[String: Any]]) ?? []).prefix(20).compactMap { raw -> JamArtist? in
                guard let id = raw["id"] as? String else { return nil }
                return JamArtist(id: id, name: raw["name"] as? String ?? id)
            }
            return .results(JamResults(req: int("req") ?? 0, songs: Array(songs), albums: Array(albums), artists: Array(artists)))
        case "jam_browse": return .browse(req: int("req") ?? 0, kind: string("kind", 10), id: string("id"))
        case "jam_add":
            let match = (json["match"] as? [String: Any]).map { raw in
                RemoteTrack(id: "", path: raw["p"] as? String, title: raw["ti"] as? String ?? "", artist: raw["ar"] as? String ?? "",
                            album: raw["al"] as? String ?? "", durationMs: (raw["d"] as? NSNumber)?.intValue ?? 0)
            }
            return .add(id: (json["id"] as? String).flatMap { $0.isEmpty ? nil : $0 }, match: match)
        case "jam_nope": return .nope(why: string("why", 20), title: json["ti"] as? String)
        case "jam_do":
            return .command(what: string("do", 10), posMs: int("pos"), at: int("at"), id: json["id"] as? String)
        default: return .other(type)
        }
    }

    private static func person(_ raw: [String: Any]) -> JamPerson {
        JamPerson(gid: String((raw["gid"] as? String ?? "").prefix(16)), who: String((raw["who"] as? String ?? "").prefix(40)),
                  name: String((raw["name"] as? String ?? "").prefix(60)), app: String((raw["app"] as? String ?? "").prefix(30)))
    }

    private static func by(_ raw: [String: Any]) -> JamBy {
        JamBy(gid: String((raw["gid"] as? String ?? "").prefix(16)), who: String((raw["who"] as? String ?? "").prefix(40)))
    }

}

/// The lines this Mac writes, ready to send (with the newline).
public enum JamOut {
    public static func encode(_ object: [String: Any]) -> Data { RemoteMessage.encode(object) }

    static func track(_ track: RemoteTrack) -> [String: Any] {
        ["id": track.id, "p": track.p, "ti": track.ti, "ar": track.ar, "al": track.al, "d": track.d]
    }

    public static var pingLine: Data { encode(["t": "ping"]) }
    public static func bye(_ why: String? = nil) -> Data { encode(why.map { ["t": "bye", "why": $0] } ?? ["t": "bye"]) }

    public static func hello(name: String, who: String, invite: String? = nil) -> Data {
        var object: [String: Any] = ["t": "jam_hello", "v": JamWire.version, "name": name, "who": who, "app": JamWire.app]
        if let invite { object["invite"] = invite }
        return encode(object)
    }

    public static var waitLine: Data { encode(["t": "jam_wait"]) }

    public static func welcome(jam: String, host: String, you: String, control: Bool) -> Data {
        encode(["t": "jam_welcome", "v": JamWire.version, "jam": jam, "host": host, "you": you, "control": control])
    }

    public static func invite(jam: String, host: String, name: String, port: Int, token: String) -> Data {
        encode(["t": "jam_invite", "v": JamWire.version, "jam": jam, "host": host, "name": name, "app": JamWire.app, "port": port, "invite": token])
    }

    public static func state(_ state: JamState) -> Data {
        var object: [String: Any] = ["t": "jam_state", "rev": state.rev, "playing": state.playing, "pos": state.positionMs, "control": state.control,
                                     "people": state.people.map { ["gid": $0.gid, "who": $0.who, "name": $0.name, "app": $0.app] }]
        if let song = state.song { object["song"] = track(song) }
        return encode(object)
    }

    public static func queue(_ queue: JamQueue) -> Data {
        let items: [[String: Any]] = queue.items.map { item in
            var object = track(item.track)
            if let by = item.by { object["by"] = ["gid": by.gid, "who": by.who] }
            return object
        }
        return encode(["t": "jam_queue", "rev": queue.rev, "index": queue.index, "offset": queue.offset, "total": queue.total, "items": items])
    }

    public static func coverGet(id: String) -> Data { encode(["t": "jam_cover_get", "id": id]) }

    public static func cover(id: String, jpg: Data?) -> Data {
        var object: [String: Any] = ["t": "jam_cover", "id": id]
        if let jpg { object["jpg"] = jpg.base64EncodedString() }
        return encode(object)
    }

    public static func search(req: Int, query: String) -> Data { encode(["t": "jam_search", "req": req, "q": query]) }

    public static func results(_ results: JamResults) -> Data {
        encode(["t": "jam_results", "req": results.req, "songs": results.songs.prefix(50).map(track),
                "albums": results.albums.prefix(20).map { ["id": $0.id, "ti": $0.title, "ar": $0.artist] },
                "artists": results.artists.prefix(20).map { ["id": $0.id, "name": $0.name] }])
    }

    public static func browse(req: Int, kind: String, id: String) -> Data { encode(["t": "jam_browse", "req": req, "kind": kind, "id": id]) }

    public static func add(id: String) -> Data { encode(["t": "jam_add", "id": id]) }

    /// One of the guest's own songs: the path's last three parts only, never the whole path.
    public static func add(match: RemoteTrack) -> Data {
        encode(["t": "jam_add", "match": ["ti": match.ti, "ar": match.ar, "al": match.al, "d": match.d, "p": match.p]])
    }

    public static func nope(_ why: String, title: String? = nil) -> Data {
        encode(title.map { ["t": "jam_nope", "why": why, "ti": $0] } ?? ["t": "jam_nope", "why": why])
    }

    public static func command(_ what: String, posMs: Int? = nil, at: Int? = nil, id: String? = nil) -> Data {
        var object: [String: Any] = ["t": "jam_do", "do": what]
        if let posMs { object["pos"] = posMs }
        if let at { object["at"] = at }
        if let id { object["id"] = id }
        return encode(object)
    }
}

/// Splits what comes in on a line into whole lines. A line over 64 KB is dropped as it comes in, before any JSON is read,
/// and so is everything up to its end.
public struct JamLineBuffer: Sendable {
    private var pending = Data()
    private var skipping = false

    public init() {}

    public mutating func push(_ data: Data) -> [Data] {
        var lines: [Data] = []
        var rest = data[...]
        while let newline = rest.firstIndex(of: 0x0A) {
            let part = rest[rest.startIndex..<newline]
            if skipping {
                skipping = false
            } else if pending.count + part.count <= JamWire.maxLine {
                let line = pending + part
                if !line.isEmpty { lines.append(Data(line)) }
            }
            pending = Data()
            rest = rest[rest.index(after: newline)...]
        }
        if !skipping {
            pending.append(contentsOf: rest)
            if pending.count > JamWire.maxLine {
                pending = Data()
                skipping = true
            }
        }
        return lines
    }
}

/// At most `count` in any `window` seconds: a guest's searches (4 a second), adds (20 a minute) and covers (4 a second).
public struct JamBucket: Sendable {
    private let count: Int
    private let window: TimeInterval
    private var times: [TimeInterval] = []

    public init(count: Int, window: TimeInterval) { self.count = count; self.window = window }

    public mutating func take(now: TimeInterval) -> Bool {
        times.removeAll { now - $0 >= window }
        guard times.count < count else { return false }
        times.append(now)
        return true
    }
}

/// Lower case without accents, so "hakan" finds Håkan (the host's search, as on Android).
public func jamFold(_ text: String) -> String {
    text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil).lowercased()
}
