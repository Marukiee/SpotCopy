import AppKit
import CoreServices
import PixelPlayerKit
import SwiftUI

/// Whether macOS lets SpotCopy work the Spotify app (Automation), the last step of Set up Spotify.
@MainActor @Observable
final class SpotifyAppAccess {
    static let shared = SpotifyAppAccess()

    enum State: Equatable { case unknown, notInstalled, asking, allowed, denied }

    private(set) var state: State = .unknown
    /// Set up Spotify is open (from Settings, or the switch before it is set up).
    var setupOpen = false

    private var installed: Bool { NSWorkspace.shared.urlForApplication(withBundleIdentifier: SpotifyAppScript.bundleID) != nil }
    private var running: Bool {
        NSRunningApplication.runningApplications(withBundleIdentifier: SpotifyAppScript.bundleID).contains { $0.isFinishedLaunching }
    }

    /// Looks without asking: macOS only answers while the Spotify app runs, so a yes from before is remembered.
    func check() {
        if let fake = ProcessInfo.processInfo.environment["PP_SPOTIFY_APP"], Debug.active {
            state = fake == "allowed" ? .allowed : fake == "denied" ? .denied : .unknown
            return
        }
        guard installed else { state = .notInstalled; return }
        if UserDefaults.standard.bool(forKey: "spotify.appAllowed") { state = .allowed }
        guard running else { return }
        Task.detached {
            let status = Self.permission(ask: false)
            await MainActor.run { SpotifyAppAccess.shared.take(status) }
        }
    }

    /// Asks macOS (its own question, the first time): the Spotify app opens hidden first when it isn't running.
    func connect() {
        guard installed else { state = .notInstalled; return }
        state = .asking
        let ask = {
            Task.detached {
                let status = Self.permission(ask: true)
                await MainActor.run { SpotifyAppAccess.shared.take(status, asked: true) }
            }
        }
        if running { ask(); return }
        guard let url = NSWorkspace.shared.urlForApplication(withBundleIdentifier: SpotifyAppScript.bundleID) else { return }
        let configuration = NSWorkspace.OpenConfiguration()
        configuration.activates = false
        configuration.hides = true
        NSWorkspace.shared.openApplication(at: url, configuration: configuration) { _, _ in
            Task { @MainActor in
                for _ in 0..<20 where !SpotifyAppAccess.shared.running { try? await Task.sleep(for: .milliseconds(250)) }
                try? await Task.sleep(for: .seconds(1))
                ask()
            }
        }
    }

    private func take(_ status: OSStatus, asked: Bool = false) {
        switch status {
        case noErr:
            state = .allowed
            UserDefaults.standard.set(true, forKey: "spotify.appAllowed")
        case OSStatus(errAEEventNotPermitted):
            state = .denied
            UserDefaults.standard.set(false, forKey: "spotify.appAllowed")
        default:
            // Not asked yet, or Spotify didn't answer: as it was, unless a question was just asked.
            if asked || state == .asking { state = .unknown }
        }
    }

    nonisolated private static func permission(ask: Bool) -> OSStatus {
        let target = NSAppleEventDescriptor(bundleIdentifier: SpotifyAppScript.bundleID)
        guard let desc = target.aeDesc else { return OSStatus(procNotFound) }
        return AEDeterminePermissionToAutomateTarget(desc, typeWildCard, typeWildCard, ask)
    }

    static let automationSettings = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Automation")!
    static let download = URL(string: "https://www.spotify.com/download/mac/")!
}

/// Set up Spotify (Mark, 2026-12-02: "ik zie niet wat ik waar moet invullen"), as on the phone: a short line and five
/// numbered steps in the order they are done, each with a green check once it is. A step that waits for the one before
/// is faint. On the Mac the values go in with the Mac's own buttons and fields.
struct SpotifySetupView: View {
    let onClose: () -> Void
    @State private var clientID = SpotifyAccount.shared.clientID
    @State private var copied = false
    private var spotify: SpotifyAccount { .shared }
    private var access: SpotifyAppAccess { .shared }

    private var hasClientID: Bool { !spotify.clientID.isEmpty }
    private var builtIn: Bool { !SpotifyAccount.builtInClientID.isEmpty }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Set up Spotify").font(.title2.bold())
                        Text("Spotify songs play in SpotCopy through the Spotify app on this Mac. Set it up once, in this order.")
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    step(1, "Open your app on the Spotify dashboard", done: hasClientID) {
                        Text("The app you made for PixelPlayer or your phone works too. No app yet? Create one there.")
                            .foregroundStyle(.secondary)
                        Text.path("developer.spotify.com", "Dashboard")
                        Button("Open Dashboard") { NSWorkspace.shared.open(URL(string: "https://developer.spotify.com/dashboard")!) }
                    }
                    step(2, "Check the redirect address and save", done: hasClientID) {
                        Text.path("Your app", "Settings", "Edit")
                        value("Redirect URIs", SpotifyWeb.redirectURI)
                        Text("Already there when PixelPlayer on your phone uses this app. Tick Web API, then click Save at the bottom.")
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    step(3, "Paste the Client ID", done: hasClientID) {
                        if builtIn {
                            Text("Built into this version of SpotCopy.").foregroundStyle(.secondary)
                        } else {
                            Text.path("Your app", "Settings", "Basic Information", "Client ID")
                            HStack(spacing: 8) {
                                TextField("Client ID", text: $clientID)
                                    .textFieldStyle(.roundedBorder)
                                    .frame(maxWidth: 300)
                                    .onChange(of: clientID) { spotify.clientID = clientID.trimmingCharacters(in: .whitespacesAndNewlines) }
                                Button("Paste") {
                                    if let text = NSPasteboard.general.string(forType: .string) { clientID = text.trimmingCharacters(in: .whitespacesAndNewlines) }
                                }
                            }
                        }
                    }
                    step(4, "Log in with Spotify", done: spotify.loggedIn, waiting: !hasClientID) {
                        if spotify.loggedIn {
                            Text(spotify.displayName.map { "Logged in as \($0)." } ?? "Logged in.").foregroundStyle(.secondary)
                            Button("Log Out") { spotify.logOut() }
                        } else {
                            Text("Opens Spotify's login page. Click Agree there.").foregroundStyle(.secondary)
                            HStack(spacing: 10) {
                                Button("Log In") { spotify.logIn() }
                                    .buttonStyle(.borderedProminent)
                                    .tint(PP.primary)
                                    .disabled(!hasClientID || spotify.loggingIn)
                                if spotify.loggingIn { ProgressView().controlSize(.small) }
                            }
                            if let problem = spotify.problem {
                                Text(problem).foregroundStyle(.red).fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                    step(5, "Connect the Spotify app", done: access.state == .allowed, waiting: !spotify.loggedIn) {
                        appStep
                    }
                }
                .padding(24)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            Divider()
            HStack {
                Spacer()
                Button("Done", action: onClose).keyboardShortcut(.defaultAction)
            }
            .padding(16)
        }
        .frame(width: 560, height: 640)
        // The same as Edit chords: SpotCopy's own dark sheet.
        .background(PP.menu)
        .onAppear { access.check() }
        .onChange(of: spotify.clientID) { _, id in if clientID.trimmingCharacters(in: .whitespacesAndNewlines) != id { clientID = id } }
    }

    @ViewBuilder private var appStep: some View {
        switch access.state {
        case .allowed:
            Text("Connected. Spotify songs play here through the Spotify app.").foregroundStyle(.secondary)
        case .notInstalled:
            Text("The Spotify app isn't on this Mac yet.").foregroundStyle(.secondary)
            Button("Get Spotify") { NSWorkspace.shared.open(SpotifyAppAccess.download) }
        case .denied:
            Text("macOS doesn't let SpotCopy work the Spotify app. Turn on Spotify under SpotCopy there.")
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            Text.path("System Settings", "Privacy & Security", "Automation")
            Button("Open System Settings") { NSWorkspace.shared.open(SpotifyAppAccess.automationSettings) }
        case .asking, .unknown:
            Text("Needs the Spotify app logged in, with Premium. The first time macOS asks to let SpotCopy control Spotify: click OK.")
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 10) {
                Button("Connect") { access.connect() }
                    .disabled(!spotify.loggedIn || access.state == .asking)
                if access.state == .asking { ProgressView().controlSize(.small) }
            }
        }
    }

    /// A numbered step: the number in a ring, a green check once done; faint while it waits for the step before.
    private func step<Content: View>(_ number: Int, _ title: String, done: Bool, waiting: Bool = false,
                                     @ViewBuilder content: () -> Content) -> some View {
        HStack(alignment: .top, spacing: 14) {
            ZStack {
                if done {
                    Image(systemName: "checkmark.circle.fill").font(.system(size: 24)).foregroundStyle(PP.primary)
                } else {
                    Circle().strokeBorder(Color.secondary, lineWidth: 1.5)
                    Text("\(number)").font(.system(size: 12, weight: .semibold)).foregroundStyle(.secondary)
                }
            }
            .frame(width: 24, height: 24)
            VStack(alignment: .leading, spacing: 8) {
                Text(title).font(.headline)
                content()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .opacity(waiting ? 0.4 : 1)
        .disabled(waiting)
    }

    /// A value to put in on the dashboard: its field small and grey, the value itself, and Copy.
    private func value(_ field: String, _ text: String) -> some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(field).font(.caption).foregroundStyle(.secondary)
                Text(text).font(.system(size: 14, design: .monospaced)).textSelection(.enabled)
            }
            Spacer(minLength: 8)
            Button(copied ? "Copied" : "Copy") {
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(text, forType: .string)
                copied = true
                DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { copied = false }
            }
        }
        .padding(10)
        .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(Color.primary.opacity(0.05)))
        .frame(maxWidth: 420)
    }
}
