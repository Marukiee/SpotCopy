import AppKit
import PixelPlayerKit

/// Plays a Spotify song on this Mac through the Spotify app, in the background (Mark, 2026-12-02). SpotCopy stays the
/// player: its bar, queue and buttons drive the Spotify app, and the app's place in the song comes back into the bar.
/// When the song ends SpotCopy goes on with its own queue, before Spotify would play something of its own.
@MainActor
final class SpotifyAppPlayer {
    static let shared = SpotifyAppPlayer()

    /// A Spotify song plays through the Spotify app now.
    private(set) var active = false
    private var uri: String?
    private var timer: Timer?
    /// The end was seen and the next song asked for; once per song.
    private var finished = false
    private var startedAt = Date.distantPast
    /// A play or pause from here, so the app's report of the old state does not flip the button back meanwhile.
    private var commandAt = Date.distantPast
    /// AppleScript waits for the Spotify app's answer: on a line of its own, so a slow Spotify never holds up the window.
    private let queue = DispatchQueue(label: "nl.markmaaktmedia.spotcopy.spotify-app")
    private var model: PlayerModel { .shared }

    /// The Spotify app is on this Mac: Spotify songs can play here.
    var isInstalled: Bool { NSWorkspace.shared.urlForApplication(withBundleIdentifier: SpotifyAppScript.bundleID) != nil }

    private var isRunning: Bool {
        NSRunningApplication.runningApplications(withBundleIdentifier: SpotifyAppScript.bundleID).contains { $0.isFinishedLaunching }
    }

    func play(_ song: Song, at seconds: Double) {
        guard let uri = song.source.spotifyURI, let script = SpotifyAppScript.play(uri, at: seconds) else { return }
        self.uri = uri
        active = true
        finished = false
        startedAt = .now
        commandAt = .now
        let volume = SpotifyAppScript.volume(model.volume)
        whenRunning { [weak self] in
            self?.run(volume)
            self?.run(script)
        }
        startTimer()
    }

    func setPlaying(_ playing: Bool) {
        guard active else { return }
        commandAt = .now
        run(playing ? SpotifyAppScript.resume : SpotifyAppScript.pause)
    }

    func seek(to seconds: Double) {
        guard active else { return }
        finished = false
        run(SpotifyAppScript.seek(seconds))
    }

    func setVolume(_ value: Double) {
        guard active else { return }
        run(SpotifyAppScript.volume(value))
    }

    /// Another song or another output takes over: the Spotify app pauses, and SpotCopy stops following it.
    func stop() {
        guard active else { return }
        active = false
        uri = nil
        timer?.invalidate()
        timer = nil
        if isRunning { run(SpotifyAppScript.pause) }
    }

    // MARK: The Spotify app

    /// Opens the Spotify app hidden when it is not running, and waits until it answers.
    private func whenRunning(_ body: @escaping @MainActor () -> Void) {
        if isRunning { body(); return }
        guard let url = NSWorkspace.shared.urlForApplication(withBundleIdentifier: SpotifyAppScript.bundleID) else { return }
        let configuration = NSWorkspace.OpenConfiguration()
        configuration.activates = false
        configuration.hides = true
        NSWorkspace.shared.openApplication(at: url, configuration: configuration) { _, _ in
            DispatchQueue.main.async {
                // A freshly opened Spotify takes a moment before it takes commands.
                Task { @MainActor in
                    for _ in 0..<20 where !SpotifyAppPlayer.shared.isRunning { try? await Task.sleep(for: .milliseconds(250)) }
                    try? await Task.sleep(for: .seconds(1))
                    body()
                }
            }
        }
    }

    /// Runs a script on the Spotify app's own line; the answer comes back on the main actor.
    private func run(_ source: String, answer: (@MainActor (String?) -> Void)? = nil) {
        queue.async {
            var error: NSDictionary?
            let result = NSAppleScript(source: source)?.executeAndReturnError(&error).stringValue
            let code = error?[NSAppleScript.errorNumber] as? Int
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    // -1743: macOS has not allowed SpotCopy to control Spotify (yet).
                    if code == -1743 { SpotifyAppPlayer.shared.notAllowed() }
                    answer?(result)
                }
            }
        }
    }

    private func notAllowed() {
        guard active else { return }
        model.notice = "Allow SpotCopy to control Spotify: System Settings › Privacy & Security › Automation."
        stop()
        model.isPlaying = false
    }

    // MARK: Following the Spotify app

    private func startTimer() {
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { _ in
            MainActor.assumeIsolated { SpotifyAppPlayer.shared.poll() }
        }
    }

    private var polling = false

    private func poll() {
        guard active, !polling, isRunning else { return }
        polling = true
        run(SpotifyAppScript.state) { [weak self] text in
            self?.polling = false
            guard let self, self.active, let text, let state = SpotifyAppScript.parse(text) else { return }
            self.apply(state)
        }
    }

    private func apply(_ state: SpotifyAppScript.State) {
        let settling = Date.now.timeIntervalSince(startedAt) < 2.5
        // The app moved on to another song (its own autoplay, or a song picked in it): our song is over.
        if state.trackURI != uri {
            if !settling { songEnded() }
            return
        }
        // Just before the end, so Spotify never starts a song of its own in between.
        if state.playing, let left = state.remaining, left < 0.45 { songEnded(); return }
        if Date.now.timeIntervalSince(commandAt) > 1.5, model.isPlaying != state.playing { model.isPlaying = state.playing }
        if !settling || state.positionSeconds > 0.5 { model.position = state.positionSeconds }
    }

    private func songEnded() {
        guard !finished else { return }
        finished = true
        run(SpotifyAppScript.pause)
        active = false
        timer?.invalidate()
        timer = nil
        Playback.shared.next(automatic: true)
    }
}
