import Foundation

/// How to play a chord on a guitar in standard tuning: for every string (low E first) the fret, 0 for open and nil for
/// not played. Worked out for any chord name, so G, Cadd9, F#m7b5 and D/F# all get theirs.
public struct Voicing: Equatable, Hashable, Sendable {
    public var frets: [Int?]

    public init(_ frets: [Int?]) {
        self.frets = frets
    }

    /// From "x32010" or, with frets above 9, "x-10-12-12-11-x".
    public init?(_ text: String) {
        let parts = text.contains("-") ? text.split(separator: "-").map(String.init) : text.map { String($0) }
        guard parts.count == 6 else { return nil }
        frets = parts.map { Int($0) }
    }

    public var text: String {
        let parts = frets.map { $0.map(String.init) ?? "x" }
        return frets.contains { ($0 ?? 0) > 9 } ? parts.joined(separator: "-") : parts.joined()
    }

    /// The lowest fret pressed, 0 when only open strings sound.
    public var lowest: Int { frets.compactMap { $0 }.filter { $0 > 0 }.min() ?? 0 }
    public var highest: Int { frets.compactMap { $0 }.max() ?? 0 }

    /// The fret the diagram starts at: 1 when the chord fits the first frets, else the lowest fret pressed.
    public var startFret: Int { highest <= 4 ? 1 : lowest }

    /// A finger lying across strings at the lowest fret: from which string to which (low E is 0), when it does.
    public var barre: (from: Int, to: Int, fret: Int)? {
        let low = lowest
        guard low > 0 else { return nil }
        let at = frets.indices.filter { frets[$0] == low }
        guard let first = at.first, let last = at.last, last > first else { return nil }
        // Every string from the first to the last is pressed at that fret or higher.
        guard (first...last).allSatisfy({ (frets[$0] ?? -1) >= low }) else { return nil }
        // Only when the strings at that fret couldn't be played with fingers left over.
        let fingers = frets.compactMap { $0 }.filter { $0 > 0 }.count
        guard fingers > 4 || at.count >= 3 else { return nil }
        return (first, last, low)
    }
}

public enum ChordShapes {
    /// Standard tuning, low to high, as notes in the octave (E is 4).
    static let tuning = [4, 9, 2, 7, 11, 4]

    /// The shapes most players reach for first, for the chords every song has. The rest is worked out.
    static let common: [String: [String]] = [
        "C": ["x32010"], "C7": ["x32310"], "Cmaj7": ["x32000"], "Cadd9": ["x32033"], "Cm": ["x35543"],
        "D": ["xx0232"], "D7": ["xx0212"], "Dm": ["xx0231"], "Dm7": ["xx0211"], "Dmaj7": ["xx0222"], "Dsus2": ["xx0230"], "Dsus4": ["xx0233"],
        "E": ["022100"], "E7": ["020100"], "Em": ["022000"], "Em7": ["022030"], "Emaj7": ["021100"], "Esus4": ["022200"],
        "F": ["133211"], "Fmaj7": ["xx3210"], "Fm": ["133111"],
        "G": ["320003"], "G7": ["320001"], "Gmaj7": ["320002"], "Gsus4": ["330013"],
        "A": ["x02220"], "A7": ["x02020"], "Am": ["x02210"], "Am7": ["x02010"], "Amaj7": ["x02120"], "Asus2": ["x02200"], "Asus4": ["x02230"],
        "B": ["x24442"], "B7": ["x21202"], "Bm": ["x24432"], "Bm7": ["x20202"],
        "F#": ["244322"], "F#m": ["244222"], "F#7": ["242322"], "C#": ["x46664"], "C#m": ["x46654"], "G#m": ["466444"],
        "Ab": ["466544"], "Bb": ["x13331"], "Bbm": ["x13321"], "Eb": ["x68886"], "Ebm": ["x68876"], "Gm": ["355333"],
        "D/F#": ["200232"], "G/B": ["x20003"], "C/G": ["332010"], "C/E": ["032010"], "Am/G": ["302210"], "F/C": ["x33211"],
    ]

    /// The notes of a chord name as places in the octave: the root first, then the rest; the bass of a slash chord
    /// separately. Nil for what is not a chord.
    public static func notes(of chord: String) -> (root: Int, tones: [Int], required: Set<Int>, bass: Int)? {
        guard Chord.isChord(chord), let root = Chord.note(Substring(chord)) else { return nil }
        var name = String(chord.dropFirst(root.length))
        var bass = root.pitch
        if let slash = name.lastIndex(of: "/"), let low = Chord.note(name[name.index(after: slash)...]) {
            bass = low.pitch
            name = String(name[..<slash])
        }
        name = name.replacingOccurrences(of: "(", with: "").replacingOccurrences(of: ")", with: "")
        // Intervals in half tones above the root.
        var third: Int? = 4, fifth = 7
        var extra: [Int] = []
        var rest = Substring(name)
        func take(_ prefix: String) -> Bool {
            guard rest.hasPrefix(prefix) else { return false }
            rest = rest.dropFirst(prefix.count)
            return true
        }
        if take("maj") || take("M") {
            // maj7, maj9: the major seventh.
            let number = Int(rest.prefix { $0.isNumber }) ?? 7
            rest = rest.drop { $0.isNumber }
            extra.append(11)
            if number >= 9 { extra.append(2) }
            if number >= 13 { extra.append(9) }
        } else if take("min") || (rest.hasPrefix("m") && !rest.hasPrefix("maj") && take("m")) {
            third = 3
            if take("maj") || take("M") { extra.append(11); rest = rest.drop { $0.isNumber } }
        } else if take("dim") || take("\u{00B0}") {
            third = 3; fifth = 6
            if take("7") { extra.append(9) }
        } else if take("\u{00F8}") {
            third = 3; fifth = 6; extra.append(10)
            rest = rest.drop { $0.isNumber }
        } else if take("aug") || take("+") {
            fifth = 8
        }
        // A number: 6, 7, 9, 11, 13 (with the seventh below it), or 5 for a power chord.
        if let number = Int(rest.prefix { $0.isNumber }) {
            rest = rest.drop { $0.isNumber }
            switch number {
            case 5: third = nil
            case 6: extra.append(9)
            case 7: extra.append(10)
            case 9: extra += [10, 2]
            case 11: extra += [10, 5]
            case 13: extra += [10, 9]
            case 69: extra += [9, 2]
            default: break
            }
        }
        // sus, add and altered notes, in any order.
        while !rest.isEmpty {
            if take("sus") {
                let number = Int(rest.prefix { $0.isNumber }) ?? 4
                rest = rest.drop { $0.isNumber }
                third = number == 2 ? 2 : 5
            } else if take("add") {
                let number = Int(rest.prefix { $0.isNumber }) ?? 9
                rest = rest.drop { $0.isNumber }
                extra.append([2: 2, 9: 2, 4: 5, 11: 5, 6: 9, 13: 9][number] ?? 2)
            } else if take("b") || take("-") {
                let number = Int(rest.prefix { $0.isNumber }) ?? 0
                rest = rest.drop { $0.isNumber }
                if number == 5 { fifth = 6 } else if let interval = [9: 1, 13: 8][number] { extra.append(interval) }
            } else if take("#") || take("+") {
                let number = Int(rest.prefix { $0.isNumber }) ?? 0
                rest = rest.drop { $0.isNumber }
                if number == 5 { fifth = 8 } else if let interval = [9: 3, 11: 6][number] { extra.append(interval) }
            } else {
                rest = rest.dropFirst()
            }
        }
        let intervals = [0] + (third.map { [$0] } ?? []) + [fifth] + extra
        let tones = intervals.map { (root.pitch + $0) % 12 }
        // The fifth may go when the hand runs out of fingers; root, third and the rest stay.
        var required = Set(tones)
        if extra.count >= 2 || (extra.count == 1 && third != nil) { required.remove((root.pitch + fifth) % 12) }
        if extra.count >= 3 { required.remove(root.pitch) }
        return (root.pitch, Array(Set(tones)).sorted(), required, bass)
    }

    private static var known: [String: [Voicing]] = [:]
    private static let lock = NSLock()

    /// Ways to play a chord, the usual one first, then up the neck. Empty for what is not a chord.
    public static func voicings(for chord: String) -> [Voicing] {
        lock.lock(); defer { lock.unlock() }
        if let done = known[chord] { return done }
        let found = work(chord)
        known[chord] = found
        return found
    }

    static func work(_ chord: String) -> [Voicing] {
        guard let notes = notes(of: chord) else { return [] }
        let tones = Set(notes.tones).union([notes.bass])
        var scored: [(Voicing, Double)] = []
        var seen = Set<[Int?]>()
        for start in 0...11 {
            // Per string: not played, or a fret in reach that sounds one of the chord's notes.
            let options: [[Int?]] = tuning.map { open in
                var list: [Int?] = [nil]
                if start <= 3, tones.contains(open % 12) { list.append(0) }
                for fret in max(1, start)...(max(1, start) + 3) where tones.contains((open + fret) % 12) { list.append(fret) }
                return list
            }
            func walk(_ string: Int, _ frets: [Int?]) {
                if string == 6 {
                    guard !seen.contains(frets), let score = score(frets, notes: notes) else { return }
                    seen.insert(frets)
                    scored.append((Voicing(frets), score))
                    return
                }
                for option in options[string] { walk(string + 1, frets + [option]) }
            }
            walk(0, [])
        }
        var list = scored.sorted { $0.1 < $1.1 }.map(\.0)
        // The usual shapes first, when the chord is one of them.
        let firsts = (common[chord] ?? []).compactMap { Voicing($0) }
        list.removeAll { firsts.contains($0) }
        list = firsts + list
        // One per region of the neck at most twice, so the arrows go somewhere new, and not too many.
        var picked: [Voicing] = []
        var perStart: [Int: Int] = [:]
        for voicing in list {
            let region = voicing.lowest / 2
            if perStart[region, default: 0] >= 2, !firsts.contains(voicing) { continue }
            perStart[region, default: 0] += 1
            picked.append(voicing)
            if picked.count == 8 { break }
        }
        let head = picked.prefix(max(1, firsts.count))
        return Array(head) + picked.dropFirst(head.count).sorted { $0.lowest < $1.lowest }
    }

    /// Lower is easier and more usual; nil when the shape can't be played or misses the chord.
    static func score(_ frets: [Int?], notes: (root: Int, tones: [Int], required: Set<Int>, bass: Int)) -> Double? {
        let played = frets.indices.filter { frets[$0] != nil }
        guard played.count >= 4, let low = played.first else { return nil }
        // Strings not played: only below the chord, and at most one between or above.
        let inside = (low...5).filter { frets[$0] == nil }.count
        guard inside <= 1 else { return nil }
        let sounds = played.map { (tuning[$0] + frets[$0]!) % 12 }
        guard sounds.first == notes.bass, notes.required.isSubset(of: Set(sounds)) else { return nil }
        let pressed = played.compactMap { frets[$0] }.filter { $0 > 0 }
        let lowest = pressed.min() ?? 0
        guard (pressed.max() ?? 0) - lowest <= 3 else { return nil }
        // Fingers: a barre at the lowest fret takes one for all its strings.
        let voicing = Voicing(frets)
        var fingers = pressed.count
        if let barre = voicing.barre { fingers = pressed.count - (frets[barre.from...barre.to].filter { $0 == barre.fret }.count - 1) }
        guard fingers <= 4 else { return nil }
        // An open string above a barre can't sound.
        if let barre = voicing.barre, frets[barre.from...barre.to].contains(0) { return nil }
        var score = Double(lowest) * 1.2 + Double(fingers) * 0.8 + Double(6 - played.count) * 0.9 + Double(inside) * 3.5
        score += Double((pressed.max() ?? 0) - lowest) * 0.6
        // Open strings make a chord easy low on the neck; far up they are unusual.
        let open = played.filter { frets[$0] == 0 }.count
        score += lowest <= 3 ? -Double(open) * 0.5 : Double(open) * 1.5
        if voicing.barre != nil { score += 1.5 }
        return score
    }
}
