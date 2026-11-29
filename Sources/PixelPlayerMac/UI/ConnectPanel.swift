import SwiftUI
import PixelPlayerKit

/// Connect as Spotify shows it (audit of open.spotify.com, 2026-11-29): a panel of 320 on the right, where the queue is,
/// with Connect and a cross at the top; a card in #1F1F1F with the device that plays now, its name green; under it the
/// other devices as rows with grey icons, the name in white and a grey line. Ours keeps what PixelPlayer adds: the volume
/// of the group and of each room, Sonos rooms to add to the group, phones as remote players, and the tips.
struct ConnectPanel: View {
    @Environment(PlayerModel.self) private var model
    private var remote: RemoteController { .shared }
    private var sonos: SonosOutput { .shared }

    private var onSonos: Bool { sonos.controlsPlayback || !model.group.isEmpty }
    private var groupedRooms: [SonosOutput.Room] { sonos.rooms.filter { sonos.isOn($0) } }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 4) {
                Text("Connect").font(.mix(16, .bold))
                Spacer()
                BarIcon(symbol: "xmark", label: "Close") { withAnimation(Motion.panel) { model.showDevices = false } }
            }
            .padding(.leading, 16).padding(.trailing, 12)
            .padding(.vertical, 10)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    current
                    Text("Select another device")
                        .font(.mix(16, .bold))
                        .padding(.horizontal, 16)
                        .padding(.top, 24)
                        .padding(.bottom, 8)
                    VStack(spacing: 0) {
                        if onSonos || remote.isActive {
                            DeviceRow(kind: .mac, name: "This Mac", detail: "Mac speakers", chosen: false) { backToMac() }
                        }
                        ForEach(sonos.rooms) { room in
                            DeviceRow(kind: .speaker, name: room.name, detail: "Sonos", chosen: sonos.isOn(room),
                                      locked: sonos.isLocked(room)) {
                                sonos.setRoom(room, on: !sonos.isOn(room))
                            }
                            .help(sonos.isLocked(room) ? "This room leads the group. Remove the other rooms first." : "")
                        }
                        ForEach(remote.phones) { phone in
                            DeviceRow(kind: .phone, name: phone.name, detail: remote.note(for: phone) ?? "Remote player",
                                      chosen: remote.active == phone) {
                                remote.active == phone ? remote.disconnect() : remote.connect(phone)
                            }
                        }
                    }
                    .padding(.horizontal, 8)
                    tips
                }
                .padding(.bottom, 90)
            }
            .scrollIndicators(.automatic)
        }
        .background(PP.libraryPanel)
        .onAppear { remote.refreshPhones(); sonos.connectShown(true) }
        .onDisappear { sonos.connectShown(false) }
    }

    /// The card with what plays now: its icon and name in green, then the volume (of each room too when there are
    /// several), and Disconnect when it is not this Mac.
    private var current: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Current device").font(.mix(14, .bold)).foregroundStyle(PP.subdued)
            HStack(spacing: 12) {
                DeviceIcon(kind: remote.isActive ? .phone : onSonos ? .speaker : .mac)
                    .frame(width: 24, height: 24)
                    .foregroundStyle(PP.primary)
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.groupName).font(.mix(16)).foregroundStyle(PP.primary).lineLimit(2)
                    Text(remote.isActive ? "Phone" : onSonos ? "Sonos" : "Mac speakers").font(.mix(14)).foregroundStyle(PP.subdued)
                }
                Spacer(minLength: 0)
                if onSonos || remote.isActive {
                    Button("Disconnect") { backToMac() }
                        .buttonStyle(PillButtonStyle(kind: .outline, height: 28))
                }
            }
            BarVolume()
                .frame(height: 28)
            if groupedRooms.count > 1 {
                Button { withAnimation(Motion.panel) { model.individualVolume.toggle() } } label: {
                    HStack {
                        Text("Volume of each room").font(.mix(14))
                        Spacer()
                        PlayerIconImage(symbol: "chevron.down", size: 12)
                            .rotationEffect(.degrees(model.individualVolume ? 180 : 0))
                    }
                    .foregroundStyle(PP.subdued)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                if model.individualVolume {
                    ForEach(groupedRooms) { room in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(room.name).font(.mix(14))
                            ThinSlider(value: Binding(get: { Library.shared.isSample ? model.volumes[room.id] ?? 0 : sonos.volume(of: room) },
                                                      set: { Library.shared.isSample ? (model.volumes[room.id] = $0) : sonos.setVolume(of: room, $0) }))
                                .frame(height: 16)
                        }
                        .transition(.opacity.combined(with: .move(edge: .top)))
                    }
                }
            }
        }
        .padding(16)
        .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(PP.adaptive(0xF2F2F2, 0x1F1F1F)))
        .padding(.horizontal, 8)
    }

    /// Grey lines under the list, as Spotify's tips: what the search is doing, and how to add a phone.
    @ViewBuilder
    private var tips: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let note = sonos.note {
                Text(note)
            } else if sonos.rooms.isEmpty {
                Text("Looking for speakers\u{2026}")
            }
            if remote.phones.isEmpty {
                Text("Pair a phone with this Mac and turn on \(Text.path("PixelPlayer", "Settings", "Remote player", "Use this phone as remote player")) on it.")
            }
        }
        .font(.mix(14))
        .foregroundStyle(PP.subdued)
        .padding(.horizontal, 16)
        .padding(.top, 16)
    }

    private func backToMac() {
        remote.disconnect()
        sonos.backToMac()
        model.group = []
    }
}

/// One device in the list: a grey icon of 24, the name in 16 white and a grey line under it, lighter under the pointer;
/// a Sonos room in the group, or the phone that plays, has a green check at the end.
private struct DeviceRow: View {
    let kind: DeviceIcon.Kind
    let name: String
    let detail: String
    let chosen: Bool
    var locked = false
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        HStack(spacing: 12) {
            DeviceIcon(kind: kind).frame(width: 24, height: 24)
                .foregroundStyle(chosen ? AnyShapeStyle(PP.primary) : AnyShapeStyle(PP.subdued))
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(.mix(16)).foregroundStyle(chosen ? AnyShapeStyle(PP.primary) : AnyShapeStyle(.primary)).lineLimit(1)
                Text(detail).font(.mix(14)).foregroundStyle(PP.subdued).lineLimit(2)
            }
            Spacer(minLength: 8)
            if chosen {
                PlayerIconImage(symbol: "checkmark.circle.fill", size: 16).foregroundStyle(PP.primary)
            }
        }
        .padding(.horizontal, 8)
        .frame(minHeight: 64)
        .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(hovering ? 0.1 : 0)))
        .contentShape(Rectangle())
        .onTapGesture { if !locked { action() } }
        .opacity(locked ? 0.5 : 1)
        .onHover { hovering = $0 && !Debug.active }
        .animation(nil, value: hovering)
    }
}

/// The devices, drawn in Spotify's thin lines: a laptop, a speaker, a phone.
struct DeviceIcon: View {
    enum Kind { case mac, speaker, phone }
    let kind: Kind

    var body: some View {
        Canvas { context, size in
            let w = size.width, h = size.height
            let line = StrokeStyle(lineWidth: max(1.4, w * 0.075), lineCap: .round, lineJoin: .round)
            switch kind {
            case .mac:
                let screen = Path(roundedRect: CGRect(x: w * 0.16, y: h * 0.2, width: w * 0.68, height: h * 0.46), cornerRadius: w * 0.05)
                context.stroke(screen, with: .foreground, style: line)
                var base = Path()
                base.move(to: CGPoint(x: w * 0.04, y: h * 0.8)); base.addLine(to: CGPoint(x: w * 0.96, y: h * 0.8))
                context.stroke(base, with: .foreground, style: line)
            case .speaker:
                let box = Path(roundedRect: CGRect(x: w * 0.24, y: h * 0.06, width: w * 0.52, height: h * 0.88), cornerRadius: w * 0.08)
                context.stroke(box, with: .foreground, style: line)
                context.stroke(Path(ellipseIn: CGRect(x: w * 0.35, y: h * 0.44, width: w * 0.3, height: w * 0.3)), with: .foreground, style: line)
                context.fill(Path(ellipseIn: CGRect(x: w * 0.45, y: h * 0.18, width: w * 0.1, height: w * 0.1)), with: .foreground)
            case .phone:
                let body = Path(roundedRect: CGRect(x: w * 0.28, y: h * 0.06, width: w * 0.44, height: h * 0.88), cornerRadius: w * 0.09)
                context.stroke(body, with: .foreground, style: line)
                var bar = Path()
                bar.move(to: CGPoint(x: w * 0.44, y: h * 0.82)); bar.addLine(to: CGPoint(x: w * 0.56, y: h * 0.82))
                context.stroke(bar, with: .foreground, style: line)
            }
        }
    }
}

/// A thin bar of 0 to 100 like the volume in the player: grey track, white fill that turns green with a knob under the
/// pointer.
struct ThinSlider: View {
    @Binding var value: Double
    @LocalState private var hovering = false
    @LocalState private var dragging = false

    var body: some View {
        GeometryReader { geo in
            let width = max(1, geo.size.width)
            let filled = CGFloat(min(max(value, 0), 100) / 100) * width
            ZStack(alignment: .leading) {
                Capsule().fill(Color.primary.opacity(0.2)).frame(height: 3)
                Capsule().fill(hovering || dragging ? AnyShapeStyle(PP.primary) : AnyShapeStyle(Color.primary.opacity(0.8)))
                    .frame(width: filled, height: 3)
            }
            .frame(height: 3)
            .overlay(alignment: .leading) {
                Circle().fill(.white)
                    .shadow(color: .black.opacity(0.3), radius: 1.5, y: 0.5)
                    .frame(width: 12, height: 12)
                    .offset(x: filled - 6)
                    .opacity(hovering || dragging ? 1 : 0)
            }
            .frame(maxHeight: .infinity)
            .contentShape(Rectangle())
            .onHover { hovering = $0 }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { drag in
                        dragging = true
                        value = Double(min(max(drag.location.x / width, 0), 1) * 100).rounded()
                    }
                    .onEnded { _ in dragging = false }
            )
        }
    }
}
