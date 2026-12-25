import Foundation
import Observation
import PixelPlayerKit

/// What you played, kept on this Mac: per song when it last started here. With Navidrome's `played` (read only, kept with
/// the library) it makes Recently played in the queue column: every song once, at its last play, by day, as SpotCopy's
/// Recents on Android (Mark, 2026-12-02).
@MainActor @Observable
final class ListenHistory {
    static let shared = ListenHistory()

    /// Song id to seconds since 1970. A scripted run keeps its own (Store gives it a throwaway store).
    private(set) var played: [String: Double] = Store.defaults.dictionary(forKey: "history.played") as? [String: Double] ?? [:]
    /// Song id to where it was last played from (a route key); none for a song played on its own.
    private(set) var from: [String: String] = Store.defaults.dictionary(forKey: "history.from") as? [String: String] ?? [:]

    /// A song starts: it goes to the top of Recently played, under the page it plays from (`source`, a route key).
    func record(_ song: Song, from source: String?) {
        guard !song.id.isEmpty, !Library.shared.isSample, !PrivateSession.shared.active else { return }
        played[song.id] = Date.now.timeIntervalSince1970
        from[song.id] = source
        Store.defaults.set(from, forKey: "history.from")
        // Kept small: the newest 2000 (the list shows 300, the rest covers songs that left the library).
        if played.count > 2000 {
            for old in played.sorted(by: { $0.value < $1.value }).prefix(played.count - 2000) { played[old.key] = nil; from[old.key] = nil }
        }
        Store.defaults.set(played, forKey: "history.played")
    }

    /// Every song played, once, with when it played last (here or in another app, by Navidrome), newest first, at most 300.
    var entries: [(song: Song, at: Double)] {
        let library = Library.shared
        if library.isSample { return Self.sample }
        var server: [String: Double] = [:]
        for song in library.songs { if let at = song.lastPlayed { server[song.id] = at } }
        return PlayHistory.merge(own: played, server: server, shown: library.shownID(for:)).compactMap { entry in
            library.song(id: entry.id).map { (song: $0, at: entry.at) }
        }
    }

    /// Where a song shown in Recently played was played from: kept for it or for its server copy; the design shots have
    /// their own.
    func source(of id: String) -> String? {
        if Library.shared.isSample { return Self.sampleFrom[id] ?? (id.hasPrefix("many-") ? "album:" + id.split(separator: "-").prefix(2).joined(separator: "-") : nil) }
        if let key = from[id] { return key }
        return Library.shared.song(id: id)?.source.serverID.flatMap { from[$0] }
    }

    private static let sampleFrom: [String: String] = {
        var map: [String: String] = [:]
        for title in ["Night Signal", "Afterglow Drive", "Coastline 1987", "Glasshouse", "Low Sun", "Harbour Lights"] {
            if let song = Sample.songs.first(where: { $0.title == title }) { map[song.id] = "playlist:p1" }
        }
        for title in ["Smoke and Velvet", "Quiet Corner"] {
            if let song = Sample.songs.first(where: { $0.title == title }) { map[song.id] = "album:a2" }
        }
        return map
    }()

    /// The made-up music of the design shots: some songs today, yesterday and before.
    private static var sample: [(song: Song, at: Double)] {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now).timeIntervalSince1970
        let now = Date.now.timeIntervalSince1970
        let hour = 3600.0
        // Today: the song that plays, then six from Night Drive (four show, two behind "more"), one on its own;
        // yesterday two from an album and one on its own; earlier two on their own.
        let plan: [(String, Double)] = [
            ("Blue Hour", now - 300), ("Night Signal", now - 600), ("Afterglow Drive", now - 840), ("Coastline 1987", now - 1100),
            ("Glasshouse", now - 1350), ("Low Sun", now - 1600), ("Harbour Lights", now - 1850), ("Lemonade Sky", now - 2400),
            ("Smoke and Velvet", today - 4 * hour), ("Quiet Corner", today - 4.1 * hour), ("Golden Static", today - 5 * hour),
            ("Snowfield", today - 110 * hour), ("Wildflower Morning", today - 110.1 * hour),
        ]
        let shown = plan.compactMap { title, at in Sample.songs.first { $0.title == title }.map { (song: $0, at: at) } }
        // With the big made-up library (PP_SAMPLE_MANY) a long list, forty songs a day from their albums.
        let many = Library.shared.songs.filter { $0.id.hasPrefix("many-") }.prefix(280)
        return shown + many.enumerated().map { index, song in (song: song, at: today - Double(140 + index / 40 * 24) * hour - Double(index % 40) * 60) }
    }
}
