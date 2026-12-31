import Foundation
@testable import PixelPlayerKit

/// The sheet's chords moved onto the lyrics' own lines, so switching chords on changes no word. The same cases as
/// Android's ChordLyricsTest. All made up.
func chordLyricsChecks() {
    func lrc(_ lines: [String]) -> Lyrics {
        Lyrics(lines: lines.enumerated().map { Lyrics.Line(time: 10 + Double($0.offset) * 5, text: $0.element) })
    }
    func make(_ sheet: String, _ lyrics: Lyrics) -> ChordLyrics? {
        ChordLyrics.make(timeline: ChordTimeline.make(sheet: ChordPro.parse(sheet), lyrics: lyrics), lyrics: lyrics)
    }
    /// The chords of a line as "chord@word": which word of the lyric line each one lands on.
    func on(_ c: ChordLyrics?, _ i: Int, _ text: String) -> [String] {
        let characters = Array(text)
        return (c?[i]?.chords ?? []).map { p in
            let rest = String(characters[min(p.at, characters.count)...])
            let word = rest.split(separator: " ", omittingEmptySubsequences: false).first.map(String.init) ?? ""
            return "\(p.chord)@\(word.isEmpty ? "end" : word)"
        }
    }

    // The same words, the same letters.
    let w1 = lrc(["Paper boats along the harbour wall", "Neon fading into blue"])
    let c1 = make("[Am]Paper boats a[F]long the harbour [C]wall\n[G]Neon fading into [Am]blue", w1)
    check(on(c1, 0, w1.lines[0].text) == ["Am@Paper", "F@long", "C@wall"], "chords land on the same words of the lyric line")
    check(on(c1, 1, w1.lines[1].text) == ["G@Neon", "Am@blue"], "and on the next line")
    let text1 = w1.lines[0].text
    let along = text1.distance(from: text1.startIndex, to: text1.range(of: "along")!.lowerBound)
    check((c1?[0]?.chords.count ?? 0) >= 2 && c1?[0]?.chords[1].at == along + 1, "a[F]long: on the second letter of along, as in the sheet")

    // Other spellings, and a word only the sheet has.
    let w2 = lrc(["Tonight the city sleeps", "Because you never called"])
    let c2 = make("[G]Tonite the city [D]sleeps\n'Cause you [C]never, ever [G]called", w2)
    check(on(c2, 0, w2.lines[0].text) == ["G@Tonight", "D@sleeps"], "a word spelt otherwise still takes its chord")
    check(on(c2, 1, w2.lines[1].text) == ["C@never", "G@called"], "a word only the sheet has gives its chord to the nearest word")

    // One sheet line for two lyric lines.
    let w3 = lrc(["Paper boats along the harbour wall", "Neon fading into blue", "Slow down"])
    let c3 = make("[Am]Paper boats along the harbour wall, [F]neon fading into [C]blue\n[G]Slow down", w3)
    check(on(c3, 0, w3.lines[0].text) == ["Am@Paper"], "one sheet line for two: the first lyric line")
    check(on(c3, 1, w3.lines[1].text) == ["F@Neon", "C@blue"], "and the second shares it")
    check(on(c3, 2, w3.lines[2].text) == ["G@Slow"], "and the line after goes on as usual")

    // Two sheet lines for one lyric line.
    let w4 = lrc(["Slow down, the road will wait", "Stay a little longer"])
    let c4 = make("[C]Slow down\nthe [G]road will wait\n[F]Stay a little [C]longer", w4)
    check(on(c4, 0, w4.lines[0].text) == ["C@Slow", "G@road"], "two sheet lines for one lyric line")
    check(on(c4, 1, w4.lines[1].text) == ["F@Stay", "C@longer"], "then the next line")
    check(c4?[1]?.before.isEmpty == true, "the second half is not an extra row")

    // The sheet runs one line on into the next lyric line and puts its last word on a line of its own: that word is the
    // end of the second lyric line, not an extra line (Android's theSheetBreaksTwoSharedLinesElsewhere).
    let w7 = lrc(["Paper boats along the harbour wall", "Neon fading into blue", "Slow down"])
    let c7 = make("[Am]Paper boats along the harbour [F]wall, neon fading into\n[C]blue\n[G]Slow down", w7)
    check(on(c7, 0, w7.lines[0].text) == ["Am@Paper", "F@wall"], "a sheet line shared by two lyric lines: the first")
    check(on(c7, 1, w7.lines[1].text) == ["C@blue"], "its last word on a line of its own ends the second lyric line")
    check(c7?[1]?.before.isEmpty == true && c7?[2]?.before.isEmpty == true, "and is not shown again as an extra row")

    // A long sheet line that starts at the end of the lyric line before it and leaves its last word for a line of its own
    // (Flemming, Paracetamollen; Mark, 2026-12-26): each chord on its own word, also in the line before, and the last
    // word not shown again as a row of its own.
    let w9 = lrc(["Paper boats along the harbour wall and neon fading into blue", "Slow down, the road will wait for us tonight, my love", "Your coat still on the chair"])
    let c9 = make("[Am]Paper boats along the harbour wall\nAnd neon [F]fading into blue, slow down, the road will [C]wait for us tonight, my\nLove\n[G]Your coat still on the chair", w9)
    check(on(c9, 0, w9.lines[0].text) == ["Am@Paper", "F@fading"], "a chord on a word of the lyric line before stays on that word")
    check(on(c9, 1, w9.lines[1].text) == ["C@wait"], "and the rest of the sheet line's chords on their own line")
    check(c9?[1]?.before.isEmpty == true && c9?[2]?.before.isEmpty == true, "a last word on a line of its own is not shown twice")

    // The sheet puts the first word of a lyric line on a line of its own: it goes with that lyric line.
    let w10 = lrc(["Your coat still on the chair", "Where did the summer go, the harbour lights are out"])
    let c10 = make("[G]Your coat still on the chair\n[C]Where\nDid the [Am]summer go\nThe harbour [F]lights are out", w10)
    check(on(c10, 1, w10.lines[1].text) == ["C@Where", "Am@summer", "F@lights"], "a first word on a line of its own goes with its lyric line")
    check(c10?[1]?.before.isEmpty == true, "and is not an extra row")

    // One sheet line for two lyric lines with a pause between them: the second still shares it.
    let w11 = lrc(["Paper boats along the harbour wall", "", "Neon fading into blue"])
    let c11 = make("[Am]Paper boats along the harbour wall, [F]neon fading into [C]blue", w11)
    check(on(c11, 0, w11.lines[0].text) == ["Am@Paper"], "a sheet line for two lyric lines around a pause: the first")
    check(on(c11, 2, w11.lines[2].text) == ["F@Neon", "C@blue"], "and the second after the pause")

    // A word the next lyric line starts with, that its own sheet line has too, stays with that line.
    let w12 = lrc(["Slow down, slow down", "Slow down, the road will wait"])
    let c12 = make("[C]Slow down, slow [G]down\n[Am]Slow down, the road will [F]wait", w12)
    check(on(c12, 0, w12.lines[0].text) == ["C@Slow", "G@down"], "each line keeps its own words")
    check(on(c12, 1, w12.lines[1].text) == ["Am@Slow", "F@wait"], "also when they are the same words")

    // A sung intro the sheet writes as one line in other sounds (Train, Hey, Soul Sister; Mark, 2026-12-26): its chords
    // go over the lyric lines in order, and it is not shown again as an extra row.
    let w14 = lrc(["La, la", "La-la, la-la", "La-la, la-la", "Paper boats along the harbour wall", "Neon fading into blue"])
    let c14 = make("{comment: Intro}\n[C]La-[G]ay, la-ay-ay-ay-[Am]ay, la-ay-ay-ay-[F]ay\n\n{comment: Verse}\n[C]Paper boats along the harbour [G]wall\n[F]Neon fading into [C]blue", w14)
    check(on(c14, 0, w14.lines[0].text) == ["C@La,", "G@la"], "a sung intro in other sounds: its chords in order")
    check(on(c14, 1, w14.lines[1].text) == ["Am@la-la"] && on(c14, 2, w14.lines[2].text) == ["F@la-la"], "over all its lines")
    check(on(c14, 3, w14.lines[3].text) == ["C@Paper", "G@wall"], "the verse keeps its own chords")
    check(c14?.lines.allSatisfy { !$0.before.contains { $0.kind == .words } } == true, "the intro is not shown again as a row")
    let w15 = lrc(["Paper boats along the harbour wall", "Neon fading into blue", "Slow down"])
    let c15 = make("[Am]Paper boats along the harbour wall\n[F]Coffee in a paper cup\n[G]Slow down", w15)
    check(c15?[1]?.chords.isEmpty == true, "other words beside a line without chords don't go onto it")
    check(c15?.lines.contains { $0.before.contains { $0.kind == .words && $0.text.hasPrefix("Coffee") } } == true, "they stay a row")

    // Chords the sheet writes after a line's last word go over what is sung then (Smallpools, Lovetap!; Mark, 2026-12-26).
    let w16 = lrc(["Paper boats along the harbour wall, la-la-la", "La-la-la-la", "Lanterns drifting over snow"])
    let sheet16 = "[C]Paper boats along the harbour [G]wall [Am] [F] [Am]\n[F]Lanterns drifting over [C]snow"
    let c16 = make(sheet16, w16)
    check(on(c16, 0, w16.lines[0].text) == ["C@Paper", "G@wall,", "Am@la-la-la", "F@la-la"], "chords after the last word: over the rest of the line")
    check(on(c16, 1, w16.lines[1].text) == ["Am@La-la-la-la"], "and the line after it the sheet doesn't have")
    check(on(c16, 2, w16.lines[2].text) == ["F@Lanterns", "C@snow"], "the next sheet line keeps its own")
    let stay16 = ["C@Paper", "G@wall,", "Am@end", "F@end", "Am@end"]
    let w17 = lrc(["Paper boats along the harbour wall, la-la-la", "", "La-la-la-la", "Lanterns drifting over snow"])
    let c17 = make(sheet16, w17)
    check(on(c17, 0, w17.lines[0].text) == stay16 && c17?[2]?.chords.isEmpty == true, "they stay with a pause before the next line")
    let c18 = make("[C]Paper boats along the harbour [G]wall [Am] [F] [Am]\nLa-la-la-la\n[F]Lanterns drifting over [C]snow", w16)
    check(on(c18, 0, w16.lines[0].text) == stay16 && c18?[1]?.chords.isEmpty == true, "and when the next line is in the sheet")
    let c19 = make("[C]Paper boats along the harbour [G]wall [Am]\n[F]Lanterns drifting over [C]snow", w16)
    check(on(c19, 0, w16.lines[0].text) == ["C@Paper", "G@wall,", "Am@end"] && c19?[1]?.chords.isEmpty == true, "one chord after the last word stays")

    // The sheet starts the chorus with words the lyrics sing at the end of the verse's last line.
    let w13 = lrc(["The kettle sings on the stove and the morning will", "Open slowly", "Bread and honey"])
    let c13 = make("{comment: Verse}\n[C]The kettle sings on the [G]stove\n\n{comment: Chorus}\n[Am]And the morning will\n[F]Open slowly\n[C]Bread and honey", w13)
    check(on(c13, 0, w13.lines[0].text) == ["C@The", "G@stove", "Am@and"], "a part that starts at the end of the line before")
    check(on(c13, 1, w13.lines[1].text) == ["F@Open"], "the next line keeps its own chords")
    let before13 = c13?[1]?.before ?? []
    check(before13.allSatisfy { $0.kind != .words } && before13.contains { $0.kind == .section },
          "no doubled row, the part name before the next line")

    // Part names and lines of only chords come between the lines.
    let w5 = lrc(["Your coat still on the chair", "Stay a little longer"])
    let c5 = make("{comment: Intro}\n[G] [D] [Em]\n\n{comment: Verse}\n[Am]Your coat still on the [F]chair\n\n{comment: Chorus}\n[C]Stay a little [G]longer\n{comment: Outro}\n[G] [D]", w5)
    check(c5?[0]?.before.map(\.kind) == [.section, .chords, .section], "intro, its chords and the verse's name before the first line")
    check(c5?[1]?.before.map(\.text) == ["Chorus"], "the chorus's name before its line")
    check(c5?[1]?.after.map(\.kind) == [.section, .chords], "the outro after the last line")
    check(on(c5, 1, w5.lines[1].text) == ["C@Stay", "G@longer"], "and the chorus line's chords")

    // An intro and a line of only chords light up in their turn, with the time the sheet's timing gave them.
    if let c5 {
        let intro = c5[0]?.before.firstIndex { $0.kind == .chords }
        check(intro != nil && c5[0]?.before[intro!].time != nil, "the intro's chords get a time from the sheet's timing")
        check(c5[0]?.before.first?.time == nil, "a part name gets none")
        let introTime = c5[0]?.before[intro ?? 0].time ?? 0
        check(c5.extraNow(at: introTime + 0.1, lyrics: w5, current: nil) == ChordLyrics.RowSpot(line: 0, after: false, index: intro ?? 0),
              "before the first line is sung, the intro is the row played now")
        check(c5.extraNow(at: 10.1, lyrics: w5, current: 0) == nil, "once the first line is sung, it is that line")
        let outro = c5[1]?.after.firstIndex { $0.kind == .chords }
        let outroTime = c5[1]?.after[outro ?? 0].time ?? 1000
        check(c5.extraNow(at: outroTime + 0.1, lyrics: w5, current: 1) == ChordLyrics.RowSpot(line: 1, after: true, index: outro ?? 0),
              "after the last line, the outro's chords in their turn")
        check(c5.extraNow(at: outroTime - 0.1, lyrics: w5, current: 1) == nil, "but not before their time")
    }

    // Tab lights up in its turn (Android's tabLightsUpInItsTurn): an intro of only tab plays from the start, a tab between
    // two lines in the middle of the gap. Its width is known.
    let w8 = lrc(["Your coat still on the chair", "Stay a little longer"])
    let c8 = make("{comment: Intro}\n{start_of_tab}\ne|-----0-----|\nB|---1---1---|\n{end_of_tab}\n[Am]Your coat still on the [F]chair\n{start_of_tab}\ne|--3--|\n{end_of_tab}\n[C]Stay a little [G]longer", w8)
    check(c8?[0]?.before.filter { $0.kind == .tab }.map(\.time) == [0], "an intro of only tab plays from the start")
    check(c8?[0]?.before.first { $0.kind == .tab }?.text.components(separatedBy: "\n").count == 2, "its two lines are one block")
    check(c8?[1]?.before.filter { $0.kind == .tab }.map(\.time) == [12.5], "a tab between two lines in the middle of the gap")
    check(c8?.tabChars == 14, "the longest tab line of the sheet is known")
    check(c8?.extraNow(at: 0.1, lyrics: w8, current: nil).flatMap { c8?.extra(at: $0)?.kind } == .tab, "the intro's tab is the row played now")

    // Tab read into a staff: strings, bars, notes and remarks (Android's TabStaffTest). Made up.
    let staff = TabStaff.parse("e|-------|-------|\nB|-------|-------|\nA|-3-5-12|-0-x-h-|\n   PM------------|")
    check(staff?.names == ["e", "B", "A"], "the strings' names")
    check(staff?.bars.count == 2, "two bars")
    check(staff?.bars.first?.notes.map(\.text) == ["3", "5", "12"], "the frets of the first bar, 12 as one")
    check(staff?.bars.first?.notes.last?.span == 2, "12 spans two columns")
    check(staff?.bars.last?.notes.map(\.text) == ["0", "\u{00D7}", "h"], "a dead note as a cross, a hammer-on as h")
    check(staff?.bars.map { $0.notes.first?.string } == [2, 2], "on the A string")
    check(staff?.marks.map(\.label) == ["PM"], "palm muting as a remark")
    check(TabStaff.parse("Strum softly, then louder") == nil, "text that isn't tab is no staff")
    let twice = TabStaff.parse("e|--0--|\nB|--1--|\n   PM--|\ne|--3--|\nB|--5--|")
    check(twice?.names == ["e", "B"], "two staffs one under the other: the same two strings, not four")
    check(twice?.bars.flatMap { $0.notes.map(\.text) } == ["0", "1", "3", "5"], "the second staff after the first")
    check(twice?.marks.first.map { $0.from == 1 && $0.to == 5 } == true, "a remark under the first staff stays under it")
    let six = (0..<2).map { _ in ["E", "B", "G", "D", "A", "E"].map { "\($0)|--0--|" }.joined(separator: "\n") }.joined(separator: "\n")
    check(TabStaff.parse(six)?.names.count == 6, "two staffs with E at both ends: six strings, not twelve")
    check(TabStaff.parse(["E", "B", "G", "D", "A", "E"].map { "\($0)|--0--|" }.joined(separator: "\n"))?.names.count == 6,
          "one staff with E at both ends stays one staff")
    check(staff?.rows(room: 100, minUnit: 7.5, pad: 6).count == 2 && staff?.rows(room: 1000, minUnit: 7.5, pad: 6).count == 1,
          "bars that don't fit on one row go to the next")

    // A chord after the last word.
    let w6 = lrc(["Your coat still on the chair", "Stay a little longer"])
    let c6 = make("Your coat still on the chair [G]\n[C]Stay a little longer", w6)
    check(c6?[0]?.chords.count == 1 && c6?[0]?.chords.first?.at == w6.lines[0].text.count, "a chord after the last word stays after the line")

    // No times: not laid on the lyrics.
    let plain = Lyrics(lines: [Lyrics.Line(text: "Tonight the city sleeps")])
    check(ChordLyrics.make(timeline: ChordTimeline.make(sheet: ChordPro.parse("[G]Tonight the city [D]sleeps"), lyrics: plain), lyrics: plain) == nil,
          "without synced lyrics the sheet is shown on its own")

    // The line cut up for the Mac's layout: words in pieces where a chord falls inside one.
    func placed(_ list: [(Int, String)]) -> [ChordLyrics.Placed] { list.map { ChordLyrics.Placed(at: $0.0, chord: $0.1) } }
    let f1 = ChordFlow.make("Paper boats along", chords: placed([(0, "Am"), (13, "F")]))
    check(f1.pieces.map(\.text) == ["Paper", "boats", "a", "long"], "a word is cut where a chord falls inside it")
    check(f1.pieces.map(\.word) == [0, 1, 2, 2], "and both pieces stay one word, so it wraps whole")
    check(f1.spots.map(\.piece) == [0, 3] && f1.spots.allSatisfy { !$0.end }, "each chord over the start of its piece")
    check(f1.pieces.map(\.text).joined() == "Paperboatsalong", "no letter lost or doubled")
    let f2 = ChordFlow.make("Your coat still", chords: placed([(4, "G"), (15, "D")]))
    check(f2.spots.first.map { $0.piece == 0 && $0.end && !$0.last } == true, "a chord in the space after a word goes right after that word")
    check(f2.spots.last.map { $0.piece == 2 && $0.end && $0.last } == true, "a chord after the last word goes after the line")
    let f3 = ChordFlow.make("Slow down", chords: placed([(0, "C"), (0, "G")]))
    check(f3.spots.count == 2 && f3.spots.allSatisfy { $0.piece == 0 }, "two chords on one letter both stay (the second moves right when drawn)")
    check(ChordFlow.make("   ", chords: placed([(0, "C")])).pieces.isEmpty, "a line of only spaces has no pieces")

    // The same chord one after another shows once (Mark, 2026-12-26), and the words are cut as before.
    let written = ChordFlow.make("Stay a little longer", chords: placed([(0, "E"), (5, "E7"), (7, "E"), (14, "E7"), (16, "Am"), (20, "Am7")]))
    let repeated = ChordFlow.make("Stay a little longer", chords: placed([(0, "E"), (5, "E"), (7, "E"), (14, "E"), (16, "Am"), (20, "Am")]))
    check(written.spots.map(\.chord) == ["E", "E7", "E", "E7", "Am", "Am7"], "different chords all show")
    check(repeated.spots.map(\.chord) == ["E", "Am"] && repeated.spots.map(\.id) == [0, 4], "a repeated chord shows once, and keeps its place in the line")
    check(repeated.pieces == written.pieces, "the words are the same pieces with and without the repeats")
    check(ChordFlow.make("Stay a little", chords: placed([(0, "G"), (5, "D"), (7, "G")])).spots.count == 3, "a chord that comes back after another one shows again")

    // A chord never runs off the right edge.
    check(ChordPlaces.row([(0, 20), (50, 20)], gap: 8, width: 100) == [0, 50], "chords that fit stay over their letters")
    check(ChordPlaces.row([(0, 20), (90, 20)], gap: 8, width: 100) == [0, 80], "one over the edge moves back to it")
    check(ChordPlaces.row([(0, 20), (70, 20), (90, 20)], gap: 8, width: 100) == [0, 52, 80], "and moves the one before it when they would overlap")
    check(ChordPlaces.row([(0, 20), (5, 20)], gap: 8, width: .infinity) == [0, 28], "two chords never overlap")

    // The motion of the chords coming in: FastOutSlowIn, as on the phone.
    check(ChordFlow.fastOutSlowIn(0) == 0 && ChordFlow.fastOutSlowIn(1) == 1, "the motion starts at 0 and ends at 1")
    check(abs(ChordFlow.fastOutSlowIn(0.5) - 0.7742) < 0.01, "halfway in time it is about three quarters along")
    check((1...99).allSatisfy { ChordFlow.fastOutSlowIn(Double($0) / 100) > ChordFlow.fastOutSlowIn(Double($0 - 1) / 100) }, "it only goes forward")
}
