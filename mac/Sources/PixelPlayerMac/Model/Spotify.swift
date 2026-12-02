import AppKit
import AuthenticationServices
import Observation
import PixelPlayerKit

/// Spotify in SpotCopy, still a beta (Mark, 2026-11-29): log in once, find songs that are not on the server in Search,
/// and play or queue them between your own. A Sonos speaker plays a Spotify song itself, through the Spotify account
/// linked in the Sonos app, exactly as the PixelPlayer mod on the phone does it: no Spotify Connect, so the speakers never
/// show up twice and nothing goes slower than the own Sonos link. On this Mac the Spotify app plays it in the background
/// (`SpotifyAppPlayer`), the only way Spotify allows another app to play its music.
@MainActor @Observable
final class SpotifyAccount {
    static let shared = SpotifyAccount()

    /// The beta switch in Settings, off until Mark turns it on.
    var enabled = UserDefaults.standard.bool(forKey: "spotify.enabled") {
        didSet {
            if !Debug.active { UserDefaults.standard.set(enabled, forKey: "spotify.enabled") }
            // The Spotify likes come and go from Liked Songs with the switch.
            guard ready else { return }
            Library.shared.mergeSpotifyLikes()
            if enabled { Task { await refreshLiked() } }
        }
    }
    /// The Client ID of Mark's own Spotify app: the one in this build when there is one, otherwise the one pasted in
    /// Settings (the same as on the phone). It never goes into the repository, which is public.
    var clientID = UserDefaults.standard.string(forKey: "spotify.clientID") ?? SpotifyAccount.builtInClientID {
        didSet {
            guard clientID != oldValue else { return }
            // A scripted run fills in a made-up one: never kept.
            if !Debug.active { UserDefaults.standard.set(clientID, forKey: "spotify.clientID") }
            logOut()
        }
    }
    private(set) var loggedIn = false
    private(set) var displayName: String?
    private(set) var loggingIn = false
    /// A short line in Settings when something went wrong, in Spotify's own words where it gave some.
    private(set) var problem: String?
    /// What each search found, by the search in lower case.
    private(set) var found: [String: [Song]] = [:]
    /// The songs liked on Spotify, newest first. Liked Songs shows them beside the own likes, a song that is in the
    /// library too only once, as the own copy (Mark, 2026-12-02). Kept on disk, so they show at once at the next start.
    private(set) var liked: [Song] = [] {
        didSet { if ready { Library.shared.mergeSpotifyLikes() } }
    }
    /// Set at the end of `init`. Before it the library is not told of changes: the library may itself be starting and
    /// asking for this account, and calling back into it then would hang the app at launch (an @Observable class runs
    /// its observers in its own initializer too).
    @ObservationIgnored private var ready = false
    @ObservationIgnored private var likedReadAt: Date?
    @ObservationIgnored private var readingLiked = false

    @ObservationIgnored private var tokens: SpotifyTokens?
    @ObservationIgnored private var searching: Set<String> = []
    @ObservationIgnored private var login: ASWebAuthenticationSession?
    @ObservationIgnored private let presenter = LoginPresenter()
    /// Every Spotify song seen, by id: the queue and the speakers find a song here, as the library has none of them.
    @ObservationIgnored private(set) var songs: [String: Song] = [:]

    static var builtInClientID: String {
        (Bundle.main.object(forInfoDictionaryKey: "SpotCopySpotifyClientID") as? String ?? "").trimmingCharacters(in: .whitespaces)
    }

    /// On, logged in, and Spotify songs may show up in Search.
    var isActive: Bool { enabled && loggedIn }

    private let env = ProcessInfo.processInfo.environment
    /// A scripted run never talks to Spotify: `PP_SPOTIFY_BASE` points both bases at a stub on 127.0.0.1, and
    /// `PP_SPOTIFY_SAMPLE` makes up a login and a few songs without any network.
    private var stubBase: URL? {
        guard Debug.active, let text = env["PP_SPOTIFY_BASE"], text.hasPrefix("http://127.0.0.1:") else { return nil }
        return URL(string: text)
    }
    private var sample: Bool { Debug.active && env["PP_SPOTIFY_SAMPLE"] != nil }
    private var accountsBase: URL { stubBase ?? URL(string: "https://accounts.spotify.com")! }
    private var apiBase: URL { stubBase ?? URL(string: "https://api.spotify.com")! }
    /// The login is kept in the app's settings, as the Navidrome login is: the keychain asks for the login password after
    /// every update of this app (see `ServerSettings`). A test build has settings of its own, so it never reads this one.
    private static let tokensKey = "spotify.tokens"

    private init() {
        if sample {
            enabled = true
            loggedIn = true
            displayName = "Mark"
            liked = Self.sampleLiked()
            ready = true
            return
        }
        if Debug.active, stubBase == nil { ready = true; return }
        if let data = UserDefaults.standard.data(forKey: Self.tokensKey), let saved = try? JSONDecoder().decode(SpotifyTokens.self, from: data) {
            tokens = saved
            loggedIn = true
            displayName = UserDefaults.standard.string(forKey: "spotify.name")
            if let data = try? Data(contentsOf: Self.likedURL), let kept = try? JSONDecoder().decode([Song].self, from: data) {
                for song in kept { songs[song.id] = song }
                liked = kept
            }
        }
        ready = true
    }

    /// Where the liked songs are kept between starts.
    private static var likedURL: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("PixelPlayer/spotify-liked.json")
    }

    // MARK: Liked songs

    /// Reads the songs liked on Spotify again, at most once in five minutes unless asked. A login from before the likes
    /// were asked for has no permission for them: then Settings says to log in again.
    func refreshLiked(force: Bool = false) async {
        guard isActive, !sample, !readingLiked else { return }
        if !force, let at = likedReadAt, Date().timeIntervalSince(at) < 300 { return }
        readingLiked = true
        defer { readingLiked = false }
        do {
            var all: [Song] = []
            // Up to 5000 songs, a hundred pages: far more than a hand-made list of likes.
            for page in 0..<100 {
                let answer = SpotifyWeb.savedTracks(from: try await get(SpotifyWeb.savedTracksURL(apiBase: apiBase, offset: page * 50)))
                all += answer.tracks.map { Self.song(from: $0.track, likedAt: $0.likedAt) }
                if !answer.more { break }
            }
            likedReadAt = Date()
            for song in all { songs[song.id] = song }
            if all.map(\.id) != liked.map(\.id) {
                liked = all
                if !Debug.active, let data = try? JSONEncoder().encode(all) {
                    try? FileManager.default.createDirectory(at: Self.likedURL.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try? data.write(to: Self.likedURL, options: .atomic)
                }
            }
            problem = nil
        } catch SpotifyError.refused(let status, _) where status == 401 || status == 403 {
            problem = "Log in again to show your Spotify likes."
        } catch {
            problem = Self.text(error)
        }
    }

    // MARK: Logging in

    /// Spotify's login page in a sheet of Safari, which knows the Spotify login already: mostly one click on Agree.
    func logIn() {
        let id = clientID.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !id.isEmpty else { problem = "Paste the Client ID first."; return }
        let verifier = SpotifyPKCE.randomText(64)
        let state = SpotifyPKCE.randomText(24)
        let url = SpotifyWeb.authorizeURL(accountsBase: accountsBase, clientID: id, challenge: SpotifyPKCE.challenge(for: verifier), state: state)
        problem = nil
        loggingIn = true
        let session = ASWebAuthenticationSession(url: url, callback: .customScheme(SpotifyWeb.callbackScheme)) { callback, error in
            Task { @MainActor in await SpotifyAccount.shared.finish(callback: callback, error: error, clientID: id, state: state, verifier: verifier) }
        }
        session.presentationContextProvider = presenter
        session.prefersEphemeralWebBrowserSession = false
        login = session
        if !session.start() {
            loggingIn = false
            problem = "Spotify's login page didn't open."
        }
    }

    private func finish(callback: URL?, error: Error?, clientID: String, state: String, verifier: String) async {
        defer { loggingIn = false; login = nil }
        if let error = error as? ASWebAuthenticationSessionError, error.code == .canceledLogin { return }
        guard let callback, let code = SpotifyWeb.code(from: callback, state: state) else {
            problem = "Spotify didn't log you in. Is \(SpotifyWeb.redirectURI) under Redirect URIs in your Spotify app?"
            return
        }
        do {
            let request = SpotifyWeb.tokenRequest(accountsBase: accountsBase, form: SpotifyWeb.codeForm(code: code, clientID: clientID, verifier: verifier))
            let (data, response) = try await URLSession.shared.data(for: request)
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            guard status == 200 else { throw SpotifyError.refused(status: status, reason: SpotifyWeb.reason(from: data, status: status)) }
            save(try SpotifyWeb.tokens(from: data))
            loggedIn = true
            enabled = true
            if let me = try? await get(apiBase.appendingPathComponent("v1/me")) {
                displayName = SpotifyWeb.displayName(from: me)
                UserDefaults.standard.set(displayName, forKey: "spotify.name")
            }
            await refreshLiked(force: true)
        } catch {
            problem = Self.text(error)
        }
    }

    func logOut() {
        tokens = nil
        loggedIn = false
        displayName = nil
        found = [:]
        liked = []
        likedReadAt = nil
        UserDefaults.standard.removeObject(forKey: "spotify.name")
        if !Debug.active { try? FileManager.default.removeItem(at: Self.likedURL) }
        if !Debug.active { UserDefaults.standard.removeObject(forKey: Self.tokensKey) }
    }

    private func save(_ new: SpotifyTokens) {
        tokens = new
        guard !Debug.active, let data = try? JSONEncoder().encode(new) else { return }
        UserDefaults.standard.set(data, forKey: Self.tokensKey)
    }

    /// A good access token, refreshed when it ran out. A refresh token lasts about half a year: after that, log in again.
    private func accessToken(forceRefresh: Bool = false) async throws -> String {
        guard let current = tokens else { throw SpotifyError.notLoggedIn }
        if !forceRefresh, current.isFresh() { return current.accessToken }
        let request = SpotifyWeb.tokenRequest(accountsBase: accountsBase, form: SpotifyWeb.refreshForm(refreshToken: current.refreshToken, clientID: clientID))
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard status == 200 else {
            if status == 400, String(data: data, encoding: .utf8)?.contains("invalid_grant") == true {
                logOut()
                problem = "Spotify logged you out. Log in again."
                throw SpotifyError.notLoggedIn
            }
            throw SpotifyError.refused(status: status, reason: SpotifyWeb.reason(from: data, status: status))
        }
        let fresh = try SpotifyWeb.tokens(from: data, keeping: current.refreshToken)
        save(fresh)
        return fresh.accessToken
    }

    private func get(_ url: URL) async throws -> Data {
        var token = try await accessToken()
        for attempt in 0..<2 {
            var request = URLRequest(url: url)
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            let (data, response) = try await URLSession.shared.data(for: request)
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            if status == 401, attempt == 0 {
                token = try await accessToken(forceRefresh: true)
                continue
            }
            guard status == 200 else { throw SpotifyError.refused(status: status, reason: SpotifyWeb.reason(from: data, status: status)) }
            return data
        }
        throw SpotifyError.notLoggedIn
    }

    private static func text(_ error: Error) -> String {
        switch error {
        case SpotifyError.notLoggedIn: "Not logged in to Spotify."
        case SpotifyError.refused(let status, let reason): status == 429 ? "Spotify asks to wait a moment (too many searches)." : "Spotify said no: \(reason)."
        default: "Spotify can't be reached."
        }
    }

    // MARK: Search

    /// Asks Spotify once per search (ten songs at most, all a development app may ask), after the typing stopped.
    func search(_ term: String) async {
        let key = Self.key(term)
        guard isActive, !key.isEmpty, found[key] == nil, !searching.contains(key) else { return }
        searching.insert(key)
        defer { searching.remove(key) }
        if sample {
            found[key] = Self.sampleSongs(for: term)
            for song in found[key] ?? [] { songs[song.id] = song }
            return
        }
        do {
            let tracks = SpotifyWeb.tracks(from: try await get(SpotifyWeb.searchURL(apiBase: apiBase, query: term)))
            let list = tracks.map { Self.song(from: $0) }
            for song in list { songs[song.id] = song }
            found[key] = list
            problem = nil
        } catch {
            problem = Self.text(error)
        }
    }

    /// The Spotify songs for a search, without the ones that are in the library already: those play from the server.
    func results(for term: String) -> [Song] {
        guard isActive, let list = found[Self.key(term)] else { return [] }
        let library = Library.shared
        return list.filter { song in
            let title = TextMatch.loose(song.title)
            return !library.songs.contains { TextMatch.loose($0.title) == title && TextMatch.contains($0.artist, song.album.artist) }
        }
    }

    /// A Spotify song from a queue kept from before: known again, so the speakers find it.
    func remember(_ song: Song) {
        if song.source.spotifyURI != nil, songs[song.id] == nil { songs[song.id] = song }
    }

    private static func key(_ term: String) -> String { term.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }

    static func song(from track: SpotifyTrack, likedAt: Date? = nil) -> Song {
        let album = Album(id: "spotify-album:" + track.albumID, title: track.album, artist: track.artists.first ?? "", year: track.year,
                          genre: "", coverURL: track.coverURL, tint: 0x1F1F1F)
        var song = Song(id: track.uri, title: track.title, album: album, seconds: track.durationMs / 1000,
                        artistName: track.artists.joined(separator: ", "))
        song.source.spotifyURI = track.uri
        // Liked Songs sorts and shows "Date added" by when it was liked, as Spotify does.
        if let likedAt {
            song.addedAt = likedAt.timeIntervalSince1970
            song.addedText = RelativeDateTimeFormatter().localizedString(for: likedAt, relativeTo: .now)
        }
        return song
    }

    /// The own copy of a Spotify song in the library, by the same rule as Search: the title alike and the artist in it.
    /// `index` holds the library by loose title, made once for a whole list.
    static func ownCopy(of song: Song, in index: [String: [Song]]) -> Song? {
        index[TextMatch.loose(song.title)]?.first { TextMatch.contains($0.artist, song.album.artist) }
    }

    /// Made up for scripted runs: two songs only on Spotify, and one that is in the sample library too (shown once).
    private static func sampleLiked() -> [Song] {
        var list = sampleSongs(for: "").prefix(2).map { $0 }
        let album = Album(id: "spotify-album:sampleblue", title: "Blue Hour Sessions", artist: "Odile Brandt Trio", year: 2024, genre: "", art: .tide)
        var twin = Song(id: "spotify:track:sampletwin000", title: "Blue Hour", album: album, seconds: 288, artistName: "Odile Brandt Trio")
        twin.source.spotifyURI = twin.id
        list.append(twin)
        for index in list.indices {
            list[index].addedAt = Date().addingTimeInterval(Double(-3600 * (index + 1))).timeIntervalSince1970
            list[index].addedText = "today"
        }
        return list
    }

    /// Made up for scripted runs, with drawn covers: no network.
    private static func sampleSongs(for term: String) -> [Song] {
        let made: [(String, String, String, ArtStyle, Int)] = [
            ("Northern Lights", "Ella Vos", "Lights", .aurora, 214),
            ("Coastline", "The Harbour Club", "Coastline", .tide, 187),
            ("Copper Sky", "Mira Lune", "Copper Sky", .copperMoon, 243),
        ]
        return made.enumerated().map { index, item in
            let album = Album(id: "spotify-album:sample\(index)", title: item.2, artist: item.1, year: 2025, genre: "", art: item.3)
            var song = Song(id: "spotify:track:sampletrack\(index)00", title: item.0, album: album, seconds: item.4, artistName: item.1)
            song.source.spotifyURI = "spotify:track:sampletrack\(index)00"
            return song
        }
    }
}

extension Song {
    /// A song from Spotify: it plays on Sonos or through the Spotify app, and never goes to Navidrome (no like, no playlist, no listen).
    var isSpotify: Bool { source.spotifyURI != nil }
}

/// Where the login sheet hangs: the main window.
private final class LoginPresenter: NSObject, ASWebAuthenticationPresentationContextProviding {
    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        MainActor.assumeIsolated { NSApp.keyWindow ?? NSApp.windows.first { $0.isVisible } ?? NSWindow() }
    }
}
