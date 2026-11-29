import Foundation
@testable import PixelPlayerKit

/// The chord sheet laid along the synced lyrics when the two don't say exactly the same: other spellings, other line
/// breaks, a chorus written once, ad-libs, lines only one of them has, and a sheet of another song. All made up.
func chordTimingChecks() {
    func lrc(_ lines: [String]) -> Lyrics {
        Lyrics(lines: lines.enumerated().map { Lyrics.Line(time: 10 + Double($0.offset) * 5, text: $0.element) })
    }
    func time(_ timeline: ChordTimeline, of text: String, occurrence: Int = 0) -> Double? {
        timeline.rows.filter { $0.line.text == text }.dropFirst(occurrence).first?.time
    }

    // Other spellings and small differences: still the same line.
    let sung = lrc([
        "Tonight the city sleeps",
        "I'm going to leave the light on for you",
        "The colour of the morning",
        "Because you never called",
    ])
    let spelled = ChordPro.parse("""
    [G]Tonite the city [D]sleeps
    [Em]I'm gonna leave the [C]light on for you
    The [G]color of the [D]morning
    'Cause you [C]never called
    """)
    let t1 = ChordTimeline.make(sheet: spelled, lyrics: sung)
    check(time(t1, of: "Tonite the city sleeps") == 10, "a misspelt word: the line still gets its time")
    check(time(t1, of: "I'm gonna leave the light on for you") == 15, "gonna for going to: same line")
    check(time(t1, of: "The color of the morning") == 20, "color and colour: same line")
    check(time(t1, of: "'Cause you never called") == 25, "'Cause for Because: same line")
    check(t1.matched == 4, "all four sung lines found their chords")
    check(ChordTimeline.likeness(["mornin", "colour"], ["morning", "color"]) == 1, "a word spelt a little differently counts as the same word")
    check(ChordTimeline.likeness(["blue"], ["true"]) == 0, "but short words that differ in more than a letter stay different")

    // Other line breaks: one sheet line for two sung lines, and two sheet lines for one.
    let broken = ChordPro.parse("""
    [Am]Paper boats along the harbour wall, [F]neon fading into blue
    [C]Slow down
    the [G]road will wait
    """)
    let t2 = ChordTimeline.make(sheet: broken, lyrics: lrc(["Paper boats along the harbour wall", "Neon fading into blue", "Slow down, the road will wait"]))
    check(time(t2, of: "Paper boats along the harbour wall, neon fading into blue") == 10, "one sheet line holding two sung lines starts with the first")
    check(time(t2, of: "Slow down") == 20, "two sheet lines for one sung line: the first gets its time")
    if let second = time(t2, of: "the road will wait") { check(second > 20, "and the second comes after it") } else { check(false, "the second half gets a time") }

    // A chorus the sheet writes once, ad-libs only in the lyrics, a remark only in the sheet.
    let chorus = ["Stay a little longer", "Before the lights come on"]
    let song = lrc(["Your coat still on the chair", "The radio is low"] + chorus + ["(Oh, oh)", "And everything is slow"] + chorus)
    let once = ChordPro.parse("""
    {comment: Verse}
    [Am]Your coat still on the [F]chair
    The [C]radio is [G]low

    {comment: Chorus}
    [C]Stay a little [G]longer
    Be[Am]fore the lights come [F]on

    {comment: Verse 2}
    And [Am]everything is [G]slow
    (repeat chorus)
    """)
    let t3 = ChordTimeline.make(sheet: once, lyrics: song)
    check(time(t3, of: "Stay a little longer", occurrence: 0) == 20, "the chorus the first time")
    check(time(t3, of: "Stay a little longer", occurrence: 1) == 40, "and again when it is sung again, with its chords")
    check(t3.rows.filter { $0.line == .section("Chorus") }.count == 2, "the repeated chorus gets its name again")
    check(t3.rows.contains { $0.line.text == "(Oh, oh)" && $0.time == 30 && $0.line.chords.isEmpty }, "an ad-lib only in the lyrics shows, timed, without chords")
    check(t3.rows.contains { $0.line.text == "(repeat chorus)" }, "a remark only in the sheet stays in its place")

    // A part the sheet leaves out (verse 2 "as verse 1"): those sung lines show as words, at their time, without chords.
    let short = ChordPro.parse("""
    [G]The streetlights hum a [D]quiet tune
    [Em]The city folds into the [C]blue
    {comment: Verse 2: as verse 1}
    [C]Stay a little [G]longer
    """)
    let t4 = ChordTimeline.make(sheet: short, lyrics: lrc(["The streetlights hum a quiet tune", "The city folds into the blue", "Two coffees going cold", "Your coat still on the chair", "Stay a little longer"]))
    check(time(t4, of: "Two coffees going cold") == 20, "a sung line the sheet doesn't have keeps its time")
    check(time(t4, of: "Stay a little longer") == 30, "and the sheet picks up again after it")
    check(t4.synced, "mostly matching: the chords follow the song")

    // The parts in another order (a live version): lines found out of order still get their time.
    let order = ChordPro.parse("""
    [C]Stay a little [G]longer
    [G]The streetlights hum a [D]quiet tune
    """)
    let t5 = ChordTimeline.make(sheet: order, lyrics: lrc(["The streetlights hum a quiet tune", "Stay a little longer"]))
    check(time(t5, of: "Stay a little longer") == 15, "a line sung later than the sheet has it is found anyway")

    // A sheet of another song: no line fits, so the sheet is shown whole, untimed, rather than mixed with the lyrics.
    let other = ChordPro.parse("""
    [Am]Paper boats along the harbour wall
    [F]Neon fading into blue
    [C]Slow down, the road will wait
    """)
    let t6 = ChordTimeline.make(sheet: other, lyrics: lrc(["Tonight the city sleeps", "I'm going to leave the light on", "The colour of the morning"]))
    check(!t6.synced, "nothing fits: untimed")
    check(t6.rows.count == other.lines.count, "and only the sheet's own lines")
}
