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

    /// For one lyric line: extra rows before it, its chords, and (for the last line) extra rows after it.
    public struct LineChords: Equatable, Sendable {
        public var before: [ChordSheet.Line] = []
        public var chords: [Placed] = []
        public var after: [ChordSheet.Line] = []
        public var isEmpty: Bool { before.isEmpty && chords.isEmpty && after.isEmpty }
    }

    public var lines: [LineChords]

    public subscript(i: Int) -> LineChords? { lines.indices.contains(i) ? lines[i] : nil }

    /// Nil when the sheet couldn't be laid along synced lyrics: then the sheet is shown on its own.
    public static func make(timeline: ChordTimeline, lyrics: Lyrics) -> ChordLyrics? {
        guard timeline.synced, lyrics.isSynced, !lyrics.lines.isEmpty else { return nil }
        let lyric = lyrics.lines
        let hasWords = lyric.map { !ChordTimeline.words($0.text).isEmpty }
        var taken = Array(repeating: false, count: lyric.count)
        var sheetFor = Array(repeating: [ChordSheet.Line](), count: lyric.count)
        var before = Array(repeating: [ChordSheet.Line](), count: lyric.count)
        var pending: [ChordSheet.Line] = []
        var last = -1
        func lineAt(_ time: Double) -> Int? {
            lyric.indices.first { lyric[$0].time == time && hasWords[$0] && !taken[$0] }
                ?? lyric.indices.first { lyric[$0].time == time && hasWords[$0] }
        }
        for row in timeline.rows {
            let line = row.line
            if line.kind == .blank { continue }
            if line.kind == .words, let time = row.time, !row.estimated {
                guard let j = lineAt(time) else { pending.append(line); continue }
                before[j] += pending
                pending.removeAll()
                sheetFor[j].append(line)
                taken[j] = true
                last = j
            } else if line.kind == .words, last >= 0, pending.isEmpty, continues(sheetFor[last], line, lyric[last].text) {
                // The rest of the lyric line before it (the sheet broke one lyric line in two).
                sheetFor[last].append(line)
            } else {
                // A part name, a line of only chords, tab, or a line only the sheet has: an extra row.
                pending.append(line)
            }
        }
        var out = lyric.indices.map { LineChords(before: before[$0]) }
        if !pending.isEmpty { out[out.count - 1].after = pending }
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
        return ChordLyrics(lines: out)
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
