import Foundation
@testable import PixelPlayerKit

/// Song radio and the mixes: only alike artists, and spread. The same made-up library as SpotCopy's RecommendTest.kt.
func recommendChecks() {
    func songs(_ artist: String, _ genre: String, _ year: Int, albums: Int = 2, per: Int = 10) -> [Recommend.Song] {
        (1...albums).flatMap { a in
            (1...per).map { n in Recommend.Song(key: "\(artist)-\(a)-\(n)", artist: artist, album: "\(artist) album \(a)", genres: Recommend.tags(genre), year: year + a) }
        }
    }
    let library = songs("Fjord Kids", "Indie Pop", 2011) + songs("Paper Lanterns", "Indie Pop; Indie Folk", 2012)
        + songs("Neon Harbour", "Indie Rock; Indie Pop", 2010) + songs("Cold Tram", "Indie Rock", 2019)
        + songs("The Highway Men", "Rock; Heartland Rock", 1977) + songs("Glitter Club", "Pop", 2015) + songs("Night Brass", "Jazz", 1962)
    let artistOf = Dictionary(uniqueKeysWithValues: library.map { ($0.key, $0.artist) })
    func artists(_ keys: [String]) -> [String] { keys.compactMap { artistOf[$0] } }

    // The radio takes only alike artists.
    let lib = Recommend.Library(songs: library)
    let radio = Recommend.radio(lib, seedArtist: "Fjord Kids", seedSong: "Fjord Kids-1-1")
    let inRadio = Set(artists(radio))
    check(radio.first == "Fjord Kids-1-1", "the radio starts with its song")
    check(inRadio.isSuperset(of: ["Fjord Kids", "Paper Lanterns", "Neon Harbour"]), "the radio has the alike artists")
    check(!inRadio.contains("The Highway Men") && !inRadio.contains("Night Brass"), "no seventies rock or jazz in an indie pop radio")
    check(radio.count == 50, "the radio has 50 songs")
    check(Recommend.radio(lib, seedArtist: "Fjord Kids", seedSong: "Fjord Kids-1-1") == radio, "the same radio every time")

    // Never the same artist within three songs, as far as there are artists for; no artist more than a quarter.
    let order = artists(radio)
    let gap = min(3, Set(order).count - 1)
    var spaced = true
    for i in order.indices { for j in (i + 1)..<min(i + gap + 1, order.count) where order[i] == order[j] { spaced = false } }
    check(spaced, "never the same artist within three songs in a radio")
    var counts: [String: Int] = [:]
    for artist in order.dropFirst() { counts[artist, default: 0] += 1 }
    let most = max(12, (49 + counts.count - 1) / counts.count)
    check(counts.values.allSatisfy { $0 <= most }, "no artist more than a quarter of a radio")

    // The server's similar artists count most.
    let withServer = Recommend.Library(songs: library, similar: ["Fjord Kids": ["Glitter Club"]])
    let serverRadio = Set(artists(Recommend.radio(withServer, seedArtist: "Fjord Kids", seedSong: nil)))
    check(serverRadio.contains("Glitter Club"), "an artist the server calls similar comes in")
    check(!serverRadio.contains("The Highway Men"), "still no artist that isn't alike")

    // Playlists together make artists alike.
    let together = Recommend.Library(songs: library, playlists: [["Night Brass-1-1", "Cold Tram-1-1"], ["Night Brass-2-3", "Cold Tram-2-2"]])
    check(together.alike("Night Brass", "Cold Tram") > together.alike("Night Brass", "The Highway Men"), "artists in the same playlists are alike")

    // Mix groups keep alike artists together, and a mix never has one artist twice in a row.
    let groups = Recommend.groups(lib, artistsByPlays: ["Fjord Kids", "The Highway Men", "Neon Harbour", "Glitter Club", "Paper Lanterns", "Cold Tram", "Night Brass"])
    let indie = groups.first { $0.contains("Fjord Kids") } ?? []
    check(indie.contains("Paper Lanterns") && indie.contains("Neon Harbour"), "the indie group holds the indie artists")
    check(!indie.contains("The Highway Men"), "rock from the seventies is not in the indie group")
    check(groups.allSatisfy { $0.count >= 2 }, "no group of one")
    let mix = artists(Recommend.mix(lib, artists: indie))
    check(zip(mix, mix.dropFirst()).allSatisfy { $0 != $1 }, "a mix never has one artist twice in a row")
    check(Recommend.mix(lib, artists: indie, seed: 1) != Recommend.mix(lib, artists: indie, seed: 2), "another day, another mix")

    // The spread keeps the gap as wide as it can: two artists take turns.
    let two = (1...6).map { Recommend.Song(key: "a\($0)", artist: "A", album: "x") } + (1...6).map { Recommend.Song(key: "b\($0)", artist: "B", album: "y") }
    let turns = Recommend.spread(two).map(\.artist)
    check(zip(turns, turns.dropFirst()).allSatisfy { $0 != $1 }, "two artists take turns")
    check(Recommend.spread(two).count == 12, "the spread keeps every song")
    // Enough artists: three apart, and one album not within five.
    let many = (0..<24).map { Recommend.Song(key: "s\($0)", artist: "Artist \($0 % 6)", album: "Album \($0 % 6)-\($0 % 12 / 6)") }
    let spreadMany = Recommend.spread(many)
    var threeApart = true
    for i in spreadMany.indices { for j in (i + 1)..<min(i + 4, spreadMany.count) where spreadMany[i].artist == spreadMany[j].artist { threeApart = false } }
    check(threeApart, "with six artists the same artist is three songs apart")

    // Genre words count by what they say.
    check(Recommend.tagAlike("indie pop", "indie rock") == 0.5, "a shared word that says something counts half")
    check(Recommend.tagAlike("pop", "indie pop") == 0.25, "only a broad word counts a quarter")
    check(Recommend.tagAlike("heartland rock", "indie pop") == 0, "nothing in common counts nothing")
    check(lib.alike("Fjord Kids", "Cold Tram") >= 0.3, "indie pop and indie rock are alike")
    check(lib.alike("Fjord Kids", "Glitter Club") < 0.3, "indie pop and plain pop are not alike enough")
    check(lib.alike("Fjord Kids", "The Highway Men") < 0.1, "indie pop and heartland rock are not alike")

    // Tags and years.
    check(Recommend.tags("Indie-Rock; indie pop") == ["indie rock", "indie pop"], "tags are split and folded")
    check(Recommend.tags("Unknown") == [], "unknown is no tag")
    check(Recommend.year("2014-05-02") == 2014 && Recommend.year("") == nil, "a year is read from a date")
    check(Recommend.seed("Song Radio") == Recommend.seed("Song Radio") && Recommend.seed("a") != Recommend.seed("b"), "a seed is the same for the same text")

    // Autoplay after an album: songs like it, none of the album itself, nothing that played lately, no seventies rock.
    let albumKeys = (1...10).map { "Fjord Kids-1-\($0)" }
    let played: Set<String> = ["Paper Lanterns-1-1", "Neon Harbour-2-4"]
    let after = Recommend.autoplay(lib, seeds: albumKeys, recent: Set(albumKeys).union(played), size: 25)
    let afterArtists = Set(artists(after))
    check(after.count == 25, "autoplay fills 25 songs")
    check(Set(after).isDisjoint(with: albumKeys) && Set(after).isDisjoint(with: played), "autoplay plays nothing of the album or what played lately")
    check(afterArtists.contains("Fjord Kids") && afterArtists.contains("Paper Lanterns"), "autoplay keeps to the artist and the artists alike")
    check(!afterArtists.contains("The Highway Men") && !afterArtists.contains("Night Brass"), "no seventies rock or jazz after an indie pop album")
    // A playlist of two kinds goes on with both.
    let mixed = ["Fjord Kids-1-1", "Fjord Kids-1-2", "Night Brass-1-1", "Night Brass-1-2"]
    let afterMixed = Set(artists(Recommend.autoplay(lib, seeds: mixed, recent: Set(mixed), size: 25)))
    check(afterMixed.contains("Night Brass") && afterMixed.contains("Fjord Kids"), "autoplay after a mixed playlist goes on with both kinds")
    // It never runs dry: with every alike song played lately, it still finds songs, and with everything played too.
    let indieKeys = library.filter { ["Fjord Kids", "Paper Lanterns", "Neon Harbour", "Cold Tram", "Glitter Club"].contains($0.artist) }.map(\.key)
    check(Recommend.autoplay(lib, seeds: albumKeys, recent: Set(indieKeys), size: 25).count == 25, "autoplay goes on when the alike songs all played")
    check(Recommend.autoplay(lib, seeds: albumKeys, recent: Set(library.map(\.key)), size: 25).count == 25, "autoplay goes on when everything played")
}
