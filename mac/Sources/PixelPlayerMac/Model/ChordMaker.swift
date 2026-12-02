import AppKit
import PixelPlayerKit

/// Generate chords (Mark, 2026-12-02): the chord tool on this Mac (tools/akkoorden-herkennen) makes a sheet for one song
/// on request, in the background, in about half a minute. One song at a time; others wait their turn. A small bar above
/// the player shows how far it is; the sheet it makes waits for Approve chords, as the tool's own sheets do.
@MainActor @Observable
final class ChordMaker {
    static let shared = ChordMaker()

    /// The song being made now, and how far it is (0 to 1).
    private(set) var current: Song?
    private(set) var progress: Double = 0
    /// Songs asked for after it, in turn.
    private(set) var waiting: [Song] = []
    /// The song whose chords were just made: the card stays with Review chords until it is pressed or closed (Mark,
    /// 2026-12-02: "als hij klaar is, dat er dan review chords staat om door te drukken").
    private(set) var ready: Song?

    @ObservationIgnored private var process: Process?
    @ObservationIgnored private var stage = Stage.all[0]
    @ObservationIgnored private var stageAt = Date()
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var outcome: [String: Any]?
    @ObservationIgnored private var buffer = ""
    /// Which run is the current one: what a stopped run still says, after the next song has begun, is left out.
    @ObservationIgnored private var run = 0
    /// A scripted run shows a made-up state: no tool runs.
    @ObservationIgnored private var fake = false

    private init() {
        // The tool writes only at the end: stopped on quitting, it leaves nothing half done.
        NotificationCenter.default.addObserver(forName: NSApplication.willTerminateNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { ChordMaker.shared.stopProcess() }
        }
    }

    // MARK: The tool

    /// Where the chord tool lives once installed (its README): scripts, Python, models and settings.
    static var data: URL {
        if let path = ProcessInfo.processInfo.environment["AKKOORDEN_DATA"] { return URL(fileURLWithPath: path) }
        return FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Library/Application Support/akkoorden-herkennen")
    }
    private static var python: URL { data.appendingPathComponent("venv/bin/python") }
    private static var script: URL { data.appendingPathComponent("app/herken.py") }

    /// The chord tool is on this Mac: only then can songs get chords made.
    var isInstalled: Bool {
        FileManager.default.isExecutableFile(atPath: Self.python.path) && FileManager.default.fileExists(atPath: Self.script.path)
    }

    /// The chords folder the tool writes to, from its settings.
    private static var toolFolder: URL? {
        guard let data = try? Data(contentsOf: Self.data.appendingPathComponent("instellingen.json")),
              let settings = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let path = settings["akkoorden"] as? String else { return nil }
        return URL(fileURLWithPath: (path as NSString).expandingTildeInPath)
    }

    /// A song of your own music can get chords made; a Spotify song or one only on a speaker has no file on this Mac.
    func canMake(_ song: Song) -> Bool { isInstalled && !song.isSpotify && !song.isFromSpeaker }

    func isMaking(_ song: Song) -> Bool { current?.id == song.id || waiting.contains { $0.id == song.id } }

    func make(_ song: Song) {
        guard !isMaking(song) else { return }
        if current == nil { start(song) } else { waiting.append(song) }
    }

    func stop(_ song: Song) {
        if let index = waiting.firstIndex(where: { $0.id == song.id }) {
            waiting.remove(at: index)
            return
        }
        guard current?.id == song.id else { return }
        stopProcess()
        finish(nil)
    }

    private func start(_ song: Song) {
        ready = nil
        current = song
        progress = 0
        outcome = nil
        buffer = ""
        fake = false
        run += 1
        let turn = run
        enter("lezen")
        startTimer()
        let process = Process()
        process.executableURL = Self.python
        var arguments = ["-u", Self.script.path, "--artiest", song.artist, "--titel", song.title]
        // Another chords folder than the tool's (a scripted run, or one chosen in Settings): the sheet goes there instead,
        // and the tool's own bookkeeping stays as it is.
        let folder = ChordsModel.shared.folder.resolvingSymlinksInPath().path
        if Self.toolFolder?.resolvingSymlinksInPath().path != folder { arguments += ["--proef", folder] }
        process.arguments = arguments
        process.currentDirectoryURL = Self.script.deletingLastPathComponent()
        var environment = ProcessInfo.processInfo.environment
        // Opened from the Dock the PATH is bare, and the tool needs ffmpeg (mostly from Homebrew).
        environment["PATH"] = "/opt/homebrew/bin:/usr/local/bin:" + (environment["PATH"] ?? "/usr/bin:/bin:/usr/sbin:/sbin")
        environment["PYTHONUNBUFFERED"] = "1"
        process.environment = environment
        let output = Pipe()
        process.standardOutput = output
        // The models say a lot on the side; a scripted run keeps it, to see what went wrong.
        if let debug = Debug.directory, FileManager.default.createFile(atPath: debug.appendingPathComponent("chordtool.log").path, contents: nil) {
            process.standardError = (try? FileHandle(forWritingTo: debug.appendingPathComponent("chordtool.log"))) ?? FileHandle.nullDevice
        } else {
            process.standardError = FileHandle.nullDevice
        }
        output.fileHandleForReading.readabilityHandler = { handle in
            let data = handle.availableData
            guard !data.isEmpty, let text = String(data: data, encoding: .utf8) else { return }
            DispatchQueue.main.async { MainActor.assumeIsolated { ChordMaker.shared.read(text, turn: turn) } }
        }
        process.terminationHandler = { ended in
            output.fileHandleForReading.readabilityHandler = nil
            let rest = String(data: output.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    ChordMaker.shared.read(rest + "\n", turn: turn)
                    ChordMaker.shared.ended(ended)
                }
            }
        }
        do {
            try process.run()
            self.process = process
        } catch {
            finish(["uitkomst": "fout"])
        }
    }

    /// The tool's lines "@@ {json}": a step it begins, or how it ended.
    private func read(_ text: String, turn: Int) {
        guard turn == run, current != nil else { return }
        buffer += text
        while let end = buffer.firstIndex(of: "\n") {
            let line = String(buffer[..<end])
            buffer.removeSubrange(...end)
            guard line.hasPrefix("@@ "), let data = line.dropFirst(3).data(using: .utf8),
                  let message = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { continue }
            if let step = message["stap"] as? String { enter(step) }
            if message["uitkomst"] != nil { outcome = message }
        }
    }

    private func ended(_ ended: Process) {
        guard ended === process else { return }
        process = nil
        finish(outcome ?? ["uitkomst": "fout"])
    }

    /// Stops the tool and what it started (the second recogniser runs as a process of its own).
    private func stopProcess() {
        guard let process else { return }
        self.process = nil
        guard process.isRunning else { return }
        let children = Process()
        children.executableURL = URL(fileURLWithPath: "/usr/bin/pkill")
        children.arguments = ["-TERM", "-P", String(process.processIdentifier)]
        try? children.run()
        process.terminate()
    }

    private func finish(_ outcome: [String: Any]?) {
        let song = current
        timer?.invalidate()
        timer = nil
        current = nil
        progress = 0
        fake = false
        if let song, let outcome {
            if outcome["uitkomst"] as? String == "geschreven" { ready = song } else { PlayerModel.shared.notice = Self.message(outcome, for: song) }
        }
        ChordsModel.shared.reload()
        if !waiting.isEmpty { start(waiting.removeFirst()) }
    }

    static func message(_ outcome: [String: Any], for song: Song) -> String {
        switch outcome["uitkomst"] as? String {
        case "geschreven": return "Chords ready for \(song.title). Approve them in the lyrics menu"
        case "onzeker": return "No chords for \(song.title): the tool wasn't sure enough"
        case "geen_bestand": return "\(song.title) isn't in the music folder on this Mac"
        case "heeft_blad": return "\(song.title) has chords already"
        case "lengte": return "Chords are made for songs of 1 to 12 minutes"
        case "geheugen": return "Not enough free memory for the chord tool now. Try again later"
        case "pauze": return "The chord tool is paused"
        default: return "Couldn't make chords for \(song.title)"
        }
    }

    /// Review chords: the song plays (the queue stays as it is) with its lyrics and the chords over them, where Approve
    /// chords is in the menu.
    func review() {
        guard let song = ready else { return }
        ready = nil
        let model = PlayerModel.shared
        if model.current.id != song.id { model.play(song) }
        ChordsModel.shared.setOn(true, animated: false)
        if !model.fullPlayer { model.setFullPlayer(true) }
    }

    func closeReady() { ready = nil }

    // MARK: How far

    /// The tool's steps, where each begins on the bar and about how long it takes for a song of 3.5 minutes (measured on
    /// an M2 Max, models loaded fresh each time). Within a step the bar moves on towards the next, slower and slower, so
    /// it never stands still and never runs ahead of the tool.
    private struct Stage {
        let name: String
        let from: Double
        let seconds: Double

        static let all = [
            Stage(name: "lezen", from: 0, seconds: 1), Stage(name: "laden", from: 0.03, seconds: 1),
            Stage(name: "demucs", from: 0.06, seconds: 6.5), Stage(name: "madmom", from: 0.26, seconds: 13),
            Stage(name: "btc", from: 0.58, seconds: 1.5), Stage(name: "whisper", from: 0.62, seconds: 8),
            Stage(name: "controle", from: 0.82, seconds: 5.5), Stage(name: "schrijven", from: 0.96, seconds: 1.5),
        ]
    }

    private func enter(_ name: String) {
        guard let next = Stage.all.first(where: { $0.name == name }) else { return }
        stage = next
        stageAt = .now
        progress = max(progress, next.from)
    }

    private func startTimer() {
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { _ in
            MainActor.assumeIsolated { ChordMaker.shared.tick() }
        }
    }

    private func tick() {
        guard let current, !fake else { return }
        let index = Stage.all.firstIndex { $0.name == stage.name } ?? 0
        let to = index + 1 < Stage.all.count ? Stage.all[index + 1].from : 1
        // Longer songs take longer in the steps that listen to the whole song.
        let length = current.seconds > 0 ? min(max(Double(current.seconds) / 210, 0.4), 3) : 1
        let expected = stage.seconds * (0.5 + 0.5 * length)
        let elapsed = Date.now.timeIntervalSince(stageAt)
        progress = max(progress, stage.from + (to - stage.from) * (1 - exp(-elapsed / expected)) * 0.95)
    }

    // MARK: Scripted runs

    /// Shows a song being made at this point, with others waiting, without running the tool.
    func showFakeReady(_ song: Song) {
        stopProcess()
        timer?.invalidate()
        timer = nil
        current = nil
        waiting = []
        ready = song
    }

    func showFake(_ song: Song, progress: Double, waiting: [Song] = []) {
        stopProcess()
        timer?.invalidate()
        timer = nil
        fake = true
        current = song
        self.progress = progress
        self.waiting = waiting
    }
}
