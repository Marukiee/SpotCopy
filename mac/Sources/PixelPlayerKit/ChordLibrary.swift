import Foundation

/// The chords library: one ChordPro file per song in a folder of the user's choosing (a Syncthing folder shared with the
/// phone, for instance). The file name doesn't matter: a sheet is found by the title and artist written inside it.
/// Nothing is written to the music files or the server.
public struct ChordLibrary: Sendable {
    public struct Entry: Equatable, Sendable {
        public var file: URL
        public var sheet: ChordSheet
    }

    public let folder: URL
    public static let extensions: Set<String> = ["cho", "chopro", "chordpro", "crd", "pro"]

    public init(folder: URL) {
        self.folder = folder
    }

    /// Every sheet in the folder (not in subfolders), read once.
    public func load() -> [Entry] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        return names.filter { Self.extensions.contains(($0 as NSString).pathExtension.lowercased()) && !$0.hasPrefix(".") }.sorted().compactMap { name in
            let file = folder.appendingPathComponent(name)
            guard let data = try? Data(contentsOf: file), let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .windowsCP1252) else { return nil }
            let sheet = ChordPro.parse(text)
            return sheet.isEmpty ? nil : Entry(file: file, sheet: sheet)
        }
    }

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
        let file = earlier ?? folder.appendingPathComponent(Self.fileName(title: song.title, artist: song.artist))
        try Data(ChordPro.format(sheet).utf8).write(to: file, options: .atomic)
        return file
    }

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

/// Which sheet belongs to which song: by title and artist, compared loosely (case, accents, signs, "(Live)" and
/// "feat." left out, one letter difference allowed), then the same album and the nearest length among several.
public enum ChordMatch {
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
        let ranked = songs.compactMap { song in rank(title: title, artist: artist, song: song).map { (song, $0) } }
        guard let best = ranked.map(\.1).min() else { return nil }
        return ranked.first { $0.1 == best }?.0
    }

    /// 0 the same title, 1 the same without brackets and feat., 2 a letter or so different; nil not this song. The
    /// artist must match too (one inside the other, as "Odile Brandt" and "Odile Brandt Trio"), unless the sheet has none.
    static func rank(title: String, artist: String, song: TrackKey) -> Int? {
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
                    guard let object = item as? [String: Any], let content = string(object, contentKeys) else { return nil }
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
