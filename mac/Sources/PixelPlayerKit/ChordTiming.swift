import Foundation

/// A chord sheet laid along the song: its lines in the order they are sung, each with the moment it starts, borrowed
/// from the synced lyrics by comparing the words. Nobody times anything by hand.
///
/// The sheet's own lines are shown (its chords sit at exact places in its own words); the lyrics only give the times.
/// A part the sheet writes once and the song sings three times (a chorus) is shown each time it is sung. Lines without
/// words (intro, solo) get a time between their neighbours. Without synced lyrics the sheet is shown as it is, untimed.
public struct ChordTimeline: Equatable, Sendable {
    public struct Row: Equatable, Sendable {
        public var line: ChordSheet.Line
        /// When the line starts; nil for part names, blank lines, and every line of an untimed sheet.
        public var time: Double?
        /// The time is guessed between two sung lines.
        public var estimated: Bool
        /// The second of two sheet lines for one sung line: the rest of the line before it, not a line of its own.
        public var joins: Bool
        /// A sung line the sheet doesn't have: its own words, without chords.
        public var lyricsOnly: Bool

        public init(line: ChordSheet.Line, time: Double? = nil, estimated: Bool = false, joins: Bool = false, lyricsOnly: Bool = false) {
            self.line = line
            self.time = time
            self.estimated = estimated
            self.joins = joins
            self.lyricsOnly = lyricsOnly
        }
    }

    public var rows: [Row]
    /// The lines follow the song.
    public var synced: Bool
    /// How many of the sung lines found their line in the sheet, of how many.
    public var matched: Int
    public var sung: Int

    public init(rows: [Row], synced: Bool, matched: Int = 0, sung: Int = 0) {
        self.rows = rows
        self.synced = synced
        self.matched = matched
        self.sung = sung
    }

    /// The sheet as it is, without times.
    public static func untimed(_ sheet: ChordSheet) -> ChordTimeline {
        ChordTimeline(rows: sheet.lines.map { Row(line: $0) }, synced: false)
    }

    /// The row played at a moment: the last timed row that has started. Nil before the first and for an untimed sheet.
    public func index(at seconds: Double) -> Int? {
        var found: Int?
        for (i, row) in rows.enumerated() {
            guard let time = row.time else { continue }
            if time <= seconds { found = i } else { break }
        }
        return found
    }

    /// Two lines are taken as the same from this likeness on (0 nothing alike, 1 the same words).
    static let threshold = 0.55

    public static func make(sheet: ChordSheet, lyrics: Lyrics?, duration: Double? = nil) -> ChordTimeline {
        let sung = (lyrics?.isSynced == true ? lyrics!.lines : []).enumerated().filter { $0.element.time != nil && !words($0.element.text).isEmpty }
        guard !sung.isEmpty else {
            return ChordTimeline(rows: sheet.lines.map { Row(line: $0) }, synced: false, matched: 0, sung: 0)
        }
        let sheetIndex = sheet.lines.indices.filter { sheet.lines[$0].kind == .words && !words(sheet.lines[$0].text).isEmpty }
        let a = sheetIndex.map { words(sheet.lines[$0].text) }
        let b = sung.map { words($0.element.text) }
        let pairs = align(a, b)
        // Which sheet line each sung line belongs to; the second of two sung lines on one sheet line has none of its own.
        var lineFor: [Int: Int] = [:]
        var sharesPrevious = Set<Int>()
        // The second of two sheet lines for one sung line, by the first (a last word put on a line of its own).
        var restOf: [Int: Int] = [:]
        for pair in pairs {
            lineFor[pair.b] = sheetIndex[pair.a]
            if pair.bCount == 2 { sharesPrevious.insert(pair.b + 1) }
            if pair.aCount == 2 { restOf[sheetIndex[pair.a]] = sheetIndex[pair.a + 1] }
        }

        // A sung line without a place in order may still be in the sheet elsewhere: a chorus written once, or a part
        // the sheet puts in another order. Those sheet lines are shown where they are sung, not also in their own place.
        var elsewhere: [Int: Int] = [:]
        for j in b.indices where lineFor[j] == nil && !sharesPrevious.contains(j) {
            if let s = best(b[j], in: a), s.score >= threshold { elsewhere[j] = sheetIndex[s.index] }
        }
        let shownElsewhere = Set(elsewhere.values).subtracting(lineFor.values)
        // Too little fits (a sheet of another song or version): the sheet as it is, untimed, rather than mixed with the lyrics.
        let fits = lineFor.count + sharesPrevious.count + elsewhere.count
        guard fits >= 2, Double(fits) >= Double(sung.count) * 0.25 else {
            return ChordTimeline(rows: sheet.lines.map { Row(line: $0) }, synced: false, matched: fits, sung: sung.count)
        }

        var rows: [Row] = []
        var next = 0
        func catchUp(to end: Int) {
            for k in next..<max(next, end) where !shownElsewhere.contains(k) { rows.append(Row(line: sheet.lines[k])) }
        }
        for (j, entry) in sung.enumerated() {
            let time = entry.element.time!
            if sharesPrevious.contains(j) { continue }
            if let s = lineFor[j], s >= next {
                catchUp(to: s)
                rows.append(Row(line: sheet.lines[s], time: time))
                next = s + 1
                // Its rest right after it, marked as such, so it goes with this sung line and is not shown again on its
                // own (Flemming, Paracetamollen: its last word on a line of its own came twice; Mark, 2026-12-26).
                if let rest = restOf[s] {
                    catchUp(to: rest)
                    rows.append(Row(line: sheet.lines[rest], joins: true))
                    next = rest + 1
                }
            } else if let source = elsewhere[j] {
                // Under its part's name when it is the part's first line.
                if let head = sheet.lines[..<source].lastIndex(where: { $0.kind != .blank }), sheet.lines[head].kind == .section,
                   rows.last?.line != sheet.lines[head] {
                    if let last = rows.last, last.line.kind != .blank { rows.append(Row(line: .blank)) }
                    rows.append(Row(line: sheet.lines[head]))
                }
                rows.append(Row(line: sheet.lines[source], time: time))
            } else {
                // Only in the lyrics (an ad-lib, a part the sheet leaves out): the words at their time, without chords.
                rows.append(Row(line: .words([ChordSheet.Part(text: entry.element.text)]), time: time, lyricsOnly: true))
            }
        }
        catchUp(to: sheet.lines.count)
        estimate(&rows, end: duration)
        return ChordTimeline(rows: rows, synced: true, matched: fits, sung: sung.count)
    }

    /// Lines of chords and words that got no time get one between their timed neighbours, spread evenly.
    static func estimate(_ rows: inout [Row], end: Double?) {
        let timed = rows.indices.filter { rows[$0].time != nil }
        guard let first = timed.first, let last = timed.last else { return }
        func spread(_ range: [Int], from start: Double, to stop: Double, includeStart: Bool) {
            let open = range.filter { rows[$0].line.kind == .words || rows[$0].line.kind == .chords }
            guard !open.isEmpty, stop > start else { return }
            let steps = Double(open.count + (includeStart ? 0 : 1))
            for (n, i) in open.enumerated() {
                rows[i].time = start + (stop - start) * Double(n + (includeStart ? 0 : 1)) / steps
                rows[i].estimated = true
            }
        }
        spread(Array(0..<first), from: 0, to: rows[first].time!, includeStart: true)
        for (p, q) in zip(timed, timed.dropFirst()) where q > p + 1 {
            spread(Array((p + 1)..<q), from: rows[p].time!, to: rows[q].time!, includeStart: false)
        }
        if last + 1 < rows.count {
            let stop = max(end ?? 0, rows[last].time! + 8)
            spread(Array((last + 1)..<rows.count), from: rows[last].time!, to: stop, includeStart: false)
        }
    }

    /// The words of a line, folded, for comparing.
    static func words(_ text: String) -> [String] {
        TextMatch.fold(text).split(separator: " ").map(String.init)
    }

    /// How alike two lines are: the words they share, counted both ways, of all their words. A word spelt a little
    /// differently (tonite and tonight, colour and color) counts as shared.
    static func likeness(_ a: [String], _ b: [String]) -> Double {
        guard !a.isEmpty, !b.isEmpty else { return 0 }
        var counts: [String: Int] = [:]
        for word in a { counts[word, default: 0] += 1 }
        var shared = 0
        var left: [String] = []
        for word in b {
            if let count = counts[word], count > 0 { shared += 1; counts[word] = count - 1 } else { left.append(word) }
        }
        var rest = counts.flatMap { Array(repeating: $0.key, count: $0.value) }
        for word in left where word.count >= 4 {
            if let k = rest.firstIndex(where: { near($0, word) }) { shared += 1; rest.remove(at: k) }
        }
        return 2 * Double(shared) / Double(a.count + b.count)
    }

    /// One letter different, added or left out (two for long words).
    static func near(_ a: String, _ b: String) -> Bool {
        let limit = min(a.count, b.count) >= 8 ? 2 : 1
        guard abs(a.count - b.count) <= limit, min(a.count, b.count) >= 4 else { return false }
        let x = Array(a), y = Array(b)
        var previous = Array(0...y.count)
        for i in 1...x.count {
            var current = [i] + Array(repeating: 0, count: y.count)
            for j in 1...y.count {
                current[j] = min(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + (x[i - 1] == y[j - 1] ? 0 : 1))
            }
            if current.min()! > limit { return false }
            previous = current
        }
        return previous[y.count] <= limit
    }

    static func best(_ line: [String], in sheet: [[String]]) -> (index: Int, score: Double)? {
        sheet.indices.map { ($0, likeness(line, sheet[$0])) }.max { $0.1 < $1.1 }
    }

    struct Pair: Equatable {
        var a: Int
        var b: Int
        /// One sheet line can hold two sung lines, or two sheet lines one sung line.
        var aCount = 1
        var bCount = 1
    }

    /// The sheet's lines matched to the sung lines in order, the best total likeness, where a line may go unmatched and
    /// one line may stand for two on the other side (the sheet and the lyrics often break lines differently).
    static func align(_ a: [[String]], _ b: [[String]]) -> [Pair] {
        let n = a.count, m = b.count
        guard n > 0, m > 0 else { return [] }
        // best[i][j]: the best score for a[i...] and b[j...]. A match scores its likeness times the lines it covers.
        var best = Array(repeating: Array(repeating: 0.0, count: m + 1), count: n + 1)
        var move = Array(repeating: Array(repeating: 0, count: m + 1), count: n + 1)
        for i in stride(from: n - 1, through: 0, by: -1) {
            for j in stride(from: m - 1, through: 0, by: -1) {
                var score = best[i + 1][j], step = 1
                if best[i][j + 1] > score { score = best[i][j + 1]; step = 2 }
                let one = likeness(a[i], b[j])
                if one >= threshold, one * 2 + best[i + 1][j + 1] > score { score = one * 2 + best[i + 1][j + 1]; step = 3 }
                // One line for two only when the pair fits better than either line alone: an ad-lib before a line must
                // not be taken into it.
                if j + 1 < m {
                    let two = likeness(a[i], b[j] + b[j + 1])
                    if two >= threshold, two > one, two > likeness(a[i], b[j + 1]), two * 3 + best[i + 1][j + 2] > score { score = two * 3 + best[i + 1][j + 2]; step = 4 }
                }
                if i + 1 < n {
                    let two = likeness(a[i] + a[i + 1], b[j])
                    if two >= threshold, two > one, two > likeness(a[i + 1], b[j]), two * 3 + best[i + 2][j + 1] > score { score = two * 3 + best[i + 2][j + 1]; step = 5 }
                }
                best[i][j] = score
                move[i][j] = step
            }
        }
        var pairs: [Pair] = []
        var i = 0, j = 0
        while i < n, j < m {
            switch move[i][j] {
            case 1: i += 1
            case 2: j += 1
            case 3: pairs.append(Pair(a: i, b: j)); i += 1; j += 1
            case 4: pairs.append(Pair(a: i, b: j, bCount: 2)); i += 1; j += 2
            case 5: pairs.append(Pair(a: i, b: j, aCount: 2)); i += 2; j += 1
            default: i += 1
            }
        }
        return pairs
    }
}
