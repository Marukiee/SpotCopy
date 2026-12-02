import SwiftUI
import PixelPlayerKit

/// The small grey tag that says Spotify in SpotCopy is still a beta.
struct BetaTag: View {
    var body: some View {
        Text("Beta")
            .font(.mix(11, .bold))
            .foregroundStyle(PP.subdued)
            .padding(.horizontal, 5)
            .frame(height: 16)
            .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(0.1)))
    }
}

/// Over Spotify's songs in the results: a title as the page's other titles, with the beta tag.
struct SpotifyResultsHeader: View {
    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text("From Spotify").titleFont(24)
            BetaTag()
        }
        .padding(.horizontal, 12)
    }
}

/// Spotify's toast: a short line in a white box at the bottom of the window, over the player, for four seconds.
struct NoticeToast: View {
    @Environment(PlayerModel.self) private var model

    var body: some View {
        VStack {
            Spacer(minLength: 0)
            if let notice = model.notice {
                Text(notice)
                    .font(.mix(14, .bold))
                    .foregroundStyle(Color.black)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(Color.white))
                    .frame(maxWidth: 520)
                    .padding(.bottom, 124)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                    .task(id: notice) {
                        try? await Task.sleep(for: .seconds(4))
                        if model.notice == notice { model.notice = nil }
                    }
            }
        }
        .frame(maxWidth: .infinity)
        .allowsHitTesting(false)
        .animation(Motion.panel, value: model.notice)
    }
}

/// Spotify in Settings › Sources: one button to log in, with the Client ID field only when this build has none.
struct SpotifySettings: View {
    @LocalState private var clientID = SpotifyAccount.shared.clientID
    private var spotify: SpotifyAccount { .shared }

    var body: some View {
        Section {
            Toggle("Spotify songs in Search", isOn: Binding(get: { spotify.enabled }, set: { on in
                spotify.enabled = on
                // Turned on without a login: straight to Spotify's login page.
                if on, !spotify.loggedIn, !spotify.clientID.isEmpty { spotify.logIn() }
            }))
            if SpotifyAccount.builtInClientID.isEmpty {
                TextField("Client ID", text: $clientID, prompt: Text("The same as on your phone"))
                    .onChange(of: clientID) { spotify.clientID = clientID.trimmingCharacters(in: .whitespacesAndNewlines) }
            }
            LabeledContent("Account") {
                HStack(spacing: 8) {
                    status
                    if spotify.loggedIn {
                        Button("Log out") { spotify.logOut() }
                    } else {
                        Button("Log in with Spotify") { spotify.logIn() }
                            .disabled(spotify.loggingIn || spotify.clientID.isEmpty)
                    }
                }
            }
        } header: {
            HStack(spacing: 6) {
                Text("Spotify")
                BetaTag()
            }
        } footer: {
            Text("Songs that aren't on your server show up in Search and play between your own: on this Mac through the Spotify app in the background, on your Sonos speakers through the Spotify account in the Sonos app. Client ID: \(Text.path("developer.spotify.com", "Dashboard", "your app")), the one PixelPlayer on your phone uses.")
                .foregroundStyle(.secondary)
        }
    }

    @ViewBuilder
    private var status: some View {
        if spotify.loggingIn {
            HStack(spacing: 6) { ProgressView().controlSize(.small); Text("Logging in…").foregroundStyle(.secondary) }
        } else if let problem = spotify.problem {
            Text(problem).foregroundStyle(.red).lineLimit(2)
        } else if spotify.loggedIn {
            Text(spotify.displayName.map { "Logged in as \($0)" } ?? "Logged in").foregroundStyle(.secondary)
        } else {
            Text("Not logged in").foregroundStyle(.secondary)
        }
    }
}
