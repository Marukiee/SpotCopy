import AppKit
import Network
import Observation
import PixelPlayerKit

/// The Jam on this Wi-Fi (SPOTCOPY-JAM-VOORSTEL.md): this Mac's own Jam listener, offered over Bonjour
/// (_spotcopy-jam._tcp) while SpotCopy is in front or hosts a Jam, and the apps found nearby while Connect or the Jam
/// window looks. The listener takes guests for the Jam this Mac hosts and invites to someone else's.
@MainActor @Observable
final class JamNearby {
    static let shared = JamNearby()

    /// An app with SpotCopy or PixelPlayer open on this Wi-Fi, from its TXT: `jam` only while it hosts one.
    struct Device: Identifiable, Hashable {
        let id: String
        let who: String
        let name: String
        let app: String
        let jam: String?
        let endpoint: NWEndpoint
    }

    private(set) var devices: [Device] = []
    /// The port this Mac's listener has, once it listens.
    private(set) var port = 0

    @ObservationIgnored private var listener: NWListener?
    @ObservationIgnored private var browser: NWBrowser?
    @ObservationIgnored private var ownName: String?
    @ObservationIgnored private var lookers = 0
    @ObservationIgnored private var appActive = true
    @ObservationIgnored private var offered: String?

    var jams: [Device] { devices.filter { $0.jam != nil } }

    private init() {
        let center = NotificationCenter.default
        center.addObserver(forName: NSApplication.didBecomeActiveNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { JamNearby.shared.appActive = true; JamNearby.shared.update() }
        }
        center.addObserver(forName: NSApplication.didResignActiveNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { JamNearby.shared.appActive = false; JamNearby.shared.update() }
        }
        center.addObserver(forName: NSApplication.willTerminateNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { JamHost.shared.end(); JamGuest.shared.leave() }
        }
        if Debug.active { devices = Self.debugDevices }
    }

    /// Who this Mac is in a Jam: the name set for it, else the first name of this Mac's user, else the Mac's own name.
    /// Never the Navidrome account's: TXT goes to everyone on the Wi-Fi.
    static var me: String {
        if let set = UserDefaults.standard.string(forKey: "owner.name"), !set.isEmpty { return String(set.prefix(40)) }
        if let first = NSFullUserName().split(separator: " ").first, !first.isEmpty { return String(first.prefix(40)) }
        return String(deviceName.prefix(40))
    }

    static var deviceName: String { Host.current().localizedName ?? "Mac" }

    /// Listens while SpotCopy is in front or hosts a Jam (a scripted run on PP_JAM_PORT, without Bonjour).
    func update() {
        let want = (appActive || JamHost.shared.on) && !Library.shared.isSample
        if want, listener == nil { listen() }
        if !want, let listener {
            listener.cancel()
            self.listener = nil
            port = 0
            offered = nil
        }
        // A Jam started or ended changes what the TXT says.
        if let listener, !Debug.active, offered != txtKey {
            offered = txtKey
            listener.service = service
        }
    }

    private var txtKey: String { "\(Self.me)|\(JamHost.shared.on ? JamHost.shared.jam : "")" }

    private var service: NWListener.Service {
        var txt = NWTXTRecord()
        txt["v"] = "1"
        txt["name"] = Self.deviceName
        txt["who"] = Self.me
        txt["app"] = JamWire.app
        if JamHost.shared.on { txt["jam"] = JamHost.shared.jam }
        return NWListener.Service(name: nil, type: JamWire.service, domain: nil, txtRecord: txt.data)
    }

    private func listen(anyPort: Bool = false) {
        let parameters = NWParameters.tcp
        parameters.allowLocalEndpointReuse = true
        let wanted = ProcessInfo.processInfo.environment["PP_JAM_PORT"].flatMap(UInt16.init) ?? JamWire.defaultPort
        let made = anyPort ? try? NWListener(using: parameters) : try? NWListener(using: parameters, on: NWEndpoint.Port(rawValue: wanted) ?? .any)
        guard let listener = made else { return }
        self.listener = listener
        if !Debug.active {
            offered = txtKey
            listener.service = service
        }
        listener.serviceRegistrationUpdateHandler = { change in
            if case .add(let endpoint) = change, case .service(let name, _, _, _) = endpoint {
                DispatchQueue.main.async { MainActor.assumeIsolated { JamNearby.shared.ownName = name } }
            }
        }
        listener.newConnectionHandler = { connection in
            DispatchQueue.main.async { MainActor.assumeIsolated { JamHost.shared.accept(JamLink(connection)) } }
        }
        listener.stateUpdateHandler = { state in
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    let nearby = JamNearby.shared
                    guard nearby.listener === listener else { return }
                    switch state {
                    case .ready: nearby.port = Int(listener.port?.rawValue ?? 0)
                    case .failed:
                        // The usual port taken: any other, as Android does.
                        listener.cancel()
                        nearby.listener = nil
                        if !anyPort { nearby.listen(anyPort: true) }
                    default: break
                    }
                }
            }
        }
        listener.start(queue: .main)
    }

    /// Connect or the Jam window shows: look for apps nearby while it does.
    func look(_ on: Bool) {
        lookers = max(0, lookers + (on ? 1 : -1))
        guard !Debug.active else { return }
        if lookers > 0, browser == nil {
            let browser = NWBrowser(for: .bonjourWithTXTRecord(type: JamWire.service, domain: nil), using: .tcp)
            browser.browseResultsChangedHandler = { results, _ in
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        let nearby = JamNearby.shared
                        nearby.devices = results.compactMap(nearby.device).sorted { $0.who.localizedCompare($1.who) == .orderedAscending }
                    }
                }
            }
            browser.start(queue: .main)
            self.browser = browser
        } else if lookers == 0, let browser {
            browser.cancel()
            self.browser = nil
            devices = []
        }
    }

    private func device(_ result: NWBrowser.Result) -> Device? {
        guard case .service(let name, _, _, _) = result.endpoint, name != ownName else { return nil }
        var txt = NWTXTRecord()
        if case .bonjour(let record) = result.metadata { txt = record }
        let jam = txt["jam"].flatMap { $0.isEmpty ? nil : $0 }
        return Device(id: name, who: String((txt["who"] ?? name).prefix(40)), name: String((txt["name"] ?? "").prefix(60)),
                      app: String((txt["app"] ?? "").prefix(30)), jam: jam, endpoint: result.endpoint)
    }

    /// A scripted run's apps nearby: `PP_JAM_NEARBY="127.0.0.1:7766 Mark jam, 127.0.0.1:7767 Sam"` (a trailing "jam"
    /// says it hosts one).
    private static var debugDevices: [Device] {
        (ProcessInfo.processInfo.environment["PP_JAM_NEARBY"] ?? "").split(separator: ",").compactMap { entry in
            let parts = entry.split(separator: " ").map(String.init)
            guard parts.count >= 2, let colon = parts[0].lastIndex(of: ":"), let port = UInt16(parts[0][parts[0].index(after: colon)...]),
                  let nwPort = NWEndpoint.Port(rawValue: port) else { return nil }
            let host = String(parts[0][..<colon])
            let hosting = parts.last == "jam"
            return Device(id: parts[0], who: parts[1], name: "\(parts[1])'s Pixel", app: "spotcopy-android", jam: hosting ? "test" : nil,
                          endpoint: .hostPort(host: NWEndpoint.Host(host), port: nwPort))
        }
    }
}
