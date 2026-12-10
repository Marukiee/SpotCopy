import Foundation

/// The orders Shuffle plays a queue in, the same as SpotCopy on Android (Shuffle.kt), so both apps mix alike.
public enum ShuffleOrder {
    /// "Fewer repeats": each item is drawn once with its weight, so one with a small weight tends to end up late
    /// (weighted random order, Efraimidis and Spirakis). Drawn once before sorting, so the sort never contradicts itself.
    public static func weighted<T>(_ items: [T], weight: (T) -> Double, random: () -> Double = { Double.random(in: 0..<1) }) -> [T] {
        items.map { ($0, pow(random(), 1 / max(weight($0), 1e-9))) }.sorted { $0.1 > $1.1 }.map(\.0)
    }

    /// A song's weight: from the last hour 0.01, today about 0.05, two weeks ago or never 1; songs played a lot count as
    /// heard recently too, so it works from the start. `lastPlayed` and `now` in seconds.
    public static func weight(lastPlayed: Double?, plays: Int, now: Double) -> Double {
        let days = lastPlayed.map { (now - $0) / 86_400 } ?? 99
        return (days < 1.0 / 24 ? 0.01 : 0.02 + 0.98 * min(days / 14, 1)) / (1 + 0.15 * Double(max(plays, 0)))
    }
}
