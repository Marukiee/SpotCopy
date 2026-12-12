import ServiceManagement
import UniformTypeIdentifiers
import SwiftUI
import PixelPlayerKit

/// The Settings window of a Mac app: tabs in the toolbar and grouped forms with the system's own rows.
struct SettingsView: View {
    @Environment(PlayerModel.self) private var model

    var body: some View {
        @Bindable var model = model
        TabView(selection: $model.settingsTab) {
            Tab("General", systemImage: "gearshape", value: SettingsTab.general) { GeneralPane() }
            Tab("Sources", systemImage: "music.note.house", value: SettingsTab.sources) { SourcesPane() }
            Tab("Playback", systemImage: "play.circle", value: SettingsTab.playback) { PlaybackPane() }
            Tab("Chords", systemImage: "guitars", value: SettingsTab.chords) { ChordsPane() }
            Tab("Appearance", systemImage: "paintpalette", value: SettingsTab.appearance) { AppearancePane() }
            Tab("Developer", systemImage: "chevron.left.forwardslash.chevron.right", value: SettingsTab.developer) { DeveloperPane() }
        }
        .frame(width: 520)
    }
}

private struct GeneralPane: View {
    @LocalState private var launchAtLogin = SMAppService.mainApp.status == .enabled
    private var menuBar: Binding<Bool> { Binding(get: { MenuBarSetting.shared.show }, set: { MenuBarSetting.shared.set($0) }) }
    @LocalState private var updater = Updater.shared
    @AppStorage("lyrics.hideSidebar") private var hideSidebarForLyrics = true

    var body: some View {
        Form {
            Section {
                Toggle("Open at login", isOn: $launchAtLogin)
                    .onChange(of: launchAtLogin) {
                        if launchAtLogin { try? SMAppService.mainApp.register() } else { try? SMAppService.mainApp.unregister() }
                        launchAtLogin = SMAppService.mainApp.status == .enabled
                    }
                    // Only the installed app opens at login, not a development build.
                    .disabled(Updater.isDevelopmentBuild)
                Toggle("Player in the menu bar", isOn: menuBar)
                Toggle("Hide the sidebar while lyrics show", isOn: $hideSidebarForLyrics)
            }
            Section("Privacy") {
                Toggle(isOn: Binding(get: { PrivateSession.shared.on }, set: { _ in PrivateSession.toggle() })) {
                    Text("Private session")
                    Text("Temporarily hides your listening activity everywhere, and ends after 6 hours.")
                }
            }
            Section("Updates") {
                Toggle("Check for updates automatically", isOn: $updater.autoCheck)
                    .disabled(Updater.isDevelopmentBuild)
                LabeledContent("Version") {
                    HStack(spacing: 8) {
                        Text(Updater.isDevelopmentBuild ? "\(updater.currentVersion), development build" : updaterStatus)
                            .foregroundStyle(.secondary)
                        Button("Check Now") { Task { await updater.check(manual: true) } }
                            .disabled(Updater.isDevelopmentBuild || updater.state == .checking)
                    }
                }
            }
        }
        .formStyle(.grouped)
        .frame(height: 390)
    }

    private var updaterStatus: String {
        switch updater.state {
        case .checking: "\(updater.currentVersion), checking…"
        case .upToDate: "\(updater.currentVersion), up to date"
        case .available(let release): "\(release.version) is ready, see the top of the window"
        case .failed(let message): "\(updater.currentVersion). \(message)"
        default: updater.currentVersion
        }
    }
}

private struct SourcesPane: View {
    @Environment(PlayerModel.self) private var model
    @AppStorage("music.watch") private var watch = true
    @LocalState private var server = ""
    @LocalState private var user = ""
    @LocalState private var password = ""
    @LocalState private var folder = MusicFolder.path
    @LocalState private var sonos = UserDefaults.standard.object(forKey: "sonos.search") as? Bool ?? true
    @LocalState private var sonosHosts = UserDefaults.standard.string(forKey: "sonos.hosts") ?? ""
    @LocalState private var sonosHome = UserDefaults.standard.string(forKey: "sonos.home") ?? ""
    @LocalState private var sonosCover = UserDefaults.standard.string(forKey: "sonos.cover") ?? ""
    @LocalState private var remoteHosts = UserDefaults.standard.string(forKey: "remote.hosts") ?? ""
    @LocalState private var away = ""
    @LocalState private var awayProblem = ""
    @FocusState private var passwordFocused: Bool
    @FocusState private var awayFocused: Bool
    @AppStorage("favorites.stars") private var likesAsStars = true

    private var library: Library { Library.shared }

    var body: some View {
        Form {
            Section {
                LabeledContent("Folder") {
                    HStack {
                        Text(folder.map { ($0 as NSString).abbreviatingWithTildeInPath } ?? "None").foregroundStyle(.secondary)
                        Button("Choose…") {
                            if let chosen = MusicFolder.choose() {
                                folder = chosen
                                Task { await library.scanLocal() }
                            }
                        }
                    }
                }
                Toggle("Add new songs automatically", isOn: $watch)
            } header: {
                Text("Music on this Mac")
            } footer: {
                Text("A song that is both here and on the server always plays from this Mac.").foregroundStyle(.secondary)
            }
            Section {
                // A paired phone's login, while this Mac has none: Use fills the fields, the password is typed here.
                if let offer = PhoneWatch.shared.serverOffer, server.isEmpty, user.isEmpty {
                    LabeledContent(offer.phone) {
                        HStack(spacing: 8) {
                            Text(offer.hint.url).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
                            Button("Use") { use(offer.hint) }
                        }
                    }
                }
                TextField("Server", text: $server, prompt: Text("http://server:4533"))
                TextField("User", text: $user)
                SecureField("Password", text: $password, prompt: Text(ServerSettings(server: server, user: user).savedAuth != nil ? "Saved" : ""))
                    .focused($passwordFocused)
                // Saved on Return or when the field is left, not on every key: each change asks both addresses.
                TextField("Tailscale address", text: $away, prompt: Text("100.101.102.103"))
                    .focused($awayFocused)
                    .onSubmit { saveAway() }
                    .onChange(of: awayFocused) { if !awayFocused { saveAway() } }
                if !awayProblem.isEmpty {
                    Text(awayProblem).foregroundStyle(.red)
                }
                LabeledContent("Status") {
                    HStack(spacing: 8) {
                        statusText
                        Button(library.client == nil ? "Connect" : "Reconnect") {
                            Task {
                                await library.connect(ServerSettings(server: server, user: user), password: password)
                                // Connecting may fill the Sonos addresses (the cover from an https login, the home server
                                // kept when the login moves to https).
                                sonosHome = UserDefaults.standard.string(forKey: "sonos.home") ?? ""
                                sonosCover = UserDefaults.standard.string(forKey: "sonos.cover") ?? ""
                            }
                        }
                        .disabled(server.isEmpty || user.isEmpty || (password.isEmpty && ServerSettings(server: server, user: user).savedAuth == nil) || library.isSample)
                    }
                }
                SaveMixesToggle()
                Toggle(isOn: $likesAsStars) {
                    Text("Likes as stars")
                    Text("Your likes are stars on the server, and its stars show in Liked Songs.")
                }
                .onChange(of: likesAsStars) { if likesAsStars { Task { await FavoritesSync.shared.sync() } } }
                .disabled(library.client == nil && !library.isSample)
            } header: {
                Text("Navidrome")
            } footer: {
                Text("\(Text.path("Navidrome", "Settings", "Users")). Only a login token is kept, not the password itself. Tailscale address: used when the server's own address can't be reached, such as away from home.")
                    .foregroundStyle(.secondary)
            }
            SpotifySettings()
            Section {
                TextField("Over the network", text: $remoteHosts, prompt: Text("192.168.1.20:47123 Pixel"))
                    .onChange(of: remoteHosts) { UserDefaults.standard.set(remoteHosts, forKey: "remote.hosts") }
            } header: {
                Text("Phones")
            } footer: {
                Text("Pair the phone with this Mac, then on the phone: \(Text.path("PixelPlayer", "Settings", "Remote player", "Use this phone as remote player")). It shows up in Connect.")
                    .foregroundStyle(.secondary)
            }
            Section {
                Toggle("Find speakers on this network", isOn: $sonos)
                    .onChange(of: sonos) { UserDefaults.standard.set(sonos, forKey: "sonos.search"); SonosOutput.shared.settingsChanged() }
                TextField("Speakers", text: $sonosHosts, prompt: Text("192.168.1.30"))
                    .onChange(of: sonosHosts) { UserDefaults.standard.set(sonosHosts, forKey: "sonos.hosts"); SonosOutput.shared.settingsChanged() }
                TextField("Home address", text: $sonosHome, prompt: Text("http://192.168.1.10:4533"))
                    .onChange(of: sonosHome) { UserDefaults.standard.set(sonosHome, forKey: "sonos.home"); SonosOutput.shared.addressesChanged() }
                // The Sonos app only shows covers it can fetch over https (Mark, 2026-12-10: no covers at all over http).
                TextField("Cover address", text: $sonosCover, prompt: Text("https://music.example.com"))
                    .onChange(of: sonosCover) { UserDefaults.standard.set(sonosCover, forKey: "sonos.cover"); SonosOutput.shared.addressesChanged() }
                LabeledContent("Found", value: SonosOutput.shared.rooms.isEmpty ? "None yet" : "\(SonosOutput.shared.rooms.count) rooms")
            } header: {
                Text("Sonos")
            } footer: {
                Text("Speakers: addresses of speakers the search misses. Home address: how the speakers reach Navidrome, when this Mac uses another address (such as Tailscale). Cover address: an https address of Navidrome, as the Sonos app only shows covers over https. Songs above 48 kHz play as FLAC 48 kHz: Navidrome converts them.")
                    .foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .frame(height: 640)
        .onAppear {
            if library.isSample {
                server = "http://music.local:4533"; user = "listener"; password = "secret"
            } else if let saved = ServerSettings.saved {
                // The password is not kept, so the field stays empty; Reconnect uses the saved token.
                server = saved.server; user = saved.user; password = ""
            } else if Debug.active, let client = library.client {
                // A scripted run against a fake server shows the login it was given.
                server = client.config.server.absoluteString; user = client.config.user
            }
            away = Self.shown(library.away)
            if ServerSettings.saved == nil, !library.isSample { PhoneWatch.shared.askServer(true) }
        }
        .onDisappear {
            PhoneWatch.shared.askServer(false)
            saveAway()
        }
    }

    /// The second address as it is typed: without the http:// the app adds.
    private static func shown(_ address: String) -> String {
        address.hasPrefix("http://") ? String(address.dropFirst("http://".count)) : address
    }

    private func saveAway() {
        guard !library.isSample, Self.shown(library.away) != away else { awayProblem = ""; return }
        awayProblem = library.changeAway(away) ?? ""
        if awayProblem.isEmpty { away = Self.shown(library.away) }
    }

    /// Takes a phone's login into the fields, and its Sonos addresses where none were typed (kept at once, as typed ones
    /// are). The login itself is kept only once Connect works with the password typed here.
    private func use(_ hint: RemoteServerHint) {
        server = hint.url
        user = hint.user
        if sonosHome.isEmpty, let home = hint.home { sonosHome = home }
        if sonosCover.isEmpty, let cover = hint.cover { sonosCover = cover }
        passwordFocused = true
    }

    @ViewBuilder
    private var statusText: some View {
        switch library.status {
        case .sample: Text("Connected · 1,284 songs").foregroundStyle(.secondary)
        case .notConnected: Text("Not connected").foregroundStyle(.secondary)
        case .loading(let what): HStack(spacing: 6) { ProgressView().controlSize(.small); Text(what).foregroundStyle(.secondary) }
        case .ready:
            Text(library.client == nil ? "\(library.songs.count.formatted()) songs on this Mac"
                 // Over Tailscale shorter, so it still fits beside Reconnect.
                 : library.viaAway ? "Connected over Tailscale · \(library.serverSongCount.formatted()) songs"
                 : "Connected · \(library.serverSongCount.formatted()) songs on the server")
                .foregroundStyle(.secondary)
        case .failed(let message): Text(message).foregroundStyle(.red).lineLimit(2)
        }
    }
}

/// Your Mix as a playlist on Navidrome, so every app shows the same one. Without an account grey, and only a click on it
/// says why: no lasting warning.
private struct SaveMixesToggle: View {
    @LocalState private var why = false
    private var library: Library { .shared }
    private var hasAccount: Bool { library.client != nil || library.isSample }
    private var on: Binding<Bool> {
        Binding(get: { hasAccount && library.saveMixes }, set: { library.answerMixQuestion(save: $0) })
    }

    var body: some View {
        Toggle(isOn: on) {
            Text("Save mixes to Navidrome")
            Text("Your Mix becomes a playlist on your server, so every app shows the same one.")
        }
        .disabled(!hasAccount)
        .overlay {
            // A greyed switch takes no clicks, so a clear layer over it takes them and tells why.
            if !hasAccount {
                Color.clear.contentShape(Rectangle()).onTapGesture { why = true }
            }
        }
        .popover(isPresented: $why, arrowEdge: .trailing) {
            Text("Connect to Navidrome first. Your mixes are saved to your account there.")
                .padding(12)
                .frame(width: 240)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// For finding out what happened and trying again: the welcome, the mixes, the server's list on disk, the Sonos log.
private struct DeveloperPane: View {
    @LocalState private var remaking = false
    @LocalState private var cacheGone = false
    private var library: Library { .shared }

    var body: some View {
        Form {
            Section {
                LabeledContent("Welcome") {
                    Button("Show Again") {
                        PlayerModel.shared.onboardingStep = 0
                        PlayerModel.shared.onboardingOnlyMixes = false
                        PlayerModel.shared.showOnboarding = true
                    }
                }
            }
            Section {
                LabeledContent("Your Mix") {
                    HStack(spacing: 8) {
                        if remaking { ProgressView().controlSize(.small) }
                        Button("Make Again") {
                            remaking = true
                            Task {
                                await library.remakeMixes()
                                remaking = false
                            }
                        }
                        .disabled(remaking || library.isSample)
                    }
                }
                LabeledContent("Last sync") {
                    if let last = library.lastMixSync {
                        VStack(alignment: .trailing, spacing: 2) {
                            Text(last.date.formatted(date: .abbreviated, time: .shortened))
                            Text(last.text).foregroundStyle(last.failed ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
                                .multilineTextAlignment(.trailing)
                        }
                    } else {
                        Text("Not yet").foregroundStyle(.secondary)
                    }
                }
            } header: {
                Text("Mixes")
            } footer: {
                Text(library.saveMixes ? "Make Again also writes Your Mix of today over the one on Navidrome."
                     : "Saving mixes to Navidrome is off, so Make Again only changes Your Mix on this Mac.")
                    .foregroundStyle(.secondary)
            }
            Section {
                LabeledContent("Server cache") {
                    HStack(spacing: 8) {
                        Text(cacheGone || !library.serverCacheExists ? "Empty" : "server-library.json").foregroundStyle(.secondary)
                        Button("Clear") {
                            library.clearServerCache()
                            cacheGone = true
                        }
                        .disabled(cacheGone || !library.serverCacheExists)
                    }
                }
                LabeledContent("Sonos log") {
                    Button("Open") { NSWorkspace.shared.open(SonosLog.fileURL) }
                        .disabled(!FileManager.default.fileExists(atPath: SonosLog.fileURL.path))
                }
            } footer: {
                Text("The server cache is read at launch, before Navidrome answers. Cleared, the next launch loads everything from Navidrome again.")
                    .foregroundStyle(.secondary)
            }
            Section {
                LabeledContent("Version", value: Updater.shared.currentVersion)
                LabeledContent("Build", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?")
            }
        }
        .formStyle(.grouped)
        .frame(height: 500)
    }
}

private struct PlaybackPane: View {
    @Environment(PlayerModel.self) private var model
    @LocalState private var crossfade = false
    @LocalState private var seconds = 4.0
    @LocalState private var normalize = false
    @LocalState private var preset = "Off"
    @AppStorage("lyrics.online") private var lookOnline = true

    var body: some View {
        @Bindable var model = model
        Form {
            // As Spotify's Listening controls: Autoplay first, the same name and line.
            Section("Listening controls") {
                Toggle(isOn: $model.autoplay) {
                    Text("Autoplay")
                    Text("Similar songs will play when what you\u{2019}re listening to ends.")
                }
                // As SpotCopy on Android: Fewer repeats first, Spotify's default.
                Picker(selection: $model.shuffleStyle) {
                    Text("Fewer repeats").tag(PlayerModel.ShuffleStyle.fewerRepeats)
                    Text("Standard").tag(PlayerModel.ShuffleStyle.standard)
                } label: {
                    Text("Shuffle style")
                    Text(model.shuffleStyle == .fewerRepeats
                         ? "Remembers recent plays, so songs you just heard are less likely to repeat soon."
                         : "Every song has an equal chance, even if you hear some more often than others.")
                }
                // Grey until they work, so nothing here pretends to do something.
                Group {
                    Toggle("Crossfade", isOn: $crossfade)
                    LabeledContent("Length") {
                        HStack {
                            Slider(value: $seconds, in: 1...12, step: 1).frame(width: 180)
                            Text("\(Int(seconds)) s").monospacedDigit().frame(width: 32, alignment: .trailing)
                        }
                    }
                    Toggle("Normalise volume", isOn: $normalize)
                }
                .disabled(true)
            }
            Section("Lyrics") {
                Toggle(isOn: $lookOnline) {
                    Text("Look up lyrics online")
                    Text("Asks LRCLIB for lyrics that aren\u{2019}t in the file or on your server. Sends the song\u{2019}s title and artist.")
                }
                .onChange(of: lookOnline) { LyricsLoader.forget() }
            }
            Section {
                Picker("Preset", selection: $preset) {
                    ForEach(["Off", "Acoustic", "Bass Booster", "Electronic", "Spoken Word"], id: \.self) { Text($0) }
                }
            } header: {
                Text("Equalizer")
            } footer: {
                Text("Crossfade, normalising and the equalizer come in a later version.").foregroundStyle(.secondary)
            }
            .disabled(true)
        }
        .formStyle(.grouped)
        .frame(height: 500)
    }
}

/// Chords over the lyrics: where the chord files are kept, importing a folder of them, and their colour.
private struct ChordsPane: View {
    private var allGreen: Binding<Bool> { Binding(get: { ChordsModel.shared.allGreen }, set: { ChordsModel.shared.allGreen = $0 }) }

    var body: some View {
        let chords = ChordsModel.shared
        Form {
            Section {
                LabeledContent("Chords folder") {
                    HStack(spacing: 8) {
                        Text(chords.chosenFolder.map { ($0.path as NSString).abbreviatingWithTildeInPath } ?? "In the app")
                            .foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
                        Button("Choose\u{2026}") { chords.askForFolder() }
                    }
                }
                if chords.chosenFolder != nil {
                    LabeledContent("") { Button("Use the app\u{2019}s own folder") { chords.choose(folder: nil) } }
                }
                LabeledContent("In the folder", value: chords.entries.count == 1 ? "1 song" : "\(chords.entries.count) songs")
            } footer: {
                Text("One ChordPro file per song. A folder that Syncthing shares with your phone gives SpotCopy there the same chords.")
                    .foregroundStyle(.secondary)
            }
            Section {
                LabeledContent("Ultimate Guitar or ChordPro files") { Button("Import\u{2026}") { chords.askToImport() } }
            } footer: {
                Text("Choose files or a folder: text copied from Ultimate Guitar, ChordPro, or JSON from an export. Each goes with the song of the same title and artist.")
                    .foregroundStyle(.secondary)
            }
            Section {
                Toggle("All chords green", isOn: allGreen)
            } footer: {
                Text("Off, the chords have the colour of the words, and the line playing now has them green.").foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .frame(height: 420)
    }
}

private struct AppearancePane: View {
    @AppStorage("appearance.mode") private var theme = "Dark"
    @LocalState private var accent = "Green"
    @LocalState private var fromCover = false

    var body: some View {
        Form {
            Section {
                // Dark, as Spotify, also by day; light only when chosen here (Mark, 2026-11-26).
                Picker("Mode", selection: $theme) {
                    ForEach(["Dark", "Light"], id: \.self) { Text($0) }
                }
                .pickerStyle(.segmented)
                .onChange(of: theme) { Appearance.apply(theme) }
            }
            FontSection()
            Section {
                Picker("Accent colour", selection: $accent) {
                    ForEach(["Green", "Blue", "Purple", "Pink"], id: \.self) { Text($0) }
                }
                Toggle("Colour from the cover in Now Playing", isOn: $fromCover)
            } footer: {
                Text("Other accent colours come in a later version.").foregroundStyle(.secondary)
            }
            .disabled(true)
        }
        .formStyle(.grouped)
        .frame(height: 300)
    }
}

/// Spotify's own letter, Mix, can't come with the app: it is imported here, as it downloads (a zip, the folder a browser
/// unpacks it to, or font files), with the button or by dropping it on the row. Without it: Figtree and the system's font.
private struct FontSection: View {
    @LocalState private var store = FontStore.shared
    @LocalState private var targeted = false

    var body: some View {
        Section {
            LabeledContent("Font") {
                HStack(spacing: 8) {
                    if store.importing {
                        ProgressView().controlSize(.small)
                    } else {
                        Text(store.name.map { "\($0), \(store.styleCount) styles" } ?? "Default").foregroundStyle(.secondary)
                    }
                    if store.available {
                        Button("Use Default") { store.useDefault() }
                    }
                    Button("Import Font…") { store.choose() }
                        .disabled(store.importing)
                }
            }
            .padding(.vertical, 2)
            .background(RoundedRectangle(cornerRadius: 6, style: .continuous).fill(Color.accentColor.opacity(targeted ? 0.15 : 0)).padding(-4))
            .dropDestination(for: URL.self) { urls, _ in
                store.importFonts(from: urls)
                return !urls.isEmpty
            } isTargeted: { targeted = $0 }
        } footer: {
            HStack(spacing: 6) {
                if let problem = store.problem {
                    Text(problem + ".").foregroundStyle(.secondary)
                }
                Link("Get the Font", destination: FontStore.source)
            }
        }
    }

}

/// Dark for the whole app, as Spotify, whatever the Mac is set to and also by day; light only when chosen in Settings.
@MainActor
enum Appearance {
    static func apply(_ mode: String) {
        // A scripted run sets its own appearance.
        guard !Debug.active else { return }
        NSApp.appearance = NSAppearance(named: mode == "Light" ? .aqua : .darkAqua)
    }

    /// The saved choice, with the old "System" (from before dark was the rule) read as dark.
    static var saved: String {
        let defaults = UserDefaults.standard
        if defaults.string(forKey: "appearance.mode") == "System" { defaults.set("Dark", forKey: "appearance.mode") }
        return defaults.string(forKey: "appearance.mode") ?? "Dark"
    }
}
