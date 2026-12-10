import Foundation
@testable import PixelPlayerKit

/// Your Mix: the same every time for a day, different the next, artists spread, recently played left out.
func mixChecks() {
    let now = 1_800_000_000.0
    var songs: [MixCandidate] = []
    for artist in 0..<12 {
        for n in 0..<10 {
            let i = artist * 10 + n
            songs.append(MixCandidate(id: "s\(i)", artist: "Artist \(artist)", liked: i % 4 == 0, playCount: (i * 7) % 13,
                                      lastPlayed: i % 9 == 0 ? now - 3600 : now - Double(i) * 86_400, added: now - Double(i % 40) * 86_400))
        }
    }
    let a = DailyMix.pick(songs, day: 1000, now: now)
    let b = DailyMix.pick(songs, day: 1000, now: now)
    let c = DailyMix.pick(songs, day: 1001, now: now)
    check(a == b, "the mix is the same all day")
    check(a != c, "the next day has another mix")
    check(a.count == 25 && Set(a).count == 25, "the mix has 25 different songs")
    let byID = Dictionary(uniqueKeysWithValues: songs.map { ($0.id, $0) })
    let artists = a.compactMap { byID[$0]?.artist }
    check(Dictionary(grouping: artists, by: { $0 }).values.allSatisfy { $0.count <= 3 }, "at most three songs per artist")
    check(zip(artists, artists.dropFirst()).allSatisfy { $0 != $1 }, "never the same artist twice in a row")
    var threeApart = true
    for i in artists.indices { for j in (i + 1)..<min(i + 4, artists.count) where artists[i] == artists[j] { threeApart = false } }
    check(threeApart, "Your Mix keeps the same artist three songs apart")
    check(a.compactMap { byID[$0] }.allSatisfy { ($0.lastPlayed ?? 0) < now - 2 * 86_400 }, "songs played in the last two days stay out")
    check(a.compactMap { byID[$0] }.contains(where: \.liked), "liked songs are in it")
    check(DailyMix.pick([], day: 1, now: now).isEmpty, "an empty library gives an empty mix")
    let few = Array(songs.prefix(6))
    check(DailyMix.pick(few, day: 1, now: now).count == 6, "a small library gives what it has")
}

/// Shuffle style "Fewer repeats", the same as SpotCopy on Android (Shuffle.kt).
func shuffleChecks() {
    let now = 1_800_000_000.0
    check(ShuffleOrder.weight(lastPlayed: nil, plays: 0, now: now) == 1 && ShuffleOrder.weight(lastPlayed: now - 30 * 86_400, plays: 0, now: now) == 1,
          "shuffle: never or long ago heard weighs 1")
    check(ShuffleOrder.weight(lastPlayed: now - 600, plays: 0, now: now) == 0.01, "shuffle: heard in the last hour weighs 0.01")
    check(abs(ShuffleOrder.weight(lastPlayed: nil, plays: 10, now: now) - 0.4) < 1e-9, "shuffle: often played weighs less")
    check(ShuffleOrder.weighted(["a", "b"], weight: { $0 == "a" ? 1 : 0.01 }, random: { 0.5 }) == ["a", "b"], "shuffle: the light one goes last")
    let items = Array(0..<10)
    var late = 0
    for _ in 0..<2000 {
        let order = ShuffleOrder.weighted(items, weight: { $0 == 3 ? 0.01 : 1 })
        if Set(order) != Set(items) || order.count != items.count { check(false, "shuffle: every song once"); break }
        if (order.firstIndex(of: 3) ?? 0) >= 5 { late += 1 }
    }
    check(late > 1800, "shuffle: a song just heard lands in the second half nearly always (\(late) of 2000)")
}

/// Editing a playlist by place (PlaylistEdit), as dragged and removed on its page.
func playlistEditChecks() {
    let ids = ["a", "b", "c", "d"]
    check(PlaylistEdit.move(ids, from: 0, before: 2) == ["b", "a", "c", "d"], "playlist: a song dragged down lands before the one it was let go on")
    check(PlaylistEdit.move(ids, from: 3, before: 1) == ["a", "d", "b", "c"], "playlist: a song dragged up lands before the one it was let go on")
    check(PlaylistEdit.move(ids, from: 1, before: nil) == ["a", "c", "d", "b"], "playlist: let go under the last song, it goes to the end")
    check(PlaylistEdit.move(ids, from: 1, before: 1) == ids && PlaylistEdit.move(ids, from: 1, before: 2) == ids, "playlist: let go on itself or just under, nothing moves")
    check(PlaylistEdit.move(ids, from: 9, before: 0) == ids, "playlist: a place that is gone moves nothing")
    let twice = ["a", "b", "a", "c"]
    check(PlaylistEdit.place(of: "a", in: twice, hint: 2) == 2, "playlist: the row taken out is the one chosen, also when the song is in it twice")
    check(PlaylistEdit.place(of: "a", in: ["b", "a"], hint: 0) == 1, "playlist: moved meanwhile, its place now is used")
    check(PlaylistEdit.place(of: "z", in: twice, hint: 0) == nil, "playlist: a song taken out elsewhere is not taken out again")
}
