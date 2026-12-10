import Foundation

/// Changes to a playlist's songs by place, so a song that is in it twice is moved or taken out once (Mark, 2026-12-10:
/// playlists edited on the Mac as on Android).
public enum PlaylistEdit {
    /// The list with the item at `from` moved to land before the item now at `before` (nil: at the end).
    public static func move<T>(_ items: [T], from: Int, before: Int?) -> [T] {
        guard items.indices.contains(from) else { return items }
        var result = items
        let item = result.remove(at: from)
        var target = before ?? items.count
        if target > from { target -= 1 }
        result.insert(item, at: min(max(target, 0), result.count))
        return result
    }

    /// The place of the song to take out: `hint` while the song is still there, otherwise its first place; nil once it
    /// is gone.
    public static func place(of id: String, in ids: [String], hint: Int?) -> Int? {
        if let hint, ids.indices.contains(hint), ids[hint] == id { return hint }
        return ids.firstIndex(of: id)
    }
}
