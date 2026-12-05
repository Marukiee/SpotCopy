import Foundation

/// What goes with what, for song radio and the mixes, from your own library (Mark, 2026-12-02: a Kakkmaddafakka radio had
/// Bruce Springsteen in it, and lists often had the same artist several times in a row). The same rules as SpotCopy on
/// Android (Recommend.kt, AANBEVELINGEN.md).
///
/// Two artists are alike by their genres (the same tags count most, a shared word such as "indie" a little), their time
/// (albums from the same years), how often you put them in the same playlists, and the server's similar artists (Navidrome
/// asks Last.fm), which count most. A radio takes only alike artists: when there are few, more of the seed artist's own
/// songs rather than unrelated ones. Every list is spread: the same artist never within three songs, the same album not
/// within five, and no artist more than a quarter of a long list.
public enum Recommend {
    /// A song as the rules see it. `artist` is who it is by (the album's artist); `genres` its album's genre tags.
    public struct Song: Hashable, Sendable {
        public var key: String
        public var artist: String
        public var album: String
        public var genres: Set<String>
        public var year: Int?
        public var plays: Int
        public var liked: Bool

        public init(key: String, artist: String, album: String, genres: Set<String> = [], year: Int? = nil, plays: Int = 0, liked: Bool = false) {
            self.key = key
            self.artist = artist
            self.album = album
            self.genres = genres
            self.year = year
            self.plays = plays
            self.liked = liked
        }
    }

    /// "Indie Rock; Indie Pop" and "indie-rock/pop" as tags ("indie rock", "indie pop", "pop").
    public static func tags(_ raw: String) -> Set<String> {
        let parts = raw.lowercased().split(whereSeparator: { ";,/|&".contains($0) })
        return Set(parts.map { part in
            part.replacingOccurrences(of: "-", with: " ").replacingOccurrences(of: "_", with: " ")
                .split(whereSeparator: \.isWhitespace).joined(separator: " ")
        }.filter { !$0.isEmpty && $0 != "unknown" && $0 != "other" })
    }

    /// A year from "2014", "2014-05-02" or 2014, nil when there is none.
    public static func year(_ raw: String) -> Int? {
        guard let range = raw.range(of: "(19|20)[0-9][0-9]", options: .regularExpression) else { return nil }
        return Int(raw[range])
    }

    private static let generic: Set<String> = ["music", "and", "the", "of"]
    /// Words too broad to say much: "pop" in "Indie Pop" and in "Pop" alone.
    private static let broad: Set<String> = ["pop", "rock", "music", "alternative", "dance", "electronic", "folk"]

    /// Two genre tags: the same 1; a word in common that says something ("indie" in "Indie Pop" and "Indie Rock") 0.5;
    /// only a broad word ("pop") 0.25.
    public static func tagAlike(_ a: String, _ b: String) -> Double {
        if a == b { return 1 }
        let other = Set(b.split(separator: " ").map(String.init))
        let shared = Set(a.split(separator: " ").map(String.init)).intersection(other).filter { $0.count > 2 && !generic.contains($0) }
        if shared.isEmpty { return 0 }
        return shared.contains { !broad.contains($0) } ? 0.5 : 0.25
    }

    public static func norm(_ artist: String) -> String { artist.lowercased().trimmingCharacters(in: .whitespaces) }

    /// What the rules know about the library: per artist its tags, years and songs, and the playlists' company.
    public final class Library: @unchecked Sendable {
        public let songs: [Song]
        public let byArtist: [String: [Song]]
        private let names: [String: String]
        private let tagWeights: [String: [String: Double]]
        private let years: [String: Int]
        /// In how many playlists each artist is, and each pair together.
        private var inLists: [String: Int] = [:]
        private var together: [String: Int] = [:]
        private let similar: [String: [String]]
        private var cache: [String: Double] = [:]
        private let lock = NSLock()

        /// `playlists` as song keys, `similar` the server's similar artists per artist, most alike first.
        public init(songs: [Song], playlists: [[String]] = [], similar: [String: [String]] = [:]) {
            self.songs = songs
            let byArtist = Dictionary(grouping: songs, by: { Recommend.norm($0.artist) })
            self.byArtist = byArtist
            var names: [String: String] = [:]
            for song in songs { names[Recommend.norm(song.artist)] = song.artist }
            self.names = names
            tagWeights = byArtist.mapValues { list in
                var counts: [String: Double] = [:]
                var seen = Set<String>()
                for song in list where seen.insert(song.album).inserted { for tag in song.genres { counts[tag, default: 0] += 1 } }
                let total = counts.values.reduce(0, +)
                return total > 0 ? counts.mapValues { $0 / total } : counts
            }
            years = byArtist.compactMapValues { list in
                let sorted = list.compactMap(\.year).sorted()
                return sorted.isEmpty ? nil : sorted[sorted.count / 2]
            }
            var normSimilar: [String: [String]] = [:]
            for (artist, list) in similar { normSimilar[Recommend.norm(artist)] = list.map(Recommend.norm) }
            self.similar = normSimilar
            let artistOf = Dictionary(songs.map { ($0.key, Recommend.norm($0.artist)) }, uniquingKeysWith: { first, _ in first })
            for list in playlists {
                var artists: [String] = []
                for key in list { if let artist = artistOf[key], !artists.contains(artist) { artists.append(artist) } }
                for artist in artists { inLists[artist, default: 0] += 1 }
                for i in artists.indices { for j in artists.indices where j > i { together[Self.pair(artists[i], artists[j]), default: 0] += 1 } }
            }
        }

        /// The artist as the library writes it.
        public func name(_ artist: String) -> String { names[Recommend.norm(artist)] ?? artist }

        private static func pair(_ a: String, _ b: String) -> String { a < b ? a + "\u{1}" + b : b + "\u{1}" + a }

        /// How alike two artists are, 0 to 1.
        public func alike(_ a: String, _ b: String) -> Double {
            let x = Recommend.norm(a), y = Recommend.norm(b)
            if x == y { return 1 }
            let key = Self.pair(x, y)
            lock.lock()
            if let known = cache[key] { lock.unlock(); return known }
            lock.unlock()
            let ta = tagWeights[x] ?? [:], tb = tagWeights[y] ?? [:]
            // Each tag against its best match on the other side (weighted by how many albums carry it), both ways.
            func side(_ from: [String: Double], _ to: [String: Double]) -> Double {
                from.reduce(0) { sum, entry in sum + entry.value * (to.keys.map { Recommend.tagAlike(entry.key, $0) }.max() ?? 0) }
            }
            let genre = ta.isEmpty || tb.isEmpty ? 0 : 0.5 * (side(ta, tb) + side(tb, ta))
            let era: Double
            if let ya = years[x], let yb = years[y] { era = max(0, 1 - Double(abs(ya - yb)) / 20) } else { era = 0.5 }
            let both = together[key] ?? 0
            let company = both == 0 ? 0 : Double(both) / Double(max(1, min(inLists[x] ?? 0, inLists[y] ?? 0)))
            var score = 0.6 * genre + 0.15 * era * (genre > 0 ? 1 : 0.3) + 0.25 * min(1, company)
            // The server's similar artists (Last.fm through Navidrome) count most, the first ones more.
            if let rank = similar[x]?.firstIndex(of: y) ?? similar[y]?.firstIndex(of: x) {
                score = max(score, 0.6 + 0.4 * min(1, max(0, 1 - Double(rank) / 30)))
            }
            let result = min(1, max(0, score))
            lock.lock(); cache[key] = result; lock.unlock()
            return result
        }

        /// The artists most alike `artist`, with how alike, best first; only those alike enough (`least`).
        public func near(_ artist: String, least: Double = 0.3, most: Int = 12) -> [(artist: String, score: Double)] {
            let seed = Recommend.norm(artist)
            var found: [(artist: String, score: Double)] = []
            for other in byArtist.keys where other != seed {
                let score = alike(artist, other)
                if score >= least { found.append((artist: other, score: score)) }
            }
            found.sort { $0.score != $1.score ? $0.score > $1.score : $0.artist < $1.artist }
            return Array(found.prefix(most))
        }
    }

    /// How much a song is wanted on a list: played and liked songs a little more.
    private static func appeal(_ song: Song) -> Double { 1 + 0.15 * log(1 + Double(song.plays)) + (song.liked ? 0.3 : 0) }

    /// Song radio: the seed song first, then songs of the seed artist and of the artists most alike, the more alike the
    /// more often, never artists that aren't alike. `size` songs at most, the same each time for the same `seed`.
    public static func radio(_ library: Library, seedArtist: String, seedSong: String?, size: Int = 50, seed: UInt64 = 1) -> [String] {
        var alike = library.near(seedArtist, least: 0.3)
        if alike.count < 3 { alike = library.near(seedArtist, least: 0.2) }
        var weights: [String: Double] = [norm(seedArtist): 1]
        for entry in alike { weights[entry.artist] = entry.score }
        let pool = weights.keys.sorted().flatMap { library.byArtist[$0] ?? [] }.filter { $0.key != seedSong }
        let first = seedSong.flatMap { key in library.songs.first { $0.key == key } }
        let picked = pick(pool, count: size - (first == nil ? 0 : 1), seed: seed) { weights[norm($0.artist)] ?? 0 }
        let spread = spread(picked, avoidFirst: first)
        return (first.map { [$0.key] } ?? []) + spread.map(\.key)
    }

    /// Autoplay, as Spotify's: when the list that played ends, songs like it play on. The list's artists count by how
    /// often they are in it, the artists most alike them follow, the more alike the more often, never artists that
    /// aren't alike while there are songs enough. First songs that are not in the list, then the list's own songs, then
    /// the rest of the library, so it never stops; never what played lately (`recent`) while there is anything else.
    public static func autoplay(_ library: Library, seeds: [String], recent: Set<String>, size: Int = 25, seed: UInt64 = 1) -> [String] {
        var artistOf: [String: String] = [:]
        for song in library.songs where artistOf[song.key] == nil { artistOf[song.key] = norm(song.artist) }
        var count: [String: Int] = [:]
        for key in seeds { if let artist = artistOf[key] { count[artist, default: 0] += 1 } }
        var weights: [String: Double] = [:]
        if let most = count.values.max() {
            // The list's main artists, eight at most: each with the artists alike it.
            let leading = count.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.prefix(8)
            for (artist, times) in leading {
                let share = 0.5 + 0.5 * Double(times) / Double(most)
                weights[artist] = max(weights[artist] ?? 0, share)
                var alike = library.near(artist, least: 0.3)
                if alike.count < 3 { alike = library.near(artist, least: 0.2) }
                for entry in alike { weights[entry.artist] = max(weights[entry.artist] ?? 0, entry.score * share) }
            }
        }
        let inList = Set(seeds)
        let open = library.songs.filter { !recent.contains($0.key) }
        let weight: (Song) -> Double = { weights[norm($0.artist)] ?? 0 }
        var picked = pick(open.filter { !inList.contains($0.key) && weight($0) > 0 }, count: size, seed: seed, weight: weight)
        func fill(_ more: [Song], salt: UInt64, by weigh: (Song) -> Double) {
            guard picked.count < size else { return }
            let taken = Set(picked.map(\.key))
            picked += pick(more.filter { !taken.contains($0.key) }, count: size - picked.count, seed: seed &+ salt, weight: weigh)
        }
        fill(open.filter { inList.contains($0.key) && weight($0) > 0 }, salt: 1, by: weight)
        fill(open, salt: 2) { _ in 1 }
        fill(library.songs, salt: 3) { _ in 1 }
        return spread(picked).map(\.key)
    }

    /// A mix of a group of artists: `size` songs, the ones you like and play a little more often, spread so no artist
    /// comes twice within three songs. The same each day for the same `seed`.
    public static func mix(_ library: Library, artists: [String], size: Int = 50, seed: UInt64 = 1) -> [String] {
        let group = Set(artists.map(norm))
        let pool = group.sorted().flatMap { library.byArtist[$0] ?? [] }
        return spread(pick(pool, count: size, seed: seed) { _ in 1 }).map(\.key)
    }

    /// Groups of alike artists for the Daily Mixes, most played artists first: each group starts from an artist and takes
    /// those alike it (at least `least`), a group at most `most` artists, every artist in one group. Groups of one go.
    public static func groups(_ library: Library, artistsByPlays: [String], count: Int = 4, least: Double = 0.35, most: Int = 8) -> [[String]] {
        var left: [String] = []
        for artist in artistsByPlays.map(norm) where library.byArtist[artist] != nil && !left.contains(artist) { left.append(artist) }
        var out: [[String]] = []
        while !left.isEmpty, out.count < count {
            let head = left.removeFirst()
            var alike: [(artist: String, score: Double)] = []
            for other in left {
                let score = library.alike(head, other)
                if score >= least { alike.append((artist: other, score: score)) }
            }
            alike.sort { $0.score != $1.score ? $0.score > $1.score : $0.artist < $1.artist }
            let members = alike.prefix(most - 1).map(\.artist)
            left.removeAll { members.contains($0) }
            if !members.isEmpty { out.append([head] + members) }
        }
        return out.map { $0.map(library.name) }
    }

    /// Draws `count` songs without repeats, each by its weight times its appeal, an artist at most a quarter of the list.
    private static func pick(_ pool: [Song], count: Int, seed: UInt64, weight: (Song) -> Double) -> [Song] {
        var random = SplitMix(seed: seed)
        var seen = Set<String>()
        var left = pool.filter { seen.insert($0.key).inserted }
        let cap = max(3, Int(Double(count) * 0.25))
        var perArtist: [String: Int] = [:]
        var out: [Song] = []
        while out.count < count, !left.isEmpty {
            var open = left.filter { perArtist[norm($0.artist), default: 0] < cap }
            if open.isEmpty { open = left }
            let total = open.reduce(0) { $0 + weight($1) * appeal($1) }
            if total <= 0 { break }
            var r = Double.random(in: 0..<1, using: &random) * total
            var choice = open[open.count - 1]
            for song in open {
                r -= weight(song) * appeal(song)
                if r <= 0 { choice = song; break }
            }
            left.removeAll { $0.key == choice.key }
            out.append(choice)
            perArtist[norm(choice.artist), default: 0] += 1
        }
        return out
    }

    /// The songs in an order where the same artist never comes within `gap` songs and the same album not within
    /// `albumGap`, as far as the songs allow (with too few artists the gap is kept as wide as it can be). Otherwise the
    /// order stays.
    public static func spread(_ songs: [Song], gap: Int = 3, albumGap: Int = 5, avoidFirst: Song? = nil) -> [Song] {
        spread(songs, artist: \.artist, album: \.album, gap: gap, albumGap: albumGap, avoidFirst: avoidFirst)
    }

    /// The same spread for anything with an artist and an album.
    public static func spread<T>(_ songs: [T], artist: (T) -> String, album: (T) -> String, gap: Int = 3, albumGap: Int = 5, avoidFirst: T? = nil) -> [T] {
        var left = songs
        var out: [T] = []
        var recent: [T] = avoidFirst.map { [$0] } ?? []
        while !left.isEmpty {
            func fits(_ song: T, _ artistGap: Int, _ albumGap: Int) -> Bool {
                let who = norm(artist(song)), what = album(song)
                let byArtist = recent.suffix(artistGap).allSatisfy { norm(artist($0)) != who }
                let byAlbum = recent.suffix(albumGap).allSatisfy { !(album($0) == what && norm(artist($0)) == who) }
                return byArtist && byAlbum
            }
            // Of the songs that keep the gap, one by the artist with the most songs still to come (so the end doesn't bunch
            // up), the earliest of those (so the order otherwise stays).
            var remaining: [String: Int] = [:]
            for song in left { remaining[norm(artist(song)), default: 0] += 1 }
            // The artist gap matters most: the album gap gives way first, then the artist gap step by step.
            let tries = [(gap, albumGap)] + stride(from: gap, through: 0, by: -1).map { ($0, 0) }
            var index = 0
            for (g, a) in tries {
                let open = left.indices.filter { fits(left[$0], g, a) }
                guard let most = open.map({ remaining[norm(artist(left[$0])), default: 0] }).max() else { continue }
                index = open.first { remaining[norm(artist(left[$0])), default: 0] == most } ?? 0
                break
            }
            let next = left.remove(at: index)
            out.append(next)
            recent.append(next)
            if recent.count > max(gap, albumGap) { recent.removeFirst() }
        }
        return out
    }

    /// A seed that stays the same for the same text on every launch (Swift's own hash changes each launch).
    public static func seed(_ text: String) -> UInt64 {
        var hash: UInt64 = 0xcbf2_9ce4_8422_2325
        for byte in text.utf8 { hash = (hash ^ UInt64(byte)) &* 0x0000_0100_0000_01b3 }
        return hash
    }
}
