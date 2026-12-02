import SwiftUI

/// The panel under the menu bar icon: the mini player for when the window is closed, with the
/// system's own buttons and sliders.
struct MenuBarPanel: View {
    @Environment(PlayerModel.self) private var model
    @Environment(\.openWindow) private var openWindow
    /// The speakers shown under "Change": a menu closes after every click, so picking several rooms took several trips.
    @State private var speakersOpen = Debug.hovered("Change")

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                CoverArt(album: model.current.album, radius: 6).frame(width: 52, height: 52)
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.current.title).font(.mix(14))
                    Text(model.current.artist).font(.mix(12)).foregroundStyle(PP.subdued)
                }
                .lineLimit(1)
                Spacer(minLength: 0)
                LikeButton()
            }
            PositionSlider(small: true)
            HStack {
                Spacer()
                // Play in the white round of the big player: the plain glyph came out grey in the panel (Mark, 2026-12-02).
                TransportButtons(roundPlay: true)
                Spacer()
            }
            Divider()
            HStack(spacing: 8) {
                DeviceIcon(kind: .speaker).frame(width: 14, height: 14).foregroundStyle(.tint)
                Text(model.groupName).lineLimit(1)
                Spacer()
                Button {
                    speakersOpen.toggle()
                    if speakersOpen { SonosOutput.shared.connectShown(true) }
                } label: {
                    HStack(spacing: 3) {
                        Text("Change")
                        Image(systemName: "chevron.down").font(.system(size: 9, weight: .semibold))
                            .rotationEffect(.degrees(speakersOpen ? 180 : 0))
                    }
                    .foregroundStyle(.tint)
                }
                .buttonStyle(.plain)
            }
            if speakersOpen { SpeakerChoices() }
            VolumeSlider(width: nil)
            Divider()
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("Up Next").font(.mix(14, .bold))
                    Spacer()
                    Text("\(model.userQueue.count + model.upNext.count) songs").font(.mix(12)).foregroundStyle(PP.subdued)
                }
                ForEach(model.userQueue.prefix(2)) { song in
                    Button { Playback.shared.jump(to: song.id) } label: { SongLine(song: song, queued: true, cover: 28).contentShape(Rectangle()) }
                        .buttonStyle(.plain).help("Play \(song.title)")
                }
                if let next = model.upNext.first {
                    Button { Playback.shared.jump(to: next.id) } label: { SongLine(song: next, cover: 28).contentShape(Rectangle()) }
                        .buttonStyle(.plain).help("Play \(next.title)")
                }
            }
            Divider()
            HStack {
                Button("Open \(AppName.shown)") { MainWindow.show(open: openWindow) }
                Spacer()
                SettingsLink { Image(systemName: "gearshape") }.help("Settings")
            }
            .buttonStyle(PressStyle())
        }
        .padding(14)
        .frame(width: 300)
    }
}

/// The rooms under "Change", each with a round at the end as macOS has for picking several speakers: filled in the
/// accent colour with a check when the room plays along. A click on a row puts the room in or takes it out, so several
/// rooms are grouped without the list closing in between (Mark, 2026-12-02).
private struct SpeakerChoices: View {
    var body: some View {
        let sonos = SonosOutput.shared
        VStack(alignment: .leading, spacing: 2) {
            ForEach(sonos.rooms) { room in
                let on = sonos.isOn(room)
                Button { sonos.setRoom(room, on: !on) } label: {
                    HStack(spacing: 8) {
                        DeviceIcon(kind: .speaker).frame(width: 13, height: 13).foregroundStyle(.secondary)
                        Text(room.name).lineLimit(1)
                        Spacer(minLength: 8)
                        if sonos.isPending(room) {
                            ProgressView().controlSize(.mini)
                        } else if on {
                            Image(systemName: "checkmark.circle.fill").font(.system(size: 15))
                                .foregroundStyle(.white, Color(nsColor: .controlAccentColor))
                        } else {
                            Circle().strokeBorder(.secondary, lineWidth: 1.2).frame(width: 15, height: 15)
                        }
                    }
                    .padding(.vertical, 4)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(sonos.isLocked(room))
                .help(on ? "Take \(room.name) out" : "Play on \(room.name) too")
            }
            if sonos.rooms.isEmpty {
                Text("No speakers found yet").foregroundStyle(.secondary)
            }
        }
        .font(.mix(13))
    }
}

/// For the screenshot only: the menu bar panel over a quiet desktop, so its material has something to show.
struct MenuBarStage: View {
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        ZStack(alignment: .topTrailing) {
            LinearGradient(colors: scheme == .dark ? [Color(hex: 0x1B2450), Color(hex: 0x4A2C6E), Color(hex: 0x0D1A33)]
                                                   : [Color(hex: 0x8FB4FF), Color(hex: 0xF3B8D9), Color(hex: 0xFFE3B8)],
                           startPoint: .topLeading, endPoint: .bottomTrailing)
            HStack(spacing: 14) {
                Spacer()
                Image(systemName: "music.note").font(.system(size: 13, weight: .semibold))
                    .frame(width: 26, height: 20).background(RoundedRectangle(cornerRadius: 5).fill(.primary.opacity(0.15)))
                Image(systemName: "wifi").font(.system(size: 12, weight: .semibold))
                Image(systemName: "battery.100").font(.system(size: 13, weight: .semibold))
                Text("Tue 24 Nov  21:41").font(.system(size: 13, weight: .medium))
            }
            .padding(.horizontal, 14).frame(height: 28)
            .background(.ultraThinMaterial)
            MenuBarPanel()
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay { RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(.primary.opacity(0.1), lineWidth: 0.5) }
                .padding(.top, 33).padding(.trailing, 112)
        }
        .frame(width: 560, height: 640)
    }
}
