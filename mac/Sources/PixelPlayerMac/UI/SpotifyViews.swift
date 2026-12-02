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
                    // Over the chords being made, when that shows.
                    .padding(.bottom, ChordMaker.shared.current == nil && ChordMaker.shared.ready == nil ? 124 : 124 + ChordMakingCard.height + 10)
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

/// Generate chords at work (Mark, 2026-12-02: "een kleine progress bar, niet fullscreen"): a small dark card over the
/// player with the song's cover, one line of text with how far it is and a cross that stops it, and a bar under it as the
/// player's. Once the chords are made it says so, with Review chords. Other pages can be used meanwhile.
struct ChordMakingCard: View {
    static let height: CGFloat = 60
    @LocalState private var hoveringClose = false
    @LocalState private var hoveringReview = false

    var body: some View {
        let maker = ChordMaker.shared
        let song = maker.current ?? maker.ready
        VStack {
            Spacer(minLength: 0)
            if let song {
                HStack(spacing: 12) {
                    CoverArt(album: song.album, radius: 4).frame(width: 40, height: 40)
                    if maker.current != nil {
                        VStack(spacing: 9) {
                            HStack(spacing: 8) {
                                (Text("Generating chords").font(.mix(13, .bold)).foregroundStyle(.primary)
                                 + Text("  \(song.title)\(maker.waiting.isEmpty ? "" : " and \(maker.waiting.count) more")").font(.mix(13)).foregroundStyle(PP.subdued))
                                    .lineLimit(1)
                                Spacer(minLength: 8)
                                Text("\(Int((maker.progress * 100).rounded()))%").font(.mix(13, tabular: true)).foregroundStyle(PP.subdued)
                                close("Stop generating chords") { maker.stop(song) }
                            }
                            // As the player's bar: a grey track and the part done in green.
                            GeometryReader { box in
                                ZStack(alignment: .leading) {
                                    Capsule().fill(Color.white.opacity(0.18))
                                    Capsule().fill(PP.primary).frame(width: max(4, box.size.width * maker.progress))
                                        .animation(.linear(duration: 0.25), value: maker.progress)
                                }
                            }
                            .frame(height: 4)
                        }
                    } else {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Chords ready").font(.mix(13, .bold)).foregroundStyle(.primary)
                            Text(song.title).font(.mix(13)).foregroundStyle(PP.subdued)
                        }
                        .lineLimit(1)
                        Spacer(minLength: 8)
                        Button { maker.review() } label: {
                            Text("Review chords").font(.mix(13, .bold)).foregroundStyle(Color.black)
                                .padding(.horizontal, 14)
                                .frame(height: 30)
                                .background(Capsule().fill(Color.white))
                                .scaleEffect(hoveringReview ? 1.04 : 1)
                                .contentShape(Capsule())
                        }
                        .buttonStyle(PressStyle())
                        .onHover { hoveringReview = $0 }
                        .animation(Motion.fade, value: hoveringReview)
                        close("Close") { maker.closeReady() }
                    }
                }
                .padding(.leading, 10)
                .padding(.trailing, 12)
                .frame(width: 400, height: Self.height)
                .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(Color(hex: 0x282828)))
                .padding(.bottom, 124)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .frame(maxWidth: .infinity)
        .animation(Motion.panel, value: song?.id)
        .animation(Motion.fade, value: maker.ready?.id)
    }

    private func close(_ help: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: "xmark").font(.system(size: 10, weight: .bold))
                .foregroundStyle(hoveringClose ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.subdued))
                .frame(width: 18, height: 18).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .onHover { hoveringClose = $0 }
        .help(help)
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
