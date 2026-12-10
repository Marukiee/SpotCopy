import SwiftUI
import AppKit
import Observation
import PixelPlayerKit

/// Where the window is. The sidebar is the library, as in Spotify: every playlist, album and artist
/// is a place of its own, with Home and search above them.
enum Route: Hashable {
    case home, search, songs, liked
    /// Playlists and albums by id; an artist by name, which is what both the server and local files share.
    case playlist(String), album(String), artist(String)
    /// All songs of one genre, from Browse.
    case genre(String)
    /// One of the Mixes for you, by id.
    case mix(String)
    /// Everything on one shelf, from its Show all: `mixes`, `recent`, `more-album:<id>`, `more-artist:<name>`, `albums:<search>`.
    case shelf(String)
    /// Songs with chords: every song of the library with a sheet in the chords folder.
    case chords

    /// A stable text form, the same one `init?(script:)` reads: for pins and anything else that is stored.
    var key: String {
        switch self {
        case .home: "home"
        case .search: "search"
        case .songs: "songs"
        case .liked: "liked"
        case .playlist(let id): "playlist:\(id)"
        case .album(let id): "album:\(id)"
        case .artist(let name): "artist:\(name)"
        case .genre(let name): "genre:\(name)"
        case .mix(let id): "mix:\(id)"
        case .shelf(let key): "shelf:\(key)"
        case .chords: "chords"
        }
    }

    /// From a script step such as `page:album:2`.
    init?(script: String) {
        let parts = script.split(separator: ":").map(String.init)
        let id = parts.count > 1 ? parts[1] : nil
        switch parts.first ?? "" {
        case "home": self = .home
        case "search": self = .search
        case "songs": self = .songs
        case "liked": self = .liked
        case "playlist": guard let id else { return nil }; self = .playlist(id)
        case "album": guard let id else { return nil }; self = .album(id)
        case "artist": guard let id else { return nil }; self = .artist(id)
        case "genre": guard let id else { return nil }; self = .genre(id)
        case "mix": guard let id else { return nil }; self = .mix(id)
        case "shelf": guard id != nil else { return nil }; self = .shelf(parts.dropFirst().joined(separator: ":"))
        case "chords": self = .chords
        default: return nil
        }
    }
}

/// What the library in the sidebar shows.
enum LibraryFilter: String, CaseIterable, Identifiable {
    case all, playlists, albums, artists
    var id: String { rawValue }
    var title: String {
        switch self {
        case .all: "All"
        case .playlists: "Playlists"
        case .albums: "Albums"
        case .artists: "Artists"
        }
    }
}

enum RepeatMode: String {
    case off, all, one
}

enum SettingsTab: String, CaseIterable, Identifiable, Hashable {
    case general, sources, playback, chords, appearance, developer
    var id: String { rawValue }
}

/// The state of the prototype. Nothing plays: the clock only moves the position so the bar is alive.
@MainActor @Observable
final class PlayerModel {
    static let shared = PlayerModel()

    var route: Route = .home {
        didSet {
            // Every move to another page goes on the back list, as in a browser; a new page clears forward.
            guard route != oldValue, !walkingHistory else { return }
            backStack.append(oldValue)
            if backStack.count > 100 { backStack.removeFirst() }
            forwardStack.removeAll()
        }
    }
    /// The pages before and after this one, for the back and forward buttons.
    private(set) var backStack: [Route] = []
    private(set) var forwardStack: [Route] = []
    @ObservationIgnored private var walkingHistory = false

    var canGoBack: Bool { !backStack.isEmpty || !searchText.isEmpty || fullPlayer }
    var canGoForward: Bool { !forwardStack.isEmpty }

    /// Back as in a browser: first out of search results or the lyrics, then to the page before.
    func goBack() {
        if fullPlayer { setFullPlayer(false); return }
        if !searchText.isEmpty { searchText = ""; return }
        guard let previous = backStack.popLast() else { return }
        forwardStack.append(route)
        walk(to: previous)
    }

    func goForward() {
        guard let next = forwardStack.popLast() else { return }
        backStack.append(route)
        walk(to: next)
    }

    private func walk(to page: Route) {
        walkingHistory = true
        searchText = ""
        fullPlayer = false
        route = page
        walkingHistory = false
    }
    var filter: LibraryFilter = .all
    var current: Song = Library.shared.isSample ? Sample.nowPlaying : (Library.shared.songs.first ?? Song.nothing) {
        didSet { if current.id != oldValue.id { autoplayLater() } }
    }
    var isPlaying = Library.shared.isSample
    /// Where the song is, in seconds. The sample music starts in the middle of a song, as in the design shots.
    var position: Double = Library.shared.isSample ? 104 : 0
    /// The songs in Liked Songs. The heart in the player follows the song that plays.
    var likedIDs: Set<String> {
        get { Library.shared.likedIDs }
        set { Library.shared.likedIDs = newValue }
    }
    var liked: Bool {
        get { likedIDs.contains(current.id) }
        set { setLiked(current, newValue) }
    }

    /// A like here: stored, and sent to the server through the two-way sync.
    func setLiked(_ song: Song, _ on: Bool) {
        // A Spotify song never goes to Navidrome, nor a song a taken-over speaker plays.
        guard !song.isSpotify, !song.isFromSpeaker else { return }
        if on { likedIDs.insert(song.id) } else { likedIDs.remove(song.id) }
        if !Library.shared.isSample { FavoritesSync.shared.localChange(songID: song.id, liked: on) }
    }
    var fullScreen = false
    /// The welcome at first launch (not in scripted runs, which open it with a script step).
    var showOnboarding = PlayerModel.firstWelcome || PlayerModel.onlyMixQuestion
    var onboardingStep = 0
    /// Someone who went through the welcome before the mixes question existed gets only that question, once, with an account.
    var onboardingOnlyMixes = PlayerModel.onlyMixQuestion

    private static var firstWelcome: Bool {
        !Library.shared.isSample && !Debug.active && !UserDefaults.standard.bool(forKey: "onboarding.done")
    }

    private static var onlyMixQuestion: Bool {
        !Library.shared.isSample && !Debug.active && UserDefaults.standard.bool(forKey: "onboarding.done")
            && !Library.shared.mixQuestionAsked && ServerSettings.saved != nil
    }
    /// The song whose details are shown in a sheet.
    var infoSong: Song?
    /// A short line at the bottom of the window for a few seconds, as Spotify's toasts.
    var notice: String?
    /// A Spotify song was picked on this Mac, which can't play it: the speaker chosen next starts it at once.
    @ObservationIgnored var playOnSpeaker = false
    /// Shuffle as in Spotify and in SpotCopy (Media3's shuffle mode): on, what comes after the current song plays in a mixed
    /// order; off, it goes back to the list's own order. A list started while it is on plays mixed from the start.
    var shuffle = false {
        didSet {
            guard shuffle != oldValue, !applyingShuffle else { return }
            if shuffle {
                unshuffled = upNext
                upNext = mixed(upNext)
            } else if let original = unshuffled {
                // Back to the list's order, without what played since and keeping songs that came in meanwhile.
                let left = Set(upNext.map(\.id))
                let known = Set(original.map(\.id))
                upNext = original.filter { left.contains($0.id) } + upNext.filter { !known.contains($0.id) }
                unshuffled = nil
            }
            RemoteController.shared.modesChanged()
            saveNowPlaying()
        }
    }

    /// Shuffle style, as SpotCopy on Android: "Fewer repeats" (Spotify's default) puts what you just or often heard late,
    /// "Standard" gives every order the same chance. A change mixes what comes next again.
    enum ShuffleStyle: String, CaseIterable {
        case fewerRepeats, standard
    }

    var shuffleStyle = ShuffleStyle(rawValue: UserDefaults.standard.string(forKey: "player.shuffleStyle") ?? "") ?? .fewerRepeats {
        didSet {
            guard shuffleStyle != oldValue else { return }
            UserDefaults.standard.set(shuffleStyle.rawValue, forKey: "player.shuffleStyle")
            if shuffle, !Following.active { upNext = mixed(upNext) }
        }
    }

    /// Songs in a shuffled order of the chosen style. Fewer repeats weighs each song by when it last played (here or in
    /// another app, by Navidrome) and how often.
    func mixed(_ songs: [Song]) -> [Song] {
        guard shuffleStyle == .fewerRepeats else { return songs.shuffled() }
        let now = Date.now.timeIntervalSince1970
        let own = ListenHistory.shared.played
        return ShuffleOrder.weighted(songs) { song in
            let last = [own[song.id], song.lastPlayed].compactMap { $0 }.max()
            return ShuffleOrder.weight(lastPlayed: last, plays: song.playCount, now: now)
        }
    }
    /// What comes next in the list's own order, kept while shuffle is on to go back to.
    private var unshuffled: [Song]?
    private var applyingShuffle = false
    /// Shuffle switched on a list that doesn't play, by its name (Mark, 2026-12-04: the switch stayed grey and mixed up
    /// what played elsewhere). It shows on that list and counts once the list starts, from its play button or a song in it.
    private var listShuffle: [String: Bool] = [:]

    /// The shuffle switch on a list: the player's shuffle while the list plays, otherwise what was chosen there, or
    /// what playing it would do.
    func shuffleOn(for title: String, songs: () -> [Song]) -> Bool {
        isPlaying(from: title, songs: songs) ? shuffle : listShuffle[title] ?? shuffle
    }

    /// A click on a list's shuffle: the player's shuffle while the list plays; otherwise only that list's, for when it starts.
    func toggleShuffle(for title: String, songs: () -> [Song]) {
        if isPlaying(from: title, songs: songs) {
            shuffle.toggle()
        } else {
            listShuffle[title] = !shuffleOn(for: title, songs: songs)
        }
    }

    /// A list that starts takes the shuffle chosen on it, before its songs are put in order or mixed.
    private func takeListShuffle(_ title: String) {
        guard !title.isEmpty, let chosen = listShuffle.removeValue(forKey: title), chosen != shuffle else { return }
        applyingShuffle = true
        shuffle = chosen
        applyingShuffle = false
        unshuffled = nil
        RemoteController.shared.modesChanged()
    }
    /// Spotify's three kinds of repeat: off, the list, the song. Off at first, then remembered.
    var repeatMode: RepeatMode = RepeatMode(rawValue: UserDefaults.standard.string(forKey: "player.repeat") ?? "") ?? .off {
        didSet {
            UserDefaults.standard.set(repeatMode.rawValue, forKey: "player.repeat")
            RemoteController.shared.modesChanged()
            // Repeat wins over Autoplay, as in Spotify: on, Autoplay's songs leave the queue; off again, they come back.
            if repeatMode == .off { autoplayLater() } else if oldValue == .off { dropAutoplay() }
        }
    }
    /// One click on repeat: off, the list, the song, off.
    func cycleRepeat() {
        if followedNotice({ "Shuffle and repeat stay with the app that plays on \($0)." }) { return }
        repeatMode = switch repeatMode { case .off: .all; case .all: .one; case .one: .off }
    }

    /// The shuffle button and the Controls menu.
    func pressShuffle() {
        if followedNotice({ "Shuffle and repeat stay with the app that plays on \($0)." }) { return }
        shuffle.toggle()
    }

    /// Shuffle and repeat as the buttons show them: a speaker taken over shows its own.
    var shownShuffle: Bool { Following.active ? Following.current?.playMode?.shuffle == true : shuffle }
    var shownRepeat: RepeatMode {
        guard let followed = Following.current else { return repeatMode }
        return switch followed.playMode?.repeatMode { case .all?: .all; case .one?: .one; default: .off }
    }

    /// Add to queue. While a speaker is taken over its queue is the other app's, and the speaker would never play songs
    /// put here: they are not added, and a notice says why.
    func addToQueue(_ songs: [Song]) {
        // In someone else's Jam, songs go to its queue.
        if JamGuest.shared.active { JamGuest.shared.add(songs); return }
        if followedNotice({ "\($0) plays its own queue. Play your own music there to add songs." }) { return }
        userQueue.append(contentsOf: songs)
    }

    /// While a speaker is taken over: shows the notice made with the speaker's name and says so, else false.
    private func followedNotice(_ text: (String) -> String) -> Bool {
        guard let followed = Following.current else { return false }
        notice = text(followed.followedName)
        return true
    }

    // MARK: Autoplay

    /// Autoplay, as Spotify's (Settings, Playback): when what you listen to ends, songs like it play on, so the queue
    /// never runs dry (Mark, 2026-12-06). On at first, as in Spotify. Repeat wins: with it on, the list plays again.
    var autoplay = UserDefaults.standard.object(forKey: "player.autoplay") as? Bool ?? true {
        didSet {
            guard autoplay != oldValue else { return }
            UserDefaults.standard.set(autoplay, forKey: "player.autoplay")
            if autoplay { autoplayLater() } else { dropAutoplay() }
        }
    }
    /// The songs Autoplay put in the queue. While they are what follows, the queue shows them under Next up, as Spotify
    /// does, not under the list that ended.
    var autoplayIDs: Set<String> = []
    /// What Autoplay goes by: the songs of the list that played last, as Spotify's "Based on" that list.
    @ObservationIgnored private var autoplaySeeds: [String] = []
    @ObservationIgnored private var autoplayPending = false

    /// Whether what follows in the queue came from Autoplay.
    var autoplaying: Bool { upNext.first.map { autoplayIDs.contains($0.id) } ?? false }

    /// Looks once everything of a change of song is in place: a song that starts with nothing after it gets Autoplay's
    /// songs at once, so the queue shows them and the speakers and the phone have them before the song ends.
    func autoplayLater() {
        guard !autoplayPending else { return }
        autoplayPending = true
        Task { @MainActor in
            autoplayPending = false
            fillAutoplay()
        }
    }

    /// Fills the queue with songs like the list when nothing follows the song that plays. Not with repeat on, and not on
    /// a speaker taken over (it plays its own queue). True when it put songs in.
    @discardableResult func fillAutoplay() -> Bool {
        guard autoplay, repeatMode == .off, !current.id.isEmpty, userQueue.isEmpty, upNext.isEmpty, !queueToRestore,
              !Following.active else { return false }
        let played = Library.shared.isSample ? [] : Playback.shared.history.suffix(300).map(\.id)
        // Never the song that plays now, also not in a library so small that everything else played already.
        let songs = Library.shared.autoplay(seeds: autoplaySeeds.isEmpty ? [current.id] : autoplaySeeds,
                                            recent: Set(played + [current.id])).filter { $0.id != current.id }
        guard !songs.isEmpty else { return false }
        autoplayIDs = Set(songs.map(\.id))
        upNext = songs
        return true
    }

    /// Autoplay switched off: its songs leave the queue.
    private func dropAutoplay() {
        guard !autoplayIDs.isEmpty else { return }
        let ids = autoplayIDs
        autoplayIDs = []
        upNext.removeAll { ids.contains($0.id) }
    }
    var volume: Double = 60 {
        didSet { Playback.shared.setVolume(volume) }
    }
    /// The queue or Connect on the right: one at a time, in the same place.
    var showQueue = false { didSet { if showQueue { showDevices = false } } }
    /// Your Library folded away with the button that slides in at its title, as in Spotify. Remembered.
    var libraryCollapsed = UserDefaults.standard.bool(forKey: "library.collapsed") {
        didSet { UserDefaults.standard.set(libraryCollapsed, forKey: "library.collapsed") }
    }
    var showDevices = false { didSet { if showDevices { showQueue = false } } }
    var fullPlayer = false
    /// The search the results page shows: set by Enter or a suggestion, as in Spotify, not by every key.
    var searchText = "" { didSet { searchDraft = searchText } }
    /// What is typed in the search field now; the panel under it follows every key.
    var searchDraft = ""
    var selectedSong: Song.ID?
    var settingsTab: SettingsTab = .general
    /// Raised to open the Settings window from a script.
    var settingsRequest = 0
    /// Bumped by ⌘L: the search field takes focus.
    var searchRequest = 0
    /// Bumped by ⌘F: the search in the list on the page opens.
    var findRequest = 0
    /// A script's `scroll:<y>`: the list page scrolls to that height.
    var debugScroll: CGFloat = -1

    /// Devices: where the music plays, and the group around it. Only the sample music has made-up rooms in it.
    var group: Set<String> = Library.shared.isSample ? ["living", "kitchen"] : []
    var volumes: [String: Double] = ["living": 42, "kitchen": 28, "bedroom": 30, "study": 20]
    var individualVolume = false

    var userQueue: [Song] = Library.shared.isSample ? Sample.userQueue : [] {
        didSet { RemoteController.shared.queueChanged(); SonosOutput.shared.queueChanged() }
    }
    var upNext: [Song] = Library.shared.isSample ? Sample.upNext : [] {
        didSet { RemoteController.shared.queueChanged(); SonosOutput.shared.queueChanged() }
    }

    var duration: Double { Double(current.seconds) }

    var groupName: String {
        if let phone = RemoteController.shared.active ?? PhoneFollower.shared.phone { return phone.name }
        if let speakers = SonosOutput.shared.groupName { return speakers }
        let names = Library.shared.isSample ? Sample.rooms.filter { group.contains($0.id) }.map(\.name) : []
        if names.isEmpty { return "This Mac" }
        return names.count == 1 ? names[0] : names.joined(separator: " + ")
    }

    var groupVolume: Double {
        get {
            if SonosOutput.shared.session != nil { return SonosOutput.shared.groupVolume }
            return group.isEmpty ? volume : group.map { volumes[$0] ?? 0 }.reduce(0, +) / Double(group.count)
        }
        set {
            if SonosOutput.shared.session != nil { SonosOutput.shared.groupVolume = newValue; return }
            guard !group.isEmpty else { volume = newValue; return }
            let delta = newValue - groupVolume
            for id in group { volumes[id] = min(100, max(0, (volumes[id] ?? 0) + delta)) }
        }
    }

    func setFullPlayer(_ on: Bool) {
        // A calm crossfade: a spring here also moved covers elsewhere in the window.
        withAnimation(Motion.fade) { fullPlayer = on }
    }

    /// The full screen player (large cover, lyrics beside it). From the full screen button the window goes into macOS full
    /// screen with it (not during scripted captures); from a click on the cover it opens in the window as it is. Closing
    /// it only leaves macOS full screen when opening it went there.
    func setFullScreen(_ on: Bool, window wholeScreen: Bool = true) {
        let window = NSApp.windows.first(where: { $0.isVisible && $0.frame.width > 800 })
        // A focused search field would draw its ring over the full screen player.
        window?.makeFirstResponder(nil)
        withAnimation(Motion.morph) { fullScreen = on }
        guard !Debug.active, let window else { return }
        if on {
            tookWholeScreen = wholeScreen && !window.styleMask.contains(.fullScreen)
            if tookWholeScreen { window.toggleFullScreen(nil) }
        } else {
            if tookWholeScreen, window.styleMask.contains(.fullScreen) { window.toggleFullScreen(nil) }
            tookWholeScreen = false
        }
    }
    /// Whether the full screen player put the window in macOS full screen, so closing it takes it out again.
    @ObservationIgnored private var tookWholeScreen = false

    /// Plays a song, with the list it was picked from as what follows it.
    /// The list the music plays from, for "Next from …" in the queue; empty when it is not one of the library's lists.
    var playingFrom = ""
    /// Where the music plays from, as a page (a playlist, album, artist, mix or radio), for Recently played: the songs of
    /// a day show under it. Nil for Search and for lists that are no page.
    var playingRoute: Route?

    func play(_ song: Song, in context: [Song] = [], remember: Bool = true) {
        // In someone else's Jam a song picked here is added to it, as on Android.
        if JamGuest.shared.active { JamGuest.shared.add([song]); return }
        playingRoute = remember && !context.isEmpty ? Self.historyRoute(of: context) : nil
        // A list that starts is what Autoplay goes by when it ends; a song picked from Autoplay's own songs keeps the list.
        if !autoplayIDs.contains(song.id) { autoplaySeeds = context.isEmpty ? [song.id] : context.prefix(2000).map(\.id) }
        autoplayIDs = []
        if !context.isEmpty {
            playingFrom = Self.source(of: context)
            takeListShuffle(playingFrom)
            if remember, let route = playedList(of: context) { notePlayed(route) }
        }
        if Library.shared.isSample {
            current = song
            position = 0
            isPlaying = true
            if let index = context.firstIndex(of: song) { upNext = Array(context[(index + 1)...]) }
        } else {
            Playback.shared.play(song, in: context)
        }
        // With shuffle on, the rest of the list follows in a mixed order, as in Spotify: the whole list, also the songs
        // above the one that starts (2026-12-04: started on a song far down, only the songs under it played). Shuffle off
        // goes on from that song in the list's order, the top of the list last.
        if shuffle, !context.isEmpty {
            if let index = context.firstIndex(of: song) { upNext = Array(context[(index + 1)...]) + Array(context[..<index]) }
            unshuffled = upNext
            upNext = mixed(upNext)
        }
    }

    // MARK: The song in the player when the app opens

    private struct Saved: Codable {
        var id: String
        var position: Double
        var userQueue: [String]
        var upNext: [String]
        var playingFrom: String
        /// The song itself, so the player shows it the moment the app opens, before the library is read.
        var song: Song?
        /// Where it plays from, as a route key, for Recently played.
        var route: String?
        /// Autoplay's songs in the queue, and the list it goes by.
        var autoplay: [String]?
        var seeds: [String]?
        /// Shuffle on, and the list's own order to go back to, so a restart keeps the same mixed order (as on Android).
        var shuffle: Bool?
        var unshuffled: [String]?
    }

    /// Which way the last change of song went: 1 on to the next, -1 back. The song in the player comes in from that side.
    @ObservationIgnored var songStep = 1
    /// The song from last time is in the player already; its queue follows once the library is there.
    @ObservationIgnored private var queueToRestore = false

    private init() {
        // The song from last time straight away, from what was saved with it, so the player never shows Not playing for
        // a moment while the library loads (Mark, 2026-11-27). Scripted runs start empty.
        guard !Debug.active, let data = Store.defaults.data(forKey: "player.last"),
              let saved = try? JSONDecoder().decode(Saved.self, from: data), let song = saved.song else { return }
        current = song
        position = min(saved.position, Double(song.seconds))
        playingFrom = saved.playingFrom
        playingRoute = saved.route.flatMap(Route.init(script:))
        queueToRestore = true
    }

    /// Remembers the song, the place in it and the queue, so the player is never empty when the app opens again.
    func saveNowPlaying() {
        // While a speaker is taken over its song is not yours to come back to: what was saved before stays.
        guard !Library.shared.isSample, !current.id.isEmpty, !Following.active else { return }
        let saved = Saved(id: current.id, position: position, userQueue: userQueue.map(\.id), upNext: upNext.prefix(300).map(\.id),
                          playingFrom: playingFrom, song: current, route: playingRoute?.key,
                          autoplay: Array(autoplayIDs), seeds: Array(autoplaySeeds.prefix(500)),
                          shuffle: shuffle, unshuffled: unshuffled.map { Array($0.prefix(300).map(\.id)) })
        if let data = try? JSONEncoder().encode(saved) { Store.defaults.set(data, forKey: "player.last") }
    }

    /// Once the library is there: the last song where it was, paused, with its queue; the first time, Your Mix.
    func restoreIfEmpty() {
        guard current.id.isEmpty || queueToRestore, !Library.shared.isSample, Library.shared.hasMusic else { return }
        let library = Library.shared
        if queueToRestore {
            // The song is there from the start; now its queue, and the library's own copy of it.
            queueToRestore = false
            guard let data = Store.defaults.data(forKey: "player.last"), let saved = try? JSONDecoder().decode(Saved.self, from: data),
                  saved.id == current.id else { return }
            if let song = library.song(id: saved.id) { current = song }
            userQueue = saved.userQueue.compactMap(library.song(id:))
            upNext = saved.upNext.compactMap(library.song(id:))
            autoplayIDs = Set(saved.autoplay ?? [])
            autoplaySeeds = saved.seeds ?? []
            restoreShuffle(saved)
            autoplayLater()
            return
        }
        if let data = Store.defaults.data(forKey: "player.last"), let saved = try? JSONDecoder().decode(Saved.self, from: data),
           let song = library.song(id: saved.id) {
            current = song
            position = min(saved.position, Double(song.seconds))
            userQueue = saved.userQueue.compactMap(library.song(id:))
            upNext = saved.upNext.compactMap(library.song(id:))
            playingFrom = saved.playingFrom
            restoreShuffle(saved)
            // Saved again at once, now with the song itself, so the next start shows it straight away.
            if saved.song == nil { saveNowPlaying() }
        } else if !Debug.active, let first = library.yourMix.first {
            // Scripted runs start empty, so their checks do not depend on what a mix picks.
            current = first
            upNext = Array(library.yourMix.dropFirst())
            playingFrom = "Your Mix"
            position = 0
        }
    }

    /// For a scripted run: forgets the queue and shuffle, then reads them back as a restart does.
    func reloadSavedForCheck() {
        applyingShuffle = true
        shuffle = false
        applyingShuffle = false
        unshuffled = nil
        upNext = []
        queueToRestore = true
        restoreIfEmpty()
    }

    /// Shuffle as it was, without mixing the saved order again.
    private func restoreShuffle(_ saved: Saved) {
        guard let on = saved.shuffle else { return }
        applyingShuffle = true
        shuffle = on
        applyingShuffle = false
        unshuffled = on ? saved.unshuffled?.compactMap(Library.shared.song(id:)) : nil
    }

    /// After the library is rebuilt: the songs in the player become the library's newest copies, so a queue restored from
    /// the local files alone learns where each song is on the server once that list is in (Mark, 2026-11-26: the Sonos
    /// skipped through the whole queue because none of it seemed to be on the server). Only what changed is set, so the
    /// phone and the speakers are not told about a queue that stayed the same.
    func refreshFromLibrary() {
        guard !current.id.isEmpty else { return }
        let library = Library.shared
        let freshCurrent = library.fresh(current)
        if freshCurrent.id == current.id && freshCurrent.source.serverID != current.source.serverID { current = freshCurrent }
        let freshUser = userQueue.map(library.fresh)
        if freshUser.map(\.source.serverID) != userQueue.map(\.source.serverID) { userQueue = freshUser }
        let freshNext = upNext.map(library.fresh)
        if freshNext.map(\.source.serverID) != upNext.map(\.source.serverID) { upNext = freshNext }
    }

    /// The lists played last, newest first (route keys), for Recents in Your Library. Remembered.
    var recentLists: [String] = UserDefaults.standard.stringArray(forKey: "library.recentLists") ?? [] {
        didSet { UserDefaults.standard.set(recentLists, forKey: "library.recentLists") }
    }

    /// A song picked in Search plays with its album after it, as Spotify's "Playing from search": the album does not
    /// come to the top of Recents and is not marked in Your Library (Mark, 2026-11-29).
    func playFromSearch(_ song: Song) {
        play(song, in: Library.shared.songs(for: .album(song.album.id)), remember: false)
        playingFrom = "Search"
    }

    /// The list of Your Library songs were played from, for Recents: the list they are, or the page that is open when
    /// they are some of its songs (a list searched in or filtered by genre, an artist's popular songs). Now that opening
    /// a list no longer brings it to the top, playing from such a part of it has to.
    private func playedList(of context: [Song]) -> Route? {
        if let list = Self.sourceRoute(of: context) { return list }
        guard Self.historyRoute(of: context) == nil else { return nil }
        switch route {
        case .liked, .songs, .playlist, .album, .artist, .chords:
            let ids = Set(Library.shared.songs(for: route).map(\.id))
            return context.allSatisfy { ids.contains($0.id) } ? route : nil
        case .home, .search, .genre, .mix, .shelf:
            return nil
        }
    }

    func notePlayed(_ route: Route) {
        guard !PrivateSession.shared.active else { return }
        var keys = recentLists.filter { $0 != route.key }
        keys.insert(route.key, at: 0)
        recentLists = Array(keys.prefix(60))
    }

    /// The list of Your Library a set of songs is, as a page: an album, an artist, Liked Songs, a playlist.
    static func sourceRoute(of context: [Song]) -> Route? {
        let ids = Set(context.map(\.id))
        let library = Library.shared
        if let album = context.first?.album, context.allSatisfy({ $0.album.id == album.id }),
           Set(library.songs(for: .album(album.id)).map(\.id)) == ids { return .album(album.id) }
        if let artist = context.first?.artist, context.allSatisfy({ $0.artist == artist }),
           Set(library.songs(for: .artist(artist)).map(\.id)) == ids { return .artist(artist) }
        if Set(library.liked.map(\.id)) == ids { return .liked }
        if ids.count == library.songs.count { return .songs }
        if Set(ChordsModel.shared.songsWithChords.map(\.id)) == ids { return .chords }
        for list in library.playlists where Set(list.songs.map(\.id)) == ids { return .playlist(list.id) }
        return nil
    }

    /// The page a set of songs was played from, for Recently played: a list of Your Library, or a mix or radio.
    static func historyRoute(of context: [Song]) -> Route? {
        if let route = sourceRoute(of: context) { return route }
        let ids = Set(context.map(\.id))
        let library = Library.shared
        for mix in library.historyMixes where Set(library.songs(for: mix).map(\.id)) == ids { return .mix(mix.id) }
        return nil
    }

    /// Where a song that starts was played from, as a route key: only when it is one of that page's songs (a song added
    /// to the queue is not).
    func historySource(for song: Song) -> String? {
        guard let route = playingRoute, Library.shared.songs(for: route).contains(where: { $0.id == song.id }) else { return nil }
        return route.key
    }

    /// Which list of the library a set of songs is, in any order (sorted or shuffled).
    static func source(of context: [Song]) -> String {
        let ids = Set(context.map(\.id))
        let library = Library.shared
        if Set(library.yourMix.map(\.id)) == ids { return "Your Mix" }
        // One album or one artist: known from the songs themselves, without going through the whole library.
        if let album = context.first?.album, context.allSatisfy({ $0.album.id == album.id }),
           Set(library.songs(for: .album(album.id)).map(\.id)) == ids { return album.title }
        if let artist = context.first?.artist, context.allSatisfy({ $0.artist == artist }),
           Set(library.songs(for: .artist(artist)).map(\.id)) == ids { return artist }
        if ids.count == library.songs.count { return "All Songs" }
        if Set(library.liked.map(\.id)) == ids { return "Liked Songs" }
        for list in library.playlists where Set(list.songs.map(\.id)) == ids { return list.title }
        if Set(ChordsModel.shared.songsWithChords.map(\.id)) == ids { return "Songs with chords" }
        for mix in library.mixes where Set(library.songs(for: mix).map(\.id)) == ids { return mix.title }
        return ""
    }

    /// Whether the music comes from this list: it was started from a list with this name and the song that plays is in it.
    func isPlaying(from title: String, songs: () -> [Song]) -> Bool {
        guard !title.isEmpty, playingFrom == title, !current.id.isEmpty else { return false }
        return songs().contains { $0.id == current.id }
    }

    /// A list's play button: pauses or resumes when the music comes from that list, otherwise plays it from the top.
    func togglePlay(from title: String, songs: () -> [Song]) {
        if isPlaying(from: title, songs: songs) { setPlaying(!isPlaying) } else { play(songs(), from: title) }
    }

    /// Plays a whole list from the top, or in a shuffled order.
    /// `from` names the list for its play button and "Next from" in the queue, when the songs alone do not tell.
    func play(_ songs: [Song], shuffled: Bool = false, from title: String? = nil) {
        if let title { takeListShuffle(title) }
        // Shuffle play turns shuffle on, as in Spotify; with shuffle on any list starts on a random song.
        if shuffled && !shuffle {
            applyingShuffle = true
            shuffle = true
            applyingShuffle = false
        }
        guard let first = shuffle ? mixed(songs).first : songs.first else { return }
        play(first, in: songs)
        if let title { playingFrom = title }
    }

    /// The order each list of songs is shown in, once it was changed from the sort menu.
    var trackOrders: [Route: TrackOrder] = [:]
    /// What a playlist's page shows besides all its songs (Mark, 2026-12-10): only the songs you like, or only those also in
    /// one of your own playlists. Chosen above the saved checks; kept while the app runs.
    enum ListFilter: Hashable {
        case liked
        case playlist(String)
    }

    var listFilters: [Route: ListFilter] = [:]
    /// Lists shown the other way round, after a second click on the column title.
    var trackReversed: [Route: Bool] = [:]

    /// A click on a column title: sort by it, or turn it round when it already sorts by it. `#` goes back to the list's own order.
    func sortTracks(by order: TrackOrder, current: TrackOrder, default first: TrackOrder) {
        if order == .custom {
            trackOrders[route] = first
            trackReversed[route] = false
        } else if order == current {
            trackReversed[route] = !(trackReversed[route] ?? false)
        } else {
            trackOrders[route] = order
            trackReversed[route] = false
        }
    }

    func setPlaying(_ playing: Bool) {
        // Play with nothing chosen yet: Your Mix from the top, or the whole library when there is no mix.
        if playing, current.id.isEmpty, !Library.shared.isSample {
            let mix = Library.shared.yourMix
            let songs = mix.isEmpty ? Library.shared.songs(for: .songs) : mix
            if let first = songs.first { play(first, in: songs) }
            return
        }
        withAnimation(.easeOut(duration: 0.12)) { isPlaying = playing }
        Playback.shared.setPlaying(playing)
    }

    /// Moves to a point in the song, from the slider or the media keys.
    func seek(to seconds: Double) {
        position = seconds
        Playback.shared.seek(to: seconds)
    }

    func go(_ route: Route) {
        // A Spotify song's album is not in the library: nothing to open.
        if case .album(let id) = route, id.hasPrefix("spotify-album:") { return }
        searchText = ""
        fullPlayer = false
        selectedSong = nil
        self.route = route
        // Opening a list does not bring it to the top of Recents: only playing a song from it does (Mark, 2026-12-04).
    }

    private var clock: Timer?

    func startClock() {
        guard clock == nil else { return }
        clock = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { _ in
            Task { @MainActor in
                let model = PlayerModel.shared
                // Only the sample music needs a pretend clock; real playback moves the position itself.
                guard Library.shared.isSample, model.isPlaying, !Debug.freezeClock else { return }
                model.position = model.position >= model.duration ? 0 : model.position + 1
            }
        }
    }
}

func timeString(_ seconds: Double) -> String {
    let s = max(0, Int(seconds.rounded()))
    return String(format: "%d:%02d", s / 60, s % 60)
}

extension Song {
    /// What the player shows before anything has played.
    static let nothing = Song(id: "", title: "Not playing", album: Album(id: "", title: "", artist: "", year: 0, genre: ""), seconds: 0,
                              artistName: "Pick something to play")
}
