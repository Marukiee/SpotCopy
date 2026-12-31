import Foundation

/// The chords library: one ChordPro file per song in a folder of the user's choosing (a Syncthing folder shared with the
/// phone, for instance). The file name doesn't matter: a sheet is found by the title and artist written inside it.
/// Nothing is written to the music files or the server.
public struct ChordLibrary: Sendable {
    public struct Entry: Equatable, Sendable {
        public var file: URL
        public var sheet: ChordSheet
        /// Made by the chord tool (tools/akkoorden-herkennen) and not approved yet: its first line is the tool's mark. It
        /// shows with its song, but stays out of Songs with chords until approved (as on the phone, Mark 2026-12-02).
        public var auto = false

        public init(file: URL, sheet: ChordSheet, auto: Bool = false) {
            self.file = file
            self.sheet = sheet
            self.auto = auto
        }
    }

    /// The first line of a sheet the chord tool made, until it is approved.
    public static let autoMark = "# automatisch gemaakt"

    public static func isAuto(_ text: String) -> Bool {
        (text.hasPrefix("\u{FEFF}") ? String(text.dropFirst()) : text).hasPrefix(autoMark)
    }

    /// A tool-made sheet approved: the same text without its first lines that start with # (the mark and what the tool
    /// noted), so it counts as a real sheet. Nil for a text without the mark.
    public static func approved(_ text: String) -> String? {
        guard isAuto(text) else { return nil }
        let lines = (text.hasPrefix("\u{FEFF}") ? String(text.dropFirst()) : text).components(separatedBy: "\n")
        return lines.drop { $0.hasPrefix("#") }.joined(separator: "\n")
    }

    /// Approves a tool-made sheet in its own file; what was there is kept as a version.
    public func approve(_ file: URL, now: Date = Date()) throws {
        guard let text = try? String(contentsOf: file, encoding: .utf8), let approved = Self.approved(text) else { return }
        try write(approved, to: file, now: now)
    }

    public let folder: URL
    public static let extensions: Set<String> = ["cho", "chopro", "chordpro", "crd", "pro"]

    public init(folder: URL) {
        self.folder = folder
    }

    /// Every sheet in the folder (not in subfolders). A file read before and not changed since comes from [cache]
    /// instead of being read again. Syncthing's conflict copies are left out: they would compete with the real sheet.
    public func load(cache: [String: (Date, Entry)] = [:]) -> (entries: [Entry], cache: [String: (Date, Entry)]) {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        var entries: [Entry] = []
        var kept: [String: (Date, Entry)] = [:]
        for name in names.sorted() where Self.extensions.contains((name as NSString).pathExtension.lowercased()) && !name.hasPrefix(".") && !name.contains(".sync-conflict-") {
            let file = folder.appendingPathComponent(name)
            let changed = (try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            if let known = cache[name], known.0 == changed {
                entries.append(known.1)
                kept[name] = known
                continue
            }
            guard let data = try? Data(contentsOf: file), let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .windowsCP1252) else { continue }
            let sheet = ChordPro.parse(text)
            guard !sheet.isEmpty else { continue }
            let entry = Entry(file: file, sheet: sheet, auto: Self.isAuto(text))
            entries.append(entry)
            kept[name] = (changed, entry)
        }
        return (entries, kept)
    }

    public func load() -> [Entry] { load(cache: [:]).entries }

    /// Saves a sheet for a song: its title, artist, album and length go in the file, so it is found again after the file
    /// is renamed. An earlier file of the same song is replaced.
    @discardableResult
    public func save(_ sheet: ChordSheet, for song: TrackKey, replacing earlier: URL? = nil) throws -> URL {
        var sheet = sheet
        sheet.title = song.title
        sheet.artist = song.artist
        sheet.album = song.album.isEmpty ? nil : song.album
        sheet.duration = song.durationMs > 0 ? song.durationMs / 1000 : nil
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = earlier ?? folder.appendingPathComponent(Self.fileName(title: song.title, artist: song.artist) { [folder] name in
            FileManager.default.fileExists(atPath: folder.appendingPathComponent(name).path)
        })
        try write(ChordPro.format(sheet), to: file)
        return file
    }

    /// Writes a chord file, keeping what was there first as a version (nothing is lost by saving). The same text again
    /// makes no version and writes nothing.
    public func write(_ text: String, to file: URL, now: Date = Date()) throws {
        if let old = try? String(contentsOf: file, encoding: .utf8) {
            if old == text { return }
            try versions.keep(old, of: file, now: now)
        }
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data(text.utf8).write(to: file, options: .atomic)
    }

    /// Takes a chord file away, keeping its last text as a version first, so History can bring it back.
    public func remove(_ file: URL, now: Date = Date()) throws {
        if let old = try? String(contentsOf: file, encoding: .utf8) { try versions.keep(old, of: file, now: now) }
        try FileManager.default.removeItem(at: file)
    }

    /// Puts an old version back as the song's file, keeping what is there now as a version first.
    public func restore(_ version: ChordVersions.Version, to file: URL, now: Date = Date()) throws {
        let text = try String(contentsOf: version.file, encoding: .utf8)
        try write(text, to: file, now: now)
    }

    public var versions: ChordVersions { ChordVersions(folder: folder) }

    /// "Artist, Title.cho", without the signs file systems refuse; a number added when the name is taken.
    public static func fileName(title: String, artist: String, taken: (String) -> Bool = { _ in false }) -> String {
        let base = [artist, title].filter { !$0.isEmpty }.joined(separator: ", ")
        let clean = String(base.map { "/\\:*?\"<>|".contains($0) || $0.isNewline ? " " : $0 }).trimmingCharacters(in: .whitespaces)
        let stem = clean.isEmpty ? "Chords" : String(clean.prefix(120))
        var name = stem + ".cho"
        var n = 2
        while taken(name) { name = "\(stem) \(n).cho"; n += 1 }
        return name
    }
}

extension ChordMatch {
    /// The sheet as saved for a song: its title, artist, album and length written in.
    public static func forSong(_ sheet: ChordSheet, _ song: TrackKey) -> ChordSheet {
        var sheet = sheet
        sheet.title = song.title; sheet.artist = song.artist
        sheet.album = song.album.isEmpty ? nil : song.album; sheet.duration = song.durationMs > 0 ? song.durationMs / 1000 : nil
        return sheet
    }
}

/// Which sheet belongs to which song: by title and artist, compared loosely (case, accents, signs, "(Live)" and
/// "feat." left out, one letter difference allowed), then the same album and the nearest length among several.
public enum ChordMatch {
    /// A real sheet before one the chord tool made, for the same song (the tool takes its own away once a real one is
    /// there, on its next run).
    public static func best(for song: TrackKey, in entries: [ChordLibrary.Entry]) -> ChordLibrary.Entry? {
        sheet(for: song, in: entries.filter { !$0.auto }) ?? sheet(for: song, in: entries.filter(\.auto))
    }

    public static func sheet(for song: TrackKey, in entries: [ChordLibrary.Entry]) -> ChordLibrary.Entry? {
        let candidates = entries.compactMap { entry -> (entry: ChordLibrary.Entry, rank: Int)? in
            guard let rank = rank(title: entry.sheet.title ?? "", artist: entry.sheet.artist ?? "", song: song) else { return nil }
            return (entry, rank)
        }
        guard let best = candidates.map(\.rank).min() else { return nil }
        let pool = candidates.filter { $0.rank == best }.map(\.entry)
        let album = TextMatch.fold(song.album)
        let sameAlbum = pool.filter { TextMatch.fold($0.sheet.album ?? "") == album }
        let finalists = sameAlbum.isEmpty ? pool : sameAlbum
        return finalists.min { a, b in
            abs((a.sheet.duration ?? 0) * 1000 - song.durationMs) < abs((b.sheet.duration ?? 0) * 1000 - song.durationMs)
        }
    }

    /// The song of the library a sheet goes with (for an import), the same rules the other way round.
    public static func song(title: String, artist: String, in songs: [TrackKey]) -> TrackKey? {
        SongIndex(songs).song(title: title, artist: artist)
    }

    /// The library's songs with their titles and artists folded once, so an import of hundreds of files doesn't fold
    /// a thousand songs again for every file.
    public struct SongIndex: Sendable {
        struct Prepared: Sendable {
            let song: TrackKey
            let foldArtist: String, looseArtist: String, artistWords: [String], titleWords: [String]
        }
        let items: [Prepared]
        let byFold: [String: [Int]]
        let byLoose: [String: [Int]]

        public init(_ songs: [TrackKey]) {
            items = songs.map { song in
                Prepared(song: song, foldArtist: TextMatch.fold(song.artist), looseArtist: TextMatch.loose(song.artist),
                         artistWords: ChordTimeline.words(song.artist), titleWords: ChordTimeline.words(TextMatch.loose(song.title)))
            }
            byFold = Dictionary(grouping: songs.indices, by: { TextMatch.fold(songs[$0].title) })
            byLoose = Dictionary(grouping: songs.indices, by: { TextMatch.loose(songs[$0].title) })
        }

        /// The same title first, then without brackets and feat., then a letter or so different; the artist must match.
        public func song(title: String, artist: String) -> TrackKey? {
            guard !title.isEmpty else { return nil }
            let fold = TextMatch.fold(artist), loose = TextMatch.loose(artist), words = ChordTimeline.words(artist)
            func artistOK(_ p: Prepared) -> Bool {
                artist.isEmpty || TextMatch.contains(fold, p.foldArtist) || TextMatch.contains(loose, p.looseArtist)
                    || ChordTimeline.likeness(words, p.artistWords) >= 0.8
            }
            if let hit = byFold[TextMatch.fold(title)]?.first(where: { artistOK(items[$0]) }) { return items[hit].song }
            let looseTitle = TextMatch.loose(title)
            if !looseTitle.isEmpty, let hit = byLoose[looseTitle]?.first(where: { artistOK(items[$0]) }) { return items[hit].song }
            let titleWords = ChordTimeline.words(looseTitle)
            guard !titleWords.isEmpty else { return nil }
            return items.first { artistOK($0) && ChordTimeline.likeness(titleWords, $0.titleWords) >= 0.85 }?.song
        }
    }

    /// 0 the same title, 1 the same without brackets and feat., 2 a letter or so different; nil not this song. The
    /// artist must match too (one inside the other, as "Odile Brandt" and "Odile Brandt Trio"), unless the sheet has none.
    public static func rank(title: String, artist: String, song: TrackKey) -> Int? {
        let artistOK = artist.isEmpty
            || TextMatch.contains(TextMatch.fold(artist), TextMatch.fold(song.artist))
            || TextMatch.contains(TextMatch.loose(artist), TextMatch.loose(song.artist))
            || ChordTimeline.likeness(ChordTimeline.words(artist), ChordTimeline.words(song.artist)) >= 0.8
        guard artistOK, !title.isEmpty else { return nil }
        if TextMatch.fold(title) == TextMatch.fold(song.title) { return 0 }
        let loose = TextMatch.loose(title)
        if !loose.isEmpty, loose == TextMatch.loose(song.title) { return 1 }
        let a = ChordTimeline.words(TextMatch.loose(title)), b = ChordTimeline.words(TextMatch.loose(song.title))
        if !a.isEmpty, ChordTimeline.likeness(a, b) >= 0.85 { return 2 }
        return nil
    }
}

/// Chord files handed over in one go (a folder from Ultimate Guitar exports): plain text as copied, ChordPro, or JSON
/// as export scripts write it. Each file can hold one sheet, or several (a JSON list).
public enum ChordImport {
    public struct Found: Equatable, Sendable {
        public var file: String
        public var title: String
        public var artist: String
        public var sheet: ChordSheet
        /// A list of saved tabs with links but without the chords themselves (what some export scripts give).
        public var onlyLink = false
    }

    public static let extensions: Set<String> = ChordLibrary.extensions.union(["txt", "json", "text"])

    /// The sheets in one file. Title and artist come from the sheet, else from the file name ("Artist - Title.txt").
    public static func read(name: String, text: String) -> [Found] {
        let stem = (name as NSString).deletingPathExtension
        if (name as NSString).pathExtension.lowercased() == "json" || text.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("{")
            || text.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("[") {
            if let data = text.data(using: .utf8), let json = try? JSONSerialization.jsonObject(with: data) {
                let items = (json as? [Any]) ?? [json]
                return items.compactMap { item in
                    guard let object = item as? [String: Any] else { return nil }
                    guard let content = string(object, contentKeys) else {
                        // A saved tab with a title and a link but no chords: listed, so the import can say what is missing.
                        guard let title = string(object, titleKeys) else { return nil }
                        return Found(file: name, title: clean(title), artist: string(object, artistKeys) ?? "", sheet: ChordSheet(lines: []), onlyLink: true)
                    }
                    var sheet = ChordText.sheet(from: content)
                    if let capo = number(object, ["capo"]), sheet.capo == 0 { sheet.capo = capo }
                    if sheet.key == nil, let key = string(object, ["tonality_name", "tonality", "key"]), Chord.isChord(key) { sheet.key = key }
                    let title = string(object, titleKeys) ?? sheet.title ?? fromName(stem).title
                    let artist = string(object, artistKeys) ?? sheet.artist ?? fromName(stem).artist
                    return Found(file: name, title: clean(title), artist: artist, sheet: sheet)
                }
            }
        }
        let sheet = ChordText.sheet(from: text)
        let named = fromName(stem)
        return [Found(file: name, title: clean(sheet.title ?? named.title), artist: sheet.artist ?? named.artist, sheet: sheet)]
    }

    static let titleKeys = ["song_name", "songName", "title", "song", "name"]
    static let artistKeys = ["artist_name", "artistName", "artist", "band_name", "band"]
    static let contentKeys = ["content", "tab_view.wiki_tab.content", "wiki_tab.content", "tab.content", "chords", "text", "body", "tab", "lyrics"]

    /// A value by key, also one level or two down ("tab_view.wiki_tab.content").
    static func value(_ object: [String: Any], _ path: String) -> Any? {
        var current: Any? = object
        for key in path.split(separator: ".") { current = (current as? [String: Any])?[String(key)] }
        return current
    }

    static func string(_ object: [String: Any], _ keys: [String]) -> String? {
        for key in keys {
            if let text = value(object, key) as? String, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return text }
        }
        return nil
    }

    static func number(_ object: [String: Any], _ keys: [String]) -> Int? {
        for key in keys {
            if let n = value(object, key) as? Int { return n }
            if let text = value(object, key) as? String, let n = Int(text.filter(\.isNumber)) { return n }
        }
        return nil
    }

    /// "Artist - Title", "Title by Artist", or just the title; "(Chords)" and "Chords" at the end are left off.
    static func fromName(_ stem: String) -> (title: String, artist: String) {
        let name = stem.replacingOccurrences(of: "_", with: " ")
        if let range = name.range(of: " - ") { return (String(name[range.upperBound...]), String(name[..<range.lowerBound])) }
        if let range = name.range(of: " by ", options: .caseInsensitive) { return (String(name[..<range.lowerBound]), String(name[range.upperBound...])) }
        return (name, "")
    }

    /// Without "Chords", "Tab" or "(ver 2)" that chord sites add to a title.
    static func clean(_ title: String) -> String {
        var text = title
        for pattern in ["\\s*\\((chords|tab|tabs|ver(sion)?\\.? ?[0-9]+|acoustic chords)\\)\\s*$", "\\s+(chords|tab|tabs)\\s*$"] {
            text = text.replacingOccurrences(of: pattern, with: "", options: [.regularExpression, .caseInsensitive])
        }
        return text.trimmingCharacters(in: .whitespaces)
    }
}

extension ChordImport {
    /// What happened to one sheet of an import.
    public struct Outcome: Equatable, Sendable {
        public var file: String
        /// "Title • Artist" of the song it went with.
        public var song: String?
        public var problem: String?
        /// Kept under its own name because no song was found: linkable by hand.
        public var saved: URL?
    }

    /// Reads chord files (or every file in folders), saves each with the song of the library it goes with, and says
    /// what happened. Runs anywhere (not on the main thread): reads the folder once and keeps what it saved in memory.
    public static func run(_ urls: [URL], into library: ChordLibrary, songs: [TrackKey]) -> [Outcome] {
        var files: [URL] = []
        for url in urls {
            var isFolder: ObjCBool = false
            if FileManager.default.fileExists(atPath: url.path, isDirectory: &isFolder), isFolder.boolValue {
                files += ((try? FileManager.default.contentsOfDirectory(atPath: url.path)) ?? []).sorted().map { url.appendingPathComponent($0) }
            } else {
                files.append(url)
            }
        }
        let index = ChordMatch.SongIndex(songs)
        var entries = library.load()
        var out: [Outcome] = []
        for file in files where extensions.contains(file.pathExtension.lowercased()) && !file.lastPathComponent.hasPrefix(".") {
            let name = file.lastPathComponent
            guard let data = try? Data(contentsOf: file), let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .windowsCP1252) else {
                out.append(Outcome(file: name, problem: "Couldn\u{2019}t be read")); continue
            }
            let sheets = read(name: name, text: text)
            if sheets.isEmpty { out.append(Outcome(file: name, problem: "No chord sheet in this file")) }
            for found in sheets {
                let label = sheets.count > 1 ? "\(name): \(found.title)" : name
                if found.onlyLink {
                    out.append(Outcome(file: label, problem: "Only a link to the tab, not the chords: paste them with Add chords"))
                } else if found.sheet.isEmpty {
                    out.append(Outcome(file: label, problem: found.sheet.lines.contains { $0.kind == .tab } ? "Only tablature, no chords" : "No chords in this file"))
                } else if let song = index.song(title: found.title, artist: found.artist) {
                    let earlier = ChordMatch.sheet(for: song, in: entries)
                    if let file = try? library.save(found.sheet, for: song, replacing: earlier?.file) {
                        var saved = found.sheet
                        saved.title = song.title; saved.artist = song.artist
                        saved.album = song.album.isEmpty ? nil : song.album; saved.duration = song.durationMs > 0 ? song.durationMs / 1000 : nil
                        entries.removeAll { $0.file == file }
                        entries.append(ChordLibrary.Entry(file: file, sheet: saved))
                    }
                    out.append(Outcome(file: label, song: "\(song.title) \u{2022} \(song.artist)"))
                } else {
                    // Kept under its own name: it links by itself once the song is in the library, or by hand now.
                    let saved = try? library.save(found.sheet, for: TrackKey(id: "", title: found.title, artist: found.artist, album: "", durationMs: 0))
                    let who = found.artist.isEmpty ? "" : " by \(found.artist)"
                    out.append(Outcome(file: label, problem: "No song called \u{201C}\(found.title)\u{201D}\(who) in your library", saved: saved))
                }
            }
        }
        return out
    }
}

/// Old versions of the chord files: every time a file is saved over, removed or restored, its text from before goes into
/// `.versies/<file name without .cho>/<date and time>.cho` in the chords folder. The folder starts with a dot, so readers
/// of the chords folder pass it by, and Syncthing takes it along to the other devices. At most `limit` per song.
public struct ChordVersions: Sendable {
    public struct Version: Equatable, Sendable {
        public var file: URL
        public var date: Date
    }

    public static let folderName = ".versies"
    public static let limit = 100
    public let folder: URL

    public init(folder: URL) {
        self.folder = folder
    }

    /// The versions folder of one chord file.
    public func folder(for file: URL) -> URL {
        folder.appendingPathComponent(Self.folderName).appendingPathComponent(file.deletingPathExtension().lastPathComponent)
    }

    /// "2026-11-30 14.05.12.cho": local time, sortable, without signs file systems refuse.
    public static func name(for date: Date) -> String {
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.dateFormat = "yyyy-MM-dd HH.mm.ss"
        return format.string(from: date) + ".cho"
    }

    /// The second version within one second is "... 2.cho": its number, 1 without.
    static func number(_ file: URL) -> Int {
        Int(file.deletingPathExtension().lastPathComponent.dropFirst(19).trimmingCharacters(in: .whitespaces)) ?? 1
    }

    public static func date(of name: String) -> Date? {
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.dateFormat = "yyyy-MM-dd HH.mm.ss"
        return format.date(from: String((name as NSString).deletingPathExtension.prefix(19)))
    }

    /// Keeps a text as the newest version of a file, unless the newest version already says the same. Old versions past
    /// the limit go.
    @discardableResult
    public func keep(_ text: String, of file: URL, now: Date = Date()) throws -> URL? {
        let dir = folder(for: file)
        let existing = list(dir)
        if let newest = existing.first, (try? String(contentsOf: newest.file, encoding: .utf8)) == text { return nil }
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var name = Self.name(for: now)
        var n = 2
        while FileManager.default.fileExists(atPath: dir.appendingPathComponent(name).path) {
            name = (Self.name(for: now) as NSString).deletingPathExtension + " \(n).cho"
            n += 1
        }
        let target = dir.appendingPathComponent(name)
        try Data(text.utf8).write(to: target, options: .atomic)
        for old in list(dir).dropFirst(Self.limit) { try? FileManager.default.removeItem(at: old.file) }
        return target
    }

    /// The versions of a file, newest first.
    public func list(for file: URL) -> [Version] { list(folder(for: file)) }

    /// Every chord file that has versions, also ones that are gone (as the file they were in).
    public func files() -> [URL] {
        let root = folder.appendingPathComponent(Self.folderName)
        let names = (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []
        return names.filter { !$0.hasPrefix(".") }.sorted().map { folder.appendingPathComponent($0 + ".cho") }
    }

    func list(_ dir: URL) -> [Version] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []
        return names.filter { ($0 as NSString).pathExtension.lowercased() == "cho" && !$0.hasPrefix(".") }
            .compactMap { name in Self.date(of: name).map { Version(file: dir.appendingPathComponent(name), date: $0) } }
            .sorted { $0.date != $1.date ? $0.date > $1.date : Self.number($0.file) > Self.number($1.file) }
    }
}

/// Your own capo, transposition and Simplify per song, the same on every device: each device writes its own file
/// `.spotcopy/speelstand-<device>.json` in the chords folder and reads those of the others; per song the newest change
/// wins. One file per device, so Syncthing never has two devices writing the same file (no conflict copies). The folder
/// starts with a dot, so readers of the chords folder pass it by.
public enum PlayStates {
    public struct State: Equatable, Sendable {
        /// The capo you play with; nil is the sheet's own.
        public var capo: Int?
        public var transpose: Int
        /// Every chord as its plain chord.
        public var simplify: Bool
        /// When it was changed, in milliseconds since 1970.
        public var changed: Int64

        public init(capo: Int?, transpose: Int, simplify: Bool = false, changed: Int64) {
            self.capo = capo
            self.transpose = transpose
            self.simplify = simplify
            self.changed = changed
        }
    }

    public static let folderName = ".spotcopy"
    public static let prefix = "speelstand-"

    /// The key of a song: folded artist and title, "kestrel bay|night signal".
    public static func key(artist: String, title: String) -> String { TextMatch.fold(artist) + "|" + TextMatch.fold(title) }

    /// "speelstand-Maruks-MacBook-Pro-3f2a9c.json": the device's name (only letters, digits and hyphens) and its own id.
    public static func fileName(device: String, id: String) -> String {
        let name = device.map { $0.isLetter || $0.isNumber ? String($0) : "-" }.joined()
            .split(separator: "-").joined(separator: "-")
        return prefix + (name.isEmpty ? "device" : String(name.prefix(40))) + "-" + id + ".json"
    }

    /// {"device": "...", "songs": {"artist|title": {"capo": 2, "transpose": -1, "simplify": true, "changed": 1764500000000}}};
    /// without "simplify" it is off.
    public static func encode(_ states: [String: State], device: String) -> Data {
        var songs: [String: Any] = [:]
        for (key, state) in states {
            var entry: [String: Any] = ["transpose": state.transpose, "changed": state.changed]
            if let capo = state.capo { entry["capo"] = capo }
            if state.simplify { entry["simplify"] = true }
            songs[key] = entry
        }
        return (try? JSONSerialization.data(withJSONObject: ["device": device, "songs": songs], options: [.sortedKeys, .prettyPrinted])) ?? Data()
    }

    public static func decode(_ data: Data) -> [String: State] {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let songs = object["songs"] as? [String: Any] else { return [:] }
        var out: [String: State] = [:]
        for (key, value) in songs {
            guard let entry = value as? [String: Any] else { continue }
            let changed = (entry["changed"] as? NSNumber)?.int64Value ?? 0
            out[key] = State(capo: (entry["capo"] as? NSNumber)?.intValue, transpose: (entry["transpose"] as? NSNumber)?.intValue ?? 0,
                             simplify: (entry["simplify"] as? NSNumber)?.boolValue ?? false, changed: changed)
        }
        return out
    }

    /// Per song the newest change of all devices; on the same moment, the one listed first.
    public static func merge(_ all: [[String: State]]) -> [String: State] {
        var out: [String: State] = [:]
        for states in all {
            for (key, state) in states where state.changed > (out[key]?.changed ?? Int64.min) { out[key] = state }
        }
        return out
    }

    /// Every device's file in the chords folder: the newest change per song of all of them.
    public static func read(folder: URL) -> [String: State] {
        let dir = folder.appendingPathComponent(folderName)
        let names = ((try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []).filter { $0.hasPrefix(prefix) && $0.hasSuffix(".json") }.sorted()
        return merge(names.compactMap { try? Data(contentsOf: dir.appendingPathComponent($0)) }.map(decode))
    }

    /// Writes this device's own file, only when it says something new.
    public static func write(_ states: [String: State], device: String, id: String, folder: URL) throws {
        let dir = folder.appendingPathComponent(folderName)
        let file = dir.appendingPathComponent(fileName(device: device, id: id))
        if let old = try? Data(contentsOf: file), decode(old) == states { return }
        // Nothing set on this device yet: no file needed.
        if states.isEmpty, !FileManager.default.fileExists(atPath: file.path) { return }
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try encode(states, device: device).write(to: file, options: .atomic)
    }
}
