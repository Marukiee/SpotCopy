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
        /// False when its word of the sheet wasn't found in the lyrics and it went with a neighbouring word (as Android).
        public var exact = true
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
        // Whether a lyric line has a line of the sheet of its own (not only its own words the timeline gave it).
        var own = Array(repeating: false, count: lyric.count)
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
            if line.kind == .words, let time = row.time, !row.estimated, !row.joins {
                guard let j = lineAt(time) else { pending.append(Extra(line: line, time: row.time)); continue }
                // Sheet lines just before it that are the start of this lyric line (the sheet put its first words on a
                // line of their own) go with it, not as rows of their own.
                var lead: [ChordSheet.Line] = []
                while let extra = pending.last, extra.kind == .words, leads(extra.line, lead + [line], lyric[j].text) {
                    lead.insert(extra.line, at: 0)
                    pending.removeLast()
                }
                before[j] += pending
                pending.removeAll()
                sheetFor[j] += lead + [line]
                if !row.lyricsOnly { own[j] = true }
                taken[j] = true
                last = j
            } else if line.kind == .words, last >= 0, pending.allSatisfy({ $0.kind == .section }),
                      row.joins || continues(sheetFor[last], line, reach(last)) {
                // The rest of the lyric line before it (the sheet broke one lyric line in two). Also across a part name:
                // a part the sheet starts with words the lyrics still sing at the end of the line before (a pickup);
                // the part name then stands before the next lyric line.
                sheetFor[last].append(line)
                own[last] = true
            } else {
                // A part name, a line of only chords, tab, or a line only the sheet has: an extra row.
                pending.append(Extra(line: line, time: row.time))
            }
        }
        // A stretch of lyric lines without chords with sheet lines with words beside it as extra rows (before, between or
        // right after those lines): when they are the same singing, the sheet lines go with those lyric lines instead
        // (Train, Hey, Soul Sister: the sung intro written in other sounds; Mark, 2026-12-26).
        var spread: [Int: [Placed]] = [:]
        func bare(_ i: Int) -> Bool { hasWords[i] && spread[i] == nil && !sheetFor[i].contains { !$0.chords.isEmpty } }
        func holder(_ k: Int) -> [Extra] { k < lyric.count ? before[k] : pending }
        var start = 0
        while start < lyric.count {
            guard bare(start) else { start += 1; continue }
            var end = start
            while end < lyric.count, bare(end) || !hasWords[end] { end += 1 }
            var lines = (start..<end).filter { hasWords[$0] }
            // The first may share the sheet line before it (one sheet line for two lyric lines).
            if let previous = stride(from: start - 1, through: 0, by: -1).first(where: { hasWords[$0] }), sheetFor[start].isEmpty {
                let so = ChordTimeline.words(sheetFor[previous].map(\.text).joined(separator: " "))
                if common(so, ChordTimeline.words(lyric[previous].text + " " + lyric[start].text)) > common(so, ChordTimeline.words(lyric[previous].text)) {
                    lines.removeFirst()
                }
            }
            let rows = (start...end).flatMap { holder($0).filter { $0.kind == .words } }
            if !lines.isEmpty, rows.contains(where: { !$0.line.chords.isEmpty }),
               let first = (start...end).first(where: { holder($0).contains { $0.kind == .words } }) {
                // The lyric lines right beside the rows: sung sounds go to the sounds next to them, other words to the one
                // to three lines next to them that are the same singing.
                let earlier = lines.filter { $0 < first }, later = lines.filter { $0 >= first }
                let sheet = rows.map(\.line)
                func sounds(_ side: [Int]) -> [Int] { Array(side.prefix { vocal(lyric[$0].text) }) }
                var sung: [Int] = []
                if vocal(sheet.map(\.text).joined(separator: " ")) {
                    sung = sounds(later)
                    if sung.isEmpty { sung = Array(sounds(Array(earlier.reversed())).reversed()) }
                }
                var target = sung
                if target.isEmpty {
                    search: for n in 1...3 {
                        for side in [Array(earlier.suffix(n)), Array(later.prefix(n))] where !side.isEmpty && sameSinging(sheet, side.map { lyric[$0].text }) {
                            target = side
                            break search
                        }
                    }
                }
                if !target.isEmpty {
                    for k in start...end {
                        if k < lyric.count { before[k].removeAll { $0.kind == .words } } else { pending.removeAll { $0.kind == .words } }
                    }
                    if !sung.isEmpty {
                        for (n, chords) in spreadOver(sheet, target.map { lyric[$0].text }).enumerated() { spread[target[n]] = chords }
                    } else {
                        for k in target { sheetFor[k].removeAll() }
                        sheetFor[target[0]] += sheet
                        own[target[0]] = true
                    }
                }
            }
            start = end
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
        // The chords onto the words, for each stretch of lyric lines without a pause or a row between them at once: a sheet
        // line that starts in the lyric line before it, or runs on into the next, still puts each chord on its own word
        // (Flemming, Paracetamollen: a chord on a word at the end of the line before went to the start of the line;
        // Mark, 2026-12-26). A lyric line without a sheet line of its own shares the one before it, also after a pause.
        var run: [Int] = []
        func flush() {
            defer { run.removeAll() }
            guard run.contains(where: { sheetFor[$0].contains { !$0.chords.isEmpty } }) else { return }
            let placed = place(
                groups: run.map { sheetFor[$0] }, texts: run.map { lyric[$0].text }, own: run.map { own[$0] },
                pause: run.enumerated().map { n, i in n == 0 || (run[n - 1] + 1..<i).contains { !hasWords[$0] } }
            )
            for (n, i) in run.enumerated() { out[i].chords = placed[n] }
        }
        for i in lyric.indices where hasWords[i] {
            if let sung = spread[i] {
                flush()
                out[i].chords = sung
                continue
            }
            if let previous = run.last, !sheetFor[i].isEmpty, !before[i].isEmpty || (previous + 1..<i).contains(where: { !hasWords[$0] }) { flush() }
            run.append(i)
        }
        flush()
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

    /// Whether `line` is the rest of the lyric line the sheet lines `so` far went with: together they fit it better, or
    /// at least half its words are words of the lyric line the lines so far left over (a last word on a line of its own,
    /// which hardly changes the likeness of a long line).
    static func continues(_ so: [ChordSheet.Line], _ line: ChordSheet.Line, _ lyric: String) -> Bool {
        guard !so.isEmpty else { return false }
        let target = ChordTimeline.words(lyric)
        let now = ChordTimeline.words(so.map(\.text).joined(separator: " "))
        let added = ChordTimeline.words(line.text)
        let with = now + added
        if ChordTimeline.likeness(with, target) > ChordTimeline.likeness(now, target) + 0.05 { return true }
        return !added.isEmpty && 2 * (common(with, target) - common(now, target)) >= added.count
    }

    /// Whether `line` is the start of the lyric line the sheet lines `rest` go with: at least half its words are words
    /// of that lyric line before the ones they have.
    static func leads(_ line: ChordSheet.Line, _ rest: [ChordSheet.Line], _ lyric: String) -> Bool {
        let target = ChordTimeline.words(lyric)
        let now = ChordTimeline.words(rest.map(\.text).joined(separator: " "))
        let added = ChordTimeline.words(line.text)
        return !added.isEmpty && 2 * (common(added + now, target) - common(now, target)) >= added.count
    }

    /// How many words two lines have in common in the same order.
    /// Words sung as sounds, not text: hey, oh, ooh, oeh, na, la, yeah, whoa, mm, da, doo.
    static let sound = try! NSRegularExpression(pattern: "^(?:h?e+y+|h?a+y+|h?a+h*|o+h*|o+e+h*|u+h*|h+u+h*|w+h*o+a*h*|h+o+|n+a+h*|l+a+|d+a+|d+[oiu]+|b+a+|y+e+a*h*|y+a+h*|m+h*|h+m+|w+o+)+$")

    /// Whether `text` is sung sounds: at least three quarters of its words.
    static func vocal(_ text: String) -> Bool {
        let words = ChordTimeline.words(text)
        let sounds = words.filter { sound.firstMatch(in: $0, range: NSRange($0.startIndex..., in: $0)) != nil }
        return !words.isEmpty && sounds.count * 4 >= words.count * 3
    }

    /// Whether sheet lines `rows` and lyric lines `lines` are the same singing written apart: both sung sounds, at least half
    /// the sheet's words in the lyrics in the same order, or the letters mostly alike ("all right" and "alright").
    static func sameSinging(_ rows: [ChordSheet.Line], _ lines: [String]) -> Bool {
        let row = rows.map(\.text).joined(separator: " "), sung = lines.joined(separator: " ")
        if vocal(row) && vocal(sung) { return true }
        let a = ChordTimeline.words(row), b = ChordTimeline.words(sung)
        if !a.isEmpty && 2 * common(a, b) >= a.count { return true }
        let x = Array(a.joined()), y = Array(b.joined())
        guard !x.isEmpty, !y.isEmpty else { return false }
        var best = Array(repeating: Array(repeating: 0, count: y.count + 1), count: x.count + 1)
        for i in stride(from: x.count - 1, through: 0, by: -1) {
            for j in stride(from: y.count - 1, through: 0, by: -1) {
                best[i][j] = x[i] == y[j] ? best[i + 1][j + 1] + 1 : max(best[i + 1][j], best[i][j + 1])
            }
        }
        return 2.0 * Double(best[0][0]) / Double(x.count + y.count) >= 0.6
    }

    /// The chords of sung sounds the sheet spells otherwise (`sheet`) spread in order over lyric lines `texts`: each at the
    /// word at the same place through the letters, never two on one word while there are words left.
    static func spreadOver(_ sheet: [ChordSheet.Line], _ texts: [String]) -> [[Placed]] {
        let b = lyricWords(texts)
        var result = Array(repeating: [Placed](), count: texts.count)
        guard let lastWord = b.last else { return result }
        let total = max(1, sheet.reduce(0) { $0 + $1.text.filter { !$0.isWhitespace }.count })
        var starts = [0]
        for word in b { starts.append(starts[starts.count - 1] + word.end - word.start) }
        var seen = 0, previous = -1
        for line in sheet {
            for part in line.parts {
                if let chord = part.chord {
                    if seen >= total {
                        result[lastWord.line].append(Placed(at: lastWord.end, chord: chord, exact: false))
                    } else {
                        let at = Double(seen) / Double(total) * Double(starts[starts.count - 1])
                        var t = b.indices.last { Double(starts[$0]) <= at } ?? 0
                        if t <= previous { t = min(previous + 1, b.count - 1) }
                        previous = t
                        result[b[t].line].append(Placed(at: b[t].start, chord: chord, exact: false))
                    }
                }
                seen += part.text.filter { !$0.isWhitespace }.count
            }
        }
        return result.map { $0.sorted { $0.at < $1.at } }
    }

    static func common(_ a: [String], _ b: [String]) -> Int {
        guard !a.isEmpty, !b.isEmpty else { return 0 }
        var best = Array(repeating: Array(repeating: 0, count: b.count + 1), count: a.count + 1)
        for i in stride(from: a.count - 1, through: 0, by: -1) {
            for j in stride(from: b.count - 1, through: 0, by: -1) {
                best[i][j] = same(a[i], b[j]) ? best[i + 1][j + 1] + 1 : max(best[i + 1][j], best[i][j + 1])
            }
        }
        return best[0][0]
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

    /// The chords of `groups` (the sheet lines of each lyric line in `texts`, empty for a line that has none of its own)
    /// moved onto those lines: all the sheet's words matched in order to all the lyric words, a word best to one of its
    /// own lyric line, else to one of the line before or after it that that line's own sheet lines leave over (the sheet
    /// and the lyrics break the lines in other places). A chord goes to the same letter of its word; a word without a
    /// match goes with its nearest matched neighbour's place. One list of chords per text. `own`: whether a text has a line
    /// of the sheet of its own (not only its own words); `pause`: whether a pause comes before it.
    static func place(groups: [[ChordSheet.Line]], texts: [String], own: [Bool]? = nil, pause: [Bool]? = nil) -> [[Placed]] {
        let own = own ?? texts.map { _ in true }, pause = pause ?? texts.map { _ in true }
        var a: [SheetWord] = []
        var home: [Int] = []
        for (g, group) in groups.enumerated() {
            let words = sheetWords(group)
            a += words
            home += Array(repeating: g, count: words.count)
        }
        let b = lyricWords(texts)
        var result = Array(repeating: [Placed](), count: texts.count)
        guard !a.isEmpty, !b.isEmpty else { return result }
        // A lyric line with no sheet line of its own counts as the one before it's (it shares that sheet line).
        var owner = Array(texts.indices)
        for t in texts.indices.dropFirst() where groups.indices.contains(t) && groups[t].isEmpty { owner[t] = owner[t - 1] }
        func weight(_ i: Int, _ j: Int) -> Double {
            guard same(a[i].fold, b[j].fold) else { return 0 }
            let line = b[j].line
            if owner[line] == home[i] { return 1 }
            return abs(line - home[i]) <= 1 || abs(owner[line] - home[i]) <= 1 ? 0.5 : 0
        }
        let n = a.count, m = b.count
        var best = Array(repeating: Array(repeating: 0.0, count: m + 1), count: n + 1)
        for i in stride(from: n - 1, through: 0, by: -1) {
            for j in stride(from: m - 1, through: 0, by: -1) {
                let w = weight(i, j)
                best[i][j] = max(best[i + 1][j], best[i][j + 1], w > 0 ? best[i + 1][j + 1] + w : 0)
            }
        }
        var match = Array(repeating: -1, count: n)
        var i = 0, j = 0
        while i < n, j < m {
            let w = weight(i, j)
            if w > 0, best[i][j] == best[i + 1][j + 1] + w {
                match[i] = j; i += 1; j += 1
            } else if best[i + 1][j] > best[i][j + 1] || (best[i + 1][j] == best[i][j + 1] && b[j].line >= home[i]) {
                i += 1
            } else {
                // On a tie, a word of a lyric line before the sheet word's own is passed, not the sheet word: it waits
                // for its own line (a repeated word keeps its first chord there).
                j += 1
            }
        }
        // Two or more chords a sheet line plays after its last word: the lyric line they went to, where, and their places in
        // its list.
        var loose: [(line: Int, at: Int, places: [Int])] = []
        for s in 0..<n {
            let word = a[s]
            if word.chords.isEmpty { continue }
            let exact = match[s] >= 0
            let target: Int
            if exact {
                target = match[s]
            } else {
                // Within the lyric lines of its own sheet line: its own, those that share it, and those its words went to.
                let group = a.indices.filter { home[$0] == home[s] }
                let matched = group.filter { match[$0] >= 0 }
                let lines = Set(texts.indices.filter { owner[$0] == home[s] } + matched.map { b[match[$0]].line })
                let span = b.indices.filter { lines.contains(b[$0].line) }
                let low = span.first ?? 0, high = span.last ?? m - 1
                if matched.isEmpty {
                    let k = s - (group.first ?? s), count = group.count
                    target = low + (count <= 1 ? 0 : Int((Double(k) * Double(high - low) / Double(count - 1)).rounded()))
                } else {
                    // The nearest matched word, the one before on a tie.
                    let near = matched.min { x, y in
                        let dx = abs(x - s), dy = abs(y - s)
                        return dx != dy ? dx < dy : (x < s ? 0 : 1) < (y < s ? 0 : 1)
                    }!
                    target = min(max(match[near] + (s - near), low), high)
                }
            }
            let lyricWord = b[target]
            let length = lyricWord.end - lyricWord.start
            var after: [Int] = []
            for (letter, chord) in word.chords {
                let at: Int
                if letter >= word.length { at = lyricWord.end }
                else if exact { at = lyricWord.start + min(letter, length - 1) }
                else { at = lyricWord.start }
                if letter >= word.length { after.append(result[lyricWord.line].count) }
                result[lyricWord.line].append(Placed(at: at, chord: chord, exact: exact))
            }
            if after.count >= 2 { loose.append((lyricWord.line, lyricWord.end, after)) }
        }
        // Those chords play over what is sung after that word: the rest of its line and the sung lines right after it that
        // the sheet doesn't have (the oh's after a chorus, an echo, an ad-lib). With such lines after it they go there, in
        // order, evenly over the words, onto no more of those lines than there are chords, and several on one word over its
        // sounds (oh-oh-oh-oh); without them they stay, and so they do when the sheet goes on on that line (Smallpools,
        // Lovetap!; Mark, 2026-12-26).
        // The lyric words a word of the sheet itself went to (not the words the timeline gave a line it doesn't have).
        var sheetWord = Array(repeating: false, count: m)
        for s in 0..<n where match[s] >= 0 && own[home[s]] { sheetWord[match[s]] = true }
        var drop = Array(repeating: Set<Int>(), count: texts.count)
        var added = Array(repeating: [Placed](), count: texts.count)
        for (line, at, places) in loose {
            if b.indices.contains(where: { sheetWord[$0] && b[$0].line == line && b[$0].start >= at }) { continue }
            if result[line].indices.contains(where: { !places.contains($0) && result[line][$0].at > at }) { continue }
            var lines: [Int] = []
            for t in line + 1..<texts.count {
                guard lines.count < places.count, !pause[t], !own[t], result[t].isEmpty, added[t].isEmpty,
                      !b.indices.contains(where: { sheetWord[$0] && b[$0].line == t }) else { break }
                lines.append(t)
            }
            if lines.isEmpty { continue }
            let words = b.filter { ($0.line == line && $0.start >= at) || lines.contains($0.line) }
            drop[line].formUnion(places)
            let groups = Dictionary(grouping: places.indices) { k in k * words.count / places.count }
            for w in groups.keys.sorted() {
                let ks = groups[w]!, word = words[w]
                let text = Array(texts[word.line])[word.start..<word.end].map { $0 }
                let sounds = [0] + (1..<max(1, text.count)).filter { text[$0 - 1] == "-" && text[$0].isLetter }
                for (j, k) in ks.enumerated() {
                    added[word.line].append(Placed(at: word.start + sounds[j * sounds.count / ks.count], chord: result[line][places[k]].chord, exact: false))
                }
            }
        }
        result = result.enumerated().map { l, list in list.enumerated().filter { !drop[l].contains($0.offset) }.map(\.element) + added[l] }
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
