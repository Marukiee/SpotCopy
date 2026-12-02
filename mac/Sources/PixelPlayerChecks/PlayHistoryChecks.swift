import Foundation
@testable import PixelPlayerKit

/// Recently played: each song once at its last play, here or on Navidrome, newest first, by day.
func playHistoryChecks() {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "Europe/Amsterdam")!
    let now = calendar.date(from: DateComponents(year: 2026, month: 12, day: 2, hour: 14))!
    let t = now.timeIntervalSince1970
    let hour = 3600.0

    // The later of the two counts; a server song played here through its copy on this Mac is one song.
    let own = ["a": t - 1 * hour, "server-b": t - 30 * hour, "gone": t - 2 * hour]
    let server = ["a": t - 50 * hour, "server-b": t - 3 * hour, "c": t - 80 * hour, "d": 0]
    let shown: (String) -> String? = { id in id == "gone" ? nil : id == "server-b" ? "local-b" : id }
    let merged = PlayHistory.merge(own: own, server: server, shown: shown)
    check(merged.map(\.id) == ["a", "local-b", "c"], "each song once, newest first, gone songs and no plays left out")
    check(merged.first?.at == t - 1 * hour, "a song played here later than on the server counts from here")
    check(merged.first { $0.id == "local-b" }?.at == t - 3 * hour, "a song played later in another app counts from there")
    let many = Dictionary(uniqueKeysWithValues: (0..<400).map { ("s\($0)", t - Double($0) * 60) })
    check(PlayHistory.merge(own: many, server: [:], shown: { $0 }).count == 300, "at most 300 songs")

    // Days.
    check(PlayHistory.day(t - 2 * hour, now: now, calendar: calendar) == "Today", "earlier today is Today")
    check(PlayHistory.day(t - 20 * hour, now: now, calendar: calendar) == "Yesterday", "last evening is Yesterday")
    check(PlayHistory.day(t - 50 * hour, now: now, calendar: calendar) == "Mon 30 Nov", "this year: weekday, day and month")
    let lastYear = calendar.date(from: DateComponents(year: 2025, month: 11, day: 30, hour: 12))!.timeIntervalSince1970
    check(PlayHistory.day(lastYear, now: now, calendar: calendar) == "Sun 30 Nov 2025", "another year has its year")
    let groups = PlayHistory.byDay(merged, now: now, calendar: calendar)
    check(groups.map(\.day) == ["Today", "Sun 29 Nov"], "grouped by day in order")
    check(groups.first?.entries.map(\.id) == ["a", "local-b"], "the songs of a day stay newest first")

    // Under where they were played from: a playlist's songs of a day together, songs on their own each alone.
    let played = [("s1", 1.0), ("s2", 1.5), ("solo", 2.0), ("s3", 2.5), ("al1", 3.0), ("s4", 26.0), ("s5", 27.0)]
        .map { PlayHistory.Entry(id: $0.0, at: t - $0.1 * hour) }
    let from = ["s1": "playlist:p1", "s2": "playlist:p1", "s3": "playlist:p1", "al1": "album:a2", "s4": "playlist:p1", "s5": "playlist:p1"]
    let days = PlayHistory.blocks(played, source: { from[$0] }, now: now, calendar: calendar)
    check(days.map(\.day) == ["Today", "Yesterday"], "blocks are grouped by day")
    let today = days.first?.blocks ?? []
    check(today.map(\.source) == ["playlist:p1", nil, "album:a2"], "a block stands where its newest song is, a song on its own alone")
    check(today.first?.entries.map(\.id) == ["s1", "s2", "s3"], "a playlist's songs of the day under it, newest first")
    check(days.last?.blocks.first?.entries.map(\.id) == ["s4", "s5"], "the same playlist on another day is a block of that day")
}
