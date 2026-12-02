import Foundation

/// The songs you played, as Spotify's Recently played and SpotCopy's Recents (Mark, 2026-12-02): each song once, at the
/// moment it played last, newest first, grouped by day.
public enum PlayHistory {
    public struct Entry: Hashable, Sendable {
        public var id: String
        /// Seconds since 1970.
        public var at: Double

        public init(id: String, at: Double) {
            self.id = id
            self.at = at
        }
    }

    /// Each song once, at its last play: played in this app (`own`, by song id) or, for songs on the server, Navidrome's
    /// `played` (`server`), the later of the two. `shown` gives the id the library shows for an id (a server song's copy
    /// on this Mac), nil for a song that is gone. Newest first, at most `limit`.
    public static func merge(own: [String: Double], server: [String: Double], shown: (String) -> String?, limit: Int = 300) -> [Entry] {
        var latest: [String: Double] = [:]
        for (id, at) in own.lazy.map({ ($0.key, $0.value) }) + server.lazy.map({ ($0.key, $0.value) }) where at > 0 {
            guard let id = shown(id) else { continue }
            if at > latest[id] ?? 0 { latest[id] = at }
        }
        return latest.map { Entry(id: $0.key, at: $0.value) }
            .sorted { $0.at != $1.at ? $0.at > $1.at : $0.id < $1.id }
            .prefix(limit).map { $0 }
    }

    /// The heading of a day: "Today", "Yesterday", "Mon 30 Nov" this year, "Mon 30 Nov 2025" before, as on Android.
    public static func day(_ at: Double, now: Date = .now, calendar: Calendar = .current) -> String {
        let date = Date(timeIntervalSince1970: at)
        if calendar.isDate(date, inSameDayAs: now) { return "Today" }
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: now), calendar.isDate(date, inSameDayAs: yesterday) { return "Yesterday" }
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.calendar = calendar
        format.timeZone = calendar.timeZone
        format.dateFormat = calendar.component(.year, from: date) == calendar.component(.year, from: now) ? "EEE d MMM" : "EEE d MMM yyyy"
        return format.string(from: date)
    }

    /// The entries by day, in their order (newest first).
    public static func byDay(_ entries: [Entry], now: Date = .now, calendar: Calendar = .current) -> [(day: String, entries: [Entry])] {
        var out: [(day: String, entries: [Entry])] = []
        for entry in entries {
            let day = day(entry.at, now: now, calendar: calendar)
            if out.last?.day == day { out[out.count - 1].entries.append(entry) } else { out.append((day, [entry])) }
        }
        return out
    }
}
