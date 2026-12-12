import Foundation

/// Where requests to Navidrome go: the login address (the server's own, at home) or a second address such as Tailscale,
/// for when the own one can't be reached (Mark, 2026-12-12, as SpotCopy on Android). The login address stays the
/// server's name everywhere: the saved token, the caches and the speakers. Only what this Mac sends out moves, so a
/// stream or cover address handed to a Sonos speaker still starts with the login and is moved to the home address there.
public final class ServerRoute: @unchecked Sendable {
    /// The login address without a slash at the end, as the addresses the client builds start.
    public let login: String
    private let lock = NSLock()
    private var second: String?
    private var viaSecond = false
    /// Told when requests start or stop going to the second address, on no particular thread.
    public var onChange: (@Sendable (_ viaAway: Bool) -> Void)?

    public init(login: URL, away: String? = nil, viaAway: Bool = false) {
        var base = login.absoluteString
        while base.hasSuffix("/") { base.removeLast() }
        self.login = base
        second = away.flatMap { $0.isEmpty ? nil : $0 }
        viaSecond = viaAway && second != nil
    }

    /// The second address, cleaned up (see `ServerRoute.awayAddress`); nil when none.
    public var away: String? {
        get { lock.withLock { second } }
        set {
            let changed: Bool = lock.withLock {
                second = newValue.flatMap { $0.isEmpty ? nil : $0 }
                let was = viaSecond
                if second == nil { viaSecond = false }
                return was != viaSecond
            }
            if changed { onChange?(false) }
        }
    }

    /// True while requests go to the second address.
    public var viaAway: Bool { lock.withLock { viaSecond } }

    /// Sends what follows to the second address (true) or the login address (false).
    public func use(away: Bool) {
        let (changed, now): (Bool, Bool) = lock.withLock {
            let now = away && second != nil
            defer { viaSecond = now }
            return (now != viaSecond, now)
        }
        if changed { onChange?(now) }
    }

    /// Where an address built on the login goes now. Other addresses stay as they are.
    public func reach(_ url: URL) -> URL {
        guard let to = lock.withLock({ viaSecond ? second : nil }) else { return url }
        return Self.moved(url, from: login, to: to)
    }

    /// The other address for a request built on the login, after `tried` gave no answer: the second address when the
    /// login was tried, the login when the second was. Nil without a second address, or for an address of another server.
    public func alternative(to asked: URL, after tried: URL) -> URL? {
        guard let to = away, Self.starts(asked, with: login) else { return nil }
        let other = tried == asked ? Self.moved(asked, from: login, to: to) : asked
        return other == tried ? nil : other
    }

    /// True when `url` is an address on the login or the second address, so it may move.
    public func isServer(_ url: URL) -> Bool {
        Self.starts(url, with: login) || away.map { Self.starts(url, with: $0) } == true
    }

    static func starts(_ url: URL, with base: String) -> Bool { url.absoluteString.hasPrefix(base + "/") }

    static func moved(_ url: URL, from: String, to: String) -> URL {
        URL(string: SonosAddresses.rebase(url.absoluteString, loginBase: from, homeBase: to)) ?? url
    }

    /// A typed second address, cleaned up: http:// when no scheme is typed, and the login's port when none is typed
    /// either, so "100.101.102.103" reaches the same Navidrome as "http://192.168.1.10:4533". Empty input is no address;
    /// nil means it isn't one.
    public static func awayAddress(_ typed: String, login: String?) -> String? {
        let raw = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !raw.isEmpty else { return "" }
        var text = raw
        if !raw.contains("://"), let login, let port = URLComponents(string: login.contains("://") ? login : "http://" + login)?.port {
            let hostPart = raw.split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false)
            let host = String(hostPart[0])
            if !host.contains(":") {
                text = host + ":\(port)" + (hostPart.count > 1 ? "/" + hostPart[1] : "")
            }
        }
        return SonosAddresses.normalize(text)
    }

    /// True when a failed request surely never reached the server: no connection was made. Only then may a request that
    /// changes something go again to the other address. A time-out or a dropped connection may have reached it.
    public static func unsent(_ error: Error) -> Bool {
        guard let error = error as? URLError else { return false }
        return [.cannotConnectToHost, .cannotFindHost, .dnsLookupFailed, .notConnectedToInternet,
                .appTransportSecurityRequiresSecureConnection].contains(error.code)
    }

    /// True when no answer came at all (as opposed to an answer saying no), so the other address is worth a try.
    public static func noAnswer(_ error: Error) -> Bool {
        guard let error = error as? URLError else { return false }
        return error.code != .cancelled && error.code != .userCancelledAuthentication
    }
}
