import Foundation
import CryptoKit

/// Spotify's Web API, as far as SpotCopy needs it: logging in and finding songs. The same as the phone's (SpotifyAuth and
/// SpotifyApi in the PixelPlayer mod): the Client ID of the app Mark made himself on developer.spotify.com, PKCE so there
/// is no secret in the app, and the redirect address that app already knows. The music itself never comes from here: a
/// Sonos speaker fetches a Spotify song with the account linked in the Sonos app.
public enum SpotifyWeb {
    /// The phone's redirect address, already under Redirect URIs in Mark's Spotify app, so the Mac needs no change there.
    public static let redirectURI = "pixelplaymod://spotify-callback"
    public static let callbackScheme = "pixelplaymod"
    public static let dashboard = URL(string: "https://developer.spotify.com/dashboard")!
    /// The most a search may ask for in development mode (February 2026).
    public static let searchLimit = 10

    /// Spotify's login page for this app. No scopes: searching needs none, so the page asks for as little as it can.
    public static func authorizeURL(accountsBase: URL, clientID: String, challenge: String, state: String) -> URL {
        var parts = URLComponents(url: accountsBase.appendingPathComponent("authorize"), resolvingAgainstBaseURL: false)!
        parts.queryItems = [
            URLQueryItem(name: "client_id", value: clientID),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "redirect_uri", value: redirectURI),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "code_challenge", value: challenge),
            URLQueryItem(name: "state", value: state),
            // Only reading the songs liked on Spotify, for Liked Songs; nothing on the account changes.
            URLQueryItem(name: "scope", value: likesScope),
        ]
        return parts.url!
    }

    /// The one permission asked: read the liked songs.
    public static let likesScope = "user-library-read"

    /// One page of the songs liked on Spotify, 50 at a time (the most Spotify gives), newest first.
    public static func savedTracksURL(apiBase: URL, offset: Int) -> URL {
        var parts = URLComponents(url: apiBase.appendingPathComponent("v1/me/tracks"), resolvingAgainstBaseURL: false)!
        parts.queryItems = [URLQueryItem(name: "limit", value: "50"), URLQueryItem(name: "offset", value: String(offset))]
        return parts.url!
    }

    /// The liked songs on a page with the moment each was liked, and whether another page follows.
    public static func savedTracks(from data: Data) -> (tracks: [(track: SpotifyTrack, likedAt: Date?)], more: Bool) {
        let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        let iso = ISO8601DateFormatter()
        let items = json?["items"] as? [[String: Any]] ?? []
        let tracks = items.compactMap { item -> (track: SpotifyTrack, likedAt: Date?)? in
            guard let raw = item["track"] as? [String: Any], let track = track(from: raw) else { return nil }
            return (track, (item["added_at"] as? String).flatMap { iso.date(from: $0) })
        }
        return (tracks, json?["next"] is String)
    }

    /// The code in Spotify's answer, after checking it belongs to the login that was started. Nil when it does not, or
    /// when the login was refused.
    public static func code(from callback: URL, state: String) -> String? {
        let items = URLComponents(url: callback, resolvingAgainstBaseURL: false)?.queryItems ?? []
        guard items.first(where: { $0.name == "state" })?.value == state else { return nil }
        return items.first(where: { $0.name == "code" })?.value.flatMap { $0.isEmpty ? nil : $0 }
    }

    public static func tokenRequest(accountsBase: URL, form: [(String, String)]) -> URLRequest {
        var request = URLRequest(url: accountsBase.appendingPathComponent("api/token"))
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        request.httpBody = form.map { "\($0.0)=\($0.1.addingPercentEncoding(withAllowedCharacters: allowed) ?? "")" }
            .joined(separator: "&").data(using: .utf8)
        return request
    }

    public static func codeForm(code: String, clientID: String, verifier: String) -> [(String, String)] {
        [("grant_type", "authorization_code"), ("code", code), ("redirect_uri", redirectURI), ("client_id", clientID), ("code_verifier", verifier)]
    }

    public static func refreshForm(refreshToken: String, clientID: String) -> [(String, String)] {
        [("grant_type", "refresh_token"), ("refresh_token", refreshToken), ("client_id", clientID)]
    }

    /// The tokens in an answer of `api/token`. Spotify does not always send a new refresh token; the old one stays good then.
    public static func tokens(from data: Data, now: Date = .now, keeping refresh: String? = nil) throws -> SpotifyTokens {
        let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
        guard let access = json["access_token"] as? String, !access.isEmpty else {
            throw SpotifyError.refused(status: 400, reason: json["error"] as? String ?? "no token")
        }
        let seconds = (json["expires_in"] as? NSNumber)?.doubleValue ?? 3600
        let newRefresh = (json["refresh_token"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        guard let refreshToken = newRefresh ?? refresh else { throw SpotifyError.refused(status: 400, reason: "no refresh token") }
        return SpotifyTokens(accessToken: access, refreshToken: refreshToken, expiresAt: now.addingTimeInterval(seconds))
    }

    public static func searchURL(apiBase: URL, query: String) -> URL {
        var parts = URLComponents(url: apiBase.appendingPathComponent("v1/search"), resolvingAgainstBaseURL: false)!
        // No market: with a user token Spotify uses the account's own country.
        parts.queryItems = [URLQueryItem(name: "q", value: query), URLQueryItem(name: "type", value: "track"),
                            URLQueryItem(name: "limit", value: "\(searchLimit)")]
        return parts.url!
    }

    /// The songs in a search answer, leaving out the ones Spotify says can't be played.
    public static func tracks(from data: Data) -> [SpotifyTrack] {
        let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        let items = (json?["tracks"] as? [String: Any])?["items"] as? [[String: Any]] ?? []
        return items.compactMap(track(from:))
    }

    /// One song of an answer, or nil when it can't be played or its id is not a Spotify id.
    static func track(from track: [String: Any]) -> SpotifyTrack? {
            guard let id = track["id"] as? String, isItemID(id), (track["is_playable"] as? Bool) ?? true else { return nil }
            let album = track["album"] as? [String: Any] ?? [:]
            let images = album["images"] as? [[String: Any]] ?? []
            // The biggest picture comes first; one of about 300 is plenty for a row and the player.
            let picture = images.min { abs(($0["width"] as? Int ?? 640) - 300) < abs(($1["width"] as? Int ?? 640) - 300) }
            let cover = (picture?["url"] as? String).flatMap(URL.init(string:)).flatMap { $0.scheme == "https" || $0.host == "127.0.0.1" ? $0 : nil }
            let artists = (track["artists"] as? [[String: Any]] ?? []).compactMap { $0["name"] as? String }.filter { !$0.isEmpty }
            let year = Int(((album["release_date"] as? String) ?? "").prefix(4)) ?? 0
            return SpotifyTrack(id: id, title: track["name"] as? String ?? "", artists: artists, album: album["name"] as? String ?? "",
                                albumID: album["id"] as? String ?? id, coverURL: cover, durationMs: (track["duration_ms"] as? Int) ?? 0, year: year)
    }

    /// The name on the account, for Settings.
    public static func displayName(from data: Data) -> String? {
        let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        return (json?["display_name"] as? String).flatMap { $0.isEmpty ? nil : $0 }
    }

    /// Spotify's own reason in an error answer, without any token or address in it.
    public static func reason(from data: Data, status: Int) -> String {
        let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        return ((json?["error"] as? [String: Any])?["message"] as? String) ?? (json?["error_description"] as? String) ?? "HTTP \(status)"
    }

    public static func isItemID(_ id: String) -> Bool {
        (10...40).contains(id.count) && id.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber) }
    }
}

public struct SpotifyTokens: Codable, Sendable, Equatable {
    public var accessToken: String
    public var refreshToken: String
    public var expiresAt: Date

    public init(accessToken: String, refreshToken: String, expiresAt: Date) {
        self.accessToken = accessToken
        self.refreshToken = refreshToken
        self.expiresAt = expiresAt
    }

    /// Refreshed a minute early, so a request never goes out with a token that runs out on the way.
    public func isFresh(at now: Date = .now) -> Bool { now < expiresAt.addingTimeInterval(-60) }
}

public struct SpotifyTrack: Sendable, Hashable {
    public let id: String
    public let title: String
    public let artists: [String]
    public let album: String
    public let albumID: String
    public let coverURL: URL?
    public let durationMs: Int
    public let year: Int

    public init(id: String, title: String, artists: [String], album: String, albumID: String, coverURL: URL?, durationMs: Int, year: Int) {
        self.id = id
        self.title = title
        self.artists = artists
        self.album = album
        self.albumID = albumID
        self.coverURL = coverURL
        self.durationMs = durationMs
        self.year = year
    }

    public var uri: String { "spotify:track:\(id)" }
}

public enum SpotifyError: Error, Equatable {
    case notLoggedIn
    /// Spotify said no, with its own reason. Holds no token or address, so it may be shown and logged.
    case refused(status: Int, reason: String)
}

/// PKCE (RFC 7636): a random verifier, and its SHA-256 in base64url without padding as the challenge.
public enum SpotifyPKCE {
    private static let characters = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

    public static func randomText(_ length: Int = 64) -> String {
        var generator = SystemRandomNumberGenerator()
        return String((0..<length).map { _ in characters[Int.random(in: 0..<characters.count, using: &generator)] })
    }

    public static func challenge(for verifier: String) -> String {
        Data(SHA256.hash(data: Data(verifier.utf8))).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
}
