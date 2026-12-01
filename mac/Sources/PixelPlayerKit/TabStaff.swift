import Foundation

/// Tab read as a staff, to draw in the app's own look instead of dashes (Mark, 2026-11-30: "die streepjes enz is lelijk"):
/// the strings with their names, the bars, the notes on their strings, and remarks such as palm muting with the stretch
/// they cover. Nil when the text isn't tab with string lines ("e|---"). The same rules as Android (TabStaff.kt).
public struct TabStaff: Equatable, Sendable {
    /// What is played at a column of a bar on a string: a fret ("12" spans two columns), "×", or a sign such as "h".
    public struct Note: Equatable, Sendable {
        public var column: Int
        public var string: Int
        public var text: String
        public var span: Int
    }

    /// A bar: how many columns of the tab it spans, and its notes.
    public struct Bar: Equatable, Sendable {
        public var columns: Int
        public var notes: [Note]
    }

    /// A remark over a stretch, such as palm muting: its label and the columns it covers (counted over the whole tab).
    public struct Mark: Equatable, Sendable {
        public var label: String
        public var from: Int
        public var to: Int
    }

    public var names: [String]
    public var bars: [Bar]
    public var marks: [Mark]

    /// A string line: its name (e, B, G, D, A, E, or with a sharp or flat) and what comes after its first bar line.
    static func stringLine(_ line: String) -> (name: String, body: [Character], offset: Int)? {
        let characters = Array(line)
        var i = 0
        while i < characters.count, characters[i].isWhitespace { i += 1 }
        guard i < characters.count, "ABCDEFGabcdefg".contains(characters[i]) else { return nil }
        var name = String(characters[i])
        i += 1
        if i < characters.count, characters[i] == "#" || characters[i] == "b" {
            name.append(characters[i])
            i += 1
        }
        while i < characters.count, characters[i] == " " { i += 1 }
        guard i < characters.count, characters[i] == "|" else { return nil }
        return (name, Array(characters[(i + 1)...]), i + 1)
    }

    public static func parse(_ text: String) -> TabStaff? {
        let lines = text.components(separatedBy: "\n").map { line -> String in
            var trimmed = Substring(line)
            while trimmed.last?.isWhitespace == true { trimmed = trimmed.dropLast() }
            return String(trimmed)
        }.filter { !$0.allSatisfy(\.isWhitespace) }
        let parsed = lines.enumerated().compactMap { i, line in stringLine(line).map { (line: i, name: $0.name, body: $0.body, offset: $0.offset) } }
        guard parsed.count >= 2 else { return nil }
        // A tab written as staffs one under the other (the same strings again) is one long tab: the staffs after each other.
        // The smallest set of strings that repeats ("E B G D A E" twice is two staffs, though E comes back inside one).
        let size = (2...max(2, parsed.count / 2)).first { n in
            parsed.count % n == 0 && stride(from: n, to: parsed.count, by: n).allSatisfy { g in (0..<n).allSatisfy { parsed[g + $0].name == parsed[$0].name } }
        } ?? parsed.count
        var bodies = Array(repeating: [Character](), count: size)
        // Per staff: the line its strings start on, where its body starts in its lines, and its first column in the whole.
        var staffs: [(line: Int, offset: Int, column: Int)] = []
        for g in 0..<(parsed.count / size) {
            let strings = parsed[(g * size)..<(g * size + size)]
            if g > 0, bodies[0].last != "|" { for s in 0..<size { bodies[s].append("|") } }
            staffs.append((strings.first!.line, strings.first!.offset, bodies[0].count))
            let widest = strings.map(\.body.count).max() ?? 0
            for (s, string) in strings.enumerated() {
                bodies[s] += string.body + Array(repeating: Character("-"), count: widest - string.body.count)
            }
        }
        let width = bodies.map(\.count).max() ?? 0
        func at(_ body: [Character], _ c: Int) -> Character? { body.indices.contains(c) ? body[c] : nil }
        var bars: [Bar] = []
        var start = 0
        var notes: [Note] = []
        var c = 0
        while c < width {
            if bodies.contains(where: { at($0, c) == "|" }) {
                if c > start { bars.append(Bar(columns: c - start, notes: notes)) }
                notes = []
                start = c + 1
                c += 1
                continue
            }
            for (s, body) in bodies.enumerated() {
                guard let ch = at(body, c) else { continue }
                if ch.isNumber, at(body, c - 1)?.isNumber != true {
                    var end = c
                    while at(body, end + 1)?.isNumber == true { end += 1 }
                    notes.append(Note(column: c - start, string: s, text: String(body[c...end]), span: end - c + 1))
                } else if ch == "x" || ch == "X" {
                    notes.append(Note(column: c - start, string: s, text: "\u{00D7}", span: 1))
                } else if "hpbr/\\~s".contains(ch) {
                    notes.append(Note(column: c - start, string: s, text: String(ch), span: 1))
                }
            }
            c += 1
        }
        if width > start { bars.append(Bar(columns: width - start, notes: notes)) }
        // Remarks: a word (PM, let ring) followed by dashes up to where it ends.
        var marks: [Mark] = []
        let pattern = try? NSRegularExpression(pattern: "([A-Za-z.][A-Za-z. ]*?)(-+\\|?|\\s*$)")
        for (n, line) in lines.enumerated() where stringLine(line) == nil {
            // Under the staff it follows: its columns counted from where that staff's body starts.
            let staff = staffs.last { $0.line <= n } ?? staffs[0]
            let range = NSRange(line.startIndex..., in: line)
            for match in pattern?.matches(in: line, range: range) ?? [] {
                guard let whole = Range(match.range, in: line), let labelRange = Range(match.range(at: 1), in: line) else { continue }
                let label = line[labelRange].trimmingCharacters(in: .whitespaces)
                guard !label.isEmpty, !whole.isEmpty else { continue }
                let first = line.distance(from: line.startIndex, to: whole.lowerBound)
                let last = line.distance(from: line.startIndex, to: whole.upperBound) - 1
                marks.append(Mark(label: label, from: first - staff.offset + staff.column, to: last - staff.offset + staff.column))
            }
        }
        return TabStaff(names: parsed.prefix(size).map(\.name), bars: bars.filter { $0.columns > 0 }, marks: marks)
    }

    /// Which bars go on which row: as many as fit with at least `minUnit` a column and `pad` on each side of every bar,
    /// a row always taking at least one bar; a later row starts with the strings' names again.
    public func rows(room: Double, minUnit: Double, pad: Double) -> [[Int]] {
        var out: [[Int]] = []
        var row: [Int] = []
        var columns = 0
        for (i, bar) in bars.enumerated() {
            if !row.isEmpty, Double(columns + bar.columns) * minUnit + Double(row.count + 1) * 2 * pad > room {
                out.append(row)
                row = []
                columns = 0
            }
            row.append(i)
            columns += bar.columns
        }
        if !row.isEmpty { out.append(row) }
        return out
    }

    /// The first column of each bar, counted over the whole tab (bar lines count as a column), for the remarks.
    public var firstColumns: [Int] {
        var out: [Int] = []
        var at = 0
        for bar in bars {
            out.append(at)
            at += bar.columns + 1
        }
        return out
    }
}
