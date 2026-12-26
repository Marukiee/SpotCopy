import CoreGraphics
import Foundation

/// The chords laid on the lyrics' own lines, so switching chords on changes no word: room opens above the lines and the
/// chords appear in it, on the same word and letter as in the sheet (Mark, 2026-11-30: "zorg dat je nergens een duidelijke
/// overgang ziet"). Part names, lines of only chords, tab and sheet lines the lyrics don't have come as extra rows between
/// the lines. Which sheet line goes with which lyric line is ChordTimeline's work; this only moves the chords across.
/// The same rules as Android (ChordLyrics.kt).
public struct ChordLyrics: Equatable, Sendable {
    /// A chord at a letter of a lyric line: `at` is its place in the line's text (counted in characters); the text's
    /// length means after its end.
    public struct Placed: Equatable, Sendable {
        public var at: Int
        public var chord: String
    }

    /// An extra row of the sheet between the lyric lines, with the time the sheet's timing gave it (an intro or a line of
    /// only chords lights up in its turn).
    public struct Extra: Equatable, Sendable {
        public var line: ChordSheet.Line
        public var time: Double?
        public var kind: ChordSheet.Kind { line.kind }
        public var text: String { line.text }

        public init(line: ChordSheet.Line, time: Double? = nil) {
            self.line = line
            self.time = time
        }
    }

    /// For one lyric line: extra rows before it, its chords, and (for the last line) extra rows after it.
    public struct LineChords: Equatable, Sendable {
        public var before: [Extra] = []
        public var chords: [Placed] = []
        public var after: [Extra] = []
        public var isEmpty: Bool { before.isEmpty && chords.isEmpty && after.isEmpty }
    }

    public var lines: [LineChords]
    /// The longest tab line of the sheet (in characters), so all its tab lines can share the one size at which it fits.
    public var tabChars = 0

    public subscript(i: Int) -> LineChords? { lines.indices.contains(i) ? lines[i] : nil }

    /// Where an extra row is: the lyric line it goes with, and its place among that line's rows before it or after it.
    public struct RowSpot: Hashable, Sendable {
        public var line: Int
        public var after: Bool
        public var index: Int

        public init(line: Int, after: Bool, index: Int) {
            self.line = line
            self.after = after
            self.index = index
        }
    }

    /// The extra row played now: an intro, a line of only chords or a line only the sheet has, whose time (from the sheet's
    /// timing) has come since lyric line `current` started. Then it lights up and is held in view, not that lyric line.
    /// Nil while a lyric line is the one sung now. Part names have no time and never light up. The rows of that line
    /// with the same time light up with it (a tab's lines share one time).
    public func extraNow(at time: Double, lyrics: Lyrics, current: Int?) -> RowSpot? {
        let since = current.flatMap { lyrics.lines.indices.contains($0) ? lyrics.lines[$0].time : nil } ?? -Double.infinity
        var found: RowSpot?
        func consider(_ extra: Extra, _ spot: RowSpot) {
            guard extra.kind == .chords || extra.kind == .words || extra.kind == .tab, let start = extra.time, start <= time, start > since else { return }
            found = spot
        }
        for (i, line) in lines.enumerated() {
            for (n, extra) in line.before.enumerated() { consider(extra, RowSpot(line: i, after: false, index: n)) }
            for (n, extra) in line.after.enumerated() { consider(extra, RowSpot(line: i, after: true, index: n)) }
        }
        return found
    }

    /// The extra row at `spot`, if there is one.
    public func extra(at spot: RowSpot) -> Extra? {
        guard let line = self[spot.line] else { return nil }
        let rows = spot.after ? line.after : line.before
        return rows.indices.contains(spot.index) ? rows[spot.index] : nil
    }

    /// Nil when the sheet couldn't be laid along synced lyrics: then the sheet is shown on its own.
    public static func make(timeline: ChordTimeline, lyrics: Lyrics) -> ChordLyrics? {
        guard timeline.synced, lyrics.isSynced, !lyrics.lines.isEmpty else { return nil }
        let lyric = lyrics.lines
        let hasWords = lyric.map { !ChordTimeline.words($0.text).isEmpty }
        var taken = Array(repeating: false, count: lyric.count)
        var sheetFor = Array(repeating: [ChordSheet.Line](), count: lyric.count)
        var before = Array(repeating: [Extra](), count: lyric.count)
        var pending: [Extra] = []
        var last = -1
        func lineAt(_ time: Double) -> Int? {
            lyric.indices.first { lyric[$0].time == time && hasWords[$0] && !taken[$0] }
                ?? lyric.indices.first { lyric[$0].time == time && hasWords[$0] }
        }
        // The lyric lines that get a sheet line of their own; one that doesn't may share the sheet line before it.
        let owned = Set(timeline.rows.compactMap { row -> Int? in
            guard row.line.kind == .words, let time = row.time, !row.estimated else { return nil }
            return lyric.indices.first { lyric[$0].time == time && hasWords[$0] }
        })
        /// The words a sheet line at lyric line `j` stands for: that line, and the next one when it shares the sheet line
        /// (Douwe Bob, This world is our home: the sheet runs on into the next lyric line and puts "Tide" on its own line).
        func reach(_ j: Int) -> String {
            guard let next = (j + 1..<lyric.count).first(where: { hasWords[$0] }), !owned.contains(next) else { return lyric[j].text }
            return lyric[j].text + " " + lyric[next].text
        }
        for row in timeline.rows {
            let line = row.line
            if line.kind == .blank { continue }
            if line.kind == .words, let time = row.time, !row.estimated {
                guard let j = lineAt(time) else { pending.append(Extra(line: line, time: row.time)); continue }
                before[j] += pending
                pending.removeAll()
                sheetFor[j].append(line)
                taken[j] = true
                last = j
            } else if line.kind == .words, last >= 0, pending.isEmpty, continues(sheetFor[last], line, reach(last)) {
                // The rest of the lyric line before it (the sheet broke one lyric line in two).
                sheetFor[last].append(line)
            } else {
                // A part name, a line of only chords, tab, or a line only the sheet has: an extra row.
                pending.append(Extra(line: line, time: row.time))
            }
        }
        // Tab has no time of its own: it plays with the chords of its part, or in the middle of the gap before the next
        // lyric line (an intro from the start, after the last line 4 s on), so it lights up in its turn too (Jimmy Eat
        // World, The Middle: an intro of only tab).
        func timedTabs(_ list: [Extra], from: Double, to: Double?) -> [Extra] {
            let start = list.compactMap(\.time).min() ?? (to.map { from <= 0 ? 0 : (from + $0) / 2 } ?? from + 4)
            return mergeTabs(list).map { extra in
                var extra = extra
                if extra.kind == .tab, extra.time == nil { extra.time = start }
                return extra
            }
        }
        var out = lyric.indices.map { i -> LineChords in
            let previous = stride(from: i - 1, through: 0, by: -1).first { hasWords[$0] }
            return LineChords(before: timedTabs(before[i], from: previous.flatMap { lyric[$0].time } ?? 0, to: lyric[i].time))
        }
        if !pending.isEmpty { out[out.count - 1].after = timedTabs(pending, from: lyric[lyric.count - 1].time ?? 0, to: nil) }
        var j = 0
        while j < lyric.count {
            let sheet = sheetFor[j]
            if sheet.isEmpty || !sheet.contains(where: { !$0.chords.isEmpty }) { j += 1; continue }
            // One sheet line for two lyric lines: the next line with words that got no sheet line of its own shares it.
            let following = (j + 1..<lyric.count).first { hasWords[$0] }
            let next = following.flatMap { sheetFor[$0].isEmpty && !taken[$0] ? $0 : nil }
            let targets = [j] + (next.map { [$0] } ?? [])
            let placed = place(sheet, texts: targets.map { lyric[$0].text })
            for (n, t) in targets.enumerated() { out[t].chords = placed[n] }
            j = (next ?? j) + 1
        }
        return ChordLyrics(lines: out, tabChars: tabChars(timeline))
    }

    /// Lines of tab one after another become one block (its lines joined by newlines), so it can be drawn as one staff.
    public static func mergeTabs(_ list: [Extra]) -> [Extra] {
        var out: [Extra] = []
        for extra in list {
            if extra.kind == .tab, let last = out.last, last.kind == .tab {
                out[out.count - 1] = Extra(line: ChordSheet.Line(kind: .tab, parts: [ChordSheet.Part(text: last.text + "\n" + extra.text)]),
                                           time: last.time ?? extra.time)
            } else {
                out.append(extra)
            }
        }
        return out
    }

    /// The longest tab line of a sheet laid along the song, without the spaces at its end.
    public static func tabChars(_ timeline: ChordTimeline) -> Int {
        timeline.rows.filter { $0.line.kind == .tab }.map { line in
            var text = Substring(line.line.text)
            while text.last?.isWhitespace == true { text = text.dropLast() }
            return text.count
        }.max() ?? 0
    }

    /// Whether `line` is the rest of the lyric line the sheet lines `so` far went with: together they fit it better.
    static func continues(_ so: [ChordSheet.Line], _ line: ChordSheet.Line, _ lyric: String) -> Bool {
        guard !so.isEmpty else { return false }
        let target = ChordTimeline.words(lyric)
        let now = ChordTimeline.words(so.map(\.text).joined(separator: " "))
        let with = now + ChordTimeline.words(line.text)
        return ChordTimeline.likeness(with, target) > ChordTimeline.likeness(now, target) + 0.05
    }

    /// A word of the sheet: as compared, how long it is, and its chords at letters of it (the length means after it).
    struct SheetWord {
        var fold: String
        var length: Int
        var chords: [(letter: Int, chord: String)]
    }

    /// A word of a lyric line: which line, where it starts and ends in that line's text, and as compared.
    struct LyricWord {
        var line: Int
        var start: Int
        var end: Int
        var fold: String
    }

    static func fold(_ word: String) -> String { ChordTimeline.words(word).joined() }

    static func sheetWords(_ lines: [ChordSheet.Line]) -> [SheetWord] {
        var out: [SheetWord] = []
        for line in lines {
            var word = ""
            var chords: [(letter: Int, chord: String)] = []
            var waiting: [String] = []
            func end() {
                guard !word.isEmpty else { return }
                out.append(SheetWord(fold: fold(word), length: word.count, chords: chords))
                word = ""
                chords = []
            }
            for part in line.parts {
                if let chord = part.chord { waiting.append(chord) }
                for character in part.text {
                    if character.isWhitespace { end(); continue }
                    if !waiting.isEmpty {
                        for chord in waiting { chords.append((word.count, chord)) }
                        waiting.removeAll()
                    }
                    word.append(character)
                }
            }
            // Chords after the last word belong after it.
            if !waiting.isEmpty {
                if !word.isEmpty {
                    for chord in waiting { chords.append((word.count, chord)) }
                } else if var previous = out.popLast() {
                    for chord in waiting { previous.chords.append((previous.length, chord)) }
                    out.append(previous)
                }
            }
            end()
        }
        return out
    }

    static func lyricWords(_ texts: [String]) -> [LyricWord] {
        var out: [LyricWord] = []
        for (n, text) in texts.enumerated() {
            let characters = Array(text)
            var i = 0
            while i < characters.count {
                if characters[i].isWhitespace { i += 1; continue }
                let start = i
                while i < characters.count, !characters[i].isWhitespace { i += 1 }
                out.append(LyricWord(line: n, start: start, end: i, fold: fold(String(characters[start..<i]))))
            }
        }
        return out
    }

    static func same(_ a: String, _ b: String) -> Bool { !a.isEmpty && (a == b || ChordTimeline.near(a, b)) }

    /// The sheet's chords moved onto lyric lines `texts`: each sheet word matched to a lyric word in order (the longest
    /// run of equal words), a chord to the same letter of its word; a word without a match goes with its nearest matched
    /// neighbour's place. One list of chords per text.
    static func place(_ sheet: [ChordSheet.Line], texts: [String]) -> [[Placed]] {
        let a = sheetWords(sheet)
        let b = lyricWords(texts)
        var result = Array(repeating: [Placed](), count: texts.count)
        guard !a.isEmpty, !b.isEmpty else { return result }
        let n = a.count, m = b.count
        var best = Array(repeating: Array(repeating: 0, count: m + 1), count: n + 1)
        for i in stride(from: n - 1, through: 0, by: -1) {
            for j in stride(from: m - 1, through: 0, by: -1) {
                best[i][j] = same(a[i].fold, b[j].fold) ? best[i + 1][j + 1] + 1 : max(best[i + 1][j], best[i][j + 1])
            }
        }
        var match = Array(repeating: -1, count: n)
        var i = 0, j = 0
        while i < n, j < m {
            if same(a[i].fold, b[j].fold), best[i][j] == best[i + 1][j + 1] + 1 {
                match[i] = j; i += 1; j += 1
            } else if best[i + 1][j] >= best[i][j + 1] {
                i += 1
            } else {
                j += 1
            }
        }
        let matched = match.indices.filter { match[$0] >= 0 }
        for s in 0..<n {
            let word = a[s]
            if word.chords.isEmpty { continue }
            let exact = match[s] >= 0
            let target: Int
            if exact {
                target = match[s]
            } else if matched.isEmpty {
                target = n == 1 ? 0 : Int((Double(s) * Double(m - 1) / Double(n - 1)).rounded())
            } else {
                // The nearest matched word, the one before on a tie.
                let near = matched.min { x, y in
                    let dx = abs(x - s), dy = abs(y - s)
                    return dx != dy ? dx < dy : (x < s ? 0 : 1) < (y < s ? 0 : 1)
                }!
                target = min(max(match[near] + (s - near), 0), m - 1)
            }
            let lyricWord = b[target]
            let length = lyricWord.end - lyricWord.start
            for (letter, chord) in word.chords {
                let at: Int
                if letter >= word.length { at = lyricWord.end }
                else if exact { at = lyricWord.start + min(letter, length - 1) }
                else { at = lyricWord.start }
                result[lyricWord.line].append(Placed(at: at, chord: chord))
            }
        }
        return result.map { list in list.enumerated().sorted { $0.element.at != $1.element.at ? $0.element.at < $1.element.at : $0.offset < $1.offset }.map(\.element) }
    }
}

/// Where the chords of one row of words stand.
public enum ChordPlaces {
    /// Each chord at the place it wants (`x`, over its letter), or right of the one before it when they would overlap. One
    /// that would run off the right edge moves back until it fits, and pushes the ones before it only as far as needed
    /// (Mark, 2026-12-26: the last Am of a long line was cut off).
    public static func row(_ chords: [(x: CGFloat, width: CGFloat)], gap: CGFloat, width: CGFloat) -> [CGFloat] {
        var out: [CGFloat] = []
        var right = -CGFloat.infinity
        for chord in chords {
            let x = max(chord.x, right + gap)
            out.append(x)
            right = x + chord.width
        }
        guard width.isFinite else { return out }
        var edge = width
        for n in out.indices.reversed() {
            guard out[n] + chords[n].width > edge else { break }
            out[n] = max(0, edge - chords[n].width)
            edge = out[n] - gap
        }
        return out
    }
}

/// A lyric line cut up for the chords: its words in pieces, each piece starting where a chord is played inside a word,
/// and each chord with the piece it goes over.
public struct ChordFlow: Equatable, Sendable {
    public struct Piece: Equatable, Sendable {
        public var word: Int
        /// Where it starts in the line's text (in characters).
        public var start: Int
        public var text: String
    }

    public struct Spot: Equatable, Sendable {
        public var piece: Int
        public var end: Bool
        public var last: Bool
        public var chord: String
        /// Its place among the line's chords as the sheet has them, so a chord keeps its own view when another one shows
        /// or goes (Simplify).
        public var id = 0
    }

    public var pieces: [Piece] = []
    public var spots: [Spot] = []

    /// A chord right after the same chord isn't shown (see `ChordSheet.Line.withoutRepeats`); the words are still cut there,
    /// so they are the same pieces with Simplify on or off.
    public static func make(_ text: String, chords: [ChordLyrics.Placed]) -> ChordFlow {
        let characters = Array(text)
        var words: [(start: Int, end: Int)] = []
        var i = 0
        while i < characters.count {
            if characters[i].isWhitespace { i += 1; continue }
            let start = i
            while i < characters.count, !characters[i].isWhitespace { i += 1 }
            words.append((start, i))
        }
        guard !words.isEmpty else { return ChordFlow() }
        var out = ChordFlow()
        // Where each piece starts in the text, and each word's last piece.
        var pieceAt: [Int: Int] = [:]
        var lastPiece: [Int] = []
        for (w, word) in words.enumerated() {
            let cuts = Set(chords.map(\.at).filter { $0 > word.start && $0 < word.end }).sorted()
            var from = word.start
            for cut in cuts + [word.end] {
                pieceAt[from] = out.pieces.count
                out.pieces.append(Piece(word: w, start: from, text: String(characters[from..<cut])))
                from = cut
            }
            lastPiece.append(out.pieces.count - 1)
        }
        for (n, placed) in chords.enumerated() where n == 0 || chords[n - 1].chord != placed.chord {
            let at = max(0, placed.at)
            if let piece = pieceAt[at] {
                out.spots.append(Spot(piece: piece, end: false, last: false, chord: placed.chord, id: n))
            } else if at < words[0].start {
                out.spots.append(Spot(piece: 0, end: false, last: false, chord: placed.chord, id: n))
            } else {
                // In the spaces after a word, or after the last one: right after that word.
                let w = words.lastIndex { $0.end <= at } ?? 0
                out.spots.append(Spot(piece: lastPiece[w], end: true, last: w == words.count - 1, chord: placed.chord, id: n))
            }
        }
        return out
    }

    /// Android's FastOutSlowIn, cubic-bezier(0.4, 0, 0.2, 1): how far along the motion is at share `x` of its time.
    public static func fastOutSlowIn(_ x: Double) -> Double {
        guard x > 0 else { return 0 }
        guard x < 1 else { return 1 }
        func curve(_ t: Double, _ a: Double, _ b: Double) -> Double { 3 * (1 - t) * (1 - t) * t * a + 3 * (1 - t) * t * t * b + t * t * t }
        var low = 0.0, high = 1.0
        for _ in 0..<40 {
            let mid = (low + high) / 2
            if curve(mid, 0.4, 0.2) < x { low = mid } else { high = mid }
        }
        return curve((low + high) / 2, 0, 1)
    }
}
