import SwiftUI
import AppKit
import PixelPlayerKit
import Network

/// Scripted captures of the prototype, so every direction is shown in the same state. Only active
/// with `PP_DEBUG_DIR` set. Screenshots are made with `screencapture -l` of the app's own windows,
/// never of the screen. A popover is a window of its own: it is captured too and laid over the picture
/// of the main window at its real place.
///
/// - `PP_APPEARANCE=light|dark`, `PP_WINDOW=1180x760`, `PP_SLOW=6`, `PP_FREEZE=1`
/// - `PP_SCRIPT=page:home,wait:1,shot:a-home,devices:1,wait:1.5,shot:a-devices,quit`
///   Steps: page (home, search, songs, liked, playlist:<id>, album:<id>, artist:<id>, shelf:<key>), filter, search:<text>, sort:<order>, queue (1|0), devices (1|0), full (1|0), indiv (1|0), play (1|0),
///   minimize, resize:<w>x<h>, osfull (1|0), fontimport:<path>, fontdefault, openapp (as Open PixelPlayer in the menu bar), resume, dump, render:<name>[:sheet] (without the screen),
///   appearance, wait, slow, shot:<name>, settings:<tab>, settingsshot:<name>, closesettings,
///   stage:<name> (menu bar panel), frames:<name>:<seconds>, quit.
@MainActor
enum Debug {
    private static let env = ProcessInfo.processInfo.environment
    static let directory: URL? = env["PP_DEBUG_DIR"].map { URL(fileURLWithPath: $0, isDirectory: true) }
    static var active: Bool { directory != nil }
    /// True while a script draws a view off screen (rendersearch).
    static var offscreen = false
    /// `PP_MARQUEE=1` lets long titles run in a scripted run too (they stand still otherwise, for steady screenshots).
    static var marquee: Bool { env["PP_MARQUEE"] != nil }
    /// `PP_HOVER=Night Drive,Jazz` draws those rows, tiles and cards as if the pointer were on them, for screenshots of hover.
    static func hovered(_ title: String) -> Bool {
        active && hoveredTitles.contains(title)
    }
    private static let hoveredTitles = Set((ProcessInfo.processInfo.environment["PP_HOVER"] ?? "").split(separator: ",").map(String.init))
    /// A scripted run has no pointer, so every list row has its links, menu and buttons, except while it measures
    /// scrolling (PP_PERF=1): then they are as for someone whose pointer is elsewhere.
    static var liveRows: Bool { active && !perf }
    /// `PP_QUIET=1`: a scripted run behind everything else, that never becomes the active app or takes the pointer, for
    /// testing while someone uses the Mac (Mark, 2026-12-25: it threw him out of a full screen video). scripts/run.sh sets
    /// it with QUIET=1.
    static let quiet = ProcessInfo.processInfo.environment["PP_QUIET"] != nil
    private static let perf = ProcessInfo.processInfo.environment["PP_PERF"] != nil
    /// `PP_CHOICE=Kitchen` opens the choice of that speaker row in Connect (keep playing this or play your own music), as a tap would.
    static func choice(_ name: String) -> Bool { ProcessInfo.processInfo.environment["PP_CHOICE"] == name }
    nonisolated(unsafe) static var freezeClock = false
    private static var started = false
    private static var stageWindow: NSWindow?

    static func launch() {
        guard let directory else { return }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let model = PlayerModel.shared
        if let slow = env["PP_SLOW"].flatMap(Double.init) { Motion.slow = slow }
        freezeClock = env["PP_FREEZE"] != nil
        setAppearance(env["PP_APPEARANCE"])
    }

    static func windowAppeared() {
        guard active, !started else { return }
        started = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) {
            if let size = env["PP_WINDOW"]?.split(separator: "x").compactMap({ Double($0) }), size.count == 2, let window = mainWindow() {
                window.setContentSize(NSSize(width: size[0], height: size[1]))
                window.center()
            }
            if quiet {
                mainWindow()?.ignoresMouseEvents = true
                mainWindow()?.orderBack(nil)
                return
            }
            mainWindow()?.makeKeyAndOrderFront(nil)
            mainWindow()?.makeFirstResponder(nil)
            NSApp.activate()
        }
        if let script = env["PP_SCRIPT"] {
            let steps = script.split(separator: ",").map(String.init)
            Task { @MainActor in
                try? await Task.sleep(for: .seconds(2.0))
                for step in steps { await perform(step) }
            }
        }
    }

    private static func setAppearance(_ name: String?) {
        switch name {
        case "dark": NSApp.appearance = NSAppearance(named: .darkAqua)
        case "light": NSApp.appearance = NSAppearance(named: .aqua)
        // Dark unless asked, as the app itself starts.
        case nil: NSApp.appearance = NSAppearance(named: .darkAqua)
        default: break
        }
    }

    private static func isPopover(_ window: NSWindow) -> Bool {
        String(describing: type(of: window)).contains("Popover")
    }

    static func mainWindow() -> NSWindow? {
        NSApp.windows.first { $0.isVisible && $0 !== stageWindow && !isPopover($0) && $0.styleMask.contains(.titled) && $0.frame.width > 800 }
    }

    private static func settingsWindow() -> NSWindow? {
        NSApp.windows.first { $0.isVisible && $0 !== stageWindow && !isPopover($0) && $0.styleMask.contains(.titled) && $0.frame.width <= 800 }
    }

    private static func perform(_ step: String) async {
        let model = PlayerModel.shared
        let parts = step.split(separator: ":").map(String.init)
        let value = parts.count > 1 ? parts[1] : ""
        switch parts[0] {
        case "page":
            if let route = Route(script: parts.dropFirst().joined(separator: ":")) {
                model.searchText = ""
                if model.fullPlayer { model.fullPlayer = false }
                model.route = route
            }
        case "filter":
            if let f = LibraryFilter(rawValue: value) { model.filter = f }
        case "search":
            model.searchText = value
        case "queue":
            withAnimation(Motion.panel) { model.showQueue = value == "1" }
        case "keepplaying":
            // `keepplaying:<group's title>` takes that sample group over, as Keep playing this in its choice does.
            // With PP_SONOS_HOSTS the speakers are found first, as Connect does when it opens.
            let sonos = SonosOutput.shared
            sonos.connectShown(true)
            for _ in 0..<40 where !sonos.blocks.contains(where: { $0.title == value }) { try? await Task.sleep(for: .milliseconds(250)) }
            if let block = sonos.blocks.first(where: { $0.title == value }) { sonos.keepPlaying(block) }
        case "devices":
            model.showDevices = value == "1"
        case "full":
            model.setFullPlayer(value == "1")
        case "chords":
            // `chords:1` shows the chords over the lyrics, `chords:capo=0`, `chords:transpose=2` set them for the song,
            // `chords:simple=1` simplifies them.
            if value.hasPrefix("capo=") { ChordsModel.shared.setCapo(Int(value.dropFirst(5)) ?? 0, for: model.current) }
            else if value.hasPrefix("transpose=") { ChordsModel.shared.setTranspose(Int(value.dropFirst(10)) ?? 0, for: model.current) }
            else if value == "anim1" || value == "anim0" { ChordsModel.shared.setOn(value == "anim1") }
            else if value.hasPrefix("simple=") { ChordsModel.shared.setSimplify(value.hasSuffix("1"), for: model.current) }
            else { ChordsModel.shared.setOn(value == "1", animated: false) }
        case "chordfake":
            // `chordfake:<title>:<0 to 1>[:<waiting title>]` shows that song's chords being made, without the chord tool.
            if let song = Library.shared.songs.first(where: { $0.title == value }) {
                let waiting = parts.dropFirst(3).compactMap { title in Library.shared.songs.first { $0.title == title } }
                ChordMaker.shared.showFake(song, progress: Double(parts.count > 2 ? parts[2] : "") ?? 0.4, waiting: waiting)
            }
        case "chordready":
            // `chordready:<title>` shows the card of chords just made, with Review chords.
            if let song = Library.shared.songs.first(where: { $0.title == value }) { ChordMaker.shared.showFakeReady(song) }
        case "chordreview":
            ChordMaker.shared.review()
        case "chordmake":
            // `chordmake:<artist>|<title>` runs the chord tool for that song, into this run's chords folder.
            let names = value.split(separator: "|").map(String.init)
            if names.count == 2 {
                let album = Album(id: "debug-album", title: "", artist: names[0], year: 0, genre: "", coverURL: nil, tint: 0x1F1F1F)
                ChordMaker.shared.make(Song(id: "debug:" + value, title: names[1], album: album, seconds: 200, artistName: names[0]))
            }
        case "playsong":
            // `playsong:<title>` starts that song with the whole library after it.
            if let song = Library.shared.songs.first(where: { $0.title == value }) { model.play(song, in: Library.shared.songs) }
        case "playlast":
            // `playlast:<album title>` starts the last song of that album from the album, as a click on it does.
            if let album = Library.shared.albums.first(where: { $0.title == value }) {
                let songs = Library.shared.songs(for: .album(album.id))
                if let last = songs.last { model.play(last, in: songs) }
            }
        case "playfirst":
            // `playfirst:<album title>` starts the album from its first song, the rest after it.
            if let album = Library.shared.albums.first(where: { $0.title == value }) {
                let songs = Library.shared.songs(for: .album(album.id))
                if let first = songs.first { model.play(first, in: songs) }
            }
        case "autoplay":
            model.autoplay = value == "1"
        case "jump":
            // `jump:<title>` plays that song of the queue, as a click on it does.
            if let song = model.upNext.first(where: { $0.title == value }) { Playback.shared.jump(to: song.id) }
        case "followstate":
            // `followstate:<name>` writes what a speaker taken over plays, its queue and its play mode.
            let follower = SonosFollower.shared
            let line = "active=\(follower.active) source=\(String(describing: follower.source)) track=\(follower.track) queue=\(follower.queue.count) "
                + "current=\(model.current.title) currentID=\(model.current.id) next=\(model.upNext.map { $0.title + "#" + $0.id }.joined(separator: " | ")) "
                + "shuffle=\(model.shownShuffle) repeat=\(model.shownRepeat.rawValue) userQueue=\(model.userQueue.count) notice=\(model.notice ?? "")"
            try? line.write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "keepphone":
            // `keepphone:<name>` follows that phone (PP_REMOTE_TCP lists it) as Keep playing this does, `phonestate:<name>`
            // writes what Connect sees of it and what the player shows.
            RemoteController.shared.refreshPhones()
            if let phone = RemoteController.shared.phones.first(where: { $0.name == value }) { PhoneFollower.shared.start(phone) }
        case "phonestate":
            let phones = RemoteController.shared.phones
            let lines = phones.map { phone in "\(phone.name): own=\(PhoneWatch.shared.seen[phone.id]?.canOwn ?? false) now=\(PhoneWatch.shared.nowPlaying(phone)?.line ?? "-")" }
            let line = lines.joined(separator: "; ") + " following=\(PhoneFollower.shared.phone?.name ?? "-") current=\(model.current.title)#\(model.current.id) "
                + "playing=\(model.isPlaying) next=\(model.upNext.map { $0.title + "#" + $0.id }.joined(separator: " | ")) notice=\(model.notice ?? "")"
            try? line.write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "qmove":
            // `qmove:<title>:<title it goes before, or end>` drags a song of the queue, `qremove:<title>` removes one,
            // `qclear` is Clear queue: on a speaker taken over they change the speaker's queue.
            if let song = model.upNext.first(where: { $0.title == value }) {
                let target = parts.count > 2 ? model.upNext.first(where: { $0.title == parts[2] }) : nil
                Following.current?.move(song.id, before: target?.id)
            }
        case "qremove":
            if let song = model.upNext.first(where: { $0.title == value }) { Following.current?.remove(song.id) }
        case "qclear":
            Following.current?.clear()
        case "clearqueue":
            model.userQueue = []
            model.upNext = []
        case "playstate":
            // `playstate:<name>` writes whether it plays, where and what, for checks of the sleep timer.
            let line = "playing=\(model.isPlaying) position=\(String(format: "%.2f", model.position)) duration=\(String(format: "%.2f", model.duration)) song=\(model.current.title) timer=\(SleepTimer.shared.label ?? "off") shuffle=\(model.shuffle) next=\(model.upNext.prefix(4).map(\.title).joined(separator: " | ")) count=\(model.upNext.count) autoplaying=\(model.autoplaying) repeat=\(model.repeatMode.rawValue)"
            try? line.write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "type":
            // `type:<text>` types into the field that has the typing cursor, as the keyboard does.
            (mainWindow()?.firstResponder as? NSTextView)?.insertText(value, replacementRange: NSRange(location: NSNotFound, length: 0))
            try? await Task.sleep(for: .seconds(0.3))
        case "scrollperf":
            // `scrollperf:<name>:<points per frame>:<frames>` moves the page's list that far down every frame, as a fast
            // flick does, and writes how many frames came late: for checks of smooth scrolling through a big list.
            let speed = Double(parts.count > 2 ? parts[2] : "") ?? 60
            let frames = Int(parts.count > 3 ? parts[3] : "") ?? 240
            if let scroll = FrameProbe.biggestScroll(in: mainWindow()?.contentView) {
                // PP_PERF_CLOCK=1 steps on a timer of 120 a second instead of the display, which draws nothing while the
                // screen is locked: then a late step means the main thread was busy.
                let clock = ProcessInfo.processInfo.environment["PP_PERF_CLOCK"] != nil
                let report = clock ? await FrameProbe.clocked(scroll: scroll, speed: speed, frames: frames)
                                   : await FrameProbe.run(scroll: scroll, speed: speed, frames: frames)
                try? report.write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
            }
        case "queueperf":
            // `queueperf:<name>:<points per frame>:<frames>[:wheel]` flings the queue (or Recently played) and writes how many
            // frames came late, the main thread's busy time and whether a row left its place sideways meanwhile.
            if let scroll = FrameProbe.queueScroll(in: mainWindow()?.contentView) {
                let report = await FrameProbe.queue(scroll: scroll, speed: Double(parts.count > 2 ? parts[2] : "") ?? 60,
                                                    frames: Int(parts.count > 3 ? parts[3] : "") ?? 240, wheel: parts.count > 4)
                try? report.write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
            }
        case "queuedrop":
            // `queuedrop:<title>:<x>:<y>:<name>` holds that song of Next up over a point (in points at 100%, as leftclick) as
            // a drag would, takes a picture with the green line, and lets it go there: only the receiving end, no pointer.
            if let window = mainWindow(), let content = window.contentView, parts.count > 4, let x = Double(parts[2]), let y = Double(parts[3]),
               let song = model.upNext.first(where: { $0.title == value }) {
                let zoom = ZoomLevel.shared.value
                let drag = FakeDrag(text: "next:" + song.id, at: NSPoint(x: x * zoom, y: content.bounds.height - y * zoom), in: window)
                // As macOS: the innermost view there that takes drops.
                var target: NSView?
                func walk(_ view: NSView) {
                    guard !view.isHidden else { return }
                    if !view.registeredDraggedTypes.isEmpty, view.bounds.contains(view.convert(drag.draggingLocation, from: nil)) { target = view }
                    view.subviews.forEach(walk)
                }
                walk(content)
                let entered = target?.draggingEntered(drag)
                let updated = target?.draggingUpdated(drag)
                try? await Task.sleep(for: .seconds(0.4))
                await shot(parts[4]) { mainWindow() }
                let ready = target?.prepareForDragOperation(drag) ?? false
                let done = target?.performDragOperation(drag) ?? false
                target?.concludeDragOperation(drag)
                try? await Task.sleep(for: .seconds(1))
                let line = "view=\(target.map { String(describing: type(of: $0)).prefix(40) } ?? "none") entered=\(entered?.rawValue ?? 99) updated=\(updated?.rawValue ?? 99) "
                    + "ready=\(ready) done=\(done)\nuser=" + model.userQueue.map(\.title).joined(separator: ", ")
                    + "\nnext=" + model.upNext.prefix(12).map(\.title).joined(separator: ", ")
                try? line.write(to: file("\(parts[4]).txt"), atomically: true, encoding: .utf8)
            }
        case "scrolls":
            // `scrolls:<name>` writes every scroll view's size and that of what is in it: one wider than its window slides sideways.
            var lines: [String] = []
            func walk(_ v: NSView) {
                if let s = v as? NSScrollView, let doc = s.documentView {
                    let place = s.convert(s.bounds, to: nil)
                    lines.append("at x=\(place.minX) w=\(place.width) | clip=\(s.contentView.bounds) doc=\(doc.frame) hElastic=\(s.horizontalScrollElasticity.rawValue) vElastic=\(s.verticalScrollElasticity.rawValue) hScroller=\(s.hasHorizontalScroller) style=\(s.scrollerStyle.rawValue)")
                }
                v.subviews.forEach(walk)
            }
            if let content = mainWindow()?.contentView { walk(content) }
            try? lines.joined(separator: "\n").write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "framewatch":
            // `framewatch:start`, then other steps, then `framewatch:<name>`: how many frames came late meanwhile (opening
            // the lyrics over a big list, say).
            if value == "start" { FrameProbe.startWatch(in: mainWindow()?.contentView) }
            else { try? FrameProbe.stopWatch().write(to: file("\(value).txt"), atomically: true, encoding: .utf8) }
        case "scrollstate":
            // `scrollstate:<name>` writes how far the page's list is scrolled (in points).
            let scroll = FrameProbe.biggestScroll(in: mainWindow()?.contentView)
            try? "y=\(Int(scroll?.contentView.bounds.origin.y ?? -1)) content=\(Int(scroll?.documentView?.frame.height ?? 0))".write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "recentstate":
            // `recentstate:<name>` writes the lists Recents in Your Library puts first, newest first.
            try? model.recentLists.prefix(8).joined(separator: "\n").write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "shuffle":
            model.shuffle = value == "1"
        case "away":
            // `away:<address>` saves a second address as the Tailscale field in Settings does; `away:` clears it.
            if let problem = Library.shared.changeAway(parts.dropFirst().joined(separator: ":")) { try? problem.write(to: file("away-problem.txt"), atomically: true, encoding: .utf8) }
        case "reload":
            // Reads the server's library again, which first picks home or the second address.
            await Library.shared.reload()
        case "reloadsaved":
            // What a restart brings back: the queue and shuffle are saved, forgotten, and read back as at launch.
            model.saveNowPlaying()
            model.reloadSavedForCheck()
        case "shufflestate":
            // `shufflestate:<name>` writes whether shuffle is on and what comes next.
            let line = "shuffle=\(model.shuffle) next=\(model.upNext.map(\.title).joined(separator: " | "))"
            try? line.write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "sleep":
            // `sleep:end` or `sleep:<minutes>` starts the sleep timer.
            if value == "end" { SleepTimer.shared.endOfTrack() } else if let minutes = Int(value) { SleepTimer.shared.start(minutes: minutes) }
        case "library":
            // `library:folded` folds Your Library away, `library:open` brings it back (remembered, so end a run open).
            withAnimation(Motion.panel) { model.libraryCollapsed = value == "folded" }
        case "playlist":
            // `playlist:<id>` presses the green button of that playlist, as on its tile on Home.
            if let list = Library.shared.playlists.first(where: { $0.id == value }) {
                model.togglePlay(from: list.title) { list.songs }
            }
        case "playmix":
            // `playmix:<id>` presses the green button of that mix, as on its cover.
            if let mix = Library.shared.mix(id: value) {
                model.togglePlay(from: mix.title) { Library.shared.songs(for: mix) }
            }
        case "back":
            model.goBack()
        case "forward":
            model.goForward()
        case "like", "unlike":
            if let song = Library.shared.songs.first(where: { $0.title == value }) { model.setLiked(song, parts[0] == "like") }
        case "seek":
            model.seek(to: Double(value) ?? 0)
        case "phone":
            // `phone:<name>` plays on that phone (PP_REMOTE_TCP lists them), `phone:off` comes back to the Mac.
            let remote = RemoteController.shared
            remote.refreshPhones()
            if value == "off" { remote.disconnect() } else if let phone = remote.phones.first(where: { $0.name == value }) { remote.connect(phone) }
        case "next":
            Playback.shared.next()
        case "prev":
            Playback.shared.previous()
        case "pause", "resume":
            model.setPlaying(parts[0] == "resume")
        case "volume":
            model.volume = Double(value) ?? 50
        case "repeat":
            model.repeatMode = value == "1" ? .all : value == "one" ? .one : .off
        case "addqueue", "playnext":
            if let song = Library.shared.songs.first(where: { $0.title == value }) {
                if parts[0] == "playnext" { model.userQueue.insert(song, at: 0) } else { model.addToQueue([song]) }
            }
        case "sonos", "sonosoff":
            // `sonos:<room>` adds a room (PP_SONOS_HOSTS lists the speakers), `sonosoff:<room>` takes it out.
            let sonos = SonosOutput.shared
            sonos.connectShown(true)
            for _ in 0..<40 where !sonos.rooms.contains(where: { $0.name == value }) { try? await Task.sleep(for: .milliseconds(250)) }
            if let room = sonos.rooms.first(where: { $0.name == value }) { sonos.setRoom(room, on: parts[0] == "sonos") }
        case "notice":
            // `notice:<text>` shows the toast at the bottom of the window.
            model.notice = value
        case "sonosmac":
            SonosOutput.shared.backToMac()
        case "groupvolume":
            model.groupVolume = Double(value) ?? 30
        case "sonosstate":
            let sonos = SonosOutput.shared
            let rooms = sonos.session?.group.members.map(\.name).joined(separator: "+") ?? "-"
            let line = "\(value)\tcurrent=\(model.current.title)\tpos=\(Int(model.position))\tplaying=\(model.isPlaying)\trooms=\(rooms)"
                + "\tvolume=\(sonos.session?.groupVolume.map(String.init) ?? "-")\tspeakerPlaying=\(sonos.session?.isPlaying ?? false)"
                + "\tqueue=\(model.userQueue.count)+\(model.upNext.count)\tnote=\(sonos.note ?? "-")\n"
            let url = file("sonos.txt")
            if let handle = try? FileHandle(forWritingTo: url) {
                handle.seekToEndOfFile(); handle.write(Data(line.utf8)); try? handle.close()
            } else {
                try? line.write(to: url, atomically: true, encoding: .utf8)
            }
        case "onboarding":
            // `onboarding:<step>` opens the welcome at that step (0 to 5 with an account, the mixes question is 3),
            // `onboarding:mixes` only the mixes question as someone who saw the welcome before, `onboarding:off` closes it.
            if value == "off" {
                model.showOnboarding = false
            } else {
                model.onboardingOnlyMixes = value == "mixes"
                model.onboardingStep = Int(value) ?? 0
                model.showOnboarding = true
            }
        case "testupdate":
            // The whole update path against the real latest release: check, download, the checks, and the swap.
            // Run a release build with PP_UPDATE_TEST_FROM set; the new app is put in place but not opened.
            await Updater.shared.runTestUpdate()
        case "update":
            // `update:available|downloading|installing|failed` shows the update card with a made-up release.
            let release = Updater.Release(version: "0.2.0", notes: "Faster start\n\nNew\n\n\u{2022} Lyrics follow the song on Sonos\n\u{2022} Add songs to a playlist from the right-click menu",
                                          zipURL: URL(string: "https://example.invalid/PixelPlayer-macOS.zip")!, shaURL: nil, sigURL: nil,
                                          size: 18_400_000, page: URL(string: "https://example.invalid")!)
            switch value {
            case "available": Updater.shared.state = .available(release)
            case "downloading": Updater.shared.state = .available(release); try? await Task.sleep(for: .milliseconds(50)); Updater.shared.state = .downloading(release, Double(parts.count > 2 ? parts[2] : "0.42") ?? 0.42)
            case "installing": Updater.shared.state = .downloading(release, 1); try? await Task.sleep(for: .milliseconds(50)); Updater.shared.state = .installing
            default: Updater.shared.state = .idle
            }
        case "remotestate":
            // What the Mac shows while a phone plays, for the remote checks.
            let remote = RemoteController.shared
            let line = "\(parts.count > 1 ? value : "state")\tcurrent=\(model.current.title)\tid=\(model.current.id)\tpos=\(Int(model.position))"
                + "\tplaying=\(model.isPlaying)\tvolume=\(Int(model.volume))\tqueue=\(model.userQueue.count)+\(model.upNext.count)"
                + "\tactive=\(remote.active?.name ?? "-")\tnote=\(remote.active.flatMap(remote.note(for:)) ?? remote.phones.first.flatMap(remote.note(for:)) ?? "-")\n"
            let url = file("remote.txt")
            if let handle = try? FileHandle(forWritingTo: url) {
                handle.seekToEndOfFile(); handle.write(Data(line.utf8)); try? handle.close()
            } else {
                try? line.write(to: url, atomically: true, encoding: .utf8)
            }
        case "menu":
            // `menu:song:<title>:<x>:<y>`, `menu:lyrics:<title>:<x>:<y>` (the lyrics' three dots), `menu:library:<title>:<x>:<y>`,
            // `menu:queue:<x>:<y>` or `menu:viewas:<x>:<y>` opens
            // that menu as a right click or the button would, at that point of the window (in points at 100%).
            let numbers = parts.compactMap { Double($0) }
            let point = numbers.count >= 2 ? CGPoint(x: numbers[numbers.count - 2], y: numbers[numbers.count - 1]) : CGPoint(x: 600, y: 300)
            var entries: [MenuEntry] = []
            switch value {
            case "song": if let song = Library.shared.songs.first(where: { $0.title == parts[2] }) { entries = SongMenu.entries(for: song) }
            case "queuesong": if let song = Library.shared.songs.first(where: { $0.title == parts[2] }) { entries = SongMenu.entries(for: song, remove: {}) }
            case "lyrics": if let song = Library.shared.songs.first(where: { $0.title == parts[2] }) { entries = SongMenu.entries(for: song, lyrics: true) }
            case "library": if let item = LibraryItem.all.first(where: { $0.title == parts[2] }) { entries = LibraryItemMenu.entries(for: item) }
            case "profile": entries = ProfileButton.entries()
            case "playlistsong":
                // `menu:playlistsong:<title>:<x>:<y>`: a song's menu on the page of the playlist that is open.
                if case .playlist(let id) = model.route, let song = Library.shared.songs.first(where: { $0.title == parts[2] }) {
                    entries = SongMenu.entries(for: song, playlist: PlaylistPlace(id: id, place: nil))
                }
            default: break
            }
            MenuPresenter.shared.show(entries, at: point)
            try? await Task.sleep(for: .seconds(0.4))
        case "menuhover":
            // `menuhover:<level>:<row>` lights that row of the open menu, as the pointer would; a row with a submenu opens it.
            MenuPresenter.shared.hover(level: Int(value) ?? 0, index: parts.count > 2 ? Int(parts[2]) : nil)
            try? await Task.sleep(for: .seconds(0.4))
        case "menuclose":
            MenuPresenter.shared.close()
        case "responder":
            // `responder:<name>` writes what has the typing cursor in the window, and whether the window is key.
            let window = mainWindow()
            let responder = window?.firstResponder
            let line = "key=\(window?.isKeyWindow ?? false) responder=\(responder.map { String(describing: type(of: $0)) } ?? "nil") fieldEditor=\((responder as? NSTextView)?.isFieldEditor ?? false) caret=\((responder as? NSTextView)?.insertionPointColor.usingColorSpace(.sRGB).map { String(format: "%.2f %.2f %.2f", $0.redComponent, $0.greenComponent, $0.blueComponent) } ?? "-")"
            try? line.write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "scroll":
            // `scroll:<y>` scrolls the list page to that height (for the bar that comes in at the top).
            model.debugScroll = CGFloat(Double(value) ?? 0)
            try? await Task.sleep(for: .seconds(0.5))
        case "searchpanel":
            // `searchpanel:1` opens the panel under the search field as a click in it does (a scripted run's window is
            // not the active one, so the field never gets the typing cursor itself), `searchpanel:0` closes it.
            SearchPanel.shared.focused = value == "1"
            if value == "1" { SearchPanel.shared.typingStarted() }
            try? await Task.sleep(for: .seconds(0.3))
        case "draft":
            // `draft:<text>` types that in the search field (the panel follows), `draft:` empties it.
            model.searchDraft = value
            try? await Task.sleep(for: .seconds(0.3))
        case "searchkey":
            // `searchkey:down` or `searchkey:up` moves along the panel's rows, `searchkey:enter` presses Enter.
            // `searchkey:cmddown` and `searchkey:cmdup` press Command and the arrow, the volume keys of the menu.
            let command = value.hasPrefix("cmd")
            let up = value.hasSuffix("up")
            let arrow = String(Character(UnicodeScalar(up ? NSUpArrowFunctionKey : NSDownArrowFunctionKey)!))
            if value == "enter" { SearchPanel.shared.submit() } else if let window = mainWindow(),
               let event = NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: command ? [.command, .numericPad, .function] : [],
                                            timestamp: ProcessInfo.processInfo.systemUptime,
                                            windowNumber: window.windowNumber, context: nil, characters: command ? arrow : "",
                                            charactersIgnoringModifiers: command ? arrow : "",
                                            isARepeat: false, keyCode: up ? 126 : 125) {
                NSApp.postEvent(event, atStart: false)
            }
            try? await Task.sleep(for: .seconds(0.3))
        case "select":
            // `select:<title>` selects that song in the library, as a click on its row does.
            if let song = Library.shared.songs.first(where: { $0.title == value }) { TrackSelection.select(song, in: Library.shared.songs) }
        case "searchfocus":
            // Puts the typing cursor in the search field, as ⌘L does.
            model.searchRequest += 1
            try? await Task.sleep(for: .seconds(0.4))
        case "doubleclick":
            // `doubleclick:<x>:<y>` sends a double click through the window at that point (in points at 100%).
            if let window = mainWindow(), let content = window.contentView, parts.count > 2, let x = Double(parts[1]), let y = Double(parts[2]) {
                let zoom = ZoomLevel.shared.value
                let location = NSPoint(x: x * zoom, y: content.bounds.height - y * zoom)
                for clicks in [1, 2] {
                    for type in [NSEvent.EventType.leftMouseDown, .leftMouseUp] {
                        if let event = NSEvent.mouseEvent(with: type, location: location, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime,
                                                          windowNumber: window.windowNumber, context: nil, eventNumber: 0, clickCount: clicks, pressure: 1) {
                            NSApp.postEvent(event, atStart: false)
                        }
                    }
                }
                try? await Task.sleep(for: .seconds(1))
            }
        case "rightclick", "leftclick":
            // `rightclick:<x>:<y>` sends a real click through the window at that point (in points at 100%), as the mouse
            // would: for checking what a right click opens and what a click outside a menu does.
            if let window = mainWindow(), let content = window.contentView, parts.count > 2, let x = Double(parts[1]), let y = Double(parts[2]) {
                let zoom = ZoomLevel.shared.value
                let location = NSPoint(x: x * zoom, y: content.bounds.height - y * zoom)
                let types: [NSEvent.EventType] = parts[0] == "rightclick" ? [.rightMouseDown, .rightMouseUp] : [.leftMouseDown, .leftMouseUp]
                for type in types {
                    if let event = NSEvent.mouseEvent(with: type, location: location, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime,
                                                      windowNumber: window.windowNumber, context: nil, eventNumber: 0, clickCount: 1, pressure: 1) {
                        NSApp.postEvent(event, atStart: false)
                    }
                }
                try? await Task.sleep(for: .seconds(0.5))
            }
        case "settingsclick":
            // `settingsclick:<x>:<y>` clicks in the Settings window at that point, in points from its top left (title bar
            // included, as on a screenshot of it).
            if let window = settingsWindow(), parts.count > 2, let x = Double(parts[1]), let y = Double(parts[2]) {
                let location = NSPoint(x: x, y: window.frame.height - y)
                for type in [NSEvent.EventType.leftMouseDown, .leftMouseUp] {
                    if let event = NSEvent.mouseEvent(with: type, location: location, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime,
                                                      windowNumber: window.windowNumber, context: nil, eventNumber: 0, clickCount: 1, pressure: 1) {
                        NSApp.postEvent(event, atStart: false)
                    }
                }
                try? await Task.sleep(for: .seconds(0.8))
            }
        case "mixstate":
            // `mixstate:<name>` writes the playlists, the mixes and Your Mix as the app shows them, for the mix checks.
            let library = Library.shared
            var lines = ["save=\(library.saveMixes) asked=\(library.mixQuestionAsked)", "last=\(library.lastMixSync?.text ?? "-")"]
            lines += library.playlists.map { "playlist\t\($0.id)\t\($0.title)\t\($0.songs.count)" }
            lines += library.mixes.map { "mix\t\($0.id)\t\($0.title)\t\($0.subtitle)\t\(library.songs(for: $0).count)" }
            lines.append("yourmix\t\(library.yourMix.count)\t" + library.yourMix.map { $0.source.serverID ?? "local:\($0.id)" }.joined(separator: ","))
            // The artists in playing order, for checking the spread: Your Mix, every mix and every radio.
            lines.append("order\tYour Mix\t" + library.yourMix.map(\.artist).joined(separator: " | "))
            for mix in library.mixes + library.radios.values.sorted(by: { $0.title < $1.title }) {
                lines.append("order\t\(mix.title)\t" + library.songs(for: mix).map(\.artist).joined(separator: " | "))
            }
            try? lines.joined(separator: "\n").write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "plremove", "plmove", "pledit", "pldelete":
            // On a playlist's page: `plremove:<place>` takes out the song there, `plmove:<from>:<before or end>` drags one,
            // `pledit:<name>:<description>` is Edit details, `pldelete` deletes it (the sheets that ask are skipped).
            guard case .playlist(let id) = model.route else { break }
            let songs = Library.shared.songs(for: model.route)
            switch parts[0] {
            case "plremove":
                if let place = Int(value), songs.indices.contains(place) {
                    await Library.shared.removeFromPlaylist(songs[place], playlistID: id, place: place)
                }
            case "plmove":
                if let from = Int(value) { await Library.shared.movePlaylistSong(playlistID: id, from: from, before: parts.count > 2 ? Int(parts[2]) : nil) }
            case "pledit":
                await Library.shared.editPlaylist(id: id, name: value, comment: parts.count > 2 ? parts[2] : "")
            default:
                await Library.shared.deletePlaylist(id: id)
            }
        case "jamlisten":
            // The Jam listener on PP_JAM_PORT, as when SpotCopy comes to the front.
            JamNearby.shared.update()
        case "jamstart": JamHost.shared.start()
        case "jamsheet": JamScreen.shared.sheet = value == "1"
        case "jamend": JamHost.shared.end()
        case "jamlet":
            // `jamlet` lets in the first one asking, `jamno` turns them away.
            if let first = JamHost.shared.asking.first { JamHost.shared.letIn(first) }
        case "jamno":
            if let first = JamHost.shared.asking.first { JamHost.shared.refuse(first) }
        case "jamcontrol": JamHost.shared.setControl(value == "1")
        case "jamjoin":
            // `jamjoin:<host>:<port>:<who>` asks to join that Jam over TCP.
            if parts.count >= 3, let port = UInt16(parts[2]), let nwPort = NWEndpoint.Port(rawValue: port) {
                let who = parts.count > 3 ? parts[3] : "Host"
                JamGuest.shared.join(.init(key: value, who: who, name: "\(who)'s phone", app: "spotcopy-android",
                                           endpoint: .hostPort(host: NWEndpoint.Host(value), port: nwPort)))
            }
        case "jamleave": JamGuest.shared.leave()
        case "jamsearch":
            // `jamsearch:<words>` searches the host's library, writes what came back and adds the first, as a click on it.
            let found = await JamGuest.shared.search(value)?.songs.map { JamGuest.song(for: $0, place: -2, library: false) } ?? []
            try? found.map { "\($0.title)\t\($0.artist)\t\($0.id)" }.joined(separator: "\n").write(to: file("jamsearch.txt"), atomically: true, encoding: .utf8)
            if let first = found.first { model.play(first, in: found) }
        case "jamadd":
            // `jamadd:<title>` adds one of this Mac's songs to the Jam it is in.
            if let song = Library.shared.songs.first(where: { $0.title == value }) { model.addToQueue([song]) }
        case "jamstate":
            // `jamstate:<name>` writes the Jam as this Mac sees it, host or guest.
            let host = JamHost.shared, guest = JamGuest.shared
            var lines = ["host on=\(host.on) port=\(JamNearby.shared.port) control=\(host.control) guests=\(host.guests.map { "\($0.gid):\($0.who)" }.joined(separator: ",")) asking=\(host.asking.map(\.who).joined(separator: ","))"]
            lines.append("queue current=\(model.current.title) by=\(host.currentBy?.who ?? guest.currentBy?.who ?? "-")")
            lines += model.userQueue.enumerated().map { "user \($0.offset) \($0.element.title) by=\(host.addedBy[$0.offset]?.who ?? "-")" }
            lines += model.upNext.enumerated().map { "next \($0.offset) \($0.element.title) by=\(guest.aheadBy.indices.contains($0.offset) ? guest.aheadBy[$0.offset]?.who ?? "-" : "-")" }
            lines.append("guest in=\(guest.host ?? "-") waiting=\(guest.waiting?.who ?? "-") you=\(guest.you) control=\(guest.control) people=\(guest.people.map(\.who).joined(separator: ",")) playing=\(model.isPlaying) notice=\(model.notice ?? "")")
            try? lines.joined(separator: "\n").write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "likedonly":
            // `likedonly:1` shows only the songs you like on the playlist that is open, `likedonly:0` all of them.
            model.listFilters[model.route] = value == "1" ? .liked : nil
        case "listfilter":
            // `listfilter:<playlist id>` shows only the songs of the open playlist that are also in that one.
            model.listFilters[model.route] = .playlist(value)
        case "private":
            // `private:1` starts a private session, `private:0` ends it.
            PrivateSession.shared.set(value == "1")
        case "historystate":
            // `historystate:<name>` writes Recently played as the queue column shows it: day, title, artist.
            let entries = ListenHistory.shared.entries
            let lines = entries.map { "\(PlayHistory.day($0.at))\t\($0.song.title)\t\($0.song.artist)\t\(Int($0.at))\tfrom=\(ListenHistory.shared.source(of: $0.song.id) ?? "-")" }
            try? lines.joined(separator: "\n").write(to: file("\(value).txt"), atomically: true, encoding: .utf8)
        case "radio", "artistradio":
            // `radio:<song title>` opens that song's radio, `artistradio:<artist>` the artist's, as the menus do.
            if parts[0] == "radio", let song = Library.shared.songs.first(where: { $0.title == value }) {
                await Library.shared.openRadio(song: song)
            } else if parts[0] == "artistradio" {
                await Library.shared.openRadio(artist: value)
            }
        case "remakemixes":
            await Library.shared.remakeMixes()
        case "mixanswer":
            // `mixanswer:1` is Yes to saving the mixes, `mixanswer:0` Not now.
            Library.shared.answerMixQuestion(save: value == "1")
        case "dump":
            // What the merged library looks like, for checks of the local-first rules.
            let lines = Library.shared.songs.map { "\($0.id)\t\($0.title)\t\($0.artist)\tlocal=\($0.isLocal)\tserver=\($0.source.serverID ?? "-")\tliked=\(Library.shared.likedIDs.contains($0.id))" }
            try? lines.joined(separator: "\n").write(to: file("library.txt"), atomically: true, encoding: .utf8)
        case "sort":
            // `sort:title|artist|album|added|custom` orders the list on the page, as the sort menu does.
            if let order = TrackOrder(rawValue: value) { model.trackOrders[model.route] = order }
        case "reverse":
            // `reverse:1` turns the list on the page round, as a second click on its column title does.
            model.trackReversed[model.route] = value == "1"
        case "view":
            // `view:compact|list` picks how lists look, as View as does.
            UserDefaults.standard.set(value, forKey: "tracks.view")
        case "minimize":
            mainWindow()?.miniaturize(nil)
        case "hittest":
            // `hittest:560x24/800x24` logs which view a click lands on at points of the band (from the window's top left), to check the moved
            // title bar does not take clicks meant for Home, the search field or back.
            if let window = mainWindow(), let frame = window.contentView?.superview {
                for point in value.split(separator: "/") {
                    let xy = point.split(separator: "x").compactMap { Double($0) }
                    guard xy.count == 2 else { continue }
                    let hit = frame.hitTest(NSPoint(x: xy[0], y: window.frame.height - xy[1]))
                    var chain: [String] = []
                    var view = hit
                    while let current = view, chain.count < 4 { chain.append(String(describing: type(of: current))); view = current.superview }
                    FileHandle.standardError.write(Data("hittest \(point): \(chain.joined(separator: " < "))\n".utf8))
                }
            }
        case "resize":
            // `resize:1400x820` changes the window's size, to check what follows a resize (the traffic lights).
            let size = value.split(separator: "x").compactMap { Double($0) }
            if size.count == 2 { mainWindow()?.setContentSize(NSSize(width: size[0], height: size[1])) }
        case "osfull":
            // `osfull:1|0`: the window's own full screen (the green button), not the app's full-screen player.
            if let window = mainWindow(), window.styleMask.contains(.fullScreen) != (value == "1") { window.toggleFullScreen(nil) }
        case "fontimport":
            // `fontimport:<path>`: what Import Font… does with a zip, a folder or a font file (set PP_FONTS_DIR to keep the
            // copy out of Application Support).
            FontStore.shared.importFonts(from: [URL(fileURLWithPath: value)])
            while FontStore.shared.importing { try? await Task.sleep(for: .milliseconds(50)) }
            FileHandle.standardError.write(Data("font: \(FontStore.shared.name ?? "default"), \(FontStore.shared.styleCount) styles, \(FontStore.shared.problem ?? "ok")\n".utf8))
        case "fontdefault":
            FontStore.shared.useDefault()
        case "openapp":
            // What Open PixelPlayer in the menu bar panel does.
            MainWindow.show(open: nil)
        case "fullscreen":
            model.setFullScreen(value == "1")
        case "info":
            model.infoSong = value == "1" ? model.current : nil
        case "indiv":
            withAnimation(Motion.panel) { model.individualVolume = value == "1" }
        case "play":
            withAnimation(Motion.bouncy) { model.isPlaying = value == "1" }
        case "appearance":
            setAppearance(value)
        case "slow":
            Motion.slow = Double(value) ?? 1
        case "wait":
            try? await Task.sleep(for: .seconds(Double(value) ?? 1))
        case "shot":
            await shot(value) { mainWindow() }
        case "rawshot":
            // `rawshot:<name>`: the window as it is, without bringing it forward first (that would close an open popover).
            if let window = mainWindow() { await capture(window.windowNumber, to: file("\(value).png")) }
        case "sheetshot":
            // `sheetshot:<name>`: the window with its open sheet laid over it at its place (two captures of the app's own
            // windows, put together).
            await sheetShot(value)
        case "chordpaste":
            // `chordpaste:1` opens Add chords for the song that plays, with a made-up page from Ultimate Guitar pasted in.
            ChordsModel.shared.pasteText = value == "1" ? ChordSamples.pasted : ""
            ChordsModel.shared.adding = value == "0" ? nil : model.current
        case "chordimport":
            // `chordimport:<folder>` imports the chord files in that folder and shows the list, `chordimport:0` closes it.
            if value == "0" { ChordsModel.shared.imported = nil } else { ChordsModel.shared.importFiles([URL(fileURLWithPath: value)]) }
        case "chordhistory":
            // `chordhistory:1` opens Chord history for the song that plays; `chordsave:<text>` saves that ChordPro text
            // for it (as Edit chords does), to make versions in a scripted run.
            ChordsModel.shared.history = value == "1" ? model.current : nil
        case "chordsave":
            ChordsModel.shared.save(ChordPro.parse(value.replacingOccurrences(of: "|", with: "\n")), for: model.current)
        case "chordcard":
            // `chordcard:<name>` opens that chord's card in the row of the song's chords, `chordcard:0` closes it;
            // `chordvariant:<n>` shows its n-th way of playing.
            ChordsModel.shared.debugCard = value == "0" ? nil : value
        case "chordvariant":
            if let card = ChordsModel.shared.debugCard, let n = Int(value) { ChordsModel.shared.setVariant(n, for: card) }
        case "chordedit":
            // `chordedit:1` opens Edit chords (or Add chords) for the song that plays, as its menu does.
            if value == "1" { ChordsModel.shared.edit(model.current) } else { ChordsModel.shared.adding = nil }
        case "render":
            // `render:<name>[:sheet]` draws the window (or its sheet) into a picture without the screen, so it also works
            // while the screen is locked. Glass and materials come out flat; for checking content, not looks.
            let window = parts.count > 2 && parts[2] == "sheet" ? mainWindow()?.attachedSheet : mainWindow()
            if let view = window?.contentView, let rep = view.bitmapImageRepForCachingDisplay(in: view.bounds) {
                view.cacheDisplay(in: view.bounds, to: rep)
                try? rep.representation(using: .png, properties: [:])?.write(to: file("\(value).png"))
            }
        case "focusshot":
            // Moves keyboard focus a few steps, as Tab does, and captures without clearing it: for checking focus rings.
            if let window = mainWindow() {
                for _ in 0..<(Int(parts.count > 2 ? parts[2] : "3") ?? 3) { window.selectNextKeyView(nil) }
                try? await Task.sleep(for: .seconds(0.5))
                await capture(window.windowNumber, to: file("\(value).png"))
            }
        case "settings":
            if let tab = SettingsTab(rawValue: value) { model.settingsTab = tab }
            if settingsWindow() == nil { model.settingsRequest += 1 }
            try? await Task.sleep(for: .seconds(1.2))
        case "spotifysetup":
            // `spotifysetup:1` opens Set up Spotify over Settings; `spotifyclient:<id>` fills in a made-up Client ID.
            SpotifyAppAccess.shared.setupOpen = value == "1"
            try? await Task.sleep(for: .seconds(0.8))
        case "spotifyclient":
            SpotifyAccount.shared.clientID = value
        case "settingsbottom":
            // Scrolls the Settings form to its end, for a picture of its last section.
            func scrollViews(_ view: NSView) -> [NSScrollView] { (view as? NSScrollView).map { [$0] } ?? [] + view.subviews.flatMap(scrollViews) }
            if let view = settingsWindow()?.contentView {
                for scroll in scrollViews(view) {
                    guard let document = scroll.documentView else { continue }
                    let y = document.isFlipped ? max(0, document.bounds.height - scroll.contentView.bounds.height) : 0
                    scroll.contentView.scroll(to: NSPoint(x: 0, y: y))
                    scroll.reflectScrolledClipView(scroll.contentView)
                }
            }
            try? await Task.sleep(for: .seconds(0.5))
        case "settingsrender":
            // `settingsrender:<name>` draws Settings (or the sheet over it) into a picture without the screen.
            let window = settingsWindow()?.attachedSheet ?? settingsWindow()
            if let view = window?.contentView, let rep = view.bitmapImageRepForCachingDisplay(in: view.bounds) {
                view.cacheDisplay(in: view.bounds, to: rep)
                try? rep.representation(using: .png, properties: [:])?.write(to: file("\(value).png"))
            }
        case "settingsshot":
            await shot(value) { settingsWindow() }
        case "closesettings":
            settingsWindow()?.close()
            mainWindow()?.makeKeyAndOrderFront(nil)
            try? await Task.sleep(for: .seconds(0.6))
        case "stage":
            showStage()
            try? await Task.sleep(for: .seconds(1.5))
            if let stageWindow { await capture(stageWindow.windowNumber, to: file("\(value).png")) }
            stageWindow?.orderOut(nil)
            mainWindow()?.makeKeyAndOrderFront(nil)
            NSApp.activate()
            try? await Task.sleep(for: .seconds(0.6))
        case "frames":
            if let window = mainWindow() { startFrames(window.windowNumber, name: value, seconds: Double(parts.count > 2 ? parts[2] : "4") ?? 4) }
        case "windows":
            let lines = NSApp.windows.map { "\(String(describing: type(of: $0))) visible=\($0.isVisible) id=\($0.windowNumber) frame=\($0.frame) level=\($0.level.rawValue) identifier=\($0.identifier?.rawValue ?? "-") minimized=\($0.isMiniaturized)" }
            try? lines.joined(separator: "\n").write(to: file("windows.txt"), atomically: true, encoding: .utf8)
        case "responder":
            // Which view has keyboard focus, for checks of stray focus rings.
            let line = "\(value)\t\(mainWindow()?.firstResponder.map { String(describing: type(of: $0)) } ?? "-")\tkey=\(mainWindow()?.isKeyWindow ?? false)\n"
            let url = file("responder.txt")
            if let handle = try? FileHandle(forWritingTo: url) {
                handle.seekToEndOfFile(); handle.write(Data(line.utf8)); try? handle.close()
            } else {
                try? line.write(to: url, atomically: true, encoding: .utf8)
            }
        case "glyphref":
            // `glyphref:<name>:<W>x<H>:<x>/<y>/<w>/<h>:<line>` draws one icon in that box on a canvas the size of Mark's
            // screenshot of it, white on clear, to lay over it. A line of 0 fills the shape.
            guard parts.count >= 5 else { break }
            let canvas = parts[2].split(separator: "x").compactMap { Double($0) }
            let box = parts[3].split(separator: "/").compactMap { Double($0) }
            guard canvas.count == 2, box.count == 4 else { break }
            let glyph: AnyView
            switch value {
            case "shuffle": glyph = AnyView(Glyph(kind: .shuffle))
            case "loop": glyph = AnyView(Glyph(kind: .loop))
            case "next": glyph = AnyView(Glyph(kind: .next))
            case "previous": glyph = AnyView(Glyph(kind: .previous))
            case "mic": glyph = AnyView(Glyph(kind: .mic))
            case "queue": glyph = AnyView(Glyph(kind: .queue))
            case "addqueue": glyph = AnyView(Glyph(kind: .addQueue))
            case "connect": glyph = AnyView(Glyph(kind: .connect))
            case "play": glyph = AnyView(ZStack { Circle().fill(Color.white); PlayGlyph().fill(Color.black).frame(width: box[2] * 0.39, height: box[3] * 0.44).offset(x: box[2] * 0.035) })
            default: glyph = AnyView(EmptyView())
            }
            let view = ZStack(alignment: .topLeading) { glyph.foregroundStyle(Color.white).frame(width: box[2], height: box[3]).offset(x: box[0], y: box[1]) }
                .frame(width: canvas[0], height: canvas[1], alignment: .topLeading)
            let renderer = ImageRenderer(content: view)
            renderer.scale = 1
            if let image = renderer.nsImage, let tiff = image.tiffRepresentation, let rep = NSBitmapImageRep(data: tiff) {
                try? rep.representation(using: .png, properties: [:])?.write(to: file("ref-\(value).png"))
            }
        case "rendersearch":
            // `rendersearch:<term>` draws the results page for that search off screen, 1200 by 760 at twice the size, to
            // rendersearch-<term>.png: for when the screen sleeps and no window can be captured.
            offscreen = true
            defer { offscreen = false }
            let page = SearchPage(term: value).content.environment(model).frame(width: 1200, height: 760, alignment: .top)
                .background(PP.page).environment(\.colorScheme, .dark)
            let renderer = ImageRenderer(content: page)
            renderer.scale = 2
            if let image = renderer.nsImage, let tiff = image.tiffRepresentation, let rep = NSBitmapImageRep(data: tiff) {
                try? rep.representation(using: .png, properties: [:])?.write(to: file("rendersearch-\(value).png"))
            }
        case "dragpreview":
            // `dragpreview:<title>` draws what hangs under the pointer while that song is dragged in the queue, made in one
            // go as macOS makes it (no waiting for a cover to load), to dragpreview-<title>.png at twice the size.
            if let song = Library.shared.songs.first(where: { $0.title == value }) {
                let renderer = ImageRenderer(content: QueueDragPreview(song: song).environment(model))
                renderer.scale = 2
                if let image = renderer.nsImage, let tiff = image.tiffRepresentation, let rep = NSBitmapImageRep(data: tiff) {
                    try? rep.representation(using: .png, properties: [:])?.write(to: file("dragpreview-\(value).png"))
                }
            }
        case "quit":
            try? await Task.sleep(for: .seconds(0.5))
            NSApp.terminate(nil)
        default:
            break
        }
    }

    /// One picture of a window, retried until its traffic lights are in colour (a window in the background
    /// draws its glass dimmed), with any open popover laid over it.
    private static func shot(_ name: String, window pick: () -> NSWindow?) async {
        let url = file("\(name).png")
        for attempt in 0..<4 {
            guard let window = pick() else { return }
            // Behind everything: the picture as it is, its glass and traffic lights dimmed.
            if quiet { await capture(window.windowNumber, to: url); return }
            if attempt > 0 || !(NSApp.isActive && window.isKeyWindow) {
                bringToFront()
                window.makeKeyAndOrderFront(nil)
                try? await Task.sleep(for: .seconds(0.8))
            }
            // No keyboard focus ring in the pictures.
            window.makeFirstResponder(nil)
            for popover in NSApp.windows where popover.isVisible && isPopover(popover) { popover.makeFirstResponder(nil) }
            try? await Task.sleep(for: .seconds(0.2))
            await capture(window.windowNumber, to: url)
            if looksActive(url) { break }
        }
        // An open popover is a child window of this one: screencapture -l takes it along, glass and all,
        // also where it reaches past the window's edge.
    }

    private static func sheetShot(_ name: String) async {
        guard let window = mainWindow(), let sheet = window.attachedSheet ?? window.sheets.first else { await shot(name) { mainWindow() }; return }
        let base = file("\(name)-window.png"), top = file("\(name)-sheet.png")
        await capture(window.windowNumber, to: base)
        await capture(sheet.windowNumber, to: top)
        guard let back = NSImage(contentsOf: base), let front = NSImage(contentsOf: top),
              let backRep = back.representations.first, let frontRep = front.representations.first else { return }
        // Pixels per point, from the capture of the window (shadow included, so measured on the sheet's own width).
        let scale = CGFloat(frontRep.pixelsWide) / max(1, front.size.width)
        let width = CGFloat(backRep.pixelsWide), height = CGFloat(backRep.pixelsHigh)
        guard let out = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: Int(width), pixelsHigh: Int(height), bitsPerSample: 8,
                                         samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0),
              let context = NSGraphicsContext(bitmapImageRep: out) else { return }
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = context
        back.draw(in: NSRect(x: 0, y: 0, width: width, height: height))
        // Window capture includes its shadow: line the two up by their centres across, and the sheet's top under the title.
        let frontW = CGFloat(frontRep.pixelsWide), frontH = CGFloat(frontRep.pixelsHigh)
        let x = (width - frontW) / 2
        let dy = (window.frame.maxY - sheet.frame.maxY) * scale
        let y = height - frontH - dy + (frontH - sheet.frame.height * scale) / 2 - (height - window.frame.height * scale) / 2
        front.draw(in: NSRect(x: x, y: y, width: frontW, height: frontH))
        NSGraphicsContext.restoreGraphicsState()
        try? out.representation(using: .png, properties: [:])?.write(to: file("\(name).png"))
        try? FileManager.default.removeItem(at: base)
        try? FileManager.default.removeItem(at: top)
    }

    private static func bringToFront() {
        let open = Process()
        open.executableURL = URL(fileURLWithPath: "/usr/bin/open")
        open.arguments = [Bundle.main.bundlePath]
        try? open.run()
    }

    /// True when a red traffic light shows in the top left corner.
    private static func looksActive(_ url: URL) -> Bool {
        guard let data = try? Data(contentsOf: url), let image = NSBitmapImageRep(data: data) else { return true }
        for y in stride(from: 10, to: min(160, image.pixelsHigh), by: 3) {
            for x in stride(from: 10, to: min(260, image.pixelsWide), by: 3) {
                if let c = image.colorAt(x: x, y: y)?.usingColorSpace(.sRGB),
                   c.redComponent > 0.85, c.greenComponent < 0.5, c.blueComponent < 0.5 { return true }
            }
        }
        return false
    }

    private static func file(_ name: String) -> URL { directory!.appendingPathComponent(name) }

    nonisolated private static func screencapture(_ id: Int, _ path: String) {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/sbin/screencapture")
        process.arguments = ["-x", "-o", "-l\(id)", path]
        try? process.run()
        process.waitUntilExit()
    }

    private static func capture(_ id: Int, to url: URL) async {
        let path = url.path
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            DispatchQueue.global(qos: .userInitiated).async {
                screencapture(id, path)
                done.resume()
            }
        }
    }

    /// Frames of the window, as fast as screencapture allows, each with its moment, so a clip can be
    /// put together at the real speed afterwards.
    private static func startFrames(_ id: Int, name: String, seconds: Double) {
        let folder = file("frames-\(name)")
        try? FileManager.default.removeItem(at: folder)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let slow = Motion.slow
        Thread.detachNewThread {
            let start = Date()
            var index = 0
            var log = "slow \(slow)\n"
            while Date().timeIntervalSince(start) < seconds {
                let t = Date().timeIntervalSince(start)
                screencapture(id, folder.appendingPathComponent(String(format: "%05d.png", index)).path)
                log += String(format: "%05d %.4f\n", index, t)
                index += 1
            }
            try? log.write(to: folder.appendingPathComponent("times.txt"), atomically: true, encoding: .utf8)
        }
    }

    private static func showStage() {
        let host = NSHostingView(rootView: MenuBarStage().environment(PlayerModel.shared).tint(PP.primary))
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 560, height: 640), styleMask: [.borderless], backing: .buffered, defer: false)
        window.contentView = host
        window.isReleasedWhenClosed = false
        window.center()
        window.makeKeyAndOrderFront(nil)
        stageWindow = window
    }
}

/// Scrolls a list a fixed distance on every frame of the display and notes when each frame came: a frame the main thread
/// was too busy for comes late. For `scrollperf`.
@MainActor
final class FrameProbe: NSObject {
    private var stamps: [CFTimeInterval] = []
    private var left = 0
    private var step: (() -> Void)?
    private var finished: CheckedContinuation<Void, Never>?

    /// The scroll view with the tallest content: the page's list.
    static func biggestScroll(in view: NSView?) -> NSScrollView? {
        guard let view else { return nil }
        var best: NSScrollView?
        func walk(_ v: NSView) {
            if let scroll = v as? NSScrollView, (scroll.documentView?.frame.height ?? 0) > (best?.documentView?.frame.height ?? 0) { best = scroll }
            v.subviews.forEach(walk)
        }
        walk(view)
        return best
    }

    static func run(scroll: NSScrollView, speed: Double, frames: Int) async -> String {
        let probe = FrameProbe()
        let clip = scroll.contentView
        let flipped = clip.isFlipped
        let room = (scroll.documentView?.frame.height ?? 0) - clip.bounds.height
        var moved = 0.0
        probe.step = {
            moved = min(room, moved + speed)
            let y = flipped ? moved : room - moved
            clip.scroll(to: NSPoint(x: clip.bounds.origin.x, y: y))
            scroll.reflectScrolledClipView(clip)
        }
        probe.left = frames
        let link = scroll.displayLink(target: probe, selector: #selector(tick(_:)))
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            probe.finished = done
            link.add(to: .main, forMode: .common)
        }
        link.invalidate()
        let gaps = zip(probe.stamps.dropFirst(), probe.stamps).map { ($0 - $1) * 1000 }
        let frame = gaps.sorted().first.map { max($0, 1000.0 / 125) } ?? 16.7
        let late = gaps.filter { $0 > frame * 1.5 }
        let dropped = gaps.map { max(0, Int(($0 / frame).rounded()) - 1) }.reduce(0, +)
        let worst = gaps.max() ?? 0
        return String(format: "frames=%d frame=%.1fms late=%d dropped=%d worst=%.1fms total=%.0fms ideal=%.0fms content=%.0f flipped=%@",
                      gaps.count, frame, late.count, dropped, worst, gaps.reduce(0, +), Double(gaps.count) * frame, room, flipped ? "yes" : "no")
    }

    static func clocked(scroll: NSScrollView, speed: Double, frames: Int) async -> String {
        let clip = scroll.contentView
        let flipped = clip.isFlipped
        let room = (scroll.documentView?.frame.height ?? 0) - clip.bounds.height
        var moved = 0.0
        var stamps: [CFTimeInterval] = []
        var places: [Double] = []
        let frame = 1.0 / 120
        var next = CACurrentMediaTime()
        for _ in 0..<frames {
            next += frame
            let now = CACurrentMediaTime()
            if next > now { try? await Task.sleep(for: .seconds(next - now)) } else { await Task.yield() }
            stamps.append(CACurrentMediaTime())
            places.append(moved)
            moved = min(room, moved + speed)
            clip.scroll(to: NSPoint(x: clip.bounds.origin.x, y: flipped ? moved : room - moved))
            scroll.reflectScrolledClipView(clip)
            // Lay out and commit now, as the display would ask for, so the work lands in this step.
            scroll.window?.contentView?.layoutSubtreeIfNeeded()
            CATransaction.flush()
            // A step that came late resets the beat rather than rushing to catch up.
            if CACurrentMediaTime() > next + frame { next = CACurrentMediaTime() }
        }
        let gaps = zip(stamps.dropFirst(), stamps).map { ($0 - $1) * 1000 }
        let ms = frame * 1000
        let late = gaps.filter { $0 > ms * 1.5 }
        let dropped = gaps.map { max(0, Int(($0 / ms).rounded()) - 1) }.reduce(0, +)
        let sorted = gaps.sorted()
        let p95 = sorted.isEmpty ? 0 : sorted[Int(Double(sorted.count - 1) * 0.95)]
        // Where the slowest steps were: the step before a long gap is the one that took long.
        let slowest = gaps.indices.sorted { gaps[$0] > gaps[$1] }.prefix(5).map { String(format: "%.0fms@y%.0f", gaps[$0], places[$0]) }
        return String(format: "clock frames=%d late=%d dropped=%d p95=%.1fms worst=%.1fms total=%.0fms ideal=%.0fms slowest=",
                      gaps.count, late.count, dropped, p95, sorted.last ?? 0, gaps.reduce(0, +), Double(gaps.count) * ms) + slowest.joined(separator: ",")
    }

    /// The scroll view furthest to the right: the queue's.
    static func queueScroll(in view: NSView?) -> NSScrollView? {
        guard let view else { return nil }
        var best: NSScrollView?
        func walk(_ v: NSView) {
            if let scroll = v as? NSScrollView, scroll.convert(scroll.bounds, to: nil).minX > (best.map { $0.convert($0.bounds, to: nil).minX } ?? -1) { best = scroll }
            v.subviews.forEach(walk)
        }
        walk(view)
        return best
    }

    static func queue(scroll: NSScrollView, speed: Double, frames: Int, wheel: Bool) async -> String {
        let clip = scroll.contentView
        var sideways: [String] = []
        var busy: [Double] = []
        var heights = Set<Int>()
        func rows() -> [(x: Double, y: Double)] {
            var out: [(Double, Double)] = []
            func walk(_ v: NSView) {
                if v is RightClickArea.CatcherView { let r = v.convert(v.bounds, to: scroll); out.append((r.minX, r.minY)) }
                v.subviews.forEach(walk)
            }
            if let doc = scroll.documentView { walk(doc) }
            return out
        }
        let first = Set(rows().map { ($0.x * 2).rounded() / 2 })
        let probe = FrameProbe()
        var moved = 0.0, frame = 0
        // PP_QUEUE_NEXT=<frame>: the next song starts there, as it does by itself while you scroll.
        // PP_QUEUE_SIDE=<points>: the fingers go that far sideways every frame too.
        let side = ProcessInfo.processInfo.environment["PP_QUEUE_SIDE"].flatMap(Int.init) ?? 0
        let nextAt = ProcessInfo.processInfo.environment["PP_QUEUE_NEXT"].flatMap(Int.init)
        probe.step = {
            let start = CACurrentMediaTime()
            if frame == nextAt { Playback.shared.next() }
            if wheel {
                // A trackpad's own events: a drag with a phase, then a glide.
                let half = frames / 2
                if let cg = CGEvent(scrollWheelEvent2Source: nil, units: .pixel, wheelCount: 2, wheel1: Int32(-speed), wheel2: Int32(side), wheel3: 0) {
                    cg.setIntegerValueField(.scrollWheelEventIsContinuous, value: 1)
                    let drag: Int64 = frame == 0 ? 1 : frame < half ? 2 : frame == half ? 4 : 0
                    let glide: Int64 = frame <= half ? 0 : frame == half + 1 ? 1 : frame == frames - 1 ? 3 : 2
                    if let f = CGEventField(rawValue: 99) { cg.setIntegerValueField(f, value: drag) }
                    if let f = CGEventField(rawValue: 123) { cg.setIntegerValueField(f, value: glide) }
                    if let event = NSEvent(cgEvent: cg) { scroll.scrollWheel(with: event) }
                }
            } else {
                moved += speed
                let room = max(0, (scroll.documentView?.frame.height ?? 0) - clip.bounds.height)
                clip.scroll(to: NSPoint(x: clip.bounds.origin.x, y: min(room, moved)))
                scroll.reflectScrolledClipView(clip)
            }
            scroll.window?.contentView?.layoutSubtreeIfNeeded()
            CATransaction.flush()
            busy.append((CACurrentMediaTime() - start) * 1000)
            heights.insert(Int(scroll.documentView?.frame.height ?? 0))
            let off = rows().filter { !first.contains(($0.x * 2).rounded() / 2) }
            if !off.isEmpty || abs(clip.bounds.origin.x) > 0.01 {
                sideways.append("f\(frame) clipx=\(clip.bounds.origin.x) rows=" + off.prefix(6).map { String(format: "%.1f@%.0f", $0.x, $0.y) }.joined(separator: " "))
            }
            frame += 1
        }
        // Moved from here the list has no scroll phase of its own, as it has under fingers.
        if !wheel { ListScroll.shared.queueMoving = true; ListScroll.shared.moving = true }
        defer { if !wheel { ListScroll.shared.queueMoving = false; ListScroll.shared.moving = false } }
        probe.left = frames
        if ProcessInfo.processInfo.environment["PP_PERF_CLOCK"] != nil {
            // On a timer, for a locked screen (see scrollperf): only the busy time counts then.
            while frame < frames { probe.step?(); try? await Task.sleep(for: .milliseconds(4)) }
        } else {
            let link = scroll.displayLink(target: probe, selector: #selector(tick(_:)))
            await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
                probe.finished = done
                link.add(to: .main, forMode: .common)
            }
            link.invalidate()
        }
        let gaps = zip(probe.stamps.dropFirst(), probe.stamps).map { ($0 - $1) * 1000 }
        let beat = max(gaps.min() ?? 8.3, 1000.0 / 125)
        let sorted = busy.sorted()
        return String(format: "frames=%d late=%d worst=%.0fms | busy avg=%.1fms p95=%.1fms worst=%.1fms | y=%.0f of %.0f heights=%d | first x=%@ sideways=%d\n",
                      gaps.count, gaps.filter { $0 > beat * 1.5 }.count, gaps.max() ?? 0, busy.reduce(0, +) / Double(max(1, busy.count)),
                      sorted.isEmpty ? 0 : sorted[Int(Double(sorted.count - 1) * 0.95)], sorted.last ?? 0,
                      clip.bounds.origin.y, scroll.documentView?.frame.height ?? 0, heights.count,
                      first.sorted().map { String($0) }.joined(separator: ","), sideways.count) + sideways.prefix(25).joined(separator: "\n")
    }

    private static var watching: (probe: FrameProbe, link: CADisplayLink)?

    static func startWatch(in view: NSView?) {
        guard let view else { return }
        let probe = FrameProbe()
        probe.left = .max
        let link = view.displayLink(target: probe, selector: #selector(tick(_:)))
        link.add(to: .main, forMode: .common)
        watching = (probe, link)
    }

    static func stopWatch() -> String {
        guard let (probe, link) = watching else { return "not watching" }
        link.invalidate()
        watching = nil
        let gaps = zip(probe.stamps.dropFirst(), probe.stamps).map { ($0 - $1) * 1000 }
        let frame = max(gaps.min() ?? 8.3, 1000.0 / 125)
        let late = gaps.filter { $0 > frame * 1.5 }.count
        let slowest = gaps.sorted(by: >).prefix(5).map { String(format: "%.0f", $0) }.joined(separator: ",")
        return String(format: "frames=%d late=%d worst=%.1fms slowest=%@", gaps.count, late, gaps.max() ?? 0, slowest)
    }

    @objc private func tick(_ link: CADisplayLink) {
        stamps.append(link.timestamp)
        step?()
        left -= 1
        if left <= 0, let finished {
            self.finished = nil
            step = nil
            finished.resume()
        }
    }
}

/// A drag over a window for a scripted run (`queuedrop`): what a view that takes drops asks of a real one.
private final class FakeDrag: NSObject, NSDraggingInfo {
    let draggingLocation: NSPoint
    let draggingPasteboard = NSPasteboard(name: NSPasteboard.Name("PixelPlayerDebugDrag"))
    let draggingSequenceNumber = Int.random(in: 1...1_000_000)
    private weak var window: NSWindow?

    init(text: String, at place: NSPoint, in window: NSWindow) {
        draggingLocation = place
        self.window = window
        super.init()
        draggingPasteboard.clearContents()
        draggingPasteboard.setString(text, forType: .string)
    }

    var draggingDestinationWindow: NSWindow? { window }
    var draggingSourceOperationMask: NSDragOperation { .copy }
    var draggedImageLocation: NSPoint { draggingLocation }
    var draggedImage: NSImage? { nil }
    var draggingSource: Any? { nil }
    func slideDraggedImage(to screenPoint: NSPoint) {}
    var draggingFormation: NSDraggingFormation = .default
    var animatesToDestination = false
    var numberOfValidItemsForDrop = 1
    func enumerateDraggingItems(options: NSDraggingItemEnumerationOptions, for view: NSView?, classes: [AnyClass],
                                searchOptions: [NSPasteboard.ReadingOptionKey: Any], using block: (NSDraggingItem, Int, UnsafeMutablePointer<ObjCBool>) -> Void) {}
    var springLoadingHighlight: NSSpringLoadingHighlight { .none }
    func resetSpringLoading() {}
}
