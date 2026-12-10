import Foundation
import PixelPlayerKit

/// What the Mac follows instead of playing its own music: a Sonos speaker taken over (Keep playing this, SonosFollower)
/// or a phone playing its own music (PhoneFollower). The player shows what plays there, its buttons and the queue work
/// that device, and picking a song of your own ends it. One at a time.
@MainActor
protocol Followed: AnyObject {
    /// The room or phone, for the queue's headings and notices.
    var followedName: String { get }
    /// Shuffle and repeat as the device has them, when it says.
    var playMode: SonosPlayMode? { get }
    /// What the queue says when nothing comes next there.
    var emptyQueue: (title: String, text: String) { get }
    func setPlaying(_ playing: Bool)
    func seek(toMs ms: Int)
    func setVolume(_ value: Double)
    func next()
    func previous()
    /// A song of the device's queue clicked: it plays there.
    func playQueued(_ id: String)
    /// Changes to the device's own queue, only for songs after the one that plays.
    func move(_ id: String, before targetID: String?)
    func remove(_ id: String)
    func clear()
}

@MainActor
enum Following {
    /// The speaker or phone followed now, if any.
    static var current: Followed? {
        if JamGuest.shared.active { return JamGuest.shared }
        if SonosFollower.shared.active { return SonosFollower.shared }
        if PhoneFollower.shared.active { return PhoneFollower.shared }
        return nil
    }

    static var active: Bool { current != nil }
}

extension Song {
    /// A song a followed speaker or phone plays that is not in the library: nothing to like, save or go to, and never
    /// sent to Navidrome.
    var isFromSpeaker: Bool { id.hasPrefix("sonos:") || id.hasPrefix("phone:") || id.hasPrefix("jam:") }
}
