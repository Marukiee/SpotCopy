import AppKit
import IOBluetooth
import Observation
import PixelPlayerKit

/// Looks at what phones play by themselves (Mark, 2026-12-10: the phone in Connect, with what it plays under it, as the
/// speakers have). A link that only looks: its hello asks for no session and sends no queue, so the phone goes on with
/// its own music (PixelPlayer mod.55, caps "own"). Open while Connect shows, and for the phone that is followed; closed
/// as soon as neither, or when the phone is taken over to play the Mac's music.
@MainActor @Observable
final class PhoneWatch {
    static let shared = PhoneWatch()

    /// What a phone told: whether it can show its own music, its last state and the last window on its own queue.
    struct Seen: Equatable {
        var canOwn = false
        var state: RemoteState?
        var queue: RemoteOwnQueue?
    }

    private(set) var seen: [String: Seen] = [:]

    /// A phone's Navidrome login, offered in Settings while this Mac has none.
    struct ServerOffer: Equatable {
        var phone: String
        var hint: RemoteServerHint
    }

    private(set) var serverOffer: ServerOffer?

    @ObservationIgnored private var showing = false
    @ObservationIgnored private var askingServer = false
    @ObservationIgnored private var links: [String: RemoteLink] = [:]
    @ObservationIgnored private var opening = Set<String>()
    @ObservationIgnored private var heard: [String: Date] = [:]
    @ObservationIgnored private var retryAt: [String: Date] = [:]
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var ticks = 0
    /// Told about every message of the followed phone.
    @ObservationIgnored var onState: ((String, RemoteState) -> Void)?
    @ObservationIgnored var onQueue: ((String, RemoteOwnQueue) -> Void)?

    private init() {
        NotificationCenter.default.addObserver(forName: NSApplication.willTerminateNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { for link in PhoneWatch.shared.links.values { link.send(RemoteMessage.simple("bye")) } }
        }
    }

    /// Connect opened or closed.
    func show(_ on: Bool) {
        showing = on
        update()
    }

    /// Settings shows the login of a Mac that has none: the phones are asked for theirs.
    func askServer(_ on: Bool) {
        guard on != askingServer else { return }
        askingServer = on
        if on { RemoteController.shared.refreshPhones() } else { serverOffer = nil }
        update()
    }

    /// The phones to look at now: those Connect lists while it shows (or Settings asks for a login), and the one
    /// followed; never one the Mac plays on.
    private var wanted: [RemotePhone] {
        var phones = showing || askingServer ? RemoteController.shared.phones : []
        if let followed = PhoneFollower.shared.phone, !phones.contains(followed) { phones.append(followed) }
        return phones.filter { $0 != RemoteController.shared.active }
    }

    /// Opens and closes links to match what is wanted, and keeps the clock going while any is.
    func update() {
        guard !Library.shared.isSample else { return }
        let want = wanted
        let ids = Set(want.map(\.id))
        for (id, link) in links where !ids.contains(id) { close(id, link) }
        for id in seen.keys where !ids.contains(id) && links[id] == nil { seen[id] = nil }
        for phone in want where links[phone.id] == nil && !opening.contains(phone.id) && (retryAt[phone.id] ?? .distantPast) <= .now {
            Task { await open(phone) }
        }
        if ids.isEmpty {
            timer?.invalidate()
            timer = nil
        } else if timer == nil {
            timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { _ in
                MainActor.assumeIsolated { PhoneWatch.shared.tick() }
            }
        }
    }

    /// The Mac takes the phone over to play its own music: the looking link goes first.
    func release(_ phone: RemotePhone) {
        if let link = links[phone.id] { close(phone.id, link) }
        seen[phone.id] = nil
    }

    func send(_ data: Data, to phone: RemotePhone) {
        links[phone.id]?.send(data)
    }

    /// What a phone plays by itself, for its line in Connect: nil when it plays nothing of its own or can't say.
    func nowPlaying(_ phone: RemotePhone) -> SonosNowPlaying? {
        guard let state = seen[phone.id]?.state, let song = state.own?.song else { return nil }
        return SonosNowPlaying(state: state.playWhenReady ? .playing : .paused, source: .queue, title: song.ti, artist: song.ar,
                               album: song.al, durationMs: song.d, positionMs: state.positionMs)
    }

    // MARK: Links

    private func makeLink(_ phone: RemotePhone) -> RemoteLink? {
        switch phone.kind {
        case .tcp(let host, let port):
            return port == 0 ? nil : TCPRemoteLink(host: host, port: port)
        case .bluetooth(let address):
            guard !Debug.active, let device = IOBluetoothDevice(addressString: address) else { return nil }
            return BluetoothRemoteLink(device: device)
        }
    }

    private func open(_ phone: RemotePhone) async {
        opening.insert(phone.id)
        defer { opening.remove(phone.id) }
        guard let link = makeLink(phone) else { retryAt[phone.id] = .distantFuture; return }
        link.onLine = { [weak self, weak link] line in MainActor.assumeIsolated { self?.receive(line, phone: phone, from: link) } }
        link.onClose = { [weak self, weak link] in MainActor.assumeIsolated { self?.lost(phone, link) } }
        let ok = await link.open(timeout: 6)
        // Not wanted any more while it opened, or taken over meanwhile.
        guard ok, wanted.contains(phone) else {
            link.close()
            retryAt[phone.id] = .now + 15
            return
        }
        links[phone.id] = link
        heard[phone.id] = .now
        // Only looking: no session and no queue, so the phone goes on with what it plays.
        link.send(RemoteMessage.hello(name: Host.current().localizedName ?? "Mac", session: false))
    }

    private func close(_ id: String, _ link: RemoteLink) {
        links[id] = nil
        link.send(RemoteMessage.simple("bye"))
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { link.close() }
    }

    private func lost(_ phone: RemotePhone, _ link: RemoteLink?) {
        guard let link, links[phone.id] === link else { return }
        links[phone.id] = nil
        retryAt[phone.id] = .now + 5
    }

    private func tick() {
        ticks += 1
        for (id, link) in links {
            if ticks % 2 == 0 { link.send(RemoteMessage.simple("ping")) }
            if Date.now.timeIntervalSince(heard[id] ?? .distantPast) > RemoteProtocol.silenceLimit {
                links[id] = nil
                link.close()
                retryAt[id] = .now + 5
            }
        }
        update()
    }

    private func receive(_ line: String, phone: RemotePhone, from link: RemoteLink?) {
        guard let link, links[phone.id] === link else { return }
        heard[phone.id] = .now
        guard let message = RemoteMessage.parse(line) else { return }
        switch message {
        case .hello(_, _, let caps, let server):
            seen[phone.id, default: Seen()].canOwn = caps.contains("own")
            // Only from a phone paired over Bluetooth: anyone on the network could pose as a phone and hand over the
            // address of a server of their own, that would then get the login token. A scripted run uses TCP.
            var paired = Debug.active
            if case .bluetooth = phone.kind { paired = true }
            if askingServer, paired, let server { serverOffer = ServerOffer(phone: phone.name, hint: server) }
        case .state(let state):
            if seen[phone.id]?.state != state { seen[phone.id, default: Seen()].state = state }
            // A newer queue than the last window: ask for it, in case its own_queue got lost.
            if let own = state.own, let queue = seen[phone.id]?.queue, own.rev > queue.rev, ticks % 3 == 0 {
                link.send(RemoteMessage.simple("own_get"))
            }
            onState?(phone.id, state)
        case .ownQueue(let queue):
            seen[phone.id, default: Seen()].queue = queue
            onQueue?(phone.id, queue)
        case .bye:
            links[phone.id] = nil
            link.close()
            retryAt[phone.id] = .now + 5
        default:
            break
        }
    }
}
