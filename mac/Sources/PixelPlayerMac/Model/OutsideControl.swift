import Foundation

/// Lets another app on this Mac see what plays and press the buttons, in the way Spotify and Music do it: every new song and every play
/// or pause is announced to whoever listens. Tandem shows it on the phone and the watch with it, and pauses it when its owner falls asleep.
///
/// The buttons come in the same way, as an announcement whose object is the button, so neither side needs a permission. Named after the
/// bundle id: a test copy of the app hears only its own.
@MainActor
final class OutsideControl {
    static let shared = OutsideControl()

    private struct Said: Equatable {
        let state: String
        let song: String
    }

    private let prefix = Bundle.main.bundleIdentifier ?? "nl.markmaaktmedia.PixelPlayer"
    private var observer: NSObjectProtocol?
    private var said: Said?
    private var saidPosition = 0.0
    private var saidAt = Date.distantPast

    func start() {
        guard observer == nil else { return }
        observer = DistributedNotificationCenter.default().addObserver(
            forName: Notification.Name("\(prefix).playerCommand"), object: nil, queue: .main
        ) { note in
            let button = note.object as? String
            let position = (note.userInfo?["Playback Position"] as? NSNumber)?.doubleValue
            MainActor.assumeIsolated { OutsideControl.shared.press(button, position: position) }
        }
    }

    private func press(_ button: String?, position: Double?) {
        let model = PlayerModel.shared
        switch button {
        case "play": model.setPlaying(true)
        case "pause": model.setPlaying(false)
        case "toggle": model.setPlaying(!model.isPlaying)
        case "next": Playback.shared.next()
        case "previous": Playback.shared.previous()
        case "seek":
            guard let position, position.isFinite, position >= 0 else { return }
            Playback.shared.seek(to: min(position, Double(model.current.seconds)))
        case "report":
            // Someone who just started listening: what plays now, though nothing changed.
            said = nil
            announce()
        default: break
        }
    }

    /// Says what plays, when that is news: another song, play or pause, or a place in the song that the clock alone does not explain.
    func announce() {
        let model = PlayerModel.shared
        let song = model.current
        guard !Library.shared.isSample, !song.id.isEmpty else { return }
        let now = Said(state: model.isPlaying ? "Playing" : "Paused", song: song.id)
        let expected = saidPosition + (said?.state == "Playing" ? Date().timeIntervalSince(saidAt) : 0)
        guard now != said || abs(model.position - expected) > 2 else { return }
        said = now
        saidPosition = model.position
        saidAt = Date()
        DistributedNotificationCenter.default().postNotificationName(
            Notification.Name("\(prefix).playerInfo"), object: nil,
            userInfo: [
                "Player State": now.state, "Name": song.title, "Artist": song.artist, "Album": song.album.title,
                "Duration": song.seconds * 1000, "Playback Position": model.position,
            ],
            deliverImmediately: true
        )
    }
}
