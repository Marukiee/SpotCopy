import SwiftUI
import PixelPlayerKit

/// Chords with the lyrics: on or off (remembered), the chords library (a folder of ChordPro files, for instance one that
/// Syncthing shares with the phone), and per song the capo and how far the sound is transposed.
@MainActor @Observable
final class ChordsModel {
    static let shared = ChordsModel()
    private static let env = ProcessInfo.processInfo.environment

    /// Chords on or off as chosen (the button).
    var on: Bool { didSet { if !Debug.active { UserDefaults.standard.set(on, forKey: "chords.on") } } }
    /// How far the chords have come in over the lyrics (0 to 1). Set frame by frame while they open or close, never by a
    /// SwiftUI animation, so the views read a plain number and the line sung now stays in place each frame.
    var reveal: Double
    /// While the chords are opening or closing.
    private(set) var switching = false

    static var reduceMotion: Bool { NSWorkspace.shared.accessibilityDisplayShouldReduceMotion }
    private let clock = FrameClock()

    /// Chords on or off from the button: the chords open over the lyrics in 520 ms and close in 380 ms (FastOutSlowIn, as
    /// on the phone); at once with Reduce motion. Only switching moves anything: opening the lyrics shows them as they are.
    func setOn(_ value: Bool, animated: Bool = true) {
        guard value != on else { return }
        let target: Double = value ? 1 : 0
        guard animated, !Self.reduceMotion else {
            clock.stop()
            switching = false
            on = value
            reveal = target
            return
        }
        switching = true
        // The sheet on its own (a song without synced lyrics) swaps with the lyrics in a short fade.
        withAnimation(Motion.fade) { on = value }
        let from = reveal
        clock.run(duration: (value ? 0.52 : 0.38) * Motion.slow) { [weak self] t in
            guard let self else { return }
            self.reveal = from + (target - from) * ChordFlow.fastOutSlowIn(t)
            if t >= 1 { self.switching = false }
        }
    }
    /// Every chord in Spotify's green; off (the default), the chords take the colour of the words and the line playing
    /// now has them green.
    var allGreen: Bool { didSet { if !Debug.active { UserDefaults.standard.set(allGreen, forKey: "chords.allGreen") } } }
    /// The folder the chords are kept in; nil is the app's own folder.
    private(set) var chosenFolder: URL?
    private(set) var entries: [ChordLibrary.Entry] = []
    /// Per song (by artist and title), remembered on this Mac.
    /// Your own capo, transposition and Simplify per song as set on this Mac (with when), and as set on any device (from the
    /// speelstand files in the chords folder). The newest per song counts.
    private var plays: [String: PlayStates.State]
    private var sharedPlays: [String: PlayStates.State] = [:]
    /// Which way of playing each chord was picked last, as its shape ("x32010"), remembered on this Mac. The shape
    /// rather than its place in the list, so a change in how the list is worked out never moves a choice.
    private var variants: [String: String]
    /// The song whose chords are being pasted or edited, while that sheet is open.
    var adding: Song?
    /// What Add chords opens with: the song's chords when it has them, or a made-up page in a scripted run.
    var pasteText = ""
    /// The chord whose card a scripted run opens.
    var debugCard: String?
    /// An import is running.
    var importBusy = false
    /// How many chord cards are open: while one is, the lyrics hold still under it.
    var openCards = 0
    /// What the last import found, while its list shows.
    var imported: [ChordImportSheet.Item]?
    /// While the folder is being read, and when it was read last (for Songs with chords).
    private(set) var isReading = false
    private(set) var readAt: Date?
    /// Watches a chosen folder, so sheets Syncthing brings in show up by themselves while the app is open.
    @ObservationIgnored private var watch: FolderWatch?
    @ObservationIgnored private var watched: URL?
    /// Songs with chords: the song of the library each sheet goes with, by artist and title. Worked out off the main thread
    /// when the folder or the library changes: with a big library and folder it took seconds on the main thread, every time
    /// the folder was read (also on coming back to the app), and the window didn't take clicks meanwhile (Mark, 2026-12-02:
    /// "dan kan ik niet op de Zoekbalk drukken").
    private(set) var songsWithChords: [Song] = []
    /// Per song in the library, worked out with Songs with chords: which have a real sheet and which only one the chord
    /// tool made (not approved yet). The rows read these, never the matching itself (with 900 songs that took the main
    /// thread too long).
    private(set) var chordIDs: Set<String> = []
    private(set) var autoIDs: Set<String> = []
    @ObservationIgnored private var withChordsKey = ""
    @ObservationIgnored private var withChordsTurn = 0
    /// Bumped when what was read of the folder changed, so Songs with chords is worked out again only then.
    @ObservationIgnored private var entriesVersion = 0

    private init() {
        let defaults = UserDefaults.standard
        let startOn = Debug.active ? false : defaults.bool(forKey: "chords.on")
        on = startOn
        // Opening the lyrics with chords on shows them at once; only switching animates.
        reveal = startOn ? 1 : 0
        allGreen = Self.env["PP_CHORD_COLOR"].map { $0 == "green" } ?? (Debug.active ? false : defaults.bool(forKey: "chords.allGreen"))
        if Debug.active {
            plays = [:]
        } else if let data = defaults.data(forKey: "chords.play") {
            plays = PlayStates.decode(data)
        } else {
            // From before sharing: the capo and transposition kept on this Mac, as an old change (any newer one elsewhere wins).
            let capos = defaults.dictionary(forKey: "chords.capo") as? [String: Int] ?? [:]
            let transposes = defaults.dictionary(forKey: "chords.transpose") as? [String: Int] ?? [:]
            var moved: [String: PlayStates.State] = [:]
            for key in Set(capos.keys).union(transposes.keys) { moved[key] = PlayStates.State(capo: capos[key], transpose: transposes[key] ?? 0, changed: 1) }
            plays = moved
        }
        variants = Debug.active ? [:] : (defaults.dictionary(forKey: "chords.shapes") as? [String: String] ?? [:])
        if let path = Self.env["PP_CHORDS_FOLDER"] { chosenFolder = URL(fileURLWithPath: path) }
        else if !Debug.active, let path = defaults.string(forKey: "chords.folder") { chosenFolder = URL(fileURLWithPath: path) }
        // A turn later: the library may be what is being set up right now (and may ask for this model), so it isn't
        // touched while this one is still being made.
        DispatchQueue.main.async { [weak self] in
            self?.watchLibrary()
            self?.refreshSongsWithChords()
        }
        if !Debug.active {
            // Read again on coming back to the app: sheets that arrived meanwhile show up.
            NotificationCenter.default.addObserver(forName: NSApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.reload() }
            }
        }
        reload()
    }

    /// The app's own folder, used until another is chosen. A scripted run keeps its own.
    static var ownFolder: URL {
        if let debug = Debug.directory { return debug.appendingPathComponent("chords") }
        return FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("PixelPlayer/Chords")
    }

    var folder: URL { chosenFolder ?? Self.ownFolder }
    var library: ChordLibrary { ChordLibrary(folder: folder) }

    func choose(folder: URL?) {
        cache = [:]
        chosenFolder = folder
        if !Debug.active { UserDefaults.standard.set(folder?.path, forKey: "chords.folder") }
        reload()
    }

    /// What was read of each file, by name with its modification date, so reading the folder again only reads what changed.
    private var cache: [String: (Date, ChordLibrary.Entry)] = [:]
    private var reading = 0

    /// Reads the folder again, off the main thread: new files from the phone (through Syncthing) show up.
    func reload() {
        let library = self.library, known = cache
        isReading = true
        watchFolder()
        reading += 1
        let turn = reading
        let sharing = chosenFolder
        Task.detached(priority: .userInitiated) {
            let read = library.load(cache: known)
            // Capo and transposition of all devices, only from a chosen (shared) folder.
            let others = sharing.map { PlayStates.read(folder: $0) } ?? [:]
            await MainActor.run {
                // Only the newest reading counts (the folder may have been changed in between).
                guard turn == self.reading else { return }
                self.cache = read.cache
                // Only what changed is set again: reading the folder on coming back to the app mostly finds nothing new,
                // and then nothing on screen is worked out again.
                let sheetsChanged = read.entries != self.entries
                let playsChanged = others != self.sharedPlays
                if sheetsChanged {
                    self.entries = read.entries
                    self.entriesVersion += 1
                    self.found.removeAll()
                }
                if playsChanged { self.sharedPlays = others }
                if sheetsChanged || playsChanged {
                    self.timelines.removeAll()
                    self.laidOut.removeAll()
                }
                self.refreshSongsWithChords()
                self.isReading = false
                self.readAt = Date()
                // This Mac's own file, also the first time a folder is chosen (it takes along what was set before).
                self.writePlays()
            }
        }
    }

    /// Starts watching the chosen folder (and stops watching one no longer chosen); the app's own folder only changes
    /// through the app. A burst of changes reads the folder again once, 1.5 s later.
    private func watchFolder() {
        guard !Debug.active, let folder = chosenFolder else {
            watch = nil
            watched = nil
            return
        }
        guard watched != folder else { return }
        watched = folder
        watch = FolderWatch(folder: folder) { [weak self] in self?.reload() }
    }

    /// Works out Songs with chords again when the sheets or the library changed since the last time: the matching (the same
    /// title and artist rules as the lyrics page) runs off the main thread; the list shown until then stays.
    func refreshSongsWithChords() {
        let library = Library.shared
        let songs = library.songs
        if library.isSample, entries.isEmpty {
            let sample = songs.filter { $0.title == "Blue Hour" }
            if sample.map(\.id) != songsWithChords.map(\.id) { songsWithChords = sample }
            // A scripted run marks more sample songs, to show the marks in the rows.
            let env = ProcessInfo.processInfo.environment
            let titles = { (key: String) in Set((env[key] ?? "").split(separator: ",").map(String.init)) }
            chordIDs = Set(songs.filter { $0.title == "Blue Hour" || titles("PP_CHORD_MARKS").contains($0.title) }.map(\.id))
            autoIDs = Set(songs.filter { titles("PP_CHORD_AUTO").contains($0.title) }.map(\.id))
            return
        }
        let key = "\(entriesVersion)|\(songs.count)|\(songs.first?.id ?? "")|\(songs.last?.id ?? "")"
        guard key != withChordsKey else { return }
        withChordsKey = key
        withChordsTurn += 1
        let turn = withChordsTurn
        let keys = songs.map(\.chordKey)
        let sheets = entries.map { (title: $0.sheet.title ?? "", artist: $0.sheet.artist ?? "", auto: $0.auto) }
        Task.detached(priority: .utility) {
            let index = ChordMatch.SongIndex(keys)
            var seen = Set<String>()
            var ids: [String] = []
            var made = Set<String>()
            // Sheets the chord tool made wait for approval: not in Songs with chords, but marked in the rows.
            for sheet in sheets {
                guard let found = index.song(title: sheet.title, artist: sheet.artist) else { continue }
                if sheet.auto { made.insert(found.id) } else if seen.insert(found.id).inserted { ids.append(found.id) }
            }
            let matched = ids
            let real = seen
            let auto = made.subtracting(seen)
            await MainActor.run {
                guard turn == self.withChordsTurn else { return }
                if real != self.chordIDs { self.chordIDs = real }
                if auto != self.autoIDs { self.autoIDs = auto }
                let byID = Dictionary(Library.shared.songs.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
                let list = matched.compactMap { byID[$0] }
                    .sorted { ($0.artist.lowercased(), $0.title.lowercased()) < ($1.artist.lowercased(), $1.title.lowercased()) }
                if list.map(\.id) != self.songsWithChords.map(\.id) { self.songsWithChords = list }
            }
        }
    }

    /// Works Songs with chords out again whenever the library changes (songs added or gone).
    private func watchLibrary() {
        withObservationTracking {
            _ = Library.shared.songs.count
        } onChange: { [weak self] in
            Task { @MainActor in
                self?.refreshSongsWithChords()
                self?.watchLibrary()
            }
        }
    }

    /// The songs of the library without any sheet, and those with only one the chord tool made.
    var withoutChords: [Song] { Library.shared.songs.filter { !chordIDs.contains($0.id) && !autoIDs.contains($0.id) } }
    var toApprove: [Song] { Library.shared.songs.filter { autoIDs.contains($0.id) } }

    /// Whether Songs with chords is in Your Library: as soon as the folder has sheets.
    var hasSongsWithChords: Bool { !entries.isEmpty || Library.shared.isSample }

    /// "12 songs • read 14:05", under the title of Songs with chords.
    func withChordsLine(_ count: Int) -> String {
        guard let readAt else { return songCount(count) }
        let format = DateFormatter()
        format.dateFormat = "HH:mm"
        return "\(songCount(count)) • read \(format.string(from: readAt))"
    }

    /// The device's name and its own id (made once, then kept), for its speelstand file.
    private static let device: (name: String, id: String) = {
        let defaults = UserDefaults.standard
        var id = defaults.string(forKey: "chords.deviceID") ?? ""
        if id.isEmpty {
            id = String(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(6)).lowercased()
            if !Debug.active { defaults.set(id, forKey: "chords.deviceID") }
        }
        return (Host.current().localizedName ?? "Mac", id)
    }()

    /// Keeps this Mac's capo, transposition and Simplify: in its settings, and in its own file in a chosen chords folder.
    private func writePlays() {
        guard !Debug.active || Self.env["PP_CHORDS_FOLDER"] != nil else { return }
        if !Debug.active { UserDefaults.standard.set(PlayStates.encode(plays, device: Self.device.name), forKey: "chords.play") }
        guard let folder = chosenFolder else { return }
        let states = plays, device = Self.device
        Task.detached(priority: .utility) { try? PlayStates.write(states, device: device.name, id: device.id, folder: folder) }
    }

    /// The newest capo, transposition and Simplify for a song, of this Mac and the other devices.
    private func play(for song: Song) -> PlayStates.State? {
        let key = Self.songKey(song)
        return PlayStates.merge([plays[key].map { [key: $0] } ?? [:], sharedPlays[key].map { [key: $0] } ?? [:]])[key]
    }

    private func setPlay(_ song: Song, capo: Int?, transpose: Int, simplify: Bool) {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        withAnimation(Self.nameChange) {
            plays[Self.songKey(song)] = PlayStates.State(capo: capo, transpose: transpose, simplify: simplify, changed: max(now, (play(for: song)?.changed ?? 0) + 1))
            timelines.removeAll()
            laidOut.removeAll()
        }
        writePlays()
    }

    /// Chord names fade into each other on any change of Simplify, Transpose or Capo, 240 ms as on the phone (Mark,
    /// 2026-12-01).
    static var nameChange: Animation { .easeInOut(duration: 0.24 * Motion.slow) }


    private var found: [String: ChordLibrary.Entry?] = [:]

    /// The library's sheet for a song, found by its title and artist. Remembered until the folder is read again.
    func entry(for song: Song) -> ChordLibrary.Entry? {
        if let known = found[song.id] { return known }
        let entry = ChordMatch.best(for: song.chordKey, in: entries)
        found[song.id] = .some(entry)
        return entry
    }

    func sheet(for song: Song) -> ChordSheet? {
        if Library.shared.isSample, song.title == "Blue Hour", entries.isEmpty {
            return ChordPro.parse(samplePause ? sampleChordPro.replacingOccurrences(of: "{comment: Chorus}", with: "{comment: Instrumental}\n[C] [G] [Am] [F] [N.C.]\n\n{comment: Chorus}") : sampleChordPro)
        }
        return entry(for: song)?.sheet
    }

    /// The file's text when Add chords opened, to notice a change from another device before saving over it.
    private var openedText: String?
    /// A short message after saving, when the file had changed on another device meanwhile.
    var notice: String?

    /// Saves pasted or edited chords for a song, over its earlier file if it had one. What was there is kept as a version.
    /// When the file changed on another device since Add chords opened, that text is kept as a version too (saving
    /// keeps whatever is on disk), and a short message says so.
    func save(_ sheet: ChordSheet, for song: Song) {
        let earlier = entry(for: song)?.file
        let onDisk = earlier.flatMap { try? String(contentsOf: $0, encoding: .utf8) }
        if let onDisk, let openedText, onDisk != openedText {
            notice = "These chords changed on another device while you edited them. Both are kept: the other version is in History."
        }
        _ = try? library.save(sheet, for: song.chordKey, replacing: earlier)
        openedText = nil
        reload()
    }

    /// Approves chords the chord tool made: the tool's lines go, the old text stays in History, and the song is in Songs
    /// with chords from now on. Saving an edit approves them too (a saved sheet has no such lines).
    func approve(_ song: Song) {
        guard let entry = entry(for: song), entry.auto else { return }
        try? library.approve(entry.file)
        reload()
        PlayerModel.shared.notice = "Added to Songs with chords"
    }

    /// Takes the song's chords away; their last text stays in History.
    func remove(for song: Song) {
        guard let file = entry(for: song)?.file else { return }
        try? library.remove(file)
        reload()
    }

    /// Opens Add chords: empty for a song without chords, with its chords for one that has them.
    func edit(_ song: Song) {
        openedText = entry(for: song).flatMap { try? String(contentsOf: $0.file, encoding: .utf8) }
        pasteText = sheet(for: song).map { ChordPro.format($0) } ?? ""
        adding = song
    }

    /// The song whose old versions show, while History is open.
    var history: Song?

    /// The file a song's chords are (or were) in: its own file; for a song whose file is gone, the name it gets when saved,
    /// or else the file whose newest version is this song's (a removed file that had another name).
    func historyFile(for song: Song) -> URL {
        if let file = entry(for: song)?.file { return file }
        let usual = folder.appendingPathComponent(ChordLibrary.fileName(title: song.title, artist: song.artist))
        let versions = library.versions
        if !versions.list(for: usual).isEmpty { return usual }
        for file in versions.files() {
            guard let newest = versions.list(for: file).first, let text = try? String(contentsOf: newest.file, encoding: .utf8) else { continue }
            let sheet = ChordPro.parse(text)
            if ChordMatch.rank(title: sheet.title ?? "", artist: sheet.artist ?? "", song: song.chordKey) != nil { return file }
        }
        return usual
    }

    /// The song's old versions, newest first.
    func versions(for song: Song) -> [ChordVersions.Version] {
        library.versions.list(for: historyFile(for: song))
    }

    /// Puts an old version back; what is there now becomes a version first.
    func restore(_ version: ChordVersions.Version, for song: Song) {
        try? library.restore(version, to: historyFile(for: song))
        reload()
    }

    private static func songKey(_ song: Song) -> String { PlayStates.key(artist: song.artist, title: song.title) }

    func capo(for song: Song, sheet: ChordSheet) -> Int { play(for: song)?.capo ?? sheet.capo }
    func transpose(for song: Song) -> Int { play(for: song)?.transpose ?? 0 }
    /// Every chord of the song as its plain chord (Ultimate Guitar's Simplify); the sheet itself stays as written. In the
    /// lyrics' menu, not a button (Mark, 2026-12-01), and kept per song, not for all (Mark, 2026-12-26).
    func simplify(for song: Song) -> Bool { play(for: song)?.simplify ?? (Self.env["PP_CHORD_SIMPLIFY"] != nil) }
    func setCapo(_ value: Int, for song: Song) {
        setPlay(song, capo: min(max(value, 0), 11), transpose: transpose(for: song), simplify: simplify(for: song))
    }
    func setTranspose(_ value: Int, for song: Song) {
        setPlay(song, capo: play(for: song)?.capo, transpose: min(max(value, -11), 11), simplify: simplify(for: song))
    }
    func setSimplify(_ value: Bool, for song: Song) {
        setPlay(song, capo: play(for: song)?.capo, transpose: transpose(for: song), simplify: value)
    }

    func variant(for chord: String) -> Int {
        guard let shape = variants[chord] else { return 0 }
        return ChordShapes.voicings(for: chord).firstIndex { $0.text == shape } ?? 0
    }
    func setVariant(_ value: Int, for chord: String) {
        let shapes = ChordShapes.voicings(for: chord)
        guard shapes.indices.contains(value) else { return }
        variants[chord] = shapes[value].text
        if !Debug.active { UserDefaults.standard.set(variants, forKey: "chords.shapes") }
    }

    /// The chords to play for a song, with its capo and transposition.
    func shapes(for song: Song) -> ChordSheet? {
        guard let sheet = sheet(for: song) else { return nil }
        let shaped = sheet.shapes(capo: capo(for: song, sheet: sheet), transpose: transpose(for: song))
        return simplify(for: song) ? shaped.simplified() : shaped
    }

    private var timelines: [String: ChordTimeline] = [:]

    /// The song's chords laid along its lyrics, worked out once per song, capo, transposition and lyrics, not on every
    /// tick of the position.
    func timeline(for song: Song, lyrics: Lyrics?) -> ChordTimeline? {
        guard let sheet = shapes(for: song) else { return nil }
        let key = timelineKey(song, sheet: sheet, lyrics: lyrics)
        if let known = timelines[key] { return known }
        let made = ChordTimeline.make(sheet: sheet, lyrics: lyrics, duration: Double(song.seconds))
        timelines[key] = made
        return made
    }

    private func timelineKey(_ song: Song, sheet: ChordSheet, lyrics: Lyrics?) -> String {
        "\(song.id)|\(capo(for: song, sheet: sheet))|\(transpose(for: song))|\(simplify(for: song))|\(lyrics?.lines.count ?? -1)|\(lyrics?.lines.first?.time ?? -1)"
    }

    /// The song's chords laid on the lyrics' own lines, for synced lyrics; nil when there are none or the sheet doesn't
    /// fit them (then the sheet is shown on its own). The same whether chords are on or off, so switching them changes
    /// no line. Worked out once per song, capo, transposition and lyrics; read again with the folder.
    @ObservationIgnored private var laidOut: [String: ChordLyrics?] = [:]

    func laid(for song: Song, lyrics: Lyrics?) -> ChordLyrics? {
        guard let lyrics, lyrics.isSynced, let sheet = shapes(for: song) else { return nil }
        let key = timelineKey(song, sheet: sheet, lyrics: lyrics)
        if let known = laidOut[key] { return known }
        let made = timeline(for: song, lyrics: lyrics).flatMap { ChordLyrics.make(timeline: $0, lyrics: lyrics) }
        laidOut[key] = .some(made)
        return made
    }

    /// Imports chord files (or folders of them) off the main thread: each is saved with the song it goes with, and the
    /// list of what happened shows when it is done.
    func importFiles(_ urls: [URL]) {
        let library = self.library
        let songs = Library.shared.songs.map(\.chordKey)
        importBusy = true
        Task.detached(priority: .userInitiated) {
            let outcomes = ChordImport.run(urls, into: library, songs: songs)
            await MainActor.run {
                self.importBusy = false
                self.reload()
                self.imported = outcomes.map { ChordImportSheet.Item(file: $0.file, song: $0.song, problem: $0.problem, choose: $0.saved != nil, saved: $0.saved) }
            }
        }
    }

    /// Links a sheet that found no song to the one picked by hand: the file then carries that song's title and artist.
    func link(_ file: URL, to song: Song) {
        guard let data = try? Data(contentsOf: file), let text = String(data: data, encoding: .utf8) else { return }
        _ = try? library.save(ChordPro.parse(text), for: song.chordKey, replacing: file)
        reload()
    }
}

extension Song {
    /// What the chords library compares: title, artist, album and length.
    var chordKey: TrackKey { TrackKey(id: id, title: title, artist: artist, album: album.title, durationMs: seconds * 1000) }
}

/// The made-up chords of the design shots, over the sample lyrics. The last line holds two lines of the lyrics, as
/// chord sites often write it.
let sampleChordPro = """
{key: G}
{capo: 2}

{comment: Intro}
{start_of_tab}
e|-----------------|-----------------|-----------------|-----------------|
B|-----1-------1---|-----1-------1---|-----1-------1---|-----3-------3---|
G|---2-------2-----|---2-------2-----|---0-------0-----|---0-------0-----|
D|-2-------2-------|-3-------3-------|-2-------2-------|-0-------0-------|
A|-----------------|-----------------|-3-------3-------|-2-------2-------|
E|-----------------|-----------------|-----------------|-3---------------|
   PM---------------------------------|
{end_of_tab}
[G] [D] [Em] [C]

{comment: Verse 1}
[Gmaj7]The streetlights hum a [D/F#]quiet tune
The [Em7]city folds into the [Cadd9]blue
We [G]wait between the [D]day and night
[Em]Two coffees going [C]cold

{comment: Verse 2}
[Am]Your coat still on the [F]chair
The [C]radio is [G]low
And [Am]every[F]thing is [G]slow

{comment: Chorus}
[C]Stay a little [G]longer
Be[Am]fore the lights come [F]on
[C]Here in the [G]blue hour, we [Am]don't need a [F]song

{comment: Outro}
[G] [D] [Em] [C] x2
"""

/// The sample lyrics with times, four seconds apart, so the sample chords follow them as real ones follow LRC lines.
let sampleTimedLyrics: Lyrics = {
    var lines = sampleLyrics.enumerated().map { Lyrics.Line(time: 8 + Double($0.offset) * 4, text: $0.element) }
    // A scripted check of pauses with a part of only chords in them: a ♪ before the intro and one before the chorus.
    if samplePause {
        lines.insert(Lyrics.Line(time: 34, text: ""), at: 7)
        lines.insert(Lyrics.Line(time: 0, text: ""), at: 0)
    }
    return Lyrics(lines: lines)
}()

/// PP_SAMPLE_PAUSE=1: the sample lyrics get ♪ pauses and the sample chords an instrumental before the chorus.
let samplePause = ProcessInfo.processInfo.environment["PP_DEBUG_DIR"] != nil && ProcessInfo.processInfo.environment["PP_SAMPLE_PAUSE"] != nil

// MARK: The lines

/// The chord sheet on its own, for a song whose lyrics aren't synced (or that has none): chord names in small over the
/// words, each over the letter it is played on. Its row played now rests a quarter of the way down, as lyrics with chords. Synced lyrics get their chords on their own lines instead
/// (ChordLyricText), so this shows only untimed sheets in practice; it follows the song as far as it is along.
struct ChordLines: View {
    let timeline: ChordTimeline
    let current: Int?
    /// How far the song is (0 to 1), so an untimed sheet scrolls along with it.
    var progress: Double = 0
    var size: CGFloat = 30
    @LocalState private var placed = false

    var body: some View {
        let follow = timeline.synced
        let tabChars = ChordLyrics.tabChars(timeline)
        let shown = Self.blocks(timeline)
        ScrollViewReader { proxy in
            VStack(alignment: .leading, spacing: size * 0.55) {
                if follow {
                    Color.clear
                        .containerRelativeFrame(.vertical) { height, _ in max(0, height * ChordHeld.chordsRest - size * 0.55) }
                        .id(-1)
                }
                ForEach(shown, id: \.index) { block in
                    let i = block.index
                    ChordRow(line: block.line, time: timeline.rows[i].time, size: size,
                             state: !follow || i == current ? .now : i < (current ?? -1) ? .sung : .coming,
                             playing: follow && i == current, tabChars: tabChars)
                        .id(i)
                }
            }
            .opacity(follow && !placed ? 0 : 1)
            .onAppear {
                guard follow else { placed = true; return }
                if let current { proxy.scrollTo(current, anchor: UnitPoint(x: 0, y: ChordHeld.chordsRest)) } else { proxy.scrollTo(-1, anchor: .top) }
                DispatchQueue.main.async { withAnimation(Motion.fade) { placed = true } }
            }
            .onChange(of: current) { _, row in
                // While a chord card is open the lines hold still, so the card stays by its chord.
                guard follow, ChordsModel.shared.openCards == 0 else { return }
                withAnimation(Motion.panel) {
                    if let row { proxy.scrollTo(row, anchor: UnitPoint(x: 0, y: ChordHeld.chordsRest)) } else { proxy.scrollTo(-1, anchor: .top) }
                }
            }
            // And catch up when a card closes.
            .onChange(of: ChordsModel.shared.openCards) { _, open in
                guard follow, open == 0 else { return }
                withAnimation(Motion.panel) {
                    if let current { proxy.scrollTo(current, anchor: UnitPoint(x: 0, y: ChordHeld.chordsRest)) } else { proxy.scrollTo(-1, anchor: .top) }
                }
            }
            // Without times the sheet moves along with the song: the row as far down the sheet as the song is far along
            // stays a third from the top.
            .onChange(of: follow || timeline.rows.isEmpty ? -1 : min(timeline.rows.count - 1, Int(progress * Double(timeline.rows.count)))) { _, row in
                guard row >= 0, ChordsModel.shared.openCards == 0 else { return }
                // A row inside a block of tab: the block's first row, which is the one shown.
                let target = shown.last { $0.index <= row }?.index ?? row
                withAnimation(.easeInOut(duration: 1.2)) { proxy.scrollTo(target, anchor: UnitPoint(x: 0, y: ChordHeld.chordsRest)) }
            }
        }
    }

    /// The rows shown: the sheet's rows, with lines of tab one after another as one block (at its first row's index).
    static func blocks(_ timeline: ChordTimeline) -> [(index: Int, line: ChordSheet.Line)] {
        var out: [(index: Int, line: ChordSheet.Line)] = []
        for (i, row) in timeline.rows.enumerated() {
            if row.line.kind == .tab, i > 0, timeline.rows[i - 1].line.kind == .tab, let last = out.last {
                out[out.count - 1].line = ChordSheet.Line(kind: .tab, parts: [ChordSheet.Part(text: last.line.text + "\n" + row.line.text)])
            } else {
                out.append((i, row.line))
            }
        }
        return out
    }
}

enum LineState { case sung, now, coming }

/// A line of tab in the one monospace size of its sheet: the size at which the sheet's longest tab line (`chars`) just
/// fits the width, between `smallest` and `largest`, so the columns of all its lines stay under each other.
struct TabLine: View {
    let text: String
    let chars: Int
    let largest: CGFloat
    let smallest: CGFloat
    let style: AnyShapeStyle
    @LocalState private var width: CGFloat = 0

    /// The width of one character of the monospaced letter at 10 points.
    private static let perChar = ("0" as NSString).size(withAttributes: [.font: NSFont.monospacedSystemFont(ofSize: 10, weight: .regular)]).width

    var body: some View {
        var trimmed = Substring(text)
        while trimmed.last?.isWhitespace == true { trimmed = trimmed.dropLast() }
        let count = CGFloat(max(chars, trimmed.count, 1))
        let size = width > 0 ? min(largest, max(smallest, 10 * width / (Self.perChar * count))) : largest
        return Text(String(trimmed))
            .font(.system(size: size, design: .monospaced))
            .foregroundStyle(style)
            .lineLimit(1)
            .fixedSize()
            .frame(maxWidth: .infinity, alignment: .leading)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    }
}

/// One row of a chord sheet: a part's name, a line of chords, tab, or words with their chords over them. A row with a
/// time is a place in the song: a click goes there.
struct ChordRow: View {
    let line: ChordSheet.Line
    var time: Double? = nil
    let size: CGFloat
    let state: LineState
    /// The line played now (only when the sheet follows the song).
    var playing = false
    /// The longest tab line of the sheet, for the one size all its tab lines share.
    var tabChars = 0
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false

    private var chordSize: CGFloat { ChordLyricStyle.chordSize(size) }
    /// The line as shown: the same chord one after another stands there once.
    private var shown: ChordSheet.Line { line.withoutRepeats() }

    var body: some View {
        content
            .contentShape(Rectangle())
            .onHover { inside in
                guard time != nil, !Debug.active else { return }
                hovering = inside
                if inside { NSCursor.pointingHand.push() } else { NSCursor.pop() }
            }
            .onTapGesture {
                guard let time else { return }
                model.seek(to: time)
                if !model.isPlaying { model.setPlaying(true) }
            }
            .animation(Motion.fade, value: hovering)
    }

    @ViewBuilder private var content: some View {
        switch line.kind {
        case .section:
            Text(line.text)
                .font(.mix(size * 0.5, .bold))
                .foregroundStyle(state == .now ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tertiary))
                .padding(.top, size * 0.35)
        case .blank:
            Color.clear.frame(height: 1)
        case .tab:
            if let staff = TabStaffView.staff(line.text) {
                // Tab with string lines as a staff in the app's look, not dashes (Mark, 2026-11-30: "past niet bij het thema").
                TabStaffView(staff: staff, size: size, style: textStyle)
            } else {
                // Other tab stays text, every line of the sheet in the one size at which the longest fits (Mark, 2026-11-30:
                // The Middle's intro was cut off on the phone).
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(Array(line.text.components(separatedBy: "\n").enumerated()), id: \.offset) { _, text in
                        TabLine(text: text, chars: tabChars, largest: size * 0.45, smallest: size * 0.3, style: textStyle)
                    }
                }
            }
        case .chords:
            // The chords; bars and N.C. between them and the repeat after them ("×2") small and grey, on the same line,
            // not as words (Mark, 2026-12-02: "x2" stood big under the chords).
            let mark = line.repeatMark
            FlowLayout(spacing: chordSize * 0.9, lineSpacing: 4) {
                ForEach(Array(shown.parts.enumerated()), id: \.offset) { n, part in
                    if let chord = part.chord {
                        ChordName(name: chord, font: .mix(chordSize, .bold), style: chordStyle)
                    }
                    let rest = Self.between(part.text, dropRepeat: mark != nil && n == line.parts.count - 1)
                    if !rest.isEmpty { aside(rest) }
                }
                if let mark { aside(mark) }
            }
        case .words:
            wordsLine
        }
    }

    /// What stands between or after the chords of a line of chords, small and grey, about on the chords' baseline.
    private func aside(_ text: String) -> some View {
        Text(text)
            .font(.mix((chordSize * 0.72).rounded(), .bold))
            .foregroundStyle(.tertiary)
            .padding(.top, chordSize * 0.2)
    }

    /// The text of a part of a line of chords without its spaces, and without the repeat at its end when that is shown
    /// on its own.
    static func between(_ text: String, dropRepeat: Bool) -> String {
        var tokens = text.split(separator: " ").map(String.init)
        if dropRepeat, let last = tokens.last, ChordSheet.Line.repeatMark(last) != nil { tokens.removeLast() }
        return tokens.joined(separator: " ")
    }

    private var wordsLine: some View {
        let hasChords = !line.chords.isEmpty
        return FlowLayout(spacing: size * 0.26, lineSpacing: size * 0.12) {
            ForEach(Array(ChordWords.split(shown.parts).enumerated()), id: \.offset) { _, word in
                HStack(alignment: .top, spacing: 0) {
                    ForEach(Array(word.enumerated()), id: \.offset) { _, piece in
                        VStack(alignment: .leading, spacing: 0) {
                            if hasChords {
                                // The same height over every word, with or without a chord, so all words of the line stand
                                // on one line: the air under a chord was only under words that had one, and those sank a
                                // little (Mark, 2026-12-02: "she's in it to win it", "in" lager).
                                Group {
                                    if let chord = piece.chord {
                                        ChordName(name: chord, font: .mix(chordSize, .bold), style: chordStyle)
                                            .padding(.trailing, chordSize * 0.4)
                                    } else {
                                        Text(" ").font(.mix(chordSize, .bold)).fixedSize()
                                    }
                                }
                                .frame(height: chordRowHeight, alignment: .bottomLeading)
                                .padding(.bottom, 3 * size / 20.7)
                            }
                            Text(piece.text)
                                .font(.mix(size, .bold))
                                .foregroundStyle(textStyle)
                                .fixedSize()
                        }
                    }
                }
            }
        }
    }

    /// One line of chords in their letter: the room over each word of the line.
    private var chordRowHeight: CGFloat { ChordEditorMetrics.chordRow(chordSize) }

    private var textStyle: AnyShapeStyle {
        switch state {
        case .now: AnyShapeStyle(.primary)
        case .sung: hovering ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tertiary)
        case .coming: hovering ? AnyShapeStyle(Color.primary.opacity(0.8)) : AnyShapeStyle(.secondary)
        }
    }

    private var chordStyle: AnyShapeStyle {
        // By default the chords are in the colour of the words, and green on the line played now.
        guard ChordsModel.shared.allGreen else { return playing ? AnyShapeStyle(PP.primary) : textStyle }
        switch state {
        case .now: return AnyShapeStyle(PP.primary)
        case .sung: return AnyShapeStyle(PP.primary.opacity(0.45))
        case .coming: return AnyShapeStyle(PP.primary.opacity(0.75))
        }
    }
}

/// A line's words, each split where a chord falls inside it, so a word and its chords always wrap together.
enum ChordWords {
    struct Piece: Equatable {
        var chord: String?
        var text: String
    }

    static func split(_ parts: [ChordSheet.Part]) -> [[Piece]] {
        var words: [[Piece]] = []
        var word: [Piece] = []
        var pending: String?
        func end() { if !word.isEmpty { words.append(word); word = [] } }
        for part in parts {
            if let chord = part.chord {
                // Two chords with nothing between them: the first stands alone.
                if let earlier = pending { end(); words.append([Piece(chord: earlier, text: "")]) }
                pending = chord
            }
            for character in part.text {
                if character == " " {
                    end()
                } else if let chord = pending {
                    word.append(Piece(chord: chord, text: String(character)))
                    pending = nil
                } else if word.isEmpty {
                    word.append(Piece(text: String(character)))
                } else {
                    word[word.count - 1].text.append(character)
                }
            }
        }
        end()
        if let chord = pending { words.append([Piece(chord: chord, text: "")]) }
        return words
    }
}

/// Lays out its one view at a share of its height (0 nothing, 1 all), bottom aligned, so what only the chords bring grows
/// open between the lyric lines when they come in and closes when they go.
struct GrowLayout: Layout {
    var progress: Double

    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let child = subviews.first else { return .zero }
        let size = child.sizeThatFits(proposal)
        let share = CGFloat(max(0, min(1, progress)))
        return CGSize(width: size.width, height: size.height * share)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard let child = subviews.first else { return }
        let size = child.sizeThatFits(proposal)
        child.place(at: CGPoint(x: bounds.minX, y: bounds.maxY - size.height), proposal: ProposedViewSize(size))
    }
}

/// Lays its views out left to right and starts a new line where the next one doesn't fit.
struct FlowLayout: Layout {
    var spacing: CGFloat
    var lineSpacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = arrange(width: proposal.width ?? .infinity, subviews: subviews)
        let width = rows.map(\.width).max() ?? 0
        let height = rows.map(\.height).reduce(0, +) + lineSpacing * CGFloat(max(0, rows.count - 1))
        return CGSize(width: proposal.width.map { min($0, width) } ?? width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in arrange(width: bounds.width, subviews: subviews) {
            var x = bounds.minX
            for index in row.items {
                let size = subviews[index].sizeThatFits(.unspecified)
                subviews[index].place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
                x += size.width + spacing
            }
            y += row.height + lineSpacing
        }
    }

    private struct Row { var items: [Int] = []; var width: CGFloat = 0; var height: CGFloat = 0 }

    private func arrange(width: CGFloat, subviews: Subviews) -> [Row] {
        var rows: [Row] = []
        var row = Row()
        for index in subviews.indices {
            let size = subviews[index].sizeThatFits(.unspecified)
            let needed = row.items.isEmpty ? size.width : row.width + spacing + size.width
            if !row.items.isEmpty, needed > width {
                rows.append(row)
                row = Row()
            }
            row.width = row.items.isEmpty ? size.width : row.width + spacing + size.width
            row.height = max(row.height, size.height)
            row.items.append(index)
        }
        if !row.items.isEmpty { rows.append(row) }
        return rows
    }
}

// MARK: Controls

/// Over the lyrics, on the right: Chords on or off, and while on the transposition and the capo. A song without chords
/// shows nothing here: Add chords is in its menu (right click, or the three dots).
struct ChordControls: View {
    let song: Song
    @Environment(PlayerModel.self) private var model

    var body: some View {
        let chords = ChordsModel.shared
        HStack(spacing: 8) {
            if let sheet = chords.sheet(for: song) {
                if chords.on {
                    let capo = chords.capo(for: song, sheet: sheet)
                    let shift = chords.transpose(for: song)
                    // Each as wide as its widest state, so it never changes size while you step (Mark, 2026-11-30).
                    ChordStepper(label: "Transpose", value: shift == 0 ? nil : "\(shift > 0 ? "+" : "")\(shift)",
                                 widest: [("Transpose", "-11"), ("Transpose", "+11")],
                                 minus: { chords.setTranspose(shift - 1, for: song) }, plus: { chords.setTranspose(shift + 1, for: song) })
                        .transition(Self.stepperFade)
                    ChordStepper(label: capo == 0 ? "No capo" : "Capo", value: capo == 0 ? nil : "\(capo)",
                                 widest: [("No capo", nil), ("Capo", "11")],
                                 minus: { chords.setCapo(capo - 1, for: song) }, plus: { chords.setCapo(capo + 1, for: song) })
                        .transition(Self.stepperFade)
                }
                // On, it is Spotify's chosen chip: green with black text.
                Button { chords.setOn(!chords.on) } label: {
                    Text("Chords").font(.mix(14, .bold))
                        .foregroundStyle(chords.on ? AnyShapeStyle(Color.black) : AnyShapeStyle(.primary))
                        .padding(.horizontal, 18).frame(height: 40)
                        .background(Capsule().fill(chords.on ? PP.primary : Color.clear))
                        .contentShape(Capsule())
                        .animation(.easeOut(duration: 0.22 * Motion.slow), value: chords.on)
                }
                .buttonStyle(.plain)
                .glassEffect(.regular.interactive(), in: Capsule())
                .help(chords.on ? "Hide chords" : "Show chords")
            }
        }
        .fixedSize()
    }
}

extension ChordControls {
    /// Transpose and Capo only fade (Mark, 2026-11-30: "dat kan gewoon een soort fade zijn"): in 260 ms after 60 ms, out 180 ms.
    static var stepperFade: AnyTransition {
        .asymmetric(insertion: .opacity.animation(.easeOut(duration: 0.26 * Motion.slow).delay(0.06 * Motion.slow)),
                    removal: .opacity.animation(.easeIn(duration: 0.18 * Motion.slow)))
    }
}

/// A label between a minus and a plus, as one glass capsule.
struct ChordStepper: View {
    let label: String
    /// The number, set apart from the word with room between them (Mark, 2026-11-30: "Capo 2" sat too close).
    var value: String? = nil
    /// Its widest states: the label takes their width and sits in the middle, so the capsule keeps one size.
    var widest: [(String, String?)] = []
    let minus: () -> Void
    let plus: () -> Void

    var body: some View {
        HStack(spacing: 2) {
            step("minus", action: minus)
            ZStack {
                ForEach(widest.indices, id: \.self) { i in Self.text(widest[i].0, widest[i].1).hidden() }
                Self.text(label, value)
            }
            .frame(minWidth: 76)
            step("plus", action: plus)
        }
        .padding(.horizontal, 4).frame(height: 40)
        .glassEffect(.regular, in: Capsule())
    }

    private static func text(_ label: String, _ value: String?) -> some View {
        HStack(spacing: 8) {
            Text(label).font(.mix(14, .bold))
            if let value { Text(value).font(.mix(14, .bold)).monospacedDigit() }
        }
    }

    private func step(_ symbol: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 12, weight: .bold))
                .frame(width: 32, height: 32).contentShape(Circle())
        }
        .buttonStyle(.plain)
        .hoverHighlight(radius: 16)
    }
}

/// The song's chords in a row, as they are played now (after capo and transposition).
struct ChordStrip: View {
    let chords: [String]

    var body: some View {
        HStack(spacing: 8) {
            ForEach(chords, id: \.self) { chord in
                ChordName(name: chord, font: .mix(13, .bold), style: AnyShapeStyle(.primary), debugOpen: true)
                    .padding(.horizontal, 12).frame(height: 28)
                    .background(Capsule().fill(Color.primary.opacity(0.1)))
            }
        }
    }
}
