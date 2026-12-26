import Foundation
@testable import PixelPlayerKit

/// Chord sheets: ChordPro in and out, chord names moved by half tones, and Ultimate Guitar's sheets turned into ChordPro.
/// Every sheet here is made up.
func chordChecks() {
    // Chord names.
    for name in ["G", "Em7", "Cadd9", "D/F#", "Bbmaj7", "F#m7b5", "Asus2", "E7(#9)", "Cmaj7/G", "Adim7", "Ab", "C#m"] {
        check(Chord.isChord(name), "\(name) is a chord")
    }
    for word in ["Bad", "Do", "Go", "Den", "Ex", "Am I", "the", "x2", "N.C."] {
        check(!Chord.isChord(word), "\(word) is not a chord")
    }
    check(Chord.transpose("G", by: 2, flats: nil) == "A", "G up a tone is A")
    check(Chord.transpose("D/F#", by: 2, flats: false) == "E/G#", "the bass note moves too")
    check(Chord.transpose("Em7", by: -2, flats: nil) == "Dm7", "down works")
    check(Chord.transpose("Bb", by: 1, flats: nil) == "B", "Bb up a half tone is B")
    check(Chord.transpose("C", by: 1, flats: true) == "Db", "flats when asked")
    check(Chord.transpose("C", by: 1, flats: false) == "C#", "sharps when asked")
    check(Chord.transpose("N.C.", by: 3, flats: nil) == "N.C.", "no chord stays")
    check(Chord.transpose("Am", by: 12, flats: nil) == "Am", "an octave is the same chord")
    check(Chord.prefersFlats(key: "F") == true && Chord.prefersFlats(key: "Dm") == true, "F and Dm use flats")
    check(Chord.prefersFlats(key: "A") == false && Chord.prefersFlats(key: "F#m") == false, "A and F#m use sharps")

    // ChordPro.
    let pro = """
    {title: Blue Hour}
    {artist: Odile Brandt}
    {key: G}
    {capo: 2}

    {comment: Verse 1}
    [G]The streetlights [D]hum a quiet [Em]tune
    The city [C]folds into the blue

    {start_of_chorus}
    [G] [D] [Em] [C]
    {end_of_chorus}
    # a remark that is not shown
    {start_of_tab}
    e|-----0---|
    {end_of_tab}
    """
    let sheet = ChordPro.parse(pro)
    check(sheet.title == "Blue Hour" && sheet.artist == "Odile Brandt", "title and artist")
    check(sheet.key == "G" && sheet.capo == 2, "key and capo")
    check(sheet.lines.first == .section("Verse 1"), "a comment is a part's name")
    check(sheet.lines[1].parts == [.init(chord: "G", text: "The streetlights "), .init(chord: "D", text: "hum a quiet "), .init(chord: "Em", text: "tune")],
          "chords sit at the start of their words")
    check(sheet.lines[2].parts.first == .init(text: "The city "), "words before the first chord have no chord")
    check(sheet.lines[1].text == "The streetlights hum a quiet tune", "the words without chords")
    check(sheet.lines.contains(.section("Chorus")), "a chorus gets its name")
    check(sheet.lines.contains { $0.kind == .chords && $0.chords == ["G", "D", "Em", "C"] }, "a line of chords alone")
    check(sheet.lines.last?.kind == .tab && sheet.lines.last?.text == "e|-----0---|", "tab lines stay as they are")
    check(!sheet.lines.contains { $0.text.contains("remark") }, "remarks are left out")
    check(sheet.chords == ["G", "D", "Em", "C"], "every chord once, in order")
    check(ChordPro.parse("[C]Een [N.C.]twee [Dm]drie [x2]").chords == ["C", "Dm"], "N.C. and a repeat in brackets are not among the chords")
    check(ChordPro.parse(ChordPro.format(sheet)) == sheet, "written out and read back, the sheet is the same")

    // Capo and transposing.
    check(sheet.shapes(capo: 2, transpose: 0).chords == ["G", "D", "Em", "C"], "with the sheet's capo the chords are as written")
    check(sheet.shapes(capo: 0, transpose: 0).chords == ["A", "E", "F#m", "D"], "without the capo the same sound needs other chords")
    check(sheet.shapes(capo: 2, transpose: 3).chords == ["Bb", "F", "Gm", "Eb"], "three half tones up from G is Bb, with flats")
    check(sheet.shapes(capo: 2, transpose: 3).key == "Bb", "the key moves along")

    // Ultimate Guitar, as copied from the page.
    let copied = """
    Blue Hour Chords by Odile Brandt
    Capo: 2nd fret
    Tuning: E A D G B E

    [Intro]
    G  D  Em  C   x2

    [Verse 1]
    G                D
    The streetlights hum a quiet tune
           Em            C
    The city folds into the blue

    [Chorus]
    C        G
     Stay a little longer
    """
    let ug = UltimateGuitar.sheet(from: copied)
    check(ug.title == "Blue Hour" && ug.artist == "Odile Brandt", "UG: title and artist from the top line")
    check(ug.capo == 2, "UG: capo from the head")
    check(ug.lines.first == .section("Intro"), "UG: part names in brackets")
    check(ug.lines[1].kind == .chords && ug.lines[1].chords == ["G", "D", "Em", "C"], "UG: a line of chords alone, the repeat kept as text")
    check(ug.lines[1].text.contains("x2"), "UG: x2 stays readable")
    let verse = ug.lines.first { $0.text == "The streetlights hum a quiet tune" }
    check(verse?.parts == [.init(chord: "G", text: "The streetlights "), .init(chord: "D", text: "hum a quiet tune")], "UG: chords over words go in at their columns")
    let second = ug.lines.first { $0.text == "The city folds into the blue" }
    check(second?.parts.first == .init(text: "The cit"), "UG: a chord in the middle of a word splits it")
    check(second?.chords == ["Em", "C"], "UG: both chords of the second line")
    let chorus = ug.lines.first { $0.text == "Stay a little longer" }
    check(chorus?.parts.first?.chord == "C", "UG: a chord one column before the indented words still starts them")
    check(!ug.lines.contains { $0.text.lowercased().contains("tuning") }, "UG: the tuning is left out")

    let offByOne = UltimateGuitar.sheet(from: "G                     D\nThe streetlights hum a quiet tune")
    check(offByOne.lines.first?.parts == [.init(chord: "G", text: "The streetlights hum a "), .init(chord: "D", text: "quiet tune")],
          "UG: a chord on the space before a word goes with that word")

    // Ultimate Guitar's own markup, as its JSON exports carry it.
    let marked = "[Verse 1]\n[tab][ch]Am[/ch]        [ch]F[/ch]\nTwo coffees going cold[/tab]\n[tab]e|---0---0---|\nB|---1---1---|[/tab]"
    let raw = UltimateGuitar.sheet(from: marked)
    check(raw.lines.contains { $0.parts == [.init(chord: "Am", text: "Two coffee"), .init(chord: "F", text: "s going cold")] }, "UG markup: columns count without the tags")
    check(raw.lines.filter { $0.kind == .tab }.count == 2, "UG markup: tab lines")
    check(ChordPro.format(raw).contains("[Am]Two coffee[F]s going cold"), "UG markup: written as ChordPro")

    // Simplify as on Ultimate Guitar's page (Android's simplifyAsUltimateGuitar).
    let simple: [(String, String)] = [
        ("C", "C"), ("Am", "Am"), ("Cmaj7", "C"), ("CM7", "C"), ("Am7", "Am"), ("Dsus4", "D"), ("Asus2", "A"), ("Gadd9", "G"),
        ("E5", "E"), ("G/B", "G"), ("Am/G", "Am"), ("F#m7b5", "F#m"), ("Bdim", "Bm"), ("C\u{00B0}7", "Cm"), ("Caug", "C"), ("C+", "C"),
        ("Bb7", "Bb"), ("Ebmaj9", "Eb"), ("Cm(maj7)", "Cm"), ("Dmin7", "Dm"), ("D7sus4", "D"), ("C6", "C"), ("Am6", "Am"),
        ("N.C.", "N.C."), ("x2", "x2"),
    ]
    for (from, to) in simple { check(Chord.simplify(from) == to, "simplify \(from) to \(to)") }
    let plainSheet = ChordPro.parse("[Cmaj7]Paper boats [G/B]along the [Am7]wall").simplified()
    check(plainSheet.lines.first?.chords == ["C", "G", "Am"], "a simplified sheet has the plain chords")
    check(plainSheet.lines.first?.text == "Paper boats along the wall", "and keeps its words")
    // The same chord one after another shows once (Mark, 2026-12-26).
    func once(_ text: String) -> ChordSheet.Line? { ChordPro.parse(text).lines.first?.withoutRepeats() }
    check(once("[Am]Paper [Am]boats a[Am]long [F]the wall [F]")?.chords == ["Am", "F"], "a repeated chord over words shows once")
    check(once("[Am]Paper [Am]boats a[Am]long [F]the wall [F]")?.text.trimmingCharacters(in: .whitespaces) == "Paper boats along the wall", "the words stay")
    check(once("[Am] [Am] [G] [G] [F] [C] [C] x2")?.chords == ["Am", "G", "F", "C"], "also in a line of only chords")
    check(once("[Am] [Am] [G] [G] [F] [C] [C] x2")?.repeatMark == "\u{00D7}2", "its repeat stays")
    check(once("[G] | [G] | [D]")?.chords == ["G", "G", "D"], "with a bar between them each counts")

    // The capo field of Edit chords: the text gets the line, of its own kind.
    let capoPro = "{title: Blue Hour}\n{artist: Odile Brandt Trio}\n\n{comment: Verse}\n[G]The streetlights hum"
    let withCapo = ChordText.settingCapo(4, in: capoPro)
    check(ChordText.sheet(from: withCapo).capo == 4, "a capo set in Edit chords is in the sheet")
    check(withCapo.contains("{artist: Odile Brandt Trio}\n{capo: 4}"), "as a ChordPro line after the head")
    check(ChordText.sheet(from: ChordText.settingCapo(2, in: withCapo)).capo == 2 && ChordText.settingCapo(2, in: withCapo).components(separatedBy: "{capo").count == 2,
          "changing it changes the one line")
    check(ChordText.settingCapo(0, in: withCapo) == capoPro, "no capo takes the line away again")
    let page = "Capo: 2nd fret\n\n[Verse]\nG        D\nThe streetlights hum"
    check(ChordText.sheet(from: ChordText.settingCapo(5, in: page)).capo == 5, "a page from Ultimate Guitar gets its capo line changed")
    check(!ChordText.settingCapo(5, in: page).contains("{capo"), "and stays a page from Ultimate Guitar")
    check(ChordText.sheet(from: ChordText.settingCapo(3, in: "[Verse]\nG        D\nThe streetlights hum")).capo == 3, "a page without a capo line gets one")

    // A repeat after the chords keeps the line a line of chords (Mark: "x2" stood big under them, as words).
    let repeated = ChordPro.parse("{comment: Intro}\n[Em] [Bm] [Am] [Am] x2\n[G] | [D] (x3)\n[G]Oh x2")
    check(repeated.lines[1].kind == .chords && repeated.lines[1].repeatMark == "\u{00D7}2", "[Em] [Bm] [Am] [Am] x2 is a line of chords, played twice")
    check(repeated.lines[2].kind == .chords && repeated.lines[2].repeatMark == "\u{00D7}3", "bars and (x3) too")
    check(repeated.lines[3].kind == .words && repeated.lines[3].repeatMark == nil, "a line with words stays one")
    check(ChordSheet.Line.repeatMark("2x") == "\u{00D7}2" && ChordSheet.Line.repeatMark("2") == nil, "2x is a repeat, a bare 2 is not")
    check(ChordPro.format(repeated).contains("[Em] [Bm] [Am] [Am] x2"), "and the file keeps it as written")
}
