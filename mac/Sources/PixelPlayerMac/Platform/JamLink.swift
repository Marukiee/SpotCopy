import Foundation
import Network
import PixelPlayerKit

/// One Jam line over TCP (SPOTCOPY-JAM-VOORSTEL.md): whole lines in, at most 64 KB each and dropped before any JSON is
/// read when longer, lines out, and word when it closes. Its own line, never the remote-player one.
final class JamLink: @unchecked Sendable {
    private let connection: NWConnection
    private let queue = DispatchQueue(label: "nl.markmaaktmedia.PixelPlayer.jam")
    private var buffer = JamLineBuffer()
    private var closed = false

    /// Told on the main thread.
    var onMessage: ((JamMessage) -> Void)?
    var onClose: (() -> Void)?
    /// When the other side last said anything, for closing after 12 s of silence.
    @MainActor private(set) var heard = Date()
    @MainActor private(set) var open = true

    init(_ connection: NWConnection) { self.connection = connection }

    convenience init(to endpoint: NWEndpoint) { self.init(NWConnection(to: endpoint, using: .tcp)) }

    convenience init?(host: String, port: Int) {
        guard let port = NWEndpoint.Port(rawValue: UInt16(clamping: port)), port.rawValue > 0 else { return nil }
        self.init(NWConnection(host: NWEndpoint.Host(host), port: port, using: .tcp))
    }

    /// The other side's address, without its port: to tell whether someone nearby is in the Jam already.
    var address: String {
        if case .hostPort(let host, _) = connection.currentPath?.remoteEndpoint ?? connection.endpoint {
            return "\(host)".split(separator: "%").first.map(String.init) ?? "\(host)"
        }
        return ""
    }

    /// Starts it. `ready` hears once: true when it is up, false when it failed or took longer than `timeout`.
    func start(timeout: TimeInterval = 6, ready: (@MainActor (Bool) -> Void)? = nil) {
        var answered = false
        let answer: (Bool) -> Void = { ok in
            guard !answered else { return }
            answered = true
            DispatchQueue.main.async { MainActor.assumeIsolated { ready?(ok) } }
        }
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready: answer(true)
            case .failed, .cancelled:
                answer(false)
                self?.ended()
            default: break
            }
        }
        connection.start(queue: queue)
        receive()
        queue.asyncAfter(deadline: .now() + timeout) { [weak self] in
            if !answered { answer(false); self?.connection.cancel() }
        }
    }

    func send(_ data: Data) {
        connection.send(content: data, completion: .contentProcessed { _ in })
    }

    /// Says a last thing (a bye), then closes.
    func finish(_ data: Data) {
        connection.send(content: data, completion: .contentProcessed { [weak self] _ in
            self?.queue.asyncAfter(deadline: .now() + 0.3) { self?.connection.cancel() }
        })
    }

    func close() { connection.cancel() }

    private func receive() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, done, error in
            guard let self else { return }
            if let data, !data.isEmpty {
                let messages = self.buffer.push(data).compactMap(JamMessage.parse)
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        self.heard = .now
                        for message in messages { self.onMessage?(message) }
                    }
                }
            }
            if done || error != nil { self.connection.cancel(); self.ended() } else { self.receive() }
        }
    }

    private func ended() {
        queue.async { [weak self] in
            guard let self, !self.closed else { return }
            self.closed = true
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    self.open = false
                    self.onClose?()
                }
            }
        }
    }
}
