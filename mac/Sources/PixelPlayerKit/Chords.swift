import Foundation

/// A song's chords: lines of words with the chord names at the places they are played, plus the capo and key the
/// chords are written for. Read from ChordPro (`[G]Here in the [D]blue hour`), the format the chords library keeps.
public struct ChordSheet: Equatable, Sendable {
    public enum Kind: Equatable, Sendable {
        /// Words, maybe with chords over them.
        case words
        /// Only chords, such as an intro or a solo.
        case chords
        /// The name of a part: Verse 1, Chorus.
        case section
        /// A line of tablature, shown as it is in a fixed width font.
        case tab
        /// An empty line between parts.
        case blank
    }

    /// A piece of a line: the chord played at its start (if any) and the words up to the next chord.
    public struct Part: Equatable, Sendable {
        public var chord: String?
        public var text: String

        public init(chord: String? = nil, text: String) {
            self.chord = chord
            self.text = text
        }
    }

    public struct Line: Equatable, Sendable {
        public var kind: Kind
        public var parts: [Part]

        public init(kind: Kind, parts: [Part]) {
            self.kind = kind
            self.parts = parts
        }

        public static func words(_ parts: [Part]) -> Line { Line(kind: .words, parts: parts) }
        public static func section(_ name: String) -> Line { Line(kind: .section, parts: [Part(text: name)]) }
        public static let blank = Line(kind: .blank, parts: [])

        /// The words without the chords; for a part's name or a tab line, its text.
        public var text: String { parts.map(\.text).joined() }
        public var chords: [String] { parts.compactMap(\.chord) }

        /// The line as it is shown: a chord right after the same chord goes, its words stay (Mark, 2026-12-26: "1 keer is
        /// goed"; with Simplify, E E7 E E7 read E E E E). In a line of only chords a chord stays when something stands
        /// between the two (a bar, N.C., "x2"): there it counts. The sheet itself stays as written. As on Android.
        public func withoutRepeats() -> Line {
            guard kind == .words || kind == .chords else { return self }
            var line = self
            var last: String?
            for (n, part) in parts.enumerated() {
                if let chord = part.chord {
                    if chord == last { line.parts[n].chord = nil }
                    last = chord
                }
                if kind == .chords, part.text.contains(where: { !$0.isWhitespace }) { last = nil }
            }
            return line
        }

        /// How many times a line of only chords is played, from the repeat at its end ("x2", "(x2)", "2x"), as "×2"; nil
        /// when it has none. Shown small after the chords, not as words (Mark, 2026-12-02: "x2" stood big under them).
        public var repeatMark: String? {
            guard kind == .chords, let last = parts.last?.text.split(separator: " ").last else { return nil }
            return Line.repeatMark(String(last))
        }

        /// "x2", "X3", "(x2)", "2x", "×4" as "×2" and so on; nil for anything else (a bare number is not a repeat).
        public static func repeatMark(_ token: String) -> String? {
            let lower = token.lowercased()
            guard lower.contains("x") || lower.contains("\u{00D7}"),
                  lower.range(of: "^\\(?(x|\u{00D7})?[0-9]+(x|\u{00D7})?\\)?$", options: .regularExpression) != nil else { return nil }
            let digits = lower.filter(\.isNumber)
            return digits.isEmpty ? nil : "\u{00D7}\(digits)"
        }
    }

    public var title: String?
    public var artist: String?
    /// The album and length of the song it was saved for, so it is found again among several of the same name.
    public var album: String?
    public var duration: Int?
    public var key: String?
    /// The capo the chords are written for (Ultimate Guitar's "Capo: 2nd fret"), 0 without one.
    public var capo: Int
    public var lines: [Line]

    public init(title: String? = nil, artist: String? = nil, album: String? = nil, duration: Int? = nil, key: String? = nil, capo: Int = 0, lines: [Line]) {
        self.title = title
        self.artist = artist
        self.album = album
        self.duration = duration
        self.key = key
        self.capo = capo
        self.lines = lines
    }

    /// Every chord once, in the order they first come. N.C. (no chord), a repeat or a bar put in brackets is no chord: it
    /// stood among the chords under the song's title (Mark, 2026-12-05).
    public var chords: [String] {
        var seen = Set<String>()
        return lines.flatMap(\.chords).filter { !UltimateGuitar.isNoise($0) && seen.insert($0).inserted }
    }

    /// No chords at all: nothing to show.
    public var isEmpty: Bool { !lines.contains { !$0.chords.isEmpty } }

    /// The chords moved by a number of half tones, spelled for the key they end up in. Zero leaves them as written.
    public func transposed(by semitones: Int) -> ChordSheet {
        let shift = ((semitones % 12) + 12) % 12
        guard shift != 0 else { return self }
        let home = key ?? chords.first ?? "C"
        let flats = Chord.prefersFlats(key: Chord.transpose(home, by: shift, flats: nil))
        var sheet = self
        sheet.key = key.map { Chord.transpose($0, by: shift, flats: flats) }
        sheet.lines = lines.map { line in
            var line = line
            line.parts = line.parts.map { Part(chord: $0.chord.map { Chord.transpose($0, by: shift, flats: flats) }, text: $0.text) }
            return line
        }
        return sheet
    }

    /// The chords to play with a capo and a transposition of the sound. The sheet's own capo is where it starts: with
    /// the same capo and no transposition the chords are as written.
    public func shapes(capo: Int, transpose: Int) -> ChordSheet {
        transposed(by: self.capo + transpose - capo)
    }

    /// Every chord as its plain chord (Ultimate Guitar's Simplify): Cmaj7 C, Am7 Am, Dsus4 D, G/B G. See `Chord.simplify`.
    public func simplified() -> ChordSheet {
        var sheet = self
        sheet.lines = lines.map { line in
            var line = line
            line.parts = line.parts.map { Part(chord: $0.chord.map(Chord.simplify), text: $0.text) }
            return line
        }
        return sheet
    }
}

/// Chord names: which they are, and moving them by half tones.
public enum Chord {
    static let sharps = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]
    static let flats = ["C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B"]
    /// How most chord sheets spell the black keys when the key says nothing.
    static let usual = ["C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"]
    static let letters: [Character: Int] = ["C": 0, "D": 2, "E": 4, "F": 5, "G": 7, "A": 9, "B": 11]

    /// A chord name such as G, Em7, Cadd9, D/F#, Bbmaj7, F#m7b5 or Asus2. Words such as "Bad" or "Do" are not.
    public static func isChord(_ token: String) -> Bool {
        token.range(of: pattern, options: .regularExpression) != nil
    }

    private static let pattern =
        "^[A-G](#|b|\u{266F}|\u{266D})?(maj|min|m|M|dim|aug|sus|add|\u{00B0}|\u{00F8}|\\+|-)?[0-9]{0,2}((maj|sus|add|b|#|\\+|-)?[0-9]{1,2})*(\\([^)]*\\))?(/[A-G](#|b|\u{266F}|\u{266D})?)?$"

    /// The root note's place in the octave (C is 0) and how many characters it takes.
    static func note(_ text: Substring) -> (pitch: Int, length: Int)? {
        guard let first = text.first, let base = letters[first] else { return nil }
        let next = text.dropFirst().first
        switch next {
        case "#", "\u{266F}": return ((base + 1) % 12, 2)
        case "b", "\u{266D}": return ((base + 11) % 12, 2)
        default: return (base, 1)
        }
    }

    /// The plain chord a chord comes down to, as Ultimate Guitar's Simplify (Mark, 2026-12-01: "net zoals de Ultimate
    /// Guitar webpagina"): its root, minor when the chord is minor (also half-diminished and diminished, the nearest of the
    /// easy chords), else major. Sevenths, sixths, added notes, sus, power chords and the bass note go: Cmaj7 C, Am7 Am,
    /// Dsus4 D, Gadd9 G, E5 E, G/B G, F#m7b5 F#m, Bdim Bm, Caug C, Am/G Am. Anything that isn't a chord (N.C., x2) stays.
    /// The same rule as Android (Chord.simplify).
    public static func simplify(_ chord: String) -> String {
        guard let root = note(Substring(chord)), isChord(chord) else { return chord }
        let name = String(chord.prefix(root.length))
        let quality = chord.dropFirst(root.length).split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        let minor: Bool
        if quality.hasPrefix("maj") || quality.hasPrefix("M") {
            minor = false
        } else if quality.hasPrefix("m") || quality.hasPrefix("-") || quality.hasPrefix("dim") || quality.hasPrefix("\u{00B0}") || quality.hasPrefix("\u{00F8}") {
            minor = true
        } else {
            minor = false
        }
        return name + (minor ? "m" : "")
    }

    /// The chord moved by half tones. `flats` picks the spelling of the black keys: true flats, false sharps, nil the
    /// usual mix. Anything that is not a chord (N.C., x2) stays as it is.
    public static func transpose(_ chord: String, by semitones: Int, flats: Bool?) -> String {
        let shift = ((semitones % 12) + 12) % 12
        guard shift != 0, let root = note(Substring(chord)) else { return chord }
        let names = flats == true ? Self.flats : flats == false ? Self.sharps : usual
        var rest = chord.dropFirst(root.length)
        var bass = ""
        if let slash = rest.lastIndex(of: "/"), let low = note(rest[rest.index(after: slash)...]),
           rest.index(after: slash) < rest.endIndex, rest.distance(from: rest.index(after: slash), to: rest.endIndex) == low.length {
            bass = "/" + names[(low.pitch + shift) % 12]
            rest = rest[..<slash]
        }
        return names[(root.pitch + shift) % 12] + rest + bass
    }

    /// Flat keys (F, Bb, Eb ... and their minors Dm, Gm, Cm ...) are written with flats, sharp keys with sharps; C and
    /// Am with the usual mix.
    public static func prefersFlats(key: String) -> Bool? {
        guard let root = note(Substring(key)) else { return nil }
        let minor = key.dropFirst(root.length).hasPrefix("m") && !key.dropFirst(root.length).hasPrefix("maj")
        // The major key with the same notes decides.
        let major = minor ? (root.pitch + 3) % 12 : root.pitch
        if major == 0 { return nil }
        // F, Bb, Eb, Ab, Db and Gb.
        if [5, 10, 3, 8, 1, 6].contains(major) { return key.contains("#") ? false : true }
        return false
    }
}

/// ChordPro, the text format of chord sheets: chord names in square brackets in the line, directives in braces.
public enum ChordPro {
    public static func parse(_ text: String) -> ChordSheet {
        var sheet = ChordSheet(lines: [])
        var inTab = false
        let rows = text.replacingOccurrences(of: "\u{FEFF}", with: "").replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n").components(separatedBy: "\n")
        for raw in rows {
            let row = raw.replacingOccurrences(of: "\t", with: "    ")
            let trimmed = row.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("{"), trimmed.hasSuffix("}") {
                let inner = trimmed.dropFirst().dropLast()
                let name: String, value: String
                if let colon = inner.firstIndex(where: { $0 == ":" || $0 == " " }) {
                    name = inner[..<colon].lowercased()
                    value = inner[inner.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                } else {
                    name = inner.lowercased()
                    value = ""
                }
                switch name {
                case "title", "t": sheet.title = value.isEmpty ? nil : value
                case "artist", "subtitle", "st": if sheet.artist == nil, !value.isEmpty { sheet.artist = value }
                case "album": sheet.album = value.isEmpty ? nil : value
                case "duration":
                    // Seconds, or minutes and seconds.
                    let parts = value.split(separator: ":").compactMap { Int($0.trimmingCharacters(in: .whitespaces)) }
                    sheet.duration = parts.count == 2 ? parts[0] * 60 + parts[1] : parts.first
                case "key", "k": sheet.key = value.isEmpty ? nil : value
                case "capo": sheet.capo = Int(value.filter(\.isNumber)) ?? 0
                case "comment", "c", "ci", "comment_italic", "cb", "comment_box", "highlight":
                    if !value.isEmpty { sheet.lines.append(.section(value)) }
                case "start_of_chorus", "soc": sheet.lines.append(.section(value.isEmpty ? "Chorus" : value))
                case "start_of_verse", "sov", "start_of_bridge", "sob", "start_of_part":
                    if !value.isEmpty { sheet.lines.append(.section(value)) } else if name == "start_of_bridge" || name == "sob" { sheet.lines.append(.section("Bridge")) }
                case "start_of_tab", "sot":
                    if !value.isEmpty { sheet.lines.append(.section(value)) }
                    inTab = true
                case "end_of_tab", "eot": inTab = false
                default: break
                }
                continue
            }
            if inTab {
                if !trimmed.isEmpty { sheet.lines.append(ChordSheet.Line(kind: .tab, parts: [ChordSheet.Part(text: row.replacingOccurrences(of: "\\s+$", with: "", options: .regularExpression))])) }
                continue
            }
            if trimmed.hasPrefix("#") { continue }
            if trimmed.isEmpty {
                if let last = sheet.lines.last, last.kind != .blank { sheet.lines.append(.blank) }
                continue
            }
            sheet.lines.append(line(trimmed))
        }
        while sheet.lines.last?.kind == .blank { sheet.lines.removeLast() }
        while sheet.lines.first?.kind == .blank { sheet.lines.removeFirst() }
        return sheet
    }

    /// One line of words with chords in square brackets.
    static func line(_ text: String) -> ChordSheet.Line {
        var parts: [ChordSheet.Part] = []
        var chord: String?
        var words = ""
        var rest = Substring(text)
        while let open = rest.firstIndex(of: "[") {
            guard let close = rest[open...].firstIndex(of: "]") else { break }
            words += rest[..<open]
            if chord != nil || !words.isEmpty { parts.append(ChordSheet.Part(chord: chord, text: words)) }
            let name = rest[rest.index(after: open)..<close].trimmingCharacters(in: .whitespaces)
            chord = name.isEmpty ? nil : name
            words = ""
            rest = rest[rest.index(after: close)...]
        }
        words += rest
        if chord != nil || !words.isEmpty { parts.append(ChordSheet.Part(chord: chord, text: words)) }
        // A repeat ("x2"), a bar or N.C. between or after the chords leaves a line of only chords one: "[G] [D] [Em] x2".
        let hasWords = parts.contains { part in
            part.text.split(separator: " ").contains { !UltimateGuitar.isNoise(String($0)) }
        }
        return ChordSheet.Line(kind: hasWords ? .words : .chords, parts: parts)
    }

    /// The sheet as ChordPro text, as the chords library keeps it.
    public static func format(_ sheet: ChordSheet) -> String {
        var out: [String] = []
        if let title = sheet.title { out.append("{title: \(title)}") }
        if let artist = sheet.artist { out.append("{artist: \(artist)}") }
        if let album = sheet.album { out.append("{album: \(album)}") }
        if let duration = sheet.duration { out.append("{duration: \(duration / 60):\(String(format: "%02d", duration % 60))}") }
        if let key = sheet.key { out.append("{key: \(key)}") }
        if sheet.capo > 0 { out.append("{capo: \(sheet.capo)}") }
        if !out.isEmpty { out.append("") }
        var inTab = false
        for line in sheet.lines {
            if line.kind == .tab, !inTab { out.append("{start_of_tab}"); inTab = true }
            if line.kind != .tab, inTab { out.append("{end_of_tab}"); inTab = false }
            switch line.kind {
            case .blank: out.append("")
            case .section: out.append("{comment: \(line.text)}")
            case .tab: out.append(line.text)
            case .words, .chords: out.append(line.parts.map { ($0.chord.map { "[\($0)]" } ?? "") + $0.text }.joined())
            }
        }
        if inTab { out.append("{end_of_tab}") }
        return out.joined(separator: "\n") + "\n"
    }
}

/// Chord sheets as Ultimate Guitar shows them: chords on a line of their own over the words, part names in square
/// brackets, and in its own markup `[ch]G[/ch]` and `[tab]...[/tab]`. Only reads text the user gives it.
public enum UltimateGuitar {
    public static func sheet(from text: String) -> ChordSheet {
        var sheet = ChordSheet(lines: [])
        let rows = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
            .components(separatedBy: "\n").map(clean)
        var started = false
        var i = 0
        while i < rows.count {
            let row = rows[i]
            let trimmed = row.trimmingCharacters(in: .whitespaces)
            i += 1
            if trimmed.isEmpty {
                if let last = sheet.lines.last, last.kind != .blank { sheet.lines.append(.blank) }
                continue
            }
            // The head of the page: capo, key, tuning, and "Title Chords by Artist".
            if let capo = capo(in: trimmed) { sheet.capo = capo; continue }
            if let key = key(in: trimmed) { sheet.key = key; continue }
            if trimmed.range(of: "^(tuning|tempo|bpm|difficulty|author|strumming)\\b", options: [.regularExpression, .caseInsensitive]) != nil { continue }
            if !started, let (title, artist) = titleLine(trimmed) { sheet.title = title; sheet.artist = artist; continue }
            if let name = section(trimmed) {
                started = true
                sheet.lines.append(.section(name))
                continue
            }
            started = true
            if isTab(trimmed) {
                sheet.lines.append(ChordSheet.Line(kind: .tab, parts: [ChordSheet.Part(text: row.replacingOccurrences(of: "\\s+$", with: "", options: .regularExpression))]))
                continue
            }
            if let chords = chordLine(row) {
                // Chords over words: put them into the words at their columns. Otherwise a line of chords alone.
                if i < rows.count, case let next = rows[i], !next.trimmingCharacters(in: .whitespaces).isEmpty,
                   chordLine(next) == nil, section(next.trimmingCharacters(in: .whitespaces)) == nil, !isTab(next.trimmingCharacters(in: .whitespaces)) {
                    sheet.lines.append(merge(chords.filter { Chord.isChord($0.name) }, into: next))
                    i += 1
                } else {
                    sheet.lines.append(ChordSheet.Line(kind: .chords, parts: chords.enumerated().map { n, token in
                        Chord.isChord(token.name) ? ChordSheet.Part(chord: token.name, text: n == chords.count - 1 ? "" : " ")
                            : ChordSheet.Part(text: token.name + " ")
                    }))
                }
                continue
            }
            sheet.lines.append(.words([ChordSheet.Part(text: trimmed)]))
        }
        while sheet.lines.last?.kind == .blank { sheet.lines.removeLast() }
        while sheet.lines.first?.kind == .blank { sheet.lines.removeFirst() }
        return sheet
    }

    /// Without UG's markup, tabs as spaces, and no-break spaces as spaces, so the columns line up as on the page.
    static func clean(_ row: String) -> String {
        row.replacingOccurrences(of: "[ch]", with: "").replacingOccurrences(of: "[/ch]", with: "")
            .replacingOccurrences(of: "[tab]", with: "").replacingOccurrences(of: "[/tab]", with: "")
            .replacingOccurrences(of: "\u{00A0}", with: " ").replacingOccurrences(of: "\t", with: "    ")
    }

    /// "Capo: 2nd fret", "Capo 3", "capo on 4", "Capo: no capo".
    static func capo(in line: String) -> Int? {
        guard line.range(of: "^capo\\b", options: [.regularExpression, .caseInsensitive]) != nil else { return nil }
        guard let number = line.range(of: "[0-9]+", options: .regularExpression) else { return 0 }
        return Int(line[number]).map { min($0, 12) }
    }

    static func key(in line: String) -> String? {
        guard let match = line.range(of: "^key\\s*:\\s*[A-G](#|b)?m?\\s*$", options: [.regularExpression, .caseInsensitive]) else { return nil }
        return line[match].split(separator: ":").last.map { $0.trimmingCharacters(in: .whitespaces) }
    }

    /// "Blue Hour Chords by Odile Brandt" at the top of a copied page.
    static func titleLine(_ line: String) -> (String, String)? {
        guard let match = line.range(of: "^(.+?)\\s+(chords|tab|tabs|ukulele chords)\\s+by\\s+(.+)$", options: [.regularExpression, .caseInsensitive]) else { return nil }
        let text = String(line[match])
        guard let by = text.range(of: "\\s+(chords|tab|tabs|ukulele chords)\\s+by\\s+", options: [.regularExpression, .caseInsensitive]) else { return nil }
        return (String(text[..<by.lowerBound]), String(text[by.upperBound...]))
    }

    /// A part's name: "[Verse 1]", "[Chorus]", or "Chorus:" on a line of its own.
    static func section(_ line: String) -> String? {
        if line.hasPrefix("["), line.hasSuffix("]"), line.count > 2 {
            let name = line.dropFirst().dropLast().trimmingCharacters(in: .whitespaces)
            // [G] alone is a chord in ChordPro, not a part.
            return name.isEmpty || Chord.isChord(name) ? nil : name
        }
        let parts = "intro|verse|pre-chorus|prechorus|chorus|refrain|bridge|outro|solo|interlude|instrumental|hook|coda|ending|break"
        if line.range(of: "^(\(parts))( ?[0-9]+)?( ?\\(.*\\))?:?$", options: [.regularExpression, .caseInsensitive]) != nil {
            return line.hasSuffix(":") ? String(line.dropLast()) : line
        }
        return nil
    }

    /// Tablature: `e|-----0---3--|` and its like, mostly dashes and fret numbers.
    static func isTab(_ line: String) -> Bool {
        let dashes = line.filter { $0 == "-" }.count
        guard dashes >= 4, line.contains("|") || line.range(of: "^[eBGDAEbgda]\\s*[|:]", options: .regularExpression) != nil else { return false }
        let tabby = line.filter { "-|0123456789hpbrsx~/\\().*:".contains($0) || $0 == " " }.count
        return Double(tabby) >= Double(line.count) * 0.75
    }

    /// The chords of a line that holds only chords (and bars, repeats, N.C.), each with its column; nil for other lines.
    static func chordLine(_ line: String) -> [(name: String, column: Int)]? {
        var tokens: [(name: String, column: Int)] = []
        var column = 0
        var current = ""
        var start = 0
        for character in line {
            if character == " " {
                if !current.isEmpty { tokens.append((current, start)); current = "" }
            } else {
                if current.isEmpty { start = column }
                current.append(character)
            }
            column += 1
        }
        if !current.isEmpty { tokens.append((current, start)) }
        guard !tokens.isEmpty else { return nil }
        var chords = 0
        for token in tokens {
            let bare = token.name.trimmingCharacters(in: CharacterSet(charactersIn: "()"))
            if Chord.isChord(token.name) || Chord.isChord(bare) { chords += 1; continue }
            if isNoise(token.name) { continue }
            return nil
        }
        guard chords > 0 else { return nil }
        // "(G)" counts as G.
        return tokens.map { token in
            let bare = token.name.trimmingCharacters(in: CharacterSet(charactersIn: "()"))
            return Chord.isChord(bare) && !Chord.isChord(token.name) ? (bare, token.column + (token.name.hasPrefix("(") ? 1 : 0)) : token
        }
    }

    /// What may stand between chords on a chord line: bars, repeats ("x2", "2x"), "N.C.", arrows and dots.
    static func isNoise(_ token: String) -> Bool {
        let lower = token.lowercased()
        if ["|", "||", "/", "//", "-", "--", "%", "n.c.", "nc", "n.c", "...", "..", ">", "->", "(", ")", "*"].contains(lower) { return true }
        return lower.range(of: "^\\(?(x|\u{00D7})?[0-9]+(x|\u{00D7})?\\)?$", options: .regularExpression) != nil
            || lower.range(of: "^[|/.:-]+$", options: .regularExpression) != nil
    }

    /// Chords over a line of words, put in at their columns. A chord past the end of the words comes after them.
    static func merge(_ chords: [(name: String, column: Int)], into words: String) -> ChordSheet.Line {
        let characters = Array(words.replacingOccurrences(of: "\\s+$", with: "", options: .regularExpression))
        let indent = characters.prefix { $0 == " " }.count
        var parts: [ChordSheet.Part] = []
        var sorted = chords.sorted { $0.column < $1.column }.map { (name: $0.name, column: $0.column) }
        // A chord one column off, on the space before a word, belongs to that word.
        for n in sorted.indices {
            var column = sorted[n].column
            while column < characters.count, characters[column] == " ", column + 1 < characters.count,
                  n + 1 == sorted.count || column + 1 < sorted[n + 1].column { column += 1 }
            sorted[n].column = column
        }
        let firstColumn = sorted.first.map { min($0.column, characters.count) } ?? characters.count
        if firstColumn > indent { parts.append(ChordSheet.Part(text: String(characters[indent..<firstColumn]))) }
        for (n, chord) in sorted.enumerated() {
            let from = max(min(chord.column, characters.count), indent)
            let to = n + 1 < sorted.count ? max(min(sorted[n + 1].column, characters.count), from) : characters.count
            var text = String(characters[from..<to])
            // Chords past the end of the words: one space between them, so they don't sit on top of each other.
            if text.isEmpty, n + 1 < sorted.count { text = " " }
            parts.append(ChordSheet.Part(chord: chord.name, text: text))
        }
        return .words(parts)
    }
}

/// Chords as the user hands them over, in whichever form: ChordPro, or a sheet from Ultimate Guitar (copied from the
/// page, or with its own markup).
public enum ChordText {
    public static func sheet(from text: String) -> ChordSheet {
        isChordPro(text) ? ChordPro.parse(text) : UltimateGuitar.sheet(from: text)
    }

    /// Whether a pasted or edited text is ChordPro (directives, or chords in brackets against words) rather than a page from
    /// Ultimate Guitar.
    static func isChordPro(_ text: String) -> Bool {
        if text.contains("[ch]") || text.contains("[tab]") { return false }
        return text.components(separatedBy: .newlines).contains { row in
            let line = row.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("{"), line.hasSuffix("}") { return true }
            // A chord in brackets right against words: "[G]Here in the".
            guard let match = line.range(of: "\\[[A-G][^\\]\\s]*\\][^\\s\\[]", options: .regularExpression) else { return false }
            let name = line[match].dropFirst().prefix { $0 != "]" }
            return Chord.isChord(String(name))
        }
    }

    /// The text with the capo the chords are written for set to `capo` (0: none), for the capo field beside the text in
    /// Edit chords (Mark, 2026-12-02: "een plek waar je dat makkelijk kan aanpassen"). ChordPro gets or loses its
    /// `{capo: N}` line (after the head's other directives), a page from Ultimate Guitar its "Capo: N" line, so the text
    /// stays the kind it is.
    public static func settingCapo(_ capo: Int, in text: String) -> String {
        var lines = text.components(separatedBy: "\n")
        let chordPro = isChordPro(text)
        func isCapoLine(_ line: String) -> Bool {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.range(of: "^\\{\\s*capo\\s*:", options: [.regularExpression, .caseInsensitive]) != nil { return true }
            return !chordPro && UltimateGuitar.capo(in: trimmed) != nil
        }
        if let i = lines.firstIndex(where: isCapoLine) {
            if capo > 0 { lines[i] = chordPro ? "{capo: \(capo)}" : "Capo: \(capo)" } else { lines.remove(at: i) }
            return lines.joined(separator: "\n")
        }
        guard capo > 0 else { return text }
        if chordPro {
            var at = 0
            while at < lines.count {
                let line = lines[at].trimmingCharacters(in: .whitespaces).lowercased()
                guard line.hasPrefix("{"), !line.hasPrefix("{comment"), !line.hasPrefix("{c:"), !line.hasPrefix("{start_of"), !line.hasPrefix("{so") else { break }
                at += 1
            }
            lines.insert("{capo: \(capo)}", at: at)
        } else {
            lines.insert("Capo: \(capo)", at: 0)
        }
        return lines.joined(separator: "\n")
    }
}

// MARK: Editing chords in the preview

/// Editing a line's chords where they stand (Mark, 2026-12-02: chords edited in the preview, not in the text). The words
/// never change; a chord is found by its place among the line's chords (`n`, from 0) and put at a place in the line's
/// text (characters).
extension ChordSheet.Line {
    /// Each chord of the line and the place in the text it is played at.
    public var chordPlaces: [(at: Int, chord: String)] {
        var at = 0
        var out: [(at: Int, chord: String)] = []
        for part in parts {
            if let chord = part.chord { out.append((at, chord)) }
            at += part.text.count
        }
        return out
    }

    /// The line with its `n`th chord named `name` instead.
    public func renamingChord(_ n: Int, to name: String) -> ChordSheet.Line {
        var line = self
        var seen = 0
        for i in line.parts.indices where line.parts[i].chord != nil {
            if seen == n { line.parts[i].chord = name; break }
            seen += 1
        }
        return line
    }

    /// The line without its `n`th chord: the words it was over join the words before them.
    public func removingChord(_ n: Int) -> ChordSheet.Line {
        var line = self
        var seen = 0
        for i in line.parts.indices where line.parts[i].chord != nil {
            guard seen == n else { seen += 1; continue }
            if i == 0 {
                line.parts[0].chord = nil
                if line.parts[0].text.isEmpty, line.parts.count > 1 { line.parts.remove(at: 0) }
            } else {
                line.parts[i - 1].text += line.parts[i].text
                line.parts.remove(at: i)
            }
            break
        }
        return line
    }

    /// The line with `name` played at place `at` of its text; a chord already at that very place is replaced.
    public func addingChord(_ name: String, at: Int) -> ChordSheet.Line {
        var line = self
        let at = max(0, min(at, text.count))
        var start = 0
        for i in line.parts.indices {
            let length = line.parts[i].text.count
            if at == start, line.parts[i].chord == nil || length > 0 || i == line.parts.count - 1 {
                line.parts[i].chord = name
                return line
            }
            if at > start, at < start + length {
                let characters = Array(line.parts[i].text)
                line.parts[i].text = String(characters[..<(at - start)])
                line.parts.insert(ChordSheet.Part(chord: name, text: String(characters[(at - start)...])), at: i + 1)
                return line
            }
            start += length
        }
        line.parts.append(ChordSheet.Part(chord: name, text: ""))
        return line
    }
}

extension ChordSheet {
    public func changingLine(_ index: Int, _ change: (Line) -> Line) -> ChordSheet {
        guard lines.indices.contains(index) else { return self }
        var sheet = self
        sheet.lines[index] = change(lines[index])
        return sheet
    }

    /// The `n`th chord of line `from` moved to place `at` of line `to` (the same line or another).
    public func movingChord(line from: Int, _ n: Int, toLine to: Int, at: Int) -> ChordSheet {
        guard lines.indices.contains(from), lines.indices.contains(to), n < lines[from].chordPlaces.count else { return self }
        let name = lines[from].chordPlaces[n].chord
        return changingLine(from) { $0.removingChord(n) }.changingLine(to) { $0.addingChord(name, at: at) }
    }
}
