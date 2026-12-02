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

    /// A song starts: it goes to the top of Recently played.
    func record(_ song: Song) {
        guard !song.id.isEmpty, !Library.shared.isSample else { return }
        played[song.id] = Date.now.timeIntervalSince1970
        // Kept small: the newest 2000 (the list shows 300, the rest covers songs that left the library).
        if played.count > 2000 {
            for old in played.sorted(by: { $0.value < $1.value }).prefix(played.count - 2000) { played[old.key] = nil }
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

    /// The made-up music of the design shots: some songs today, yesterday and before.
    private static var sample: [(song: Song, at: Double)] {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now).timeIntervalSince1970
        let now = Date.now.timeIntervalSince1970
        let hour = 3600.0
        let times = [now - 300, now - 560, now - 840, now - 1100,
                     today - 4 * hour, today - 4.1 * hour, today - 4.2 * hour,
                     today - 33 * hour, today - 33.1 * hour, today - 33.2 * hour,
                     today - 110 * hour, today - 110.1 * hour]
        let picks = [6, 0, 12, 20, 9, 3, 17, 25, 14, 1, 22, 28]
        return zip(picks, times).compactMap { index, at in index < Sample.songs.count ? (song: Sample.songs[index], at: at) : nil }
    }
}
