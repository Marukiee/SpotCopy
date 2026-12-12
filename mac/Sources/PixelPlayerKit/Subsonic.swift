import Foundation
import CryptoKit

/// The Subsonic API that Navidrome speaks, as far as PixelPlayer needs it.
/// Token authentication (md5 of password plus salt), JSON responses.
public struct SubsonicConfig: Sendable, Equatable {
    public var server: URL
    public var user: String
    public var password: String
    public var client: String
    public var version: String
    /// A fixed salt and its token (md5 of password and salt), so the app can keep these instead of the password.
    public var savedAuth: SavedAuth?

    public struct SavedAuth: Sendable, Equatable {
        public var salt: String
        public var token: String
        public init(salt: String, token: String) { self.salt = salt; self.token = token }

        /// A new random salt with the token for this password.
        public static func make(password: String) -> SavedAuth {
            let salt = String(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(12)).lowercased()
            return SavedAuth(salt: salt, token: SubsonicClient.token(password: password, salt: salt))
        }

        /// The server and user a saved token belongs to, written one way however it was typed, so a token only ever goes
        /// back to the server and user it was made for. No scheme means http, as the app reads it; the house address and
        /// the domain of the same server are two different servers here.
        public static func owner(server: String, user: String) -> String? {
            let typed = server.trimmingCharacters(in: .whitespacesAndNewlines)
            let user = user.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !typed.isEmpty, !user.isEmpty,
                  let parts = URLComponents(string: typed.contains("://") ? typed : "http://" + typed),
                  let scheme = parts.scheme?.lowercased(), let host = parts.host?.lowercased(), !host.isEmpty else { return nil }
            let port = parts.port.flatMap { (scheme == "http" && $0 == 80) || (scheme == "https" && $0 == 443) ? nil : $0 }
            var path = parts.path
            while path.hasSuffix("/") { path.removeLast() }
            return "\(scheme)://\(host)\(port.map { ":\($0)" } ?? "")\(path)|\(user)"
        }
    }

    public init(server: URL, user: String, password: String, client: String = "PixelPlayerMac", version: String = "1.16.1") {
        self.server = server
        self.user = user
        self.password = password
        self.client = client
        self.version = version
    }
}

/// The kept Navidrome tokens, one per server and user (see `SavedAuth.owner`), in the app's settings. The one token of
/// earlier versions belongs to the server and user saved with it, and moves there once, so an update logs nobody out.
public struct SavedLogins {
    static let key = "navidrome.logins"
    private let defaults: UserDefaults
    public init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    public func auth(server: String, user: String) -> SubsonicConfig.SavedAuth? {
        guard let owner = SubsonicConfig.SavedAuth.owner(server: server, user: user), let kept = all()[owner],
              let salt = kept["salt"], let token = kept["token"], !salt.isEmpty, !token.isEmpty else { return nil }
        return SubsonicConfig.SavedAuth(salt: salt, token: token)
    }

    public func store(_ auth: SubsonicConfig.SavedAuth, server: String, user: String) {
        guard let owner = SubsonicConfig.SavedAuth.owner(server: server, user: user) else { return }
        var logins = all()
        logins[owner] = ["salt": auth.salt, "token": auth.token]
        defaults.set(logins, forKey: Self.key)
    }

    private func all() -> [String: [String: String]] {
        var logins = defaults.dictionary(forKey: Self.key) as? [String: [String: String]] ?? [:]
        if let salt = defaults.string(forKey: "navidrome.salt"), let token = defaults.string(forKey: "navidrome.token") {
            if !salt.isEmpty, !token.isEmpty, let server = defaults.string(forKey: "navidrome.server"), let user = defaults.string(forKey: "navidrome.user"),
               let owner = SubsonicConfig.SavedAuth.owner(server: server, user: user), logins[owner] == nil {
                logins[owner] = ["salt": salt, "token": token]
                defaults.set(logins, forKey: Self.key)
            }
            defaults.removeObject(forKey: "navidrome.salt")
            defaults.removeObject(forKey: "navidrome.token")
        }
        return logins
    }
}

public enum SubsonicError: Error, Equatable, LocalizedError {
    case badResponse
    case server(code: Int, message: String)
    case http(Int)

    public var errorDescription: String? {
        switch self {
        case .badResponse: "The server sent something that is not a Subsonic answer."
        case .server(_, let message): message
        case .http(let status): "The server answered with HTTP \(status)."
        }
    }
}

// MARK: Models, named after the Subsonic fields

public struct SubsonicSong: Codable, Sendable, Hashable, Identifiable {
    public var id: String
    public var title: String
    public var album: String?
    public var artist: String?
    public var albumId: String?
    public var artistId: String?
    public var track: Int?
    public var discNumber: Int?
    public var year: Int?
    public var genre: String?
    public var duration: Int?
    public var path: String?
    public var suffix: String?
    public var bitRate: Int?
    public var size: Int?
    public var coverArt: String?
    public var created: String?
    public var starred: String?
    public var playCount: Int?
    /// OpenSubsonic: when it was last played, on any device.
    public var played: String?
    /// OpenSubsonic: sample rate in Hz and bits per sample, for what a Sonos speaker can play.
    public var samplingRate: Int?
    public var bitDepth: Int?

    public init(id: String, title: String, album: String? = nil, artist: String? = nil, albumId: String? = nil, artistId: String? = nil,
                track: Int? = nil, discNumber: Int? = nil, year: Int? = nil, genre: String? = nil, duration: Int? = nil, path: String? = nil,
                suffix: String? = nil, bitRate: Int? = nil, size: Int? = nil, coverArt: String? = nil, created: String? = nil,
                starred: String? = nil, playCount: Int? = nil) {
        self.id = id; self.title = title; self.album = album; self.artist = artist; self.albumId = albumId; self.artistId = artistId
        self.track = track; self.discNumber = discNumber; self.year = year; self.genre = genre; self.duration = duration; self.path = path
        self.suffix = suffix; self.bitRate = bitRate; self.size = size; self.coverArt = coverArt; self.created = created
        self.starred = starred; self.playCount = playCount
    }
}

public struct SubsonicAlbum: Codable, Sendable, Hashable, Identifiable {
    public var id: String
    public var name: String
    public var artist: String?
    public var artistId: String?
    public var coverArt: String?
    public var songCount: Int?
    public var duration: Int?
    public var year: Int?
    public var genre: String?
    public var created: String?
    public var starred: String?
    public var song: [SubsonicSong]?
}

public struct SubsonicArtist: Codable, Sendable, Hashable, Identifiable {
    public var id: String
    public var name: String
    public var albumCount: Int?
    public var coverArt: String?
    public var starred: String?
}

public struct SubsonicPlaylist: Codable, Sendable, Hashable, Identifiable {
    public var id: String
    public var name: String
    public var songCount: Int?
    public var duration: Int?
    public var coverArt: String?
    public var owner: String?
    public var created: String?
    public var changed: String?
    public var comment: String?
    /// True for someone else's public playlist, which this account can't change.
    public var readonly: Bool?
    public var entry: [SubsonicSong]?

    /// As the mix rules see it.
    public var mixInfo: MixPlaylist {
        MixPlaylist(id: id, name: name, comment: comment, owner: owner, created: created, readonly: readonly ?? false)
    }
}

public struct SubsonicStarred: Codable, Sendable, Hashable {
    public var song: [SubsonicSong]?
    public var album: [SubsonicAlbum]?
    public var artist: [SubsonicArtist]?
}

public struct SubsonicSearch: Codable, Sendable, Hashable {
    public var song: [SubsonicSong]?
    public var album: [SubsonicAlbum]?
    public var artist: [SubsonicArtist]?
}

/// OpenSubsonic getLyricsBySongId: lyrics with a start in milliseconds per line when synced.
public struct SubsonicStructuredLyrics: Codable, Sendable, Hashable {
    public struct Line: Codable, Sendable, Hashable {
        public var start: Int?
        public var value: String
    }
    public var displayArtist: String?
    public var displayTitle: String?
    public var lang: String?
    public var offset: Int?
    public var synced: Bool
    public var line: [Line]?
}

/// The account that is signed in (getUser). Each person on the server has their own: likes (stars), playlists and plays.
public struct SubsonicUser: Codable, Sendable, Hashable {
    public var username: String
    public var email: String?

    public init(username: String, email: String? = nil) {
        self.username = username
        self.email = email
    }

    /// A name to greet with: the user name up to its first dot, dash, underscore or space, with a capital ("mark.d" is "Mark").
    public var firstName: String {
        let first = username.split(whereSeparator: { ".-_ @".contains($0) }).first.map(String.init) ?? username
        return first.prefix(1).uppercased() + first.dropFirst()
    }
}

/// The older getLyrics: one block of text found by artist and title.
public struct SubsonicLyrics: Codable, Sendable, Hashable {
    public var artist: String?
    public var title: String?
    public var value: String?
}

// MARK: Client

/// The server's answer to getTranscodeDecision (OpenSubsonic `transcoding` extension).
public struct SubsonicTranscodeDecision: Decodable, Sendable, Equatable {
    public struct Stream: Decodable, Sendable, Equatable {
        public var codec: String?
        public var audioSamplerate: Int?
        public var audioBitdepth: Int?
    }
    public var canDirectPlay: Bool?
    public var canTranscode: Bool?
    /// The ticket for getTranscodeStream. A signed token that runs out (two days on Navidrome 0.64).
    public var transcodeParams: String?
    public var transcodeStream: Stream?

    /// When the ticket runs out, from its `exp` (it is a JWT). Nil when it can't be read.
    public static func expiry(ofTicket ticket: String) -> Date? {
        let parts = ticket.split(separator: ".")
        guard parts.count >= 2 else { return nil }
        var payload = parts[1].replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        payload += String(repeating: "=", count: (4 - payload.count % 4) % 4)
        guard let data = Data(base64Encoded: payload),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let exp = object["exp"] as? Double else { return nil }
        return Date(timeIntervalSince1970: exp)
    }
}

public struct SubsonicClient: Sendable {
    public let config: SubsonicConfig
    private let session: URLSession
    /// Where requests go: the login address or a second one such as Tailscale. Shared by every copy of this client, so
    /// a switch counts for all of them. Nil: always the login address.
    public let route: ServerRoute?

    public init(config: SubsonicConfig, session: URLSession = .shared, route: ServerRoute? = nil) {
        self.config = config
        self.session = session
        self.route = route
    }

    /// A short wait for the pings that pick the address: away from home the home address often doesn't refuse but
    /// stays silent, and the usual wait is a minute.
    private static let probe: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 4
        configuration.timeoutIntervalForResource = 5
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: configuration)
    }()

    /// Where an address built on the login goes now (see `ServerRoute`). For what this Mac fetches itself: a speaker
    /// gets the login address, moved to its home address.
    public func reach(_ url: URL) -> URL { route?.reach(url) ?? url }

    /// Fetches an address of this server (a cover, say) the way the calls go, trying the other address when the first
    /// gives no answer. Other addresses are fetched as they are.
    public func data(from url: URL) async throws -> (Data, URLResponse) {
        try await send(URLRequest(url: url), changes: false)
    }

    /// Sends a request built on the login address to where requests go now. Without an answer it goes once to the other
    /// address, and requests keep going there when that one answers. A request that `changes` something goes again only
    /// when it surely never arrived, so a lost answer never adds a song twice.
    private func send(_ request: URLRequest, changes: Bool) async throws -> (Data, URLResponse) {
        guard let route, let asked = request.url, route.isServer(asked), route.away != nil else { return try await session.data(for: request) }
        let first = route.reach(asked)
        var attempt = request
        attempt.url = first
        // Not a minute of waiting at an address that stays silent when there is another to try.
        attempt.timeoutInterval = min(request.timeoutInterval, 15)
        do {
            return try await session.data(for: attempt)
        } catch {
            guard ServerRoute.noAnswer(error), !changes || ServerRoute.unsent(error),
                  let other = route.alternative(to: asked, after: first) else {
                // A request that may have arrived is not sent again, but the next one should find the server.
                if ServerRoute.noAnswer(error) { Task { await pickRoute() } }
                throw error
            }
            attempt.url = other
            guard let answer = try? await session.data(for: attempt) else { throw error }
            route.use(away: other != asked)
            return answer
        }
    }

    /// Picks where requests go: both addresses are asked at once, the login address wins when it answers, and the
    /// second one is taken as soon as it answers while the login hasn't. Returns once that is clear; a login address
    /// that answers later still takes over. When neither answers nothing changes.
    public func pickRoute() async {
        guard let route else { return }
        guard let away = route.away else { route.use(away: false); return }
        let login = route.login
        let client = self
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            let gate = PickGate(route: route, done: done)
            Task { gate.home(await client.answers(base: login)) }
            Task { gate.away(await client.answers(base: away)) }
        }
    }

    /// True when a Navidrome answers a ping at this base address, within a few seconds.
    func answers(base: String) async -> Bool {
        guard let start = URL(string: base) else { return false }
        var components = URLComponents(url: start.appendingPathComponent("rest/ping"), resolvingAgainstBaseURL: false)!
        components.queryItems = authItems()
        guard let url = components.url, let (data, _) = try? await Self.probe.data(from: url) else { return false }
        return (try? Self.decode(data, key: nil, as: Empty.self)) != nil
    }

    /// md5(password + salt), as the Subsonic API wants it. With a saved token (the app keeps no password) the same salt
    /// and token go along with every request, so a captured URL logs in as the user until the password changes.
    public static func token(password: String, salt: String) -> String {
        Insecure.MD5.hash(data: Data((password + salt).utf8)).map { String(format: "%02x", $0) }.joined()
    }

    func authItems(salt: String = UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(12).lowercased()) -> [URLQueryItem] {
        // With a saved token the same salt goes along every time; the server checks md5(password + salt) either way.
        let salt = config.savedAuth?.salt ?? salt
        let token = config.savedAuth?.token ?? Self.token(password: config.password, salt: salt)
        return [
            URLQueryItem(name: "u", value: config.user),
            URLQueryItem(name: "t", value: token),
            URLQueryItem(name: "s", value: salt),
            URLQueryItem(name: "v", value: config.version),
            URLQueryItem(name: "c", value: config.client),
            URLQueryItem(name: "f", value: "json"),
        ]
    }

    public func url(_ endpoint: String, _ params: [URLQueryItem] = []) -> URL {
        var components = URLComponents(url: config.server.appendingPathComponent("rest/\(endpoint)"), resolvingAgainstBaseURL: false)!
        components.queryItems = authItems() + params
        return components.url!
    }

    /// Calls an endpoint and decodes the part of the answer under `key` (for example `albumList2`).
    /// `changes`: the call changes something on the server and is not the same when it goes twice (see `send`).
    func get<T: Decodable>(_ endpoint: String, _ params: [URLQueryItem] = [], key: String?, as type: T.Type, changes: Bool = false) async throws -> T {
        let (data, response) = try await send(URLRequest(url: url(endpoint, params)), changes: changes)
        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) { throw SubsonicError.http(http.statusCode) }
        return try Self.decode(data, key: key, as: type)
    }

    static func decode<T: Decodable>(_ data: Data, key: String?, as type: T.Type) throws -> T {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let body = root["subsonic-response"] as? [String: Any] else { throw SubsonicError.badResponse }
        if (body["status"] as? String) != "ok" {
            let error = body["error"] as? [String: Any]
            throw SubsonicError.server(code: error?["code"] as? Int ?? 0, message: error?["message"] as? String ?? "Unknown error")
        }
        guard let key else {
            return try JSONDecoder().decode(T.self, from: Data("{}".utf8))
        }
        let part = body[key] ?? [String: Any]()
        let partData = try JSONSerialization.data(withJSONObject: part)
        return try JSONDecoder().decode(T.self, from: partData)
    }

    private struct Empty: Decodable {}
    private struct AlbumList: Decodable { var album: [SubsonicAlbum]? }
    private struct ArtistIndex: Decodable {
        struct Index: Decodable { var artist: [SubsonicArtist]? }
        var index: [Index]?
    }
    private struct PlaylistList: Decodable { var playlist: [SubsonicPlaylist]? }
    struct LyricsList: Decodable { var structuredLyrics: [SubsonicStructuredLyrics]? }

    public func ping() async throws {
        _ = try await get("ping", key: nil, as: Empty.self)
    }

    /// One page of albums. Navidrome allows up to 500 per page.
    public func albums(type: String = "alphabeticalByName", size: Int = 500, offset: Int = 0) async throws -> [SubsonicAlbum] {
        try await get("getAlbumList2", [.init(name: "type", value: type), .init(name: "size", value: "\(size)"), .init(name: "offset", value: "\(offset)")],
                      key: "albumList2", as: AlbumList.self).album ?? []
    }

    public func album(id: String) async throws -> SubsonicAlbum {
        try await get("getAlbum", [.init(name: "id", value: id)], key: "album", as: SubsonicAlbum.self)
    }

    public func artists() async throws -> [SubsonicArtist] {
        (try await get("getArtists", key: "artists", as: ArtistIndex.self).index ?? []).flatMap { $0.artist ?? [] }
    }

    /// Songs page by page. An empty query returns the whole library on Navidrome.
    public func search(_ query: String, songCount: Int = 500, songOffset: Int = 0, albumCount: Int = 0, artistCount: Int = 0) async throws -> SubsonicSearch {
        try await get("search3", [.init(name: "query", value: query), .init(name: "songCount", value: "\(songCount)"),
                                  .init(name: "songOffset", value: "\(songOffset)"), .init(name: "albumCount", value: "\(albumCount)"),
                                  .init(name: "artistCount", value: "\(artistCount)")],
                      key: "searchResult3", as: SubsonicSearch.self)
    }

    private struct ArtistInfo: Decodable { var similarArtist: [SubsonicArtist]? }

    /// The server's similar artists of an artist in the library, by name, most alike first (Navidrome asks Last.fm; only
    /// artists in the library). Only reads. Empty when the server knows none or has no such artist.
    public func similarArtists(name: String) async throws -> [String] {
        let found = try await search(name, songCount: 0, albumCount: 0, artistCount: 5).artist ?? []
        guard let id = found.first(where: { $0.name.caseInsensitiveCompare(name) == .orderedSame })?.id else { return [] }
        let info = try await get("getArtistInfo2", [.init(name: "id", value: id), .init(name: "count", value: "30"),
                                                   .init(name: "includeNotPresent", value: "false")],
                                 key: "artistInfo2", as: ArtistInfo.self)
        return (info.similarArtist ?? []).map(\.name).filter { !$0.isEmpty }
    }

    public func playlists() async throws -> [SubsonicPlaylist] {
        try await get("getPlaylists", key: "playlists", as: PlaylistList.self).playlist ?? []
    }

    public func playlist(id: String) async throws -> SubsonicPlaylist {
        try await get("getPlaylist", [.init(name: "id", value: id)], key: "playlist", as: SubsonicPlaylist.self)
    }

    public func starred() async throws -> SubsonicStarred {
        try await get("getStarred2", key: "starred2", as: SubsonicStarred.self)
    }

    public func star(songIDs: [String]) async throws {
        guard !songIDs.isEmpty else { return }
        _ = try await get("star", songIDs.map { .init(name: "id", value: $0) }, key: nil, as: Empty.self)
    }

    public func unstar(songIDs: [String]) async throws {
        guard !songIDs.isEmpty else { return }
        _ = try await get("unstar", songIDs.map { .init(name: "id", value: $0) }, key: nil, as: Empty.self)
    }

    /// Navidrome answers with the new playlist (Subsonic 1.14 and later); older servers answer with nothing.
    @discardableResult
    public func createPlaylist(name: String, songIDs: [String]) async throws -> SubsonicPlaylist? {
        let (data, response) = try await send(URLRequest(url: url("createPlaylist", [.init(name: "name", value: name)] + songIDs.map { .init(name: "songId", value: $0) })),
                                              changes: true)
        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) { throw SubsonicError.http(http.statusCode) }
        // A failed answer throws here; an answer without the playlist is no failure.
        _ = try Self.decode(data, key: nil, as: Empty.self)
        return try? Self.decode(data, key: "playlist", as: SubsonicPlaylist.self)
    }

    /// The comment and whether others see it, in one call.
    public func updatePlaylist(id: String, comment: String, isPublic: Bool) async throws {
        _ = try await get("updatePlaylist", [.init(name: "playlistId", value: id), .init(name: "comment", value: comment),
                                             .init(name: "public", value: isPublic ? "true" : "false")],
                          key: nil, as: Empty.self)
    }

    /// A new name and description (Spotify's Edit details), in one call.
    public func updatePlaylist(id: String, name: String, comment: String) async throws {
        _ = try await get("updatePlaylist", [.init(name: "playlistId", value: id), .init(name: "name", value: name),
                                             .init(name: "comment", value: comment)],
                          key: nil, as: Empty.self)
    }

    public func deletePlaylist(id: String) async throws {
        _ = try await get("deletePlaylist", [.init(name: "id", value: id)], key: nil, as: Empty.self, changes: true)
    }

    /// Replaces all songs of an existing playlist.
    public func replacePlaylist(id: String, songIDs: [String]) async throws {
        _ = try await get("createPlaylist", [.init(name: "playlistId", value: id)] + songIDs.map { .init(name: "songId", value: $0) },
                          key: nil, as: Empty.self)
    }

    public func setPlaylistComment(id: String, comment: String) async throws {
        _ = try await get("updatePlaylist", [.init(name: "playlistId", value: id), .init(name: "comment", value: comment)],
                          key: nil, as: Empty.self)
    }

    public func updatePlaylist(id: String, adding: [String] = [], removingIndexes: [Int] = []) async throws {
        _ = try await get("updatePlaylist", [.init(name: "playlistId", value: id)]
                          + adding.map { .init(name: "songIdToAdd", value: $0) }
                          + removingIndexes.map { .init(name: "songIndexToRemove", value: "\($0)") },
                          key: nil, as: Empty.self, changes: !adding.isEmpty || !removingIndexes.isEmpty)
    }

    /// `submission: false` is "now playing", `true` counts a play.
    public func scrobble(id: String, time: Date, submission: Bool) async throws {
        _ = try await get("scrobble", [.init(name: "id", value: id), .init(name: "time", value: "\(Int(time.timeIntervalSince1970 * 1000))"),
                                       .init(name: "submission", value: submission ? "true" : "false")],
                          key: nil, as: Empty.self, changes: submission)
    }

    /// OpenSubsonic playback report: shows what plays now on the server without counting a listen (ignoreScrobble).
    public func reportPlayback(id: String, positionMs: Int, state: String) async throws {
        _ = try await get("reportPlayback", [.init(name: "mediaId", value: id), .init(name: "mediaType", value: "song"),
                                             .init(name: "positionMs", value: "\(positionMs)"), .init(name: "state", value: state),
                                             .init(name: "playbackRate", value: "1.0"), .init(name: "ignoreScrobble", value: "true")],
                          key: nil, as: Empty.self)
    }

    /// Lyrics of a song by its id (OpenSubsonic). Only reads.
    public func lyrics(songID: String) async throws -> [SubsonicStructuredLyrics] {
        try await get("getLyricsBySongId", [.init(name: "id", value: songID)], key: "lyricsList", as: LyricsList.self).structuredLyrics ?? []
    }

    /// Lyrics found by artist and title, for servers without the call above. Only reads.
    public func lyrics(artist: String, title: String) async throws -> SubsonicLyrics {
        try await get("getLyrics", [.init(name: "artist", value: artist), .init(name: "title", value: title)], key: "lyrics", as: SubsonicLyrics.self)
    }

    /// Who is signed in, as the server knows the account. Only reads.
    public func account() async throws -> SubsonicUser {
        try await get("getUser", [.init(name: "username", value: config.user)], key: "user", as: SubsonicUser.self)
    }

    /// The account's picture (getAvatar). Navidrome sends the Gravatar of the account's email when its admin turned that on,
    /// otherwise a stand-in of its own.
    public func avatarURL() -> URL { url("getAvatar", [.init(name: "username", value: config.user)]) }

    public func streamURL(id: String) -> URL { url("stream", [.init(name: "id", value: id)]) }

    /// The OpenSubsonic extensions the server has, by name (such as `transcoding`). Only reads.
    public func openSubsonicExtensions() async throws -> [String] {
        struct Extension: Decodable { var name: String }
        return try await get("getOpenSubsonicExtensions", key: "openSubsonicExtensions", as: [Extension].self).map(\.name)
    }

    /// Asks the server how a player that can do what `clientInfo` says (OpenSubsonic ClientInfo, as JSON) should get a
    /// song: as it is, or converted. Only reads; the answer holds a ticket for `transcodeStreamURL`.
    public func transcodeDecision(id: String, clientInfo: Data) async throws -> SubsonicTranscodeDecision {
        var request = URLRequest(url: url("getTranscodeDecision", [.init(name: "mediaId", value: id), .init(name: "mediaType", value: "song")]))
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = clientInfo
        let (data, response) = try await send(request, changes: false)
        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) { throw SubsonicError.http(http.statusCode) }
        return try Self.decode(data, key: "transcodeDecision", as: SubsonicTranscodeDecision.self)
    }

    /// The converted stream that a `transcodeDecision` ticket stands for.
    public func transcodeStreamURL(id: String, ticket: String) -> URL {
        url("getTranscodeStream", [.init(name: "mediaId", value: id), .init(name: "mediaType", value: "song"),
                                   .init(name: "transcodeParams", value: ticket)])
    }

    public func coverArtURL(id: String, size: Int? = nil) -> URL {
        url("getCoverArt", [.init(name: "id", value: id)] + (size.map { [.init(name: "size", value: "\($0)")] } ?? []))
    }
}

/// The two pings of `pickRoute`, decided under one lock: the login address wins whenever it answers, the second address
/// only while the login hasn't, and the wait ends at the first answer or when both gave none.
private final class PickGate: @unchecked Sendable {
    private let lock = NSLock()
    private let route: ServerRoute
    private var done: CheckedContinuation<Void, Never>?
    private var homeAnswered = false
    private var heard = 0

    init(route: ServerRoute, done: CheckedContinuation<Void, Never>) {
        self.route = route
        self.done = done
    }

    func home(_ answered: Bool) {
        lock.withLock {
            heard += 1
            homeAnswered = answered
            if answered { route.use(away: false) }
            finish(if: answered)
        }
    }

    func away(_ answered: Bool) {
        lock.withLock {
            heard += 1
            if answered, !homeAnswered { route.use(away: true) }
            finish(if: answered)
        }
    }

    private func finish(if decided: Bool) {
        guard decided || heard == 2, let done else { return }
        self.done = nil
        done.resume()
    }
}
