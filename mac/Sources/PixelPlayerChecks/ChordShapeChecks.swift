import Foundation
@testable import PixelPlayerKit

/// Chord shapes: the usual one first, every shape playable and sounding the chord's notes with the right bass.
func chordShapeChecks() {
    check(ChordShapes.voicings(for: "C").first?.text == "x32010", "C: the open shape first")
    check(ChordShapes.voicings(for: "Bm").first?.text == "x24432", "Bm: the barre on the second fret first")
    check(ChordShapes.voicings(for: "D/F#").first?.text == "200232", "D/F#: F# in the bass")
    check(ChordShapes.voicings(for: "Ab").contains { $0.text == "466544" }, "Ab: the barre on the fourth fret is among them")
    check(ChordShapes.voicings(for: "N.C.").isEmpty, "no shapes for what is not a chord")
    check(ChordShapes.notes(of: "Cmaj7").map { Set($0.tones) } == [0, 4, 7, 11], "Cmaj7 is C E G B")
    check(ChordShapes.notes(of: "Am7").map { Set($0.tones) } == [9, 0, 4, 7], "Am7 is A C E G")
    check(ChordShapes.notes(of: "F#m7b5").map { Set($0.tones) } == [6, 9, 0, 4], "F#m7b5 is F# A C E")
    check(ChordShapes.notes(of: "Bdim7").map { Set($0.tones) } == [11, 2, 5, 8], "Bdim7 is B D F Ab")
    check(ChordShapes.notes(of: "Dsus2").map { Set($0.tones) } == [2, 4, 9], "Dsus2 is D E A")
    check(ChordShapes.notes(of: "E5").map { Set($0.tones) } == [4, 11], "E5 is E and B")
    check(ChordShapes.notes(of: "Cadd9").map { Set($0.tones) } == [0, 2, 4, 7], "Cadd9 is C D E G")
    check(ChordShapes.notes(of: "G/B")?.bass == 11, "G/B has B in the bass")

    // Every chord of a sheet gets shapes, and each one is right.
    let names = ["C", "C#", "Db", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"].flatMap { root in
        ["", "m", "7", "m7", "maj7", "sus2", "sus4", "add9", "dim", "6", "9", "m7b5", "/E"].map { root + $0 }
    }
    var missing: [String] = []
    var wrong: [String] = []
    for name in names {
        let shapes = ChordShapes.voicings(for: name)
        if shapes.isEmpty { missing.append(name); continue }
        guard let notes = ChordShapes.notes(of: name) else { continue }
        for shape in shapes {
            let sounding = shape.frets.indices.compactMap { i in shape.frets[i].map { (ChordShapes.tuning[i] + $0) % 12 } }
            let reach = (shape.frets.compactMap { $0 }.filter { $0 > 0 }.max() ?? 0) - shape.lowest
            if sounding.first != notes.bass || !notes.required.isSubset(of: Set(sounding)) || !Set(sounding).isSubset(of: Set(notes.tones + [notes.bass])) || reach > 3 {
                wrong.append("\(name) \(shape.text)")
            }
        }
    }
    check(missing.isEmpty, "every chord has a shape (missing: \(missing.prefix(8)))")
    check(wrong.isEmpty, "every shape sounds its chord (wrong: \(wrong.prefix(8)))")
    check(ChordShapes.voicings(for: "G").count >= 4, "several ways to play G")
}
