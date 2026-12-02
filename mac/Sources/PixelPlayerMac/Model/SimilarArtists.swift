import Foundation
import Observation
import PixelPlayerKit

/// The server's similar artists (Navidrome asks Last.fm), kept on this Mac for a month so a radio or a mix doesn't ask
/// again each time, as SpotCopy on Android does. Asked for an artist when its radio opens, and for the artists you play
/// most once the library is read. Only reads: nothing is written to the server.
@MainActor @Observable
final class SimilarArtists {
    static let shared = SimilarArtists()

    /// Per artist (as the library writes it) the alike artists, most alike first.
    private(set) var known: [String: [String]] = [:]
    @ObservationIgnored private var askedAt: [String: Double] = [:]
    @ObservationIgnored private var asking = Set<String>()

    private struct Entry: Codable {
        var artists: [String]
        var at: Double
    }

    private static let month: Double = 30 * 24 * 3600

    /// In a scripted run its own folder, so a test never fills the real app's list.
    private static var url: URL {
        Debug.directory?.appendingPathComponent("similar-artists.json")
            ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("PixelPlayer/similar-artists.json")
    }

    init() {
        guard let data = try? Data(contentsOf: Self.url), let saved = try? JSONDecoder().decode([String: Entry].self, from: data) else { return }
        known = saved.mapValues(\.artists)
        askedAt = saved.mapValues(\.at)
    }

    /// Asks the server for these artists, one after the other, unless they are known from this month. True when
    /// something new came in.
    @discardableResult
    func want(_ artists: [String]) async -> Bool {
        guard let client = Library.shared.client else { return false }
        var changed = false
        for artist in artists where !artist.isEmpty && !asking.contains(artist) {
            if known[artist] != nil, Date.now.timeIntervalSince1970 - (askedAt[artist] ?? 0) < Self.month { continue }
            asking.insert(artist)
            defer { asking.remove(artist) }
            guard let list = try? await client.similarArtists(name: artist) else { continue }
            known[artist] = list
            askedAt[artist] = Date.now.timeIntervalSince1970
            changed = true
        }
        if changed { save() }
        return changed
    }

    private func save() {
        let saved = known.reduce(into: [String: Entry]()) { $0[$1.key] = Entry(artists: $1.value, at: askedAt[$1.key] ?? 0) }
        let url = Self.url
        Task.detached(priority: .utility) {
            guard let data = try? JSONEncoder().encode(saved) else { return }
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: url, options: .atomic)
        }
    }
}
