import Foundation

/// The Spotify app on the Mac as the engine for Spotify songs: SpotCopy stays the player and the queue, the Spotify app
/// plays a Spotify song in the background when this Mac is the output (Mark, 2026-12-02). Spotify lets other apps play
/// its music only through its own app; this is the allowed way. These are the AppleScript lines it is driven with, and
/// the reading of what it says back.
public enum SpotifyAppScript {
    public static let bundleID = "com.spotify.client"
    private static let app = #"application id "com.spotify.client""#

    /// Plays one track from `seconds`. Nil for anything that is not a plain Spotify track address: only those go into
    /// a script, so nothing else can end up in it.
    public static func play(_ uri: String, at seconds: Double) -> String? {
        guard uri.hasPrefix("spotify:track:"), SpotifyWeb.isItemID(String(uri.dropFirst("spotify:track:".count))) else { return nil }
        var lines = ["tell \(app)", #"play track "\#(uri)""#]
        if seconds > 0.5 { lines.append("set player position to \(number(seconds))") }
        lines.append("end tell")
        return lines.joined(separator: "\n")
    }

    public static let pause = "tell \(app) to pause"
    public static let resume = "tell \(app) to play"

    public static func seek(_ seconds: Double) -> String { "tell \(app) to set player position to \(number(max(0, seconds)))" }

    /// The Spotify app's own volume, 0 to 100, set to SpotCopy's.
    public static func volume(_ value: Double) -> String { "tell \(app) to set sound volume to \(Int(min(100, max(0, value.rounded()))))" }

    /// State, position (seconds), length (milliseconds) and track, in one call, split by "|".
    public static let state = """
    tell \(app)
    set t to current track
    return (player state as string) & "|" & (player position as string) & "|" & ((duration of t) as string) & "|" & (id of t)
    end tell
    """

    public struct State: Sendable, Equatable {
        public var playing: Bool
        public var positionSeconds: Double
        public var durationSeconds: Double
        public var trackURI: String

        public init(playing: Bool, positionSeconds: Double, durationSeconds: Double, trackURI: String) {
            self.playing = playing
            self.positionSeconds = positionSeconds
            self.durationSeconds = durationSeconds
            self.trackURI = trackURI
        }

        /// Seconds left of the song, or nil when the length is not known.
        public var remaining: Double? { durationSeconds > 0 ? durationSeconds - positionSeconds : nil }
    }

    /// Reads the answer to `state`. Numbers may come with a decimal comma (the Mac's language), both are read.
    public static func parse(_ text: String) -> State? {
        let parts = text.components(separatedBy: "|")
        guard parts.count == 4, let position = Double(parts[1].replacingOccurrences(of: ",", with: ".")),
              let duration = Double(parts[2].replacingOccurrences(of: ",", with: ".")) else { return nil }
        return State(playing: parts[0] == "playing", positionSeconds: position, durationSeconds: duration / 1000, trackURI: parts[3])
    }

    /// A number as AppleScript reads it in a script: always a decimal point, whatever the Mac's language.
    private static func number(_ value: Double) -> String { String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), value) }
}
