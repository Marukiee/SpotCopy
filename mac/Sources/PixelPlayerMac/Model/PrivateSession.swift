import Foundation
import Observation

/// Spotify's Private session, as SpotCopy on Android has it (Mark, 2026-12-10: the same features on the Mac): for six
/// hours nothing of what plays is kept or told. No Recently played, no Recents in Your Library, no listens to Navidrome
/// and no now playing there, so it stays out of the mixes too. It ends by itself, also over a restart.
@MainActor @Observable
final class PrivateSession {
    static let shared = PrivateSession()
    static let length: TimeInterval = 6 * 3600

    /// On, for the menu and Settings; `active` is the exact check when something would be kept.
    private(set) var on = false
    @ObservationIgnored private var until = Store.defaults.double(forKey: "private.until")
    @ObservationIgnored private var end: Task<Void, Never>?

    private init() { schedule() }

    var active: Bool { Date.now.timeIntervalSince1970 < until }

    func set(_ on: Bool) {
        until = on ? Date.now.timeIntervalSince1970 + Self.length : 0
        Store.defaults.set(until, forKey: "private.until")
        schedule()
    }

    /// The menu's and Settings' switch, with a line on what it did, as on Android.
    static func toggle() {
        let on = !shared.on
        shared.set(on)
        PlayerModel.shared.notice = on ? "Private session on for 6 hours" : "Private session off"
    }

    private func schedule() {
        end?.cancel()
        let left = until - Date.now.timeIntervalSince1970
        on = left > 0
        guard left > 0 else { return }
        end = Task { [weak self] in
            try? await Task.sleep(for: .seconds(left))
            guard !Task.isCancelled else { return }
            self?.schedule()
        }
    }
}
