import SwiftUI
import AppKit

@main
struct PixelPlayerApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    private let model = PlayerModel.shared

    init() {
        // Text as thin as Spotify's: it draws every letter with -webkit-font-smoothing: antialiased, without the
        // thickening macOS adds (Mark, 2026-11-26: the letter looked a weight heavier). Set before anything is drawn,
        // for this app only.
        UserDefaults.standard.set(0, forKey: "AppleFontSmoothing")
        // The media keys and Control Center from the start, not only after the first press on play.
        _ = Playback.shared
    }

    var body: some Scene {
        WindowGroup(AppName.shown, id: "main") {
            RootView()
                .environment(model)
                .tint(PP.primary)
                .chordSheets()
        }
        // No toolbar band at the top: the content runs to the edge and the traffic lights sit in the sidebar.
        .windowStyle(.hiddenTitleBar)
        .commands {
            PlaybackCommands(model: model)
            ZoomCommands()
        }
        .defaultSize(width: 1280, height: 800)
        Settings {
            SettingsView()
                .environment(model)
                .tint(PP.primary)
                // Readable buttons as in the main window: white text in a grey ring, not green on green.
                .buttonStyle(PillButtonStyle(kind: .outline, height: 28))
        }
        // Not in the menu bar during scripted captures, so a run leaves nothing behind on the screen.
        MenuBarExtra(AppName.shown, systemImage: "music.note", isInserted: MenuBarSetting.shared.binding) {
            MenuBarPanel()
                .environment(model)
                .tint(PP.primary)
                .focusEffectDisabled()
        }
        .menuBarExtraStyle(.window)
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationWillFinishLaunching(_ notification: Notification) {
        if Debug.quiet { NSApp.setActivationPolicy(.accessory) }
        // Before the window shows, so it never flashes light on a Mac set to light.
        Appearance.apply(Appearance.saved)
        // Once: forget the sidebar width macOS saved from earlier versions, so the new, wider default shows.
        let defaults = UserDefaults.standard
        if defaults.integer(forKey: "layout.version") < 2 {
            for key in defaults.dictionaryRepresentation().keys where key.hasPrefix("NSSplitView Subview Frames") {
                defaults.removeObject(forKey: key)
            }
            defaults.set(2, forKey: "layout.version")
        }
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        if !Debug.quiet { NSApp.setActivationPolicy(.regular) }
        Debug.launch()
        if !Debug.quiet { NSApp.activate() }
        // The spacebar plays and pauses, as in Spotify, unless you are typing. Without this it pressed whatever button had
        // keyboard focus, such as Lyrics.
        NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
            let typing = NSApp.keyWindow?.firstResponder is NSText
            guard event.keyCode == 49, event.modifierFlags.intersection([.command, .option, .control, .shift]).isEmpty, !typing,
                  NSApp.keyWindow?.attachedSheet == nil else { return event }
            MainActor.assumeIsolated {
                let model = PlayerModel.shared
                // A sheet of its own (the welcome, song info) keeps the spacebar for its buttons.
                guard !model.showOnboarding, model.infoSong == nil else { return }
                model.setPlaying(!model.isPlaying)
            }
            return nil
        }
        // Escape closes the lyrics, as the lyrics button does (Mark, 2026-12-02), unless something on top of them takes it
        // first: a menu, the search panel, a chord card, a sheet, typing, or the full screen player (that has its own).
        NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
            let typing = NSApp.keyWindow?.firstResponder is NSText
            guard event.keyCode == 53, event.modifierFlags.intersection([.command, .option, .control, .shift]).isEmpty, !typing,
                  NSApp.keyWindow?.attachedSheet == nil else { return event }
            let closed = MainActor.assumeIsolated { () -> Bool in
                let model = PlayerModel.shared
                let chords = ChordsModel.shared
                guard model.fullPlayer, !model.fullScreen, !model.showOnboarding, model.infoSong == nil,
                      MenuPresenter.shared.main == nil, !SearchPanel.shared.isOpen,
                      chords.adding == nil, chords.history == nil, chords.openCards == 0 else { return false }
                model.setFullPlayer(false)
                return true
            }
            return closed ? nil : event
        }
        // The back and forward buttons on the side of a mouse.
        NSEvent.addLocalMonitorForEvents(matching: .otherMouseDown) { event in
            guard event.buttonNumber == 3 || event.buttonNumber == 4 else { return event }
            MainActor.assumeIsolated {
                if event.buttonNumber == 3 { PlayerModel.shared.goBack() } else { PlayerModel.shared.goForward() }
            }
            return nil
        }
        // macOS starts a fresh window with a narrow sidebar, whatever its minimum says; give it its intended width once.
        for delay in [0.2, 0.8] {
            DispatchQueue.main.asyncAfter(deadline: .now() + delay) { Self.widenSidebar() }
        }
        // New versions from GitHub: at launch, when the app comes to the front, and every hour. The Dev build never looks.
        Updater.shared.checkIfDue()
        Updater.shared.startPeriodicChecks()
    }

    nonisolated(unsafe) static var lastScan = Date.now

    static func widenSidebar() {
        func split(in view: NSView?) -> NSSplitView? {
            guard let view else { return nil }
            if let found = view as? NSSplitView { return found }
            for child in view.subviews { if let found = split(in: child) { return found } }
            return nil
        }
        for window in NSApp.windows where window.isVisible && window.frame.width > 800 {
            // Nothing focused at the start, so the search field does not open with a blue ring around it.
            window.makeFirstResponder(nil)
            guard let split = split(in: window.contentView), let sidebar = split.arrangedSubviews.first,
                  sidebar.frame.width < 260 else { continue }
            split.setPosition(280, ofDividerAt: 0)
        }
    }

    func applicationDidBecomeActive(_ notification: Notification) {
        Updater.shared.checkIfDue()
        // New songs in the music folder: looked for when the app comes to the front, at most every five minutes.
        // Unchanged files come from the cache, so this is quick.
        Task { @MainActor in await Library.shared.checkNewDay() }
        let watch = UserDefaults.standard.object(forKey: "music.watch") as? Bool ?? true
        if watch, !Debug.active, Date.now.timeIntervalSince(Self.lastScan) > 300 {
            Self.lastScan = .now
            Task { @MainActor in await Library.shared.scanLocal() }
        }
    }
}

/// The Controls menu, with the shortcuts of Spotify on the Mac, so hands that know Spotify feel at home.
struct PlaybackCommands: Commands {
    let model: PlayerModel

    // Fixed titles on purpose: a title that reads the player's state makes SwiftUI rebuild the whole app on every
    // change, which with a long library froze the window.
    var body: some Commands {
        CommandMenu("Controls") {
            Button("Play or Pause") { model.setPlaying(!model.isPlaying) }
            Button("Next") { Playback.shared.next() }
                .keyboardShortcut(.rightArrow, modifiers: .command)
            Button("Previous") { Playback.shared.previous() }
                .keyboardShortcut(.leftArrow, modifiers: .command)
            Divider()
            Button("Seek Forward") { model.seek(to: min(model.duration, model.position + 5)) }
                .keyboardShortcut(.rightArrow, modifiers: [.command, .shift])
            Button("Seek Backward") { model.seek(to: max(0, model.position - 5)) }
                .keyboardShortcut(.leftArrow, modifiers: [.command, .shift])
            Divider()
            Button("Volume Up") { model.groupVolume = min(100, model.groupVolume + 10) }
                .keyboardShortcut(.upArrow, modifiers: .command)
            Button("Volume Down") { model.groupVolume = max(0, model.groupVolume - 10) }
                .keyboardShortcut(.downArrow, modifiers: .command)
            Divider()
            Button("Shuffle On or Off") { model.pressShuffle() }
                .keyboardShortcut("s", modifiers: .command)
            Button("Repeat") { model.cycleRepeat() }
                .keyboardShortcut("r", modifiers: .command)
            Button("Like or Unlike") { if !model.current.id.isEmpty { model.liked.toggle() } }
                .keyboardShortcut("b", modifiers: [.option, .shift])
            Divider()
            Button("Search") { model.go(.search); model.searchRequest += 1 }
                .keyboardShortcut("l", modifiers: .command)
            Button("Queue") { withAnimation(Motion.panel) { model.showQueue.toggle() } }
                .keyboardShortcut("q", modifiers: [.option, .shift])
            Button("Connect to a Device") { withAnimation(Motion.panel) { model.showDevices.toggle() } }
                .keyboardShortcut("d", modifiers: [.option, .shift])
            // Spotify's Now playing view (⌥⇧J): here the cover with the lyrics beside it.
            Button("Now Playing") { model.setFullScreen(!model.fullScreen, window: false) }
                .keyboardShortcut("j", modifiers: [.option, .shift])
            Button("Lyrics") { model.setFullPlayer(!model.fullPlayer) }
        }
        // ⌘N makes a playlist, as in Spotify.
        CommandGroup(replacing: .newItem) {
            Button("New Playlist") { CreateButton.askForName() }
                .keyboardShortcut("n", modifiers: .command)
            Divider()
            // Chord sheets from Ultimate Guitar exports or ChordPro files, a folder or files at a time.
            Button("Import Chords\u{2026}") { ChordsModel.shared.askToImport() }
        }
        // ⌘F searches in the list on the page.
        CommandGroup(after: .textEditing) {
            Button("Find in List") { model.findRequest += 1 }
                .keyboardShortcut("f", modifiers: .command)
        }
        // Back and forward through the pages, with Spotify's shortcuts on the Mac.
        CommandMenu("Go") {
            Button("Back") { model.goBack() }
                .keyboardShortcut("[", modifiers: .command)
            Button("Forward") { model.goForward() }
                .keyboardShortcut("]", modifiers: .command)
            Divider()
            Button("Home") { model.go(.home) }
                .keyboardShortcut("h", modifiers: [.option, .shift])
            Button("Liked Songs") { model.go(.liked) }
                .keyboardShortcut("s", modifiers: [.option, .shift])
            Button("Your Library") { withAnimation(Motion.panel) { model.libraryCollapsed.toggle() } }
                .keyboardShortcut("l", modifiers: [.option, .shift])
        }
    }
}

/// Spotify's other keys for back and forward (⌥← and ⌘⌥←, ⌥→ and ⌘⌥→), next to ⌘[ and ⌘] in the Go menu. A menu item
/// takes one key, so these go through a key watcher; while typing in a field the keys stay the field's.
@MainActor
enum NavigationKeys {
    private static var monitor: Any?

    static func install() {
        guard monitor == nil else { return }
        monitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
            let used = MainActor.assumeIsolated { NavigationKeys.handle(event) }
            return used ? nil : event
        }
    }

    private static func handle(_ event: NSEvent) -> Bool {
        let mods = event.modifierFlags.intersection([.command, .option, .shift, .control])
        guard mods == [.option] || mods == [.command, .option] else { return false }
        if let editor = NSApp.keyWindow?.firstResponder as? NSTextView, editor.isFieldEditor { return false }
        switch event.keyCode {
        case 123: PlayerModel.shared.goBack(); return true
        case 124: PlayerModel.shared.goForward(); return true
        default: return false
        }
    }
}

/// Whether the player shows in the menu bar. An observable value, not an @AppStorage on the app: the menu bar item writes
/// its binding back whenever it is set up, and a write to @AppStorage, even of the same value, rebuilt the whole app,
/// which set the item up again: a loop that kept the processor busy.
@MainActor @Observable
final class MenuBarSetting {
    static let shared = MenuBarSetting()
    private(set) var show = UserDefaults.standard.object(forKey: "menubar.show") as? Bool ?? true

    func set(_ value: Bool) {
        guard value != show else { return }
        show = value
        UserDefaults.standard.set(value, forKey: "menubar.show")
    }

    var binding: Binding<Bool> {
        Binding(get: { !Debug.active && self.show }, set: { value in
            // Only a real change from the listener counts; the item's own write-back of the same value is ignored.
            guard !Debug.active else { return }
            self.set(value)
        })
    }
}
