import SwiftUI
import Observation
import Network
import PixelPlayerKit

enum LibraryStatus: Equatable {
    /// The made-up music of the design shots.
    case sample
    /// No server set up yet.
    case notConnected
    case loading(String)
    case ready
    case failed(String)
}

/// Where the Navidrome server is, and the token that logs in. The password itself is not kept: only a salt and the md5
/// token Navidrome checks, one per server and user, so a token never goes to a server or user it wasn't made for.
/// Not in the keychain: the app is signed with a certificate of its own, without a team, so the keychain takes every new
/// version for another app and asks for the login password after each update (seen on 2026-11-25).
struct ServerSettings: Equatable {
    var server: String
    var user: String

    static var saved: ServerSettings? {
        let defaults = UserDefaults.standard
        guard let server = defaults.string(forKey: "navidrome.server"), !server.isEmpty,
              let user = defaults.string(forKey: "navidrome.user"), !user.isEmpty else { return nil }
        return ServerSettings(server: server, user: user)
    }

    func save(password: String?) {
        let before = UserDefaults.standard.string(forKey: "navidrome.server")
        UserDefaults.standard.set(server, forKey: "navidrome.server")
        UserDefaults.standard.set(user, forKey: "navidrome.user")
        if let password, !password.isEmpty { store(.make(password: password)) }
        // A first cover address for Sonos, as PixelPlayer: the login itself when it is https (and not Tailscale). Only
        // when none was typed, so a field left empty on purpose stays empty.
        if UserDefaults.standard.object(forKey: "sonos.cover") == nil, let cover = SonosAddresses.suggestCoverAddress(login: server) {
            UserDefaults.standard.set(cover, forKey: "sonos.cover")
        }
        // From the home server over http to an https address: the speakers keep the home server. Only when no home
        // address was ever typed, so one cleared on purpose stays empty, as the cover address.
        if UserDefaults.standard.object(forKey: "sonos.home") == nil,
           let home = SonosAddresses.suggestHomeAddress(oldLogin: before, newLogin: server) {
            UserDefaults.standard.set(home, forKey: "sonos.home")
        }
    }

    /// The token kept for this server and user, never one made for another: typing another server or user next to a
    /// saved password asks for that password once.
    var savedAuth: SubsonicConfig.SavedAuth? { SavedLogins().auth(server: server, user: user) }

    private func store(_ auth: SubsonicConfig.SavedAuth) { SavedLogins().store(auth, server: server, user: user) }

    /// The login for the start of the app. Without a token for this server and user, Settings asks for the password; the
    /// keychain is never read, as that asks for the login password after an update.
    var config: SubsonicConfig? {
        guard let url = URL(string: server.hasPrefix("http") ? server : "http://\(server)"), let auth = savedAuth else { return nil }
        var config = SubsonicConfig(server: url, user: user, password: "")
        config.savedAuth = auth
        return config
    }
}

/// All music the app knows: the sample music for the design shots, or the Navidrome library.
@MainActor @Observable
final class Library {
    static let shared = Library()

    var status: LibraryStatus = .notConnected
    /// True while the music folder is being read; the first read of a large folder takes a while.
    var scanning = false
    var albums: [Album] = []
    var songs: [Song] = []
    var playlists: [Playlist] = []
    var likedIDs: Set<String> = []
    var mixes: [Mix] = []
    var week: [Int] = []
    var recentSearches: [String] = []
    var recentAlbums: [Album] = []
    /// Playlists, albums and artists for Your Library, made once per rebuild rather than on every draw of the sidebar.
    var collectionItems: [LibraryItem] = []
    /// Pinned items of Your Library, by route key, in the order they were pinned. Liked Songs until you unpin it, as on
    /// Spotify and in SpotCopy.
    var pinned: [String] = Store.defaults.stringArray(forKey: "library.pinned") ?? ["liked"] {
        didSet { Store.defaults.set(pinned, forKey: "library.pinned") }
    }

    func isPinned(_ route: Route) -> Bool { pinned.contains(route.key) }

    /// Songs in any playlist, for the green check in song rows.
    private(set) var playlistSongIDs: Set<String> = []

    func inPlaylist(_ song: Song) -> Bool { playlistSongIDs.contains(song.id) }

    /// Puts a song in a playlist on Navidrome or takes it out, then reads that playlist back. The listener's own action.
    func setInPlaylist(_ song: Song, playlistID: String, on: Bool) async {
        guard let client, let serverID = song.source.serverID,
              let index = serverPlaylists.firstIndex(where: { $0.id == playlistID }) else { return }
        do {
            if on {
                try await client.updatePlaylist(id: playlistID, adding: [serverID])
            } else {
                let positions = (serverPlaylists[index].entry ?? []).enumerated().filter { $0.element.id == serverID }.map(\.offset)
                guard !positions.isEmpty else { return }
                try await client.updatePlaylist(id: playlistID, removingIndexes: positions)
            }
            if let fresh = try? await client.playlist(id: playlistID) { serverPlaylists[index] = fresh }
            rebuild()
        } catch {
            status = .failed(error.localizedDescription)
        }
    }

    /// Several songs into a playlist at once (an album or a list from the right click in Your Library); songs that are
    /// only on this Mac or already in it are left out.
    func add(_ songs: [Song], toPlaylist playlistID: String) async {
        guard let client, let index = serverPlaylists.firstIndex(where: { $0.id == playlistID }) else { return }
        let inside = Set((serverPlaylists[index].entry ?? []).map(\.id))
        let ids = songs.compactMap(\.source.serverID).filter { !inside.contains($0) }
        guard !ids.isEmpty else { return }
        do {
            try await client.updatePlaylist(id: playlistID, adding: ids)
            if let fresh = try? await client.playlist(id: playlistID) { serverPlaylists[index] = fresh }
            rebuild()
        } catch {
            status = .failed(error.localizedDescription)
        }
    }

    /// A new, empty playlist on Navidrome, from the plus beside Your Library.
    func createPlaylist(named name: String) async {
        guard let client else { return }
        do {
            try await client.createPlaylist(name: name, songIDs: [])
            var lists: [SubsonicPlaylist] = []
            for list in try await client.playlists() { lists.append((try? await client.playlist(id: list.id)) ?? list) }
            serverPlaylists = lists
            rebuild()
        } catch {
            status = .failed(error.localizedDescription)
        }
    }

    /// A new playlist on Navidrome with this song in it.
    func createPlaylist(named name: String, with song: Song) async {
        guard let client, let serverID = song.source.serverID else { return }
        do {
            try await client.createPlaylist(name: name, songIDs: [serverID])
            var lists: [SubsonicPlaylist] = []
            for list in try await client.playlists() { lists.append((try? await client.playlist(id: list.id)) ?? list) }
            serverPlaylists = lists
            rebuild()
        } catch {
            status = .failed(error.localizedDescription)
        }
    }

    // MARK: Editing playlists (Mark, 2026-12-10: as SpotCopy on Android)

    /// Whether this account may change the playlist: its own, not someone else's public one.
    func canEdit(playlistID: String) -> Bool {
        guard client != nil, let list = serverPlaylists.first(where: { $0.id == playlistID }), list.readonly != true else { return false }
        guard let owner = list.owner, let me = account?.username ?? ServerSettings.saved?.user else { return true }
        return owner == me
    }

    /// A playlist's name and description, for Edit details.
    func details(ofPlaylist id: String) -> (name: String, comment: String)? {
        serverPlaylists.first { $0.id == id }.map { ($0.name, $0.comment ?? "") }
    }

    /// Edits wait for the one before, so a second drag starts from what the first one saved.
    @ObservationIgnored private var playlistWork: Task<Void, Never>?

    private func afterEarlierEdits(_ work: @escaping @MainActor () async -> Void) async {
        let previous = playlistWork
        let task = Task { @MainActor in
            await previous?.value
            await work()
        }
        playlistWork = task
        await task.value
    }

    private func keep(_ fresh: SubsonicPlaylist) {
        if let index = serverPlaylists.firstIndex(where: { $0.id == fresh.id }) { serverPlaylists[index] = fresh }
    }

    /// Takes the song at `place` out of the playlist: read fresh first, so it is the same song there, or its first place
    /// when it moved meanwhile; nothing when it is gone already.
    func removeFromPlaylist(_ song: Song, playlistID: String, place: Int?) async {
        await afterEarlierEdits { [self] in
            guard let client, let shown = serverPlaylists.first(where: { $0.id == playlistID }) else { return }
            let shownIDs = (shown.entry ?? []).map(\.id)
            // The server's id at that place; the row may show the copy on this Mac.
            guard let serverID = place.flatMap({ shownIDs.indices.contains($0) ? shownIDs[$0] : nil }) ?? song.source.serverID else { return }
            do {
                let fresh = try await client.playlist(id: playlistID)
                guard let at = PlaylistEdit.place(of: serverID, in: (fresh.entry ?? []).map(\.id), hint: place) else {
                    keep(fresh)
                    rebuild()
                    return
                }
                try await client.updatePlaylist(id: playlistID, removingIndexes: [at])
                keep((try? await client.playlist(id: playlistID)) ?? fresh)
                rebuild()
                PlayerModel.shared.notice = "Removed from \(fresh.name)"
            } catch {
                status = .failed(error.localizedDescription)
            }
        }
    }

    /// The song at `from` dragged to land before the song at `before` (nil: the end). Shown at once; saved only while the
    /// playlist on the server is still as it was shown, otherwise the server's order comes back with a line saying so, as
    /// on Android.
    func movePlaylistSong(playlistID: String, from: Int, before: Int?) async {
        await afterEarlierEdits { [self] in
            guard let client, let index = serverPlaylists.firstIndex(where: { $0.id == playlistID }) else { return }
            let shown = serverPlaylists[index].entry ?? []
            let moved = PlaylistEdit.move(shown, from: from, before: before)
            guard moved.map(\.id) != shown.map(\.id) else { return }
            serverPlaylists[index].entry = moved
            rebuild()
            do {
                let fresh = try await client.playlist(id: playlistID)
                guard (fresh.entry ?? []).map(\.id) == shown.map(\.id) else {
                    keep(fresh)
                    rebuild()
                    PlayerModel.shared.notice = "This playlist changed on Navidrome meanwhile. Try again."
                    return
                }
                try await client.replacePlaylist(id: playlistID, songIDs: moved.map(\.id))
            } catch {
                if let fresh = try? await client.playlist(id: playlistID) { keep(fresh); rebuild() }
                status = .failed(error.localizedDescription)
            }
        }
    }

    /// Spotify's Edit details: a new name and description.
    func editPlaylist(id: String, name: String, comment: String) async {
        await afterEarlierEdits { [self] in
            guard let client else { return }
            do {
                try await client.updatePlaylist(id: id, name: name, comment: comment)
                if let fresh = try? await client.playlist(id: id) { keep(fresh) }
                rebuild()
            } catch {
                status = .failed(error.localizedDescription)
            }
        }
    }

    /// Deletes the playlist on Navidrome, so it is gone in every app. Its page closes and its pin goes.
    func deletePlaylist(id: String) async {
        await afterEarlierEdits { [self] in
            guard let client else { return }
            do {
                try await client.deletePlaylist(id: id)
                let name = serverPlaylists.first { $0.id == id }?.name
                serverPlaylists.removeAll { $0.id == id }
                pinned.removeAll { $0 == Route.playlist(id).key }
                if PlayerModel.shared.route == .playlist(id) { PlayerModel.shared.go(.home) }
                rebuild()
                if let name { PlayerModel.shared.notice = "Deleted \(name)" }
            } catch {
                status = .failed(error.localizedDescription)
            }
        }
    }

    func togglePin(_ route: Route) {
        if let index = pinned.firstIndex(of: route.key) { pinned.remove(at: index) } else { pinned.append(route.key) }
    }
    private(set) var client: SubsonicClient?

    /// From launch until the first music is in, with a server set up: Your Library shows grey rows meanwhile, as Spotify's
    /// (Mark, 2026-12-13). Not once the server answered with nothing or failed.
    var arriving: Bool {
        guard client != nil, songs.isEmpty else { return false }
        switch status {
        case .notConnected, .loading: return true
        default: return false
        }
    }

    // MARK: A second address (Mark, 2026-12-12: "doe hetzelfde tailscale veld ook in de mac app", as SpotCopy 0.7.8)

    /// The server's second address, such as its Tailscale address, cleaned up; empty when none. Used when the login
    /// address can't be reached, such as away from home.
    private(set) var away: String = Store.defaults.string(forKey: Library.awayKey) ?? ""
    /// True while requests go to the second address, for the status line in Settings.
    private(set) var viaAway = false
    private static let awayKey = "navidrome.away"
    /// The address that worked last, so a start away from home goes there at once. Only kept when it is the second one.
    private static let viaKey = "navidrome.via"

    /// The route of a new login: to the second address at once when that is where requests went last time.
    private func route(for login: URL) -> ServerRoute {
        let route = ServerRoute(login: login, away: away, viaAway: !away.isEmpty && Store.defaults.string(forKey: Self.viaKey) == away)
        viaAway = route.viaAway
        let id = ObjectIdentifier(route)
        route.onChange = { via in
            Task { @MainActor in
                let library = Library.shared
                guard library.client?.route.map(ObjectIdentifier.init) == id else { return }
                library.viaAway = via
                Store.defaults.set(via ? library.away : "", forKey: Library.viaKey)
                SonosLog.write("navidrome: requests go to the \(via ? "second" : "login") address")
            }
        }
        return route
    }

    /// The second address from the field in Settings. Returns a line to show when it isn't an address.
    func changeAway(_ typed: String) -> String? {
        let login = client?.config.server.absoluteString ?? ServerSettings.saved?.server
        guard let clean = ServerRoute.awayAddress(typed, login: login) else { return "That isn't an address" }
        guard clean != away else { return nil }
        away = clean
        Store.defaults.set(clean, forKey: Self.awayKey)
        guard let client, let route = client.route else { return nil }
        route.away = clean.isEmpty ? nil : clean
        Task {
            await client.pickRoute()
            if case .failed = status { await reload() }
        }
        return nil
    }

    @ObservationIgnored private var network: NWPathMonitor?
    @ObservationIgnored private var networkSeen = false
    @ObservationIgnored private var networkPick: Task<Void, Never>?

    /// Another network, or Tailscale turned on or off: the address is picked again, and a library that failed to load
    /// tries again.
    private func watchNetwork() {
        guard network == nil else { return }
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { path in
            let up = path.status == .satisfied
            Task { @MainActor in Library.shared.networkChanged(up: up) }
        }
        monitor.start(queue: .global(qos: .utility))
        network = monitor
    }

    private func networkChanged(up: Bool) {
        // The first report is the network at the start, which the start itself handles.
        guard networkSeen else { networkSeen = true; return }
        guard up, let client, client.route?.away != nil else { return }
        networkPick?.cancel()
        networkPick = Task {
            try? await Task.sleep(for: .seconds(1.5))
            guard !Task.isCancelled else { return }
            await client.pickRoute()
            if case .failed = status { await reload() }
        }
    }

    /// What the server and the music folder gave, kept so the merged library can be rebuilt when either changes.
    private var serverAlbums: [SubsonicAlbum] = []
    private var serverSongs: [SubsonicSong] = []
    private var serverPlaylists: [SubsonicPlaylist] = []
    private var serverRecent: [SubsonicAlbum] = []
    private var localTracks: [LocalTrack] = []
    private var hiddenServer: [String: Song] = [:]
    /// Every server song, hidden copies included, as the matching rules see it.
    private(set) var serverKeys: [TrackKey] = []
    /// The merged library as the matching rules see it: local files without a server id, server rows with their own.
    private(set) var songKeys: [TrackKey] = []

    func hiddenServerSong(id: String) -> Song? { hiddenServer[id] }

    static func key(for song: SubsonicSong) -> TrackKey {
        TrackKey(id: song.id, title: song.title, artist: song.artist ?? "", album: song.album ?? "", durationMs: (song.duration ?? 0) * 1000,
                 serverID: song.id)
    }

    /// The own likes and the Spotify likes together: a song liked on Spotify that is in the library shows once, as the own
    /// copy, which plays on this Mac too; the rest come after, from Spotify.
    var liked: [Song] { songs.filter { likedIDs.contains($0.id) || spotifyLikedHere.contains($0.id) } + spotifyLikedOnly }
    /// Library songs liked on Spotify, and Spotify likes that are not in the library (see `mergeSpotifyLikes`).
    private(set) var spotifyLikedHere: Set<String> = []
    private(set) var spotifyLikedOnly: [Song] = []

    /// Puts the Spotify likes beside the own ones, when they or the library change.
    func mergeSpotifyLikes() {
        let spotify = SpotifyAccount.shared.isActive ? SpotifyAccount.shared.liked : []
        var index: [String: [Song]] = [:]
        if !spotify.isEmpty { for song in songs where !song.isSpotify { index[TextMatch.loose(song.title), default: []].append(song) } }
        var here = Set<String>()
        var only: [Song] = []
        for song in spotify {
            if let own = SpotifyAccount.ownCopy(of: song, in: index) { here.insert(own.id) } else { only.append(song) }
        }
        guard here != spotifyLikedHere || only.map(\.id) != spotifyLikedOnly.map(\.id) else { return }
        spotifyLikedHere = here
        spotifyLikedOnly = only
        collectionItems = LibraryItem.collections(of: self)
    }

    /// Your Mix of today: the one on Navidrome when another device made it today already, else our own (DailyMix).
    var yourMix: [Song] {
        if isSample { return Sample.songs }
        return (sharedMixIDs ?? mixIDs).compactMap(song(id:))
    }

    /// Today's mix made here, by song id.
    private(set) var mixIDs: [String] = []
    private var mixDay = 0
    /// Today's mix as it is on Navidrome, when it was made today (by this Mac or another device).
    private(set) var sharedMixIDs: [String]?
    /// A server song's local copy, for playlists that should play from this Mac.
    private var localByServerID: [String: String] = [:]
    /// Every song by its id, rebuilt with the library.
    private var songByID: [String: Song] = [:]

    private static var today: Int { Calendar.current.ordinality(of: .day, in: .era, for: .now) ?? 1 }
    static let mixName = MixTag.yourMixName

    // MARK: Mixes on Navidrome

    /// Whether Your Mix goes to Navidrome as a playlist, so every app shows the same one (MIXEN-NAVIDROME.md). Asked once,
    /// in the welcome; until then nothing is written. Off: nothing is written, but today's mix another app wrote is used.
    var saveMixes: Bool = Library.savedMixChoice.save {
        didSet { Store.defaults.set(saveMixes, forKey: "mixes.save") }
    }
    /// Whether the question was answered (Yes or Not now).
    var mixQuestionAsked: Bool = Library.savedMixChoice.asked {
        didSet { Store.defaults.set(mixQuestionAsked, forKey: "mixes.asked") }
    }

    /// The answer in the welcome or the switch in Settings. Yes writes today's mix at once.
    func answerMixQuestion(save: Bool) {
        mixQuestionAsked = true
        saveMixes = save
        guard save, !isSample else { return }
        // Picked again from the songs on Navidrome only, so the list here and on the server are the same.
        refreshDailyMix()
        rebuild()
        Task { await syncYourMix() }
    }

    /// A scripted run starts without an answer, unless it gives one: `PP_SAVE_MIXES=1` (Yes) or `0` (Not now).
    private static var savedMixChoice: (asked: Bool, save: Bool) {
        if Debug.active, let value = ProcessInfo.processInfo.environment["PP_SAVE_MIXES"] { return (true, value == "1") }
        return (Store.defaults.bool(forKey: "mixes.asked"), Store.defaults.bool(forKey: "mixes.save"))
    }

    /// What the last sync of the mixes did, for Settings › Developer.
    struct MixSyncReport: Codable, Equatable {
        var date: Date
        var text: String
        var failed = false
    }

    var lastMixSync: MixSyncReport? = Store.defaults.data(forKey: "mixes.lastSync").flatMap { try? JSONDecoder().decode(MixSyncReport.self, from: $0) } {
        didSet { Store.defaults.set(lastMixSync.flatMap { try? JSONEncoder().encode($0) }, forKey: "mixes.lastSync") }
    }

    private func report(_ text: String, failed: Bool = false) {
        lastMixSync = MixSyncReport(date: .now, text: text, failed: failed)
        SonosLog.write("mix sync: \(text)")
    }

    /// The songs of the mixes by mix id: today's Daily Mixes on Navidrome, made by PixelPlayer (one, `daily`) and SpotCopy
    /// (`daily:1` and on), only read; the Daily Mixes made here when the server has none for today; the genre mixes.
    private var serverMixSongs: [String: [Song]] = [:]

    // MARK: Song radio and the mixes made here

    /// The library as the recommendation rules see it (Recommend): every song with its album's artist, genres and year,
    /// plays and likes; your playlists; the server's similar artists. Made again when the library or those change.
    @ObservationIgnored private var tasteCache: Recommend.Library?

    var taste: Recommend.Library {
        if let tasteCache { return tasteCache }
        let made = Recommend.Library(
            songs: songs.filter { !$0.isSpotify }.map { song in
                Recommend.Song(key: song.id, artist: Self.radioArtist(of: song), album: song.album.id, genres: Recommend.tags(song.album.genre),
                               year: song.album.year > 0 ? song.album.year : nil, plays: song.playCount, liked: likedIDs.contains(song.id))
            },
            playlists: playlists.map { $0.songs.map(\.id) },
            similar: SimilarArtists.shared.known)
        tasteCache = made
        return made
    }

    /// Who a song is by for the radio and the mixes: its album's artist, as on Android.
    static func radioArtist(of song: Song) -> String {
        let artist = song.album.artist
        return artist.isEmpty || artist == "Unknown artist" ? song.artist : artist
    }

    /// Song and artist radios opened this session: the page by id, and its songs by id (kept as ids, so a reload of the
    /// library keeps the radio).
    private(set) var radios: [String: Mix] = [:]
    @ObservationIgnored private var radioIDs: [String: [String]] = [:]

    /// A mix by id: one of Mixes for you, a radio, or Your Mix (for its line in Recently played and its page).
    func mix(id: String) -> Mix? {
        if id == Self.yourMixID { return yourMixAsMix }
        return mixes.first { $0.id == id } ?? radios[id]
    }

    static let yourMixID = "your-mix"

    /// Your Mix as a mix: the same songs and covers as at the top of Home.
    var yourMixAsMix: Mix {
        var covers: [Album] = []
        for song in yourMix where !covers.contains(where: { $0.id == song.album.id }) && covers.count < 4 { covers.append(song.album) }
        return Mix(id: Self.yourMixID, title: "Your Mix", subtitle: "Made for \(Owner.firstName)", symbol: "sparkles", tone: .blue, covers: covers)
    }

    /// The mixes a song can be played from, for Recently played: Your Mix, Mixes for you and the radios.
    var historyMixes: [Mix] { [yourMixAsMix] + mixes + radios.values.sorted { $0.id < $1.id } }

    /// Go to song radio: the song first, then songs of its artist and of artists alike it, never artists that aren't
    /// (Mark, 2026-12-02: no Bruce Springsteen in a Kakkmaddafakka radio). The server's similar artists are asked first.
    func openRadio(song: Song) async {
        await openRadio(code: "songradio:" + song.id, artist: Self.radioArtist(of: song), seedSong: song.id, title: song.title + " Radio")
    }

    /// Go to artist radio, from the artist's page.
    func openRadio(artist: String) async {
        await openRadio(code: "radio:" + artist, artist: artist, seedSong: nil, title: artist + " Radio")
    }

    private func openRadio(code: String, artist: String, seedSong: String?, title: String) async {
        if await SimilarArtists.shared.want([artist]) { tasteCache = nil }
        let keys = Recommend.radio(taste, seedArtist: artist, seedSong: seedSong, size: 50, seed: Recommend.seed(code))
        let found = keys.compactMap(song(id:))
        guard !found.isEmpty else { return }
        // No colon or slash in the id: script steps and stored routes split on them.
        let id = "radio-" + String(Recommend.seed(code), radix: 36)
        var others: [String] = []
        for song in found where Recommend.norm(song.artist) != Recommend.norm(artist) && !others.contains(song.artist) && others.count < 3 {
            others.append(song.artist)
        }
        var albums: [Album] = []
        for song in found where !albums.contains(where: { $0.id == song.album.id }) && albums.count < 4 { albums.append(song.album) }
        // As Spotify writes a radio: "With A, B and C".
        let with = others.isEmpty ? "" : "With " + (others.count == 1 ? others[0] : others.dropLast().joined(separator: ", ") + " and " + others.last!)
        radios[id] = Mix(id: id, title: title, subtitle: with, symbol: "dot.radiowaves.left.and.right", tone: .blue, covers: albums)
        radioIDs[id] = keys
        PlayerModel.shared.go(.mix(id))
    }

    /// Autoplay's songs: like the list that played (`seeds`), none of what played lately (`recent`), a new draw each time.
    func autoplay(seeds: [String], recent: Set<String>, size: Int = 25) -> [Song] {
        let draw = Recommend.seed(seeds.prefix(4).joined(separator: "|") + "@" + String(Int(Date().timeIntervalSince1970)))
        return Recommend.autoplay(taste, seeds: seeds, recent: recent, size: size, seed: draw).compactMap(song(id:))
    }

    /// Up to four Daily Mixes made here, when Navidrome has none of today: groups of artists alike each other, the ones you
    /// play most leading, 50 songs each, spread, a new draw every day.
    private func localDailyMixes() -> [Mix] {
        let library = taste
        var plays: [String: Int] = [:], count: [String: Int] = [:]
        for song in library.songs {
            plays[Recommend.norm(song.artist), default: 0] += song.plays
            count[Recommend.norm(song.artist), default: 0] += 1
        }
        let order = library.byArtist.keys.sorted { a, b in
            (plays[a] ?? 0, count[a] ?? 0) != (plays[b] ?? 0, count[b] ?? 0) ? (plays[a] ?? 0, count[a] ?? 0) > (plays[b] ?? 0, count[b] ?? 0) : a < b
        }
        let groups = Recommend.groups(library, artistsByPlays: order, count: 4)
        return groups.enumerated().compactMap { index, artists in
            let number = index + 1
            let keys = Recommend.mix(library, artists: artists, size: 50, seed: UInt64(Self.today) &* 31 &+ UInt64(number))
            let found = keys.compactMap(song(id:))
            guard !found.isEmpty else { return nil }
            let id = "daily-mix-\(number)"
            serverMixSongs[id] = found
            // The cover of the first artist, as SpotCopy's.
            let lead = found.first { Recommend.norm(Self.radioArtist(of: $0)) == Recommend.norm(artists[0]) }?.album ?? found[0].album
            var covers = [lead]
            for song in found where !covers.contains(where: { $0.id == song.album.id }) && covers.count < 4 { covers.append(song.album) }
            return Mix(id: id, title: "Daily Mix \(number)", subtitle: artists.prefix(3).joined(separator: ", ") + (artists.count > 3 ? " and more" : ""),
                       symbol: "music.note", tone: .blue, covers: covers, pair: (number - 1) % 6 + 1)
        }
    }

    /// The server's similar artists for the artists you play most, then the Daily Mixes made here again with them.
    private func learnSimilarArtists() async {
        let library = taste
        var plays: [String: Int] = [:]
        for song in library.songs { plays[song.artist, default: 0] += song.plays }
        let most = plays.filter { $0.value > 0 }.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.prefix(20).map(\.key)
        guard await SimilarArtists.shared.want(most) else { return }
        tasteCache = nil
        rebuild()
    }

    /// Makes today's mix from the library: likes, plays and dates. Again only on a new day or a new library. While the mix
    /// goes to Navidrome only songs with a copy there are picked, so the list here and the one on the server are the same.
    func refreshDailyMix() {
        let pool = client != nil && saveMixes && songs.contains(where: { $0.source.serverID != nil })
            ? songs.filter { $0.source.serverID != nil } : songs
        let candidates = pool.map { song in
            MixCandidate(id: song.id, artist: song.artist, liked: likedIDs.contains(song.id), playCount: song.playCount,
                         lastPlayed: song.lastPlayed, added: song.addedAt, album: song.album.id)
        }
        mixIDs = DailyMix.pick(candidates, day: Self.today, now: Date.now.timeIntervalSince1970)
        mixDay = Self.today
    }

    /// A new day while the app was open: a new mix, the playlists read again (for today's Daily Mixes), and the shared one.
    func checkNewDay() async {
        guard !isSample, !songs.isEmpty, mixDay != Self.today else { return }
        refreshDailyMix()
        sharedMixIDs = nil
        if let client, let lists = try? await Self.playlistsWithSongs(client) {
            serverPlaylists = lists
            rebuild()
        }
        await syncYourMix()
    }

    /// Settings › Developer: today's mix made again here, and written over today's on Navidrome when saving is on.
    func remakeMixes() async {
        guard !isSample else { return }
        refreshDailyMix()
        sharedMixIDs = nil
        rebuild()
        if client == nil { report("Made Your Mix again on this Mac"); return }
        if let client, let lists = try? await Self.playlistsWithSongs(client) {
            serverPlaylists = lists
            rebuild()
        }
        await syncYourMix(force: true)
    }

    /// Every playlist with its songs.
    private static func playlistsWithSongs(_ client: SubsonicClient) async throws -> [SubsonicPlaylist] {
        var lists: [SubsonicPlaylist] = []
        for list in try await client.playlists() { lists.append((try? await client.playlist(id: list.id)) ?? list) }
        return lists
    }

    /// The same Your Mix on every device. The first app of the day writes it to Navidrome, the others take that one over.
    /// Only a playlist with the mark of Your Mix (or the old comment of this Mac) is ever changed or removed, and only one
    /// of this account. With saving off nothing on the server changes. `force` writes again over today's.
    func syncYourMix(force: Bool = false) async {
        guard let client, !isSample else { return }
        let user = client.config.user
        let today = MixTag(kind: "your", date: MixTag.day())
        // Another app (or this Mac) made it today already: that one it is.
        if !force, let kept = MixCopies.plan(for: today, in: serverPlaylists.map(\.mixInfo), user: user).keep, kept.tag == today,
           let entries = serverPlaylists.first(where: { $0.id == kept.id })?.entry, !entries.isEmpty {
            sharedMixIDs = entries.map { localByServerID[$0.id] ?? $0.id }
            if !saveMixes { report("Took today's Your Mix from Navidrome (\(entries.count) songs)"); return }
        } else if !saveMixes {
            report(mixQuestionAsked ? "Saving is off, so Your Mix stays on this Mac" : "Not asked yet, so Your Mix stays on this Mac")
            return
        }
        var seen = Set<String>()
        let ids = mixIDs.compactMap { song(id: $0)?.source.serverID }.filter { seen.insert($0).inserted }
        do {
            // Read again right before writing: another app may have written it a moment ago.
            let fresh = try await client.playlists()
            let plan = MixCopies.plan(for: today, in: fresh.map(\.mixInfo), user: user)
            // Two with the same mark: the oldest stays.
            for extra in plan.remove { try await client.deletePlaylist(id: extra.id) }
            var outcome: String
            if !force, let kept = plan.keep, kept.tag == today {
                if plan.remove.isEmpty {
                    // Nothing changed on the server: only this list is read again.
                    let list = try await client.playlist(id: kept.id)
                    if let index = serverPlaylists.firstIndex(where: { $0.id == kept.id }) { serverPlaylists[index] = list } else { serverPlaylists.append(list) }
                    sharedMixIDs = (list.entry ?? []).map { localByServerID[$0.id] ?? $0.id }
                    rebuild()
                    report("Took today's Your Mix from Navidrome (\(list.entry?.count ?? 0) songs)")
                    return
                }
                outcome = "Took today's Your Mix from Navidrome"
            } else if ids.count < 5 {
                report("Too few songs on Navidrome for Your Mix (\(ids.count))")
                return
            } else if let kept = plan.keep {
                try await client.replacePlaylist(id: kept.id, songIDs: ids)
                try await client.updatePlaylist(id: kept.id, comment: today.comment, isPublic: false)
                outcome = "Wrote Your Mix to Navidrome (\(ids.count) songs)"
            } else {
                let made = try await client.createPlaylist(name: Self.mixName, songIDs: ids)
                guard let id = made?.id else { throw SubsonicError.badResponse }
                try await client.updatePlaylist(id: id, comment: today.comment, isPublic: false)
                outcome = "Made Your Mix on Navidrome (\(ids.count) songs)"
            }
            if !plan.remove.isEmpty { outcome += ", removed \(plan.remove.count) twin" + (plan.remove.count == 1 ? "" : "s") }
            var lists = try await Self.playlistsWithSongs(client)
            // Another app made one at the same moment: again the oldest stays, and its songs are the mix.
            let after = MixCopies.plan(for: today, in: lists.map(\.mixInfo), user: user)
            for extra in after.remove {
                try await client.deletePlaylist(id: extra.id)
                lists.removeAll { $0.id == extra.id }
            }
            serverPlaylists = lists
            if let kept = after.keep, let entries = lists.first(where: { $0.id == kept.id })?.entry {
                sharedMixIDs = entries.map { localByServerID[$0.id] ?? $0.id }
            }
            rebuild()
            saveServerCache(account: client.config.server.absoluteString + "|" + client.config.user)
            report(outcome)
        } catch {
            report("Your Mix: \(error.localizedDescription)", failed: true)
        }
    }

    var yourMixSummary: String {
        if isSample { return "Blue Hour, Night Signal, Orbit and 18 more" }
        let mix = yourMix
        guard !mix.isEmpty else { return "Play something to get your mix going" }
        let names = mix.prefix(3).map(\.title).joined(separator: ", ")
        return mix.count > 3 ? "\(names) and \(mix.count - 3) more" : names
    }

    /// "12 songs, 1 hr 4 min", as Spotify writes it.
    static func summary(_ songs: [Song]) -> String {
        songs.isEmpty ? songCount(0) : "\(songCount(songs.count)), \(duration(songs.reduce(0) { $0 + $1.seconds }))"
    }

    /// "1 hr 4 min", or "38 min 12 sec" under an hour, as on Spotify's list pages.
    static func duration(_ seconds: Int) -> String {
        let hours = seconds / 3600, minutes = (seconds % 3600) / 60
        return hours > 0 ? "\(hours) hr \(minutes) min" : "\(minutes) min \(seconds % 60) sec"
    }
    var isSample: Bool { status == .sample }
    /// True once there is music to show.
    var hasMusic: Bool { !songs.isEmpty }
    /// True at launch with a saved login, until the server's list from last time has been read from disk: the window
    /// then shows nothing for that moment instead of "Connect your music" (Mark saw it at every launch, 2026-11-29).
    private(set) var starting = ServerSettings.saved != nil && !Debug.active
    /// How many songs the server gave, for the status line in Settings.
    var serverSongCount: Int { serverSongs.count }

    /// An album by position that is always there, for places that show a few covers.
    func album(at index: Int) -> Album {
        albums.isEmpty ? Sample.albums[index % Sample.albums.count] : albums[index % albums.count]
    }

    func song(id: String) -> Song? { songByID[id] ?? songs.first { $0.id == id } ?? SpotifyAccount.shared.songs[id] }

    /// The id the library shows for a song: itself, or the copy on this Mac of a server song; nil when it is gone.
    func shownID(for id: String) -> String? {
        if songByID[id] != nil || SpotifyAccount.shared.songs[id] != nil { return id }
        if let local = localByServerID[id], songByID[local] != nil { return local }
        return nil
    }

    /// The library's own, newest copy of a song: a song kept from before the server's list came in (the queue restored at
    /// launch) then knows its server copy. A server song that now plays from a local copy becomes that copy.
    func fresh(_ song: Song) -> Song {
        songByID[song.id] ?? localByServerID[song.id].flatMap { songByID[$0] } ?? song
    }

    init() {
        let env = ProcessInfo.processInfo.environment
        if Debug.active, let server = env["PP_LIVE_SERVER"], let url = URL(string: server) {
            // A scripted run against a fake server: the login comes from the run, not the saved settings.
            // PP_LIVE_AWAY: a second address for the same server, as the Tailscale address in Settings.
            if let second = env["PP_LIVE_AWAY"] { away = second; Store.defaults.set(second, forKey: Self.awayKey) }
            client = SubsonicClient(config: SubsonicConfig(server: url, user: env["PP_LIVE_USER"] ?? "test", password: env["PP_LIVE_PASSWORD"] ?? "test"),
                                    route: route(for: url))
            watchNetwork()
            FavoritesSync.shared.use(account: "\(server)|test")
            // PP_LIBRARY_DELAY=<seconds>: the music comes in that much later, to see Your Library while it waits.
            let delay = Double(env["PP_LIBRARY_DELAY"] ?? "") ?? 0
            Task {
                if delay > 0 { try? await Task.sleep(for: .seconds(delay)) }
                await loadServerCache(account: "\(server)|test"); await scanLocal(); await reload()
            }
        } else if Debug.active, env["PP_MUSIC_FOLDER"] != nil {
            // A scripted run against a music folder and no server: the live app as it is with only local files.
            Task { await scanLocal() }
        } else if Debug.active || env["PP_TRY"] != nil {
            // PP_TRY=1: the made-up music to click through by hand, with the pointer working as usual (a scripted run
            // turns hovering off).
            loadSample()
        } else if let settings = ServerSettings.saved, let config = settings.config {
            client = SubsonicClient(config: config, route: route(for: config.server))
            watchNetwork()
            FavoritesSync.shared.use(account: "\(settings.server)|\(settings.user)")
            Task { await loadServerCache(account: "\(settings.server)|\(settings.user)"); await scanLocal(); await reload() }
        } else if !Debug.active {
            Task { await scanLocal() }
        }
    }

    /// Reads the music folder on this Mac and merges it with the server library.
    func scanLocal() async {
        guard !isSample, let folder = MusicFolder.path else { return }
        // A scripted run keeps its own cache, so it never replaces the one of the real app.
        let cache = Debug.directory?.appendingPathComponent("local-library.json")
            ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("PixelPlayer/local-library.json")
        scanning = true
        defer { scanning = false }
        localTracks = await LocalScanner(cacheURL: cache).scan(root: URL(fileURLWithPath: folder))
        rebuild()
        if status == .notConnected, hasMusic { status = .ready }
    }

    func loadSample() {
        albums = Sample.albums
        songs = Sample.songs
        playlists = Sample.playlists
        likedIDs = Set(Sample.liked.map(\.id))
        mixes = Sample.mixes
        week = Sample.week
        recentSearches = Sample.recentSearches
        collectionItems = LibraryItem.collections(of: self)
        mergeSpotifyLikes()
        recentAlbums = Sample.albums
        // A scripted run can check a big library: PP_SAMPLE_MANY=<folder of numbered folders, each with a cover.jpg> adds an
        // album of ten songs for each, with that picture as its cover, as covers from the server or the files are loaded.
        if let folder = ProcessInfo.processInfo.environment["PP_SAMPLE_MANY"] {
            let names = ((try? FileManager.default.contentsOfDirectory(atPath: folder)) ?? []).compactMap(Int.init).sorted()
            let genres = ["Indie", "Jazz", "Electronic", "Folk", "Pop"]
            for n in names {
                let album = Album(id: "many-\(n)", title: "Album \(n)", artist: "Artist \(n % 60)", year: 1990 + n % 35, genre: genres[n % genres.count],
                                  localCover: URL(fileURLWithPath: "\(folder)/\(n)/track.mp3"), tint: UInt32(0x204060 + n * 997 % 0x9F9F9F))
                albums.append(album)
                songs += (0..<10).map { t in
                    Song(id: "many-\(n)-\(t)", title: "Song \(n).\(t + 1)", album: album, seconds: 150 + (n * 7 + t * 13) % 150, track: t + 1,
                         addedAt: Date.now.timeIntervalSince1970 - Double(n * 10 + t) * 3600)
                }
            }
        }
        // A scripted run can show an account: PP_ACCOUNT=<user name>.
        account = ProcessInfo.processInfo.environment["PP_ACCOUNT"].map { SubsonicUser(username: $0) }
        status = .sample
    }

    /// The account signed in on the server, and its photo when it has a real one. Likes, playlists and plays belong to it,
    /// so everyone with their own account keeps their own.
    var account: SubsonicUser?
    var avatar: NSImage?

    func loadAccount() async {
        guard let client else { account = nil; avatar = nil; return }
        account = (try? await client.account()) ?? SubsonicUser(username: client.config.user)
        avatar = await Self.photo(from: client.reach(client.avatarURL()))
    }

    /// Only a real photo. Navidrome sends a stand-in of its own unless its admin turned on Gravatar; then it sends the
    /// Gravatar of the account's email, asked again here with d=404 so an email without one gives no picture rather than
    /// Gravatar's logo.
    nonisolated static func photo(from url: URL) async -> NSImage? {
        guard let (_, response) = try? await URLSession.shared.data(for: URLRequest(url: url, timeoutInterval: 8)),
              let final = response.url, final.host?.contains("gravatar") == true,
              var parts = URLComponents(url: final, resolvingAgainstBaseURL: false) else { return nil }
        parts.queryItems = (parts.queryItems ?? []).filter { $0.name != "d" } + [URLQueryItem(name: "d", value: "404")]
        guard let gravatar = parts.url, let (data, answer) = try? await URLSession.shared.data(from: gravatar),
              (answer as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return NSImage(data: data)
    }

    /// Tries the server and, when it answers, keeps the settings and loads the library.
    func connect(_ settings: ServerSettings, password: String) async {
        guard let url = URL(string: settings.server.hasPrefix("http") ? settings.server : "http://\(settings.server)") else {
            status = .failed("That is not a server address.")
            return
        }
        // An empty password reconnects with the token kept for this server and user; another server or user never gets it.
        var config = SubsonicConfig(server: url, user: settings.user, password: password)
        if password.isEmpty {
            guard let auth = settings.savedAuth else { status = .failed("Type the password for this server."); return }
            config.savedAuth = auth
        }
        let candidate = SubsonicClient(config: config, route: route(for: url))
        status = .loading("Connecting")
        do {
            // Away from home the second address answers for the server.
            await candidate.pickRoute()
            try await candidate.ping()
            settings.save(password: password)
            SonosOutput.shared.addressesChanged()
            FavoritesSync.shared.use(account: "\(settings.server)|\(settings.user)")
            client = candidate
            viaAway = candidate.route?.viaAway ?? false
            Store.defaults.set(viaAway ? away : "", forKey: Self.viaKey)
            watchNetwork()
            await reload()
        } catch {
            status = .failed(error.localizedDescription)
        }
    }

    /// Reads the whole library from the server. Only reads: nothing on the server changes here.
    func reload() async {
        guard let client else { status = .notConnected; return }
        // Home or away: the address that answers, before the library is read.
        if client.route?.away != nil { await client.pickRoute() }
        Task { await loadAccount() }
        status = .loading("Loading your library")
        let started = Date()
        do {
            var serverAlbums: [SubsonicAlbum] = []
            while true {
                let page = try await client.albums(size: 500, offset: serverAlbums.count)
                serverAlbums += page
                if page.count < 500 { break }
            }
            // Album by album, as the Android app does: that works on every Navidrome, where a search with an empty query
            // returns nothing on some versions. Six at a time.
            var serverSongs: [SubsonicSong] = []
            var failedAlbums = 0
            await withTaskGroup(of: [SubsonicSong]?.self) { group in
                var albums = serverAlbums.makeIterator()
                for _ in 0..<6 {
                    guard let album = albums.next() else { break }
                    group.addTask { try? await client.album(id: album.id).song ?? [] }
                }
                for await songs in group {
                    if let songs { serverSongs += songs } else { failedAlbums += 1 }
                    if let album = albums.next() { group.addTask { try? await client.album(id: album.id).song ?? [] } }
                }
            }
            // A server that answered for too few albums gives a partial library; the one we have stays.
            if failedAlbums * 10 > serverAlbums.count { status = .failed("The server did not answer for every album."); return }
            if serverSongs.isEmpty {
                // No albums: the old way, page by page, stopping when a page repeats.
                var seen = Set<String>()
                while true {
                    let page = try await client.search("", songCount: 500, songOffset: serverSongs.count).song ?? []
                    let fresh = page.filter { seen.insert($0.id).inserted }
                    serverSongs += fresh
                    if page.count < 500 || fresh.isEmpty { break }
                }
            }
            let starred = try await client.starred()
            var lists: [SubsonicPlaylist] = []
            for list in try await client.playlists() {
                lists.append((try? await client.playlist(id: list.id)) ?? list)
            }
            let recent = (try? await client.albums(type: "recent", size: 20)) ?? []
            // Never replace a library with a partial or empty answer.
            guard !serverSongs.isEmpty else { status = hasMusic ? .ready : .failed("The server has no songs."); return }
            self.serverAlbums = serverAlbums
            self.serverSongs = serverSongs
            self.serverPlaylists = lists
            self.serverRecent = recent
            _ = starred
            rebuild()
            status = .ready
            SonosLog.write(String(format: "library ready: %d server songs in %.1f s", serverSongs.count, Date().timeIntervalSince(started)))
            reloadRetries = 0
            saveServerCache(account: client.config.server.absoluteString + "|" + client.config.user)
            await FavoritesSync.shared.sync()
            refreshDailyMix()
            await syncYourMix()
            // Only reads: the server's similar artists for the radio and the Daily Mixes made here.
            Task { await learnSimilarArtists() }
            await ScrobbleQueue.shared.send()
        } catch {
            status = .failed(error.localizedDescription)
            SonosLog.write("library failed: \(error.localizedDescription)")
            // Right after a launch or an update macOS can report the network as offline for a moment (Mark's Mac,
            // 2026-11-26): the library then stayed without the server all session. Try again a few times.
            if Self.isTransient(error), reloadRetries < Self.retryDelays.count {
                let delay = Self.retryDelays[reloadRetries]
                reloadRetries += 1
                Task {
                    try? await Task.sleep(for: .seconds(delay))
                    if case .failed = status { await reload() }
                }
            }
        }
    }

    private var reloadRetries = 0
    private static let retryDelays: [Double] = [2, 5, 15, 30, 60]

    /// A network that is away for a moment, not a wrong password or a server that says no.
    private static func isTransient(_ error: Error) -> Bool {
        let error = error as NSError
        guard error.domain == NSURLErrorDomain else { return false }
        return [NSURLErrorNotConnectedToInternet, NSURLErrorNetworkConnectionLost, NSURLErrorTimedOut, NSURLErrorCannotConnectToHost,
                NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed, NSURLErrorInternationalRoamingOff, NSURLErrorDataNotAllowed].contains(error.code)
    }

    // MARK: The server's list on disk

    /// The server's albums, songs and playlists from the last load, as the Android app keeps them in its database: read at
    /// launch, before the local files, so every song knows its server copy from the first second instead of after the
    /// whole library has been fetched again (Mark, 2026-11-26: the Sonos skipped through the queue right after a launch).
    private struct ServerCache: Codable {
        var account: String
        var albums: [SubsonicAlbum]
        var songs: [SubsonicSong]
        var playlists: [SubsonicPlaylist]
        var recent: [SubsonicAlbum]
    }

    private static var serverCacheURL: URL {
        Debug.directory?.appendingPathComponent("server-library.json")
            ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("PixelPlayer/server-library.json")
    }

    /// Settings › Developer: whether the server's list is on disk, and taking it away. The library in use stays; the next
    /// launch reads everything from Navidrome again.
    var serverCacheExists: Bool { FileManager.default.fileExists(atPath: Self.serverCacheURL.path) }

    func clearServerCache() {
        try? FileManager.default.removeItem(at: Self.serverCacheURL)
    }

    /// Only for the same server and account; read off the main thread.
    private func loadServerCache(account: String) async {
        defer { starting = false }
        guard serverSongs.isEmpty else { return }
        let url = Self.serverCacheURL
        let cache = await Task.detached { () -> ServerCache? in
            guard let data = try? Data(contentsOf: url) else { return nil }
            return try? JSONDecoder().decode(ServerCache.self, from: data)
        }.value
        guard let cache, Self.sameAccount(cache.account, account), serverSongs.isEmpty else { return }
        serverAlbums = cache.albums
        serverSongs = cache.songs
        serverPlaylists = cache.playlists
        serverRecent = cache.recent
        // The library is there at once, not only after the music folder was read or the server answered.
        rebuild()
        if status == .notConnected || status == .loading("Loading your library") || status == .loading("Connecting") { status = .ready }
        SonosLog.write("library from disk: \(cache.songs.count) server songs")
    }

    private func saveServerCache(account: String) {
        let cache = ServerCache(account: account, albums: serverAlbums, songs: serverSongs, playlists: serverPlaylists, recent: serverRecent)
        let url = Self.serverCacheURL
        Task.detached(priority: .utility) {
            guard let data = try? JSONEncoder().encode(cache) else { return }
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: url, options: .atomic)
        }
    }

    /// The saved login and the one in use name the same account, with or without http:// and a trailing slash.
    private static func sameAccount(_ a: String, _ b: String) -> Bool {
        func plain(_ text: String) -> String {
            text.lowercased().replacingOccurrences(of: "https://", with: "").replacingOccurrences(of: "http://", with: "")
                .replacingOccurrences(of: "/|", with: "|")
        }
        return plain(a) == plain(b)
    }

    /// Builds the one library: local files first, each knowing its server twin, and the server songs that have no local copy.
    private func rebuild() {
        let tints: [UInt32] = [0x23408F, 0x5B2A86, 0x14594F, 0x8C3A1E, 0x2B5C8F, 0x0F7C80, 0x4A2C7A]
        // The same colour for an album at every launch: Swift's hashValue changes per launch, so it is counted here (FNV-1a).
        func tint(_ id: String) -> UInt32 {
            var hash: UInt64 = 0xcbf29ce484222325
            for byte in id.utf8 { hash = (hash ^ UInt64(byte)) &* 0x100000001b3 }
            return tints[Int(hash % UInt64(tints.count))]
        }
        // Each album's first song (by disc and track) with a cover of its own on the server.
        var firstSongs: [String: SubsonicSong] = [:]
        for song in serverSongs {
            guard let albumID = song.albumId, song.coverArt != nil else { continue }
            if let first = firstSongs[albumID], (first.discNumber ?? 1, first.track ?? .max) <= (song.discNumber ?? 1, song.track ?? .max) { continue }
            firstSongs[albumID] = song
        }
        serverKeys = serverSongs.map(Library.key(for:))
        let index = FavoriteIndex(server: serverKeys)
        // A music file on this Mac for each server album that has one there: the cover inside it comes first, before
        // the server's (Mark, 2026-12-05).
        let serverSongByID = Dictionary(serverSongs.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var localFiles: [String: URL] = [:]
        for track in localTracks {
            let key = TrackKey(id: "local:" + track.relativePath, title: track.title, artist: track.artist, album: track.album,
                               durationMs: track.durationMs)
            guard let twin = index.serverID(for: key), let albumID = serverSongByID[twin]?.albumId, localFiles[albumID] == nil else { continue }
            localFiles[albumID] = URL(fileURLWithPath: track.path)
        }
        func makeAlbum(_ album: SubsonicAlbum) -> Album {
            let cover = album.coverArt ?? album.id
            let songCover = firstSongs[album.id]?.coverArt
            return Album(id: album.id, title: album.name, artist: album.artist ?? "Unknown artist", year: album.year ?? 0, genre: album.genre ?? "",
                         coverArtID: cover, songCoverID: songCover == cover ? nil : songCover, localCover: localFiles[album.id], tint: tint(album.id))
        }
        let albumByID = Dictionary(serverAlbums.map { ($0.id, makeAlbum($0)) }, uniquingKeysWith: { first, _ in first })
        let relative = RelativeDateTimeFormatter()
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        func makeSong(_ song: SubsonicSong) -> Song {
            let album = song.albumId.flatMap { albumByID[$0] }
                ?? Album(id: song.albumId ?? "none", title: song.album ?? "", artist: song.artist ?? "", year: song.year ?? 0,
                         genre: song.genre ?? "", coverArtID: song.coverArt)
            let created = song.created.flatMap { iso.date(from: $0) ?? ISO8601DateFormatter().date(from: $0) }
            return Song(id: song.id, title: song.title, album: album, seconds: song.duration ?? 0, artistName: song.artist, track: song.track,
                        source: SongSource(serverID: song.id, serverPath: song.path, suffix: song.suffix, bitRate: song.bitRate,
                                           sampleRate: song.samplingRate),
                        addedText: created.map { relative.localizedString(for: $0, relativeTo: .now) } ?? "", addedAt: created?.timeIntervalSince1970,
                        playCount: song.playCount ?? 0,
                        lastPlayed: song.played.flatMap { iso.date(from: $0) ?? ISO8601DateFormatter().date(from: $0) }?.timeIntervalSince1970)
        }
        let server = serverSongs.map(makeSong)
        let serverByID = Dictionary(server.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })

        // Local files: albums by album name and artist, borrowing the server's album (and cover) when it is the same one.
        var localAlbums: [String: Album] = [:]
        var locals: [Song] = []
        for track in localTracks {
            let key = TrackKey(id: "local:" + track.relativePath, title: track.title, artist: track.artist, album: track.album,
                               durationMs: track.durationMs)
            let twin = index.serverID(for: key)
            let albumKey = TextMatch.fold((track.albumArtist ?? track.artist) + "|" + track.album)
            let album = localAlbums[albumKey] ?? twin.flatMap { serverByID[$0]?.album }
                ?? Album(id: "local-album:" + albumKey, title: track.album.isEmpty ? "Unknown album" : track.album,
                         artist: track.albumArtist ?? track.artist, year: track.year ?? 0, genre: track.genre ?? "",
                         localCover: URL(fileURLWithPath: track.path), tint: tint(albumKey))
            localAlbums[albumKey] = album
            locals.append(Song(id: key.id, title: track.title, album: album, seconds: track.durationMs / 1000,
                               artistName: track.artist.isEmpty ? nil : track.artist, track: track.track,
                               source: SongSource(localURL: URL(fileURLWithPath: track.path), serverID: twin,
                                                  serverPath: twin.flatMap { serverByID[$0]?.source.serverPath }, suffix: track.suffix,
                                                  sampleRate: twin.flatMap { serverByID[$0]?.source.sampleRate }),
                               // When the file came onto this Mac, as far as the file tells.
                               addedText: track.modified > 0 ? relative.localizedString(for: Date(timeIntervalSince1970: track.modified), relativeTo: .now) : "",
                               addedAt: track.modified > 0 ? track.modified : nil,
                               playCount: twin.flatMap { serverByID[$0]?.playCount } ?? 0,
                               lastPlayed: twin.flatMap { serverByID[$0]?.lastPlayed }))
        }
        let localKeys = locals.map { TrackKey(id: $0.id, title: $0.title, artist: $0.artist, album: $0.album.title, durationMs: $0.seconds * 1000) }
        let hidden = LocalFirst.hiddenServerIDs(locals: localKeys, server: serverKeys)
        hiddenServer = Dictionary(server.filter { hidden.contains($0.id) }.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let visibleServer = server.filter { !hidden.contains($0.id) }
        songs = locals + visibleServer
        songByID = Dictionary(songs.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        songKeys = localKeys + visibleServer.map { TrackKey(id: $0.id, title: $0.title, artist: $0.artist, album: $0.album.title,
                                                            durationMs: $0.seconds * 1000, serverID: $0.id) }
        // A server song with a local copy plays from the copy, also inside a playlist.
        let localForServer = Dictionary(locals.compactMap { song in song.source.serverID.map { ($0, song) } }, uniquingKeysWith: { first, _ in first })
        localByServerID = localForServer.mapValues(\.id)
        func preferLocal(_ song: Song) -> Song { localForServer[song.id] ?? song }
        // The server's albums and the local ones, plus any album a song points at that neither list has, so an album page
        // always finds its album instead of falling back to another one.
        var known = serverAlbums.map(makeAlbum) + localAlbums.values.filter { $0.id.hasPrefix("local-album:") }.sorted { $0.title < $1.title }
        var ids = Set(known.map(\.id))
        for song in songs where ids.insert(song.album.id).inserted { known.append(song.album) }
        albums = known
        // Mixes are no playlists of the listener's: not in Your Library, not in Add to playlist. Today's Daily Mixes of
        // this account go to Mixes for you on Home, the oldest of each when there are two.
        playlists = serverPlaylists.filter { !MixTag.isMix(comment: $0.comment, name: $0.name) }.map { list in
            Playlist(id: list.id, title: list.name, songs: (list.entry ?? []).map { preferLocal(serverByID[$0.id] ?? makeSong($0)) })
        }
        let day = MixTag.day()
        let infos = serverPlaylists.map(\.mixInfo)
        let dailyTags = Set(infos.compactMap(\.tag).filter { $0.kind == "daily" && $0.date == day })
        let dailies = dailyTags.compactMap { MixCopies.copies(of: $0, in: infos, user: client?.config.user ?? "").first { $0.tag?.date == day } }
            // PixelPlayer's Daily Mix first, then Daily Mix 1, 2, ...
            .sorted { (Int($0.tag?.key ?? "") ?? 0, $0.name) < (Int($1.tag?.key ?? "") ?? 0, $1.name) }
        serverMixSongs = [:]
        tasteCache = nil
        let dailyMixes: [Mix] = dailies.compactMap { info in
            guard let list = serverPlaylists.first(where: { $0.id == info.id }), let entries = list.entry, !entries.isEmpty else { return nil }
            let songs = entries.map { preferLocal(serverByID[$0.id] ?? makeSong($0)) }
            // No colon in the id: script steps and stored routes split on it.
            let id = "server-mix-\(list.id)"
            serverMixSongs[id] = songs
            var artists: [String] = []
            for song in songs where !artists.contains(song.artist) && artists.count < 3 { artists.append(song.artist) }
            // Colours as SpotCopy's covers: Daily Mix N gets pair N, PixelPlayer's one Daily Mix pair 6.
            let number = Int(info.tag?.key ?? "") ?? 6
            return Mix(id: id, title: list.name, subtitle: artists.joined(separator: ", ") + (Set(songs.map(\.artist)).count > 3 ? " and more" : ""),
                       symbol: "music.note", tone: .blue, covers: Array(songs.map(\.album).prefix(4)), pair: (number - 1) % 6 + 1)
        }
        likedIDs = FavoritesSync.shared.storedLikes
        recentAlbums = serverRecent.map { albumByID[$0.id] ?? makeAlbum($0) }
        if recentAlbums.isEmpty { recentAlbums = Array(albums.prefix(12)) }
        // Genre mixes from the genres with the most songs, local copies first.
        let genres = Dictionary(grouping: songs.filter { !$0.album.genre.isEmpty }, by: { $0.album.genre })
            .sorted { $0.value.count > $1.value.count }.prefix(5)
        let tones: [Tone] = [.pink, .blue, .green, .amber, .teal]
        // Navidrome's Daily Mixes of today when there are any (the first app of the day made them), else our own.
        let made = dailyMixes.isEmpty && !isSample ? localDailyMixes() : []
        mixes = dailyMixes + made + genres.enumerated().map { index, entry in
            let covers = Array(Set(entry.value.map(\.album))).prefix(4)
            let id = "genre-\(entry.key)"
            // Spread like every list: the same artist not within three songs, one album not within five.
            serverMixSongs[id] = Recommend.spread(entry.value, artist: \.artist, album: \.album.id)
            return Mix(id: id, title: entry.key, subtitle: "Genre mix", symbol: "music.note", tone: tones[index % tones.count],
                       covers: Array(covers))
        }
        week = []
        if mixIDs.isEmpty || mixDay != Self.today { refreshDailyMix() }
        playlistSongIDs = Set(playlists.flatMap { $0.songs.map(\.id) })
        collectionItems = LibraryItem.collections(of: self)
        mergeSpotifyLikes()
        PlayerModel.shared.restoreIfEmpty()
        PlayerModel.shared.refreshFromLibrary()
    }

    /// The songs behind a place in the library, in the order its page shows them first.
    func songs(for route: Route) -> [Song] {
        switch route {
        case .songs: return TrackOrder.title.sorted(songs, fields: \.orderFields)
        case .liked: return liked
        case .playlist(let id): return playlists.first { $0.id == id }?.songs ?? []
        case .album(let id): return songs.filter { $0.album.id == id }.sorted { ($0.track ?? 0) < ($1.track ?? 0) }
        case .artist(let name): return TrackOrder.album.sorted(songs.filter { $0.artist == name || $0.album.artist == name }, fields: \.orderFields)
        case .genre(let name): return TrackOrder.artist.sorted(songs.filter { $0.album.genre == name }, fields: \.orderFields)
        case .mix(let id): return mix(id: id).map { songs(for: $0) } ?? []
        case .chords: return ChordsModel.shared.songsWithChords
        case .home, .search, .shelf: return []
        }
    }

    /// The songs of a mix: a genre mix plays that genre, a sample mix the albums on its cover.
    func songs(for mix: Mix) -> [Song] {
        if mix.id == Self.yourMixID { return yourMix }
        if let songs = serverMixSongs[mix.id] { return songs }
        if let ids = radioIDs[mix.id] { return ids.compactMap(song(id:)) }
        if mix.id.hasPrefix("genre-") { return songs.filter { "genre-" + $0.album.genre == mix.id } }
        let albums = Set(mix.covers.map(\.id))
        return songs.filter { albums.contains($0.album.id) }
    }

    /// The cover image address for an album from the server.
    func coverURL(for album: Album, size: Int = 600) -> URL? {
        guard let id = album.coverArtID else { return nil }
        return coverURL(id: id, size: size)
    }

    /// The address of a cover on the server by its id (an album's al-… or a song's mf-…).
    func coverURL(id: String, size: Int = 600) -> URL? {
        client?.coverArtURL(id: id, size: size)
    }
}

/// Shuffles the same way all day, so Your Mix does not change every time the page is opened.
struct SeededGenerator: RandomNumberGenerator {
    var state: UInt64
    init(seed: UInt64) { state = seed &+ 0x9E3779B97F4A7C15 }
    mutating func next() -> UInt64 {
        state &+= 0x9E3779B97F4A7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
        z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
        return z ^ (z >> 31)
    }
}
