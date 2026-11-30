import SwiftUI
import PixelPlayerKit

/// Chords with the lyrics: on or off (remembered), the chords library (a folder of ChordPro files, for instance one that
/// Syncthing shares with the phone), and per song the capo and how far the sound is transposed.
@MainActor @Observable
final class ChordsModel {
    static let shared = ChordsModel()
    private static let env = ProcessInfo.processInfo.environment

    /// Chords on or off as chosen (the button); `mounted` keeps the chords on screen while they go, `reveal` is how far
    /// they have come in (0 to 1), animated: the plain lyrics give way to the sheet's words in the same place, then the
    /// chords grow open between the lines (Mark, 2026-11-30: "nu is het zomaar ineens").
    var on: Bool { didSet { if !Debug.active { UserDefaults.standard.set(on, forKey: "chords.on") } } }
    var mounted: Bool
    var reveal: Double
    /// Bumped with every arrival or leaving, so the lines keep the one played now in its place meanwhile.
    var revealTick = 0

    static var reduceMotion: Bool { NSWorkspace.shared.accessibilityDisplayShouldReduceMotion }
    /// The chord lines opening (520 ms after 60 ms) and closing (300 ms), as on the phone.
    static func revealCurve(arriving: Bool) -> Animation {
        arriving ? .timingCurve(0.4, 0, 0.2, 1, duration: 0.52 * Motion.slow).delay(0.06 * Motion.slow)
            : .timingCurve(0.4, 0, 0.2, 1, duration: 0.3 * Motion.slow)
    }
    /// The words of the lyrics and of the sheet changing places: short and even, so there is never a moment without
    /// text and never long two texts over each other (Mark, 2026-11-30).
    static var crossfade: Animation { .linear(duration: 0.16 * Motion.slow) }

    /// Chords on or off from the button: animated, or at once with Reduce motion.
    func setOn(_ value: Bool, animated: Bool = true) {
        guard value != on else { return }
        if !animated || Self.reduceMotion {
            on = value; mounted = value; reveal = value ? 1 : 0
            return
        }
        if value {
            // The words change places at once (short crossfade) while the chord lines open.
            reveal = 0
            withAnimation(Self.crossfade) { on = true; mounted = true }
            DispatchQueue.main.async {
                withAnimation(Self.revealCurve(arriving: true)) { self.reveal = 1; self.revealTick += 1 }
            }
        } else {
            // The chord lines close first, then the words change back.
            withAnimation(.easeOut(duration: 0.22 * Motion.slow)) { on = false }
            withAnimation(Self.revealCurve(arriving: false)) {
                reveal = 0; revealTick += 1
            } completion: {
                guard !self.on else { return }
                withAnimation(Self.crossfade) { self.mounted = false }
            }
        }
    }
    /// Every chord in Spotify's green; off (the default), the chords take the colour of the words and the line playing
    /// now has them green.
    var allGreen: Bool { didSet { if !Debug.active { UserDefaults.standard.set(allGreen, forKey: "chords.allGreen") } } }
    /// The folder the chords are kept in; nil is the app's own folder.
    private(set) var chosenFolder: URL?
    private(set) var entries: [ChordLibrary.Entry] = []
    /// Per song (by artist and title), remembered on this Mac.
    /// Your own capo and transposition per song as set on this Mac (with when), and as set on any device (from the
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

    private init() {
        let defaults = UserDefaults.standard
        let startOn = Debug.active ? false : defaults.bool(forKey: "chords.on")
        on = startOn
        // Opening the lyrics with chords on shows them at once; only switching animates.
        mounted = startOn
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
                self.entries = read.entries
                self.sharedPlays = others
                self.found.removeAll()
                self.timelines.removeAll()
                // This Mac's own file, also the first time a folder is chosen (it takes along what was set before).
                self.writePlays()
            }
        }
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

    /// Keeps this Mac's capo and transposition: in its settings, and in its own file in a chosen chords folder.
    private func writePlays() {
        guard !Debug.active || Self.env["PP_CHORDS_FOLDER"] != nil else { return }
        if !Debug.active { UserDefaults.standard.set(PlayStates.encode(plays, device: Self.device.name), forKey: "chords.play") }
        guard let folder = chosenFolder else { return }
        let states = plays, device = Self.device
        Task.detached(priority: .utility) { try? PlayStates.write(states, device: device.name, id: device.id, folder: folder) }
    }

    /// The newest capo and transposition for a song, of this Mac and the other devices.
    private func play(for song: Song) -> PlayStates.State? {
        let key = Self.songKey(song)
        return PlayStates.merge([plays[key].map { [key: $0] } ?? [:], sharedPlays[key].map { [key: $0] } ?? [:]])[key]
    }

    private func setPlay(_ song: Song, capo: Int?, transpose: Int) {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        plays[Self.songKey(song)] = PlayStates.State(capo: capo, transpose: transpose, changed: max(now, (play(for: song)?.changed ?? 0) + 1))
        timelines.removeAll()
        writePlays()
    }

    private var found: [String: ChordLibrary.Entry?] = [:]

    /// The library's sheet for a song, found by its title and artist. Remembered until the folder is read again.
    func entry(for song: Song) -> ChordLibrary.Entry? {
        if let known = found[song.id] { return known }
        let entry = ChordMatch.sheet(for: song.chordKey, in: entries)
        found[song.id] = .some(entry)
        return entry
    }

    func sheet(for song: Song) -> ChordSheet? {
        if Library.shared.isSample, song.title == "Blue Hour", entries.isEmpty { return ChordPro.parse(sampleChordPro) }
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
    func setCapo(_ value: Int, for song: Song) {
        setPlay(song, capo: min(max(value, 0), 11), transpose: transpose(for: song))
    }
    func setTranspose(_ value: Int, for song: Song) {
        setPlay(song, capo: play(for: song)?.capo, transpose: min(max(value, -11), 11))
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
        return sheet.shapes(capo: capo(for: song, sheet: sheet), transpose: transpose(for: song))
    }

    private var timelines: [String: ChordTimeline] = [:]

    /// The song's chords laid along its lyrics, worked out once per song, capo, transposition and lyrics, not on every
    /// tick of the position.
    func timeline(for song: Song, lyrics: Lyrics?) -> ChordTimeline? {
        guard let sheet = shapes(for: song) else { return nil }
        let key = "\(song.id)|\(capo(for: song, sheet: sheet))|\(transpose(for: song))|\(lyrics?.lines.count ?? -1)|\(lyrics?.lines.first?.time ?? -1)"
        if let known = timelines[key] { return known }
        let made = ChordTimeline.make(sheet: sheet, lyrics: lyrics, duration: Double(song.seconds))
        timelines[key] = made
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
[G] [D] [Em] [C]

{comment: Verse 1}
[G]The streetlights hum a [D]quiet tune
The [Em]city folds into the [C]blue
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
let sampleTimedLyrics = Lyrics(lines: sampleLyrics.enumerated().map { Lyrics.Line(time: 8 + Double($0.offset) * 4, text: $0.element) })

// MARK: The lines

/// Chord names in small over the words, each over the letter it is played on; the line played now in full colour, the
/// way the lyrics show it. Synced lyrics give the times; without them the sheet is shown whole.
struct ChordLines: View {
    let timeline: ChordTimeline
    let current: Int?
    /// How far the song is (0 to 1), so an untimed sheet scrolls along with it.
    var progress: Double = 0
    var size: CGFloat = 30
    /// Hidden until scrolled to the line played now, when the lyrics open with chords on. Switched on, it shows at once:
    /// its words take the place of the lyrics' words, so there is never a moment without text.
    @LocalState private var placed = ChordsModel.shared.reveal < 1

    var body: some View {
        let follow = timeline.synced
        ScrollViewReader { proxy in
            // The same spacing and resting place as the plain lyrics, so the words land where the lyrics were.
            VStack(alignment: .leading, spacing: 0) {
                if follow {
                    Color.clear
                        .containerRelativeFrame(.vertical) { height, _ in max(0, height * 0.35 - size * 0.55) }
                        .id(-1)
                }
                ForEach(timeline.rows.indices, id: \.self) { i in
                    let row = timeline.rows[i]
                    // The gap before a line: the lyrics' gap before words, and before what only the chords bring (part
                    // names, chord lines, blank lines, tab) a gap that grows with them, so the words start where the
                    // lyrics' words were.
                    let words = row.line.kind == .words
                    ChordRow(row: row, size: size,
                             state: !follow || i == current ? .now : i < (current ?? -1) ? .sung : .coming,
                             playing: follow && i == current, reveal: ChordsModel.shared.reveal)
                        .padding(.top, i == 0 && !follow ? 0 : size * 0.55 * (words ? 1 : ChordsModel.shared.reveal))
                        .id(i)
                }
            }
            .opacity(follow && !placed ? 0 : 1)
            .onAppear {
                guard follow else { placed = true; return }
                if let current { proxy.scrollTo(current, anchor: UnitPoint(x: 0, y: 0.35)) } else { proxy.scrollTo(-1, anchor: .top) }
                DispatchQueue.main.async { withAnimation(Motion.fade) { placed = true } }
            }
            .onChange(of: current) { _, row in
                // While a chord card is open the lines hold still, so the card stays by its chord.
                guard follow, ChordsModel.shared.openCards == 0 else { return }
                withAnimation(Motion.panel) {
                    if let row { proxy.scrollTo(row, anchor: UnitPoint(x: 0, y: 0.35)) } else { proxy.scrollTo(-1, anchor: .top) }
                }
            }
            // While the chords grow open or close, the line played now stays where it is: the scroll moves along with
            // the same curve.
            .onChange(of: ChordsModel.shared.revealTick) { _, _ in
                guard follow, let current else { return }
                withAnimation(ChordsModel.revealCurve(arriving: ChordsModel.shared.reveal > 0.5)) {
                    proxy.scrollTo(current, anchor: UnitPoint(x: 0, y: 0.35))
                }
            }
            // And catch up when a card closes.
            .onChange(of: ChordsModel.shared.openCards) { _, open in
                guard follow, open == 0 else { return }
                withAnimation(Motion.panel) {
                    if let current { proxy.scrollTo(current, anchor: UnitPoint(x: 0, y: 0.35)) } else { proxy.scrollTo(-1, anchor: .top) }
                }
            }
            // Without times the sheet moves along with the song: the row as far down the sheet as the song is far along
            // stays a third from the top.
            .onChange(of: follow || timeline.rows.isEmpty ? -1 : min(timeline.rows.count - 1, Int(progress * Double(timeline.rows.count)))) { _, row in
                guard row >= 0, ChordsModel.shared.openCards == 0 else { return }
                withAnimation(.easeInOut(duration: 1.2)) { proxy.scrollTo(row, anchor: UnitPoint(x: 0, y: 0.35)) }
            }
        }
    }
}

enum LineState { case sung, now, coming }

/// One row of a chord sheet: a part's name, a line of chords, or words with their chords over them.
private struct ChordRow: View {
    let row: ChordTimeline.Row
    let size: CGFloat
    let state: LineState
    /// The line played now (only when the sheet follows the song).
    var playing = false
    /// How far the chords have come in: what only the chords bring (their names, part names, chord lines) grows from
    /// nothing; the words stand as they are.
    var reveal: Double = 1
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false

    private var chordSize: CGFloat { (size * 0.52).rounded() }

    var body: some View {
        content
            .contentShape(Rectangle())
            .onHover { inside in
                guard row.time != nil, !Debug.active else { return }
                hovering = inside
                if inside { NSCursor.pointingHand.push() } else { NSCursor.pop() }
            }
            .onTapGesture {
                guard let time = row.time else { return }
                model.seek(to: time)
                if !model.isPlaying { model.setPlaying(true) }
            }
            .animation(Motion.fade, value: hovering)
    }

    @ViewBuilder private var content: some View {
        let line = row.line
        switch line.kind {
        case .section:
            GrowLayout(progress: reveal) {
                Text(line.text)
                    .font(.mix(size * 0.5, .bold))
                    .foregroundStyle(state == .now ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tertiary))
                    .padding(.top, size * 0.35)
            }
            .opacity(reveal * reveal)
        case .blank:
            Color.clear.frame(height: 1)
        case .tab:
            GrowLayout(progress: reveal) {
                Text(line.text)
                    .font(.system(size: size * 0.45, design: .monospaced))
                    .foregroundStyle(.secondary)
                    .fixedSize()
            }
            .opacity(reveal * reveal)
        case .chords:
            GrowLayout(progress: reveal) {
                chordLine(line)
            }
            .opacity(reveal * reveal)
        case .words:
            wordsLine(line)
        }
    }

    private func chordLine(_ line: ChordSheet.Line) -> some View {
            FlowLayout(spacing: chordSize * 0.9, lineSpacing: 4) {
                ForEach(Array(line.parts.enumerated()), id: \.offset) { _, part in
                    if let chord = part.chord {
                        ChordName(name: chord, font: .mix(chordSize, .bold), style: chordStyle)
                    }
                    let rest = part.text.trimmingCharacters(in: .whitespaces)
                    if !rest.isEmpty {
                        Text(rest).font(.mix(chordSize, .bold)).foregroundStyle(textStyle)
                    }
                }
            }
    }

    @ViewBuilder private func wordsLine(_ line: ChordSheet.Line) -> some View {
            let hasChords = !line.chords.isEmpty
            FlowLayout(spacing: size * 0.26, lineSpacing: size * 0.12) {
                ForEach(Array(ChordWords.split(line.parts).enumerated()), id: \.offset) { _, word in
                    HStack(alignment: .top, spacing: 0) {
                        ForEach(Array(word.enumerated()), id: \.offset) { _, piece in
                            VStack(alignment: .leading, spacing: 0) {
                                if hasChords {
                                    // The chord comes down onto its syllable as its line grows open.
                                    GrowLayout(progress: reveal, widthToo: true) {
                                        if let chord = piece.chord {
                                            ChordName(name: chord, font: .mix(chordSize, .bold), style: chordStyle)
                                                .padding(.trailing, chordSize * 0.4)
                                        } else {
                                            Text(" ").font(.mix(chordSize, .bold)).fixedSize()
                                        }
                                    }
                                    .opacity(reveal * reveal)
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


/// Lays out its one view at a share of its height (0 nothing, 1 all), bottom aligned, so the chords grow open between the
/// lines when they come in and close when they go. With `widthToo` it takes no room across either until it grows, so the
/// words stand where the plain lyrics had them.
struct GrowLayout: Layout {
    var progress: Double
    var widthToo = false

    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let child = subviews.first else { return .zero }
        let size = child.sizeThatFits(proposal)
        let share = CGFloat(max(0, min(1, progress)))
        return CGSize(width: widthToo ? size.width * share : size.width, height: size.height * share)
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
private struct ChordStepper: View {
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
