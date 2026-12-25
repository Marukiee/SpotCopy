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
    /// The card opened with its arrow: the volume, the volume of each room, the rooms in the group, Disconnect.
    @LocalState private var details = false
    /// No grey scroll bar while the card opens or closes: macOS shows it at every change of the height, as if you
    /// scrolled (Mark, 2026-12-04). Scrolling yourself shows it as before.
    @LocalState private var hushed = false
    @LocalState private var hushes = 0

    private var onSonos: Bool { sonos.controlsPlayback || !model.group.isEmpty || SonosFollower.shared.active }
    private var groupedRooms: [SonosOutput.Room] { sonos.rooms.filter { sonos.isOn($0) } }

    /// Phones once each, also when the Mac found one twice (Bluetooth and the network).
    private var phones: [RemotePhone] {
        var seen = Set<String>()
        return remote.phones.filter { phone in remote.active == phone || seen.insert(phone.name).inserted }
            .filter { phone in remote.active != phone }
    }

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
                    // Jams on this Wi-Fi at the top, as on the phone.
                    JamNearbyRows()
                    VStack(spacing: 0) {
                        if onSonos || remote.isActive || PhoneFollower.shared.active {
                            DeviceRow(kind: .mac, name: "This computer") { backToMac() }
                        }
                        // Every speaker as Sonos groups them (variant B, Mark's choice on 2026-11-29, as on the phone): a
                        // group's row ("Marks kamer 2 + 1") with its rooms set in under it, joined by a line, so you see at
                        // once what plays together. A room in the playing group is green with a green check; another gets
                        // an empty round under the pointer. A room alone plays there alone, out of its group first.
                        // Each room is one row by its own id, the group's row apart, so when Sonos regroups (here or in the
                        // Sonos app, read every 3 s) the rows slide to their new places, a group's row fades in or out and
                        // the step in follows, instead of jumping (Mark, 2026-11-29, as on the phone).
                        let rows = speakerRows
                        ForEach(rows) { row in
                            switch row {
                            case .group(let block):
                                DeviceRow(kind: .speakers, name: block.title, chosen: sonos.plays(block), selectable: !sonos.plays(block),
                                          pending: sonos.isPending(block), tree: choiceOpen(block) ? .none : .group, nowPlaying: sonos.foreign(block),
                                          choice: choice(for: block, title: block.title) { sonos.tap(block) },
                                          menu: { groupMenu(block) }) { sonos.tap(block) }
                                    .help(sonos.plays(block) ? "Playing on \(block.title)" : onSonos ? "Add these rooms to the group" : "Play on \(block.title)")
                                    .transition(.asymmetric(insertion: .opacity.animation(.easeOut(duration: 0.22)),
                                                            removal: .opacity.animation(.easeIn(duration: 0.16))))
                            case .room(let room, let indent, let tree):
                                roomRow(room, indent: indent, tree: tree)
                            }
                        }
                        .animation(.spring(response: 0.45, dampingFraction: 0.86), value: rows.map(\.signature))
                        ForEach(phones) { phone in
                            // What the phone plays by itself under its name, as under the speakers (Mark, 2026-12-10); green
                            // with a check while it is followed.
                            let following = PhoneFollower.shared.phone == phone
                            let now = following ? nil : PhoneWatch.shared.nowPlaying(phone)
                            DeviceRow(kind: .phone, name: phone.name, detail: now == nil ? remote.note(for: phone) : nil, chosen: following,
                                      nowPlaying: now, choice: phoneChoice(phone, now)) {
                                if !following { remote.connect(phone) }
                            }
                        }
                    }
                    .padding(.horizontal, 8)
                    .padding(.top, 12)
                    JamConnectFooter()
                    tips
                }
                .padding(.bottom, 90)
            }
            .scrollIndicators(hushed ? .never : .automatic)
        }
        .background(PP.libraryPanel)
        .onAppear { remote.refreshPhones(); sonos.connectShown(true); PhoneWatch.shared.show(true); JamNearby.shared.look(true) }
        .onDisappear { PhoneWatch.shared.show(false); JamNearby.shared.look(false) }
        .onDisappear { sonos.connectShown(false) }
    }

    /// Spotify's card: what plays now, its icon and name in green, a grey line under it and an arrow on the right. The
    /// arrow opens what Spotify keeps elsewhere: the volume, the volume of each room, the rooms in the group, Disconnect.
    private var current: some View {
        VStack(alignment: .leading, spacing: 16) {
            Button {
                hushScroller()
                withAnimation(Motion.panel) { details.toggle() }
            } label: {
                HStack(spacing: 16) {
                    DeviceIcon(kind: remote.isActive || PhoneFollower.shared.active ? .phone : onSonos ? (groupedRooms.count > 1 ? .speakers : .speaker) : .mac)
                        .frame(width: 24, height: 24)
                        .foregroundStyle(PP.primary)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(remote.isActive || PhoneFollower.shared.active || onSonos ? model.groupName : "This computer").font(.mix(16)).foregroundStyle(PP.primary).lineLimit(2)
                        Text(quality).font(.mix(14)).foregroundStyle(PP.subdued)
                    }
                    Spacer(minLength: 0)
                    PlayerIconImage(symbol: "chevron.right", size: 14)
                        .foregroundStyle(PP.subdued)
                        .rotationEffect(.degrees(details ? 90 : 0))
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if details {
                VStack(alignment: .leading, spacing: 14) {
                    // No volume of the whole group here: it is in the player already (Mark, 2026-11-29). Each room's
                    // own volume, with the player's volume icon in front, as Spotify's on the Mac.
                    if groupedRooms.count > 1 {
                        ForEach(groupedRooms) { room in
                            let volume = Library.shared.isSample ? model.volumes[room.id] ?? 0 : sonos.volume(of: room)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(room.name).font(.mix(14))
                                HStack(spacing: 8) {
                                    VolumeIcon(volume: volume).frame(width: 16, height: 16).foregroundStyle(PP.subdued)
                                    ThinSlider(value: Binding(get: { volume },
                                                              set: { Library.shared.isSample ? (model.volumes[room.id] = $0) : sonos.setVolume(of: room, $0) }))
                                        .frame(height: 16)
                                }
                            }
                        }
                    }
                    if onSonos || remote.isActive || PhoneFollower.shared.active {
                        Button("Disconnect") { backToMac() }
                            .buttonStyle(PillButtonStyle(kind: .outline, height: 32))
                    }
                }
                // The rooms stay where they are and fade while the card closes over them: moved up to the top, they ran
                // through the name and "Sonos" above (Mark, 2026-12-04).
                .transition(.opacity)
            }
        }
        .padding(20)
        .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(PP.adaptive(0xF2F2F2, 0x242424)))
        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .padding(.horizontal, 8)
    }

    /// Keeps the scroll bar away until the card has settled.
    private func hushScroller() {
        hushed = true
        hushes += 1
        let hush = hushes
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(1.2 * Motion.slow))
            if hush == hushes { hushed = false }
        }
    }

    /// Under the name, as Spotify's "Lossless": what plays now sounds like, or where it plays.
    private var quality: String {
        let suffix = model.current.source.suffix?.lowercased() ?? ""
        let lossless = ["flac", "alac", "wav", "aiff", "aif"].contains(suffix)
        if remote.isActive || PhoneFollower.shared.active { return lossless ? "Phone · Lossless" : "Phone" }
        if onSonos { return lossless ? "Sonos · Lossless" : "Sonos" }
        return lossless ? "Lossless" : "Mac speakers"
    }

    /// Grey lines under the list, as Spotify's tips: what the search is doing, and how to add a phone.
    @ViewBuilder
    private var tips: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let note = sonos.freshNote {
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
        .padding(.horizontal, 20)
        .padding(.top, 16)
    }

    private func roomRow(_ room: SonosOutput.Room, indent: CGFloat, tree: TreeLine) -> some View {
        // A room on its own shows what plays on it; a room of a group leaves that to the group's row.
        let solo = indent == 0 ? sonos.soloBlock(of: room) : nil
        return DeviceRow(kind: .speaker, name: room.name, chosen: sonos.isOn(room), selectable: true, pending: sonos.isPending(room),
                  indent: indent, tree: tree, nowPlaying: solo.flatMap { sonos.foreign($0) },
                  choice: solo.flatMap { choice(for: $0, title: room.name) { sonos.tap(room) } },
                  menu: { roomMenu(room) }) { sonos.tap(room) }
            .help(sonos.isGrouped(room) ? "Play only on \(room.name)" : sonos.isOn(room) ? "Take \(room.name) out of the group"
                  : onSonos ? "Add \(room.name) to the group" : "Play on \(room.name)")
    }

    /// Under a room's three dots (and a right click), as on the phone: play there alone, add it to what plays, or take it
    /// out of its Sonos group.
    private func roomMenu(_ room: SonosOutput.Room) -> [MenuEntry] {
        var entries: [MenuEntry] = [.item("Play here", icon: .svg("play")) { sonos.playHere(room) }]
        if onSonos, !sonos.isOn(room) { entries.append(.item("Group rooms", icon: .svg("plus")) { sonos.setRoom(room, on: true) }) }
        if sonos.isGrouped(room) { entries.append(.item("Take out of the group", icon: .svg("close")) { sonos.takeOut(room) }) }
        return entries
    }

    /// Under a group's three dots, with its name on top as on the phone: play on the whole group, or take it apart.
    private func groupMenu(_ block: SonosOutput.Block) -> [MenuEntry] {
        [.header(block.title),
         .item("Play here", icon: .svg("play")) { sonos.playHere(block) },
         .item("Ungroup", icon: .svg("close")) { sonos.ungroup(block) }]
    }

    /// A tap on a speaker that plays something else asks first: keep that playing and take it over, or play your own
    /// music there (Mark, 2026-12-02). Nil for a speaker with nothing playing, paused ones too: a tap plays there at once,
    /// as before; the row still says what it had on. Only the two choices: the row above already names the speaker and
    /// what it plays (Mark, 2026-12-10).
    private func choice(for block: SonosOutput.Block, title: String, playMine: @escaping () -> Void) -> (() -> [MenuEntry])? {
        guard let now = sonos.foreign(block), now.state == .playing else { return nil }
        return {
            [.item("Keep playing this", icon: .svg("connect")) { sonos.keepPlaying(block) },
             .item("Play my music here", icon: .svg("play")) { playMine() }]
        }
    }

    /// A tap on a phone that plays its own music asks first, as a speaker does: keep that playing and work it from here,
    /// or play your own music on it. Paused, a tap plays your music there at once. Only the two choices, as for a speaker.
    private func phoneChoice(_ phone: RemotePhone, _ now: SonosNowPlaying?) -> (() -> [MenuEntry])? {
        guard let now, now.state == .playing else { return nil }
        return {
            [.item("Keep playing this", icon: .svg("connect")) { PhoneFollower.shared.start(phone) },
             .item("Play my music here", icon: .svg("play")) { remote.connect(phone) }]
        }
    }

    /// The speakers as rows: a group's row, then its rooms set in under it; a room on its own as it is.
    private var speakerRows: [SpeakerRow] {
        sonos.blocks.flatMap { block -> [SpeakerRow] in
            guard block.rooms.count > 1 else { return [.room(block.lead, indent: 0, tree: .none)] }
            let open = choiceOpen(block)
            return [.group(block)] + block.rooms.enumerated().map { index, room in
                .room(room, indent: 28, tree: open ? .none : index == block.rooms.count - 1 ? .last : .middle)
            }
        }
    }

    /// The group's choice hangs over its rooms: its line waits until the choice is closed (Mark, 2026-12-02).
    private func choiceOpen(_ block: SonosOutput.Block) -> Bool { MenuPresenter.shared.owner == "devicechoice:" + block.title }

    private func backToMac() {
        PhoneFollower.shared.stop(restore: true)
        remote.disconnect()
        sonos.backToMac()
        model.group = []
        details = false
    }
}

/// One device in the list, as Spotify's: an icon of 24 and the name in 16, nothing else unless there is something to
/// say (a phone's last message); 56 high, lighter under the pointer.
private struct DeviceRow: View {
    let kind: DeviceIcon.Kind
    let name: String
    var detail: String? = nil
    /// In the group that plays: the name green and a green check at the end.
    var chosen = false
    /// A speaker that can join the group: an empty round at the end under the pointer.
    var selectable = false
    /// Just tapped and not there yet: the round turns into a spinner until the speaker really plays (or has left).
    var pending = false
    /// A room of a group, set in under the group's row.
    var indent: CGFloat = 0
    var tree: TreeLine = .none
    /// What plays on this speaker when it is not ours: a second line, with the green bars while it plays.
    var nowPlaying: SonosNowPlaying? = nil
    /// When there is one, a tap opens these choices under the row instead of running `action`.
    var choice: (() -> [MenuEntry])? = nil
    /// A room's or a group's choices: three dots under the pointer, and the same menu on a right click.
    var menu: (() -> [MenuEntry])? = nil
    let action: () -> Void
    @LocalState private var hovering = false
    @State private var frame: CGRect = .zero

    var body: some View {
        // The round (or the check, the spinner) and the three dots take room only while they show; until then the name
        // and what plays run on to the end, and are cut off only under the pointer (Mark, 2026-12-02).
        let lit = hovering || Debug.hovered(name)
        let dots = menu != nil && lit
        let end = pending || chosen || (selectable && lit)
        HStack(spacing: 16) {
            DeviceIcon(kind: kind).frame(width: 24, height: 24)
                .foregroundStyle(chosen ? AnyShapeStyle(PP.primary) : AnyShapeStyle(.primary))
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(.mix(16)).lineLimit(1).foregroundStyle(chosen ? AnyShapeStyle(PP.primary) : AnyShapeStyle(.primary))
                if let detail { Text(detail).font(.mix(14)).foregroundStyle(PP.subdued).lineLimit(2) }
                if let nowPlaying {
                    HStack(spacing: 6) {
                        if nowPlaying.state == .playing { PlayingBars(playing: true).scaleEffect(0.8) }
                        Text(nowPlaying.line).font(.mix(14)).foregroundStyle(PP.subdued).lineLimit(1)
                    }
                }
            }
            .padding(.trailing, (end || dots ? 8 + 28 : 0) + (dots ? 28 + 16 : 0))
            Spacer(minLength: 0)
        }
        .overlay(alignment: .trailing) { endControls(dots: dots) }
        .padding(.leading, 12 + indent)
        .padding(.trailing, 12)
        .frame(minHeight: 56)
        .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(hovering ? 0.1 : 0)))
        .background { TreeLines(kind: tree) }
        // The panel's own colour under each row, so a row that slides past another glides over it, not through it.
        .background(PP.libraryPanel)
        .contentShape(Rectangle())
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(MenuPresenter.space)) } action: { frame = $0 }
        .onTapGesture { if let choice { showChoice(choice) } else { action() } }
        .spotContextMenu(owner: "devicemenu:" + name) { menu?() ?? [] }
        .onHover { hovering = $0 && !Debug.active }
        .onAppear {
            if let choice, Debug.choice(name) { DispatchQueue.main.asyncAfter(deadline: .now() + 1) { showChoice(choice) } }
        }
        .animation(nil, value: hovering)
    }

    /// The three dots under the pointer, then the round, the check or the spinner.
    private func endControls(dots: Bool) -> some View {
        HStack(spacing: 16) {
            if let menu, dots {
                MenuButton(owner: "device:" + name, entries: menu) {
                    PlayerIconImage(symbol: "ellipsis", size: 14)
                        .foregroundStyle(PP.icon)
                        .frame(width: 28, height: 28)
                        .contentShape(Rectangle())
                }
                .fixedSize()
                .help("More options for \(name)")
            }
            ZStack {
                if pending {
                    ConnectSpinner().frame(width: 16, height: 16)
                        .transition(.opacity)
                } else if chosen {
                    PlayerIconImage(symbol: "checkmark.circle.fill", size: 16).foregroundStyle(PP.primary)
                        .transition(.scale(scale: 0.4).combined(with: .opacity))
                } else if selectable && (hovering || Debug.hovered(name)) {
                    Circle().strokeBorder(PP.subdued, lineWidth: 1.5).frame(width: 16, height: 16)
                }
            }
            .frame(width: 28, height: 28)
            .animation(.spring(response: 0.3, dampingFraction: 0.7), value: pending)
            .animation(.spring(response: 0.3, dampingFraction: 0.7), value: chosen)
        }
    }

    /// The choice hangs under the row, as wide as the row (Mark, 2026-12-02).
    private func showChoice(_ entries: () -> [MenuEntry]) {
        MenuPresenter.shared.show(entries(), owner: "devicechoice:" + name, under: frame, wide: true)
    }
}

/// Where a row sits in a group's tree: the group's row, a room under it, or the last room.
enum TreeLine { case none, group, middle, last }

/// One row of speakers in Connect, by an id that stays the same when Sonos regroups.
private enum SpeakerRow: Identifiable {
    case group(SonosOutput.Block)
    case room(SonosOutput.Room, indent: CGFloat, tree: TreeLine)

    var id: String {
        switch self {
        case .group(let block): "group:" + block.id
        case .room(let room, _, _): room.id
        }
    }

    /// What changes the layout: the order, the step in and the line.
    var signature: String {
        switch self {
        case .group(let block): "\(id)|\(block.rooms.count)"
        case .room(_, let indent, let tree): "\(id)|\(indent)|\(tree)"
        }
    }
}

/// The line that joins what belongs together to the row above it, as on the phone: grey #535353, 1.5 wide, down from that
/// row's picture and across to each row under it. For a group's rooms in Connect, and for the songs under the playlist or
/// album they were played from in Recently played (Mark, 2026-12-25: "net zoals je hebt bij de apparaten").
struct TreeLines: View {
    let kind: TreeLine
    /// The middle of the picture above, from the row's edge. In Connect its icon is 24 in and its row 56 high.
    var x: CGFloat = 24
    /// Where the line starts under that picture.
    var from: CGFloat = 42
    /// Where it ends, just before a row's own picture.
    var to: CGFloat = 36
    /// The height of a row's own middle; nil for half the row.
    var middle: CGFloat? = 28
    /// The room between two rows, which the line crosses.
    var gap: CGFloat = 0

    var body: some View {
        if kind != .none {
            Line(kind: kind, x: x, from: from, to: to, middle: middle, gap: gap)
                .stroke(Color(hex: 0x535353), style: StrokeStyle(lineWidth: 1.5, lineCap: .round))
                .allowsHitTesting(false)
        }
    }

    private struct Line: Shape {
        let kind: TreeLine
        let x, from, to: CGFloat
        let middle: CGFloat?
        let gap: CGFloat

        func path(in rect: CGRect) -> Path {
            var path = Path()
            let middle = middle ?? rect.midY
            switch kind {
            case .none:
                break
            case .group:
                path.move(to: CGPoint(x: x, y: from))
                path.addLine(to: CGPoint(x: x, y: rect.maxY + gap))
            case .middle, .last:
                path.move(to: CGPoint(x: x, y: 0))
                path.addLine(to: CGPoint(x: x, y: kind == .last ? middle : rect.maxY + gap))
                path.move(to: CGPoint(x: x, y: middle))
                path.addLine(to: CGPoint(x: to, y: middle))
            }
            return path
        }
    }
}

/// The round of a speaker on its way: the grey ring with a green arc going round, as big as the check it turns into.
private struct ConnectSpinner: View {
    var body: some View {
        TimelineView(.animation) { timeline in
            let turn = timeline.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 0.9) / 0.9
            ZStack {
                Circle().strokeBorder(PP.subdued.opacity(0.5), lineWidth: 1.5)
                Circle().inset(by: 0.75).trim(from: 0, to: 0.28)
                    .stroke(PP.primary, style: StrokeStyle(lineWidth: 1.5, lineCap: .round))
                    .rotationEffect(.degrees(turn * 360 - 90))
            }
        }
        .accessibilityLabel("Connecting")
    }
}

/// The devices: the speaker, the group of speakers and the phone are the same traced Spotify icons as SpotCopy's on the
/// phone (ic_sp_device_*), 20.2 high in a box of 24 as there. Only the laptop is still drawn here: the phone has none.
struct DeviceIcon: View {
    enum Kind { case mac, speaker, speakers, phone }
    let kind: Kind

    var body: some View {
        switch kind {
        case .speaker: traced("device_speaker")
        case .speakers: traced("device_group")
        case .phone: traced("device_phone")
        case .mac: drawn
        }
    }

    private func traced(_ name: String) -> some View {
        GeometryReader { geo in
            SpotifyIcon(name: name)
                .fill(style: FillStyle(eoFill: true))
                .frame(width: geo.size.width, height: geo.size.height * 20.2 / 24)
                .frame(width: geo.size.width, height: geo.size.height)
        }
    }

    private var drawn: some View {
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
            case .speakers:
                // Two speakers side by side, as Spotify draws a group: a small one with a dot, a large one with a cone.
                let small = Path(roundedRect: CGRect(x: w * 0.04, y: h * 0.18, width: w * 0.3, height: h * 0.64), cornerRadius: w * 0.06)
                context.stroke(small, with: .foreground, style: line)
                context.fill(Path(ellipseIn: CGRect(x: w * 0.15, y: h * 0.44, width: w * 0.08, height: w * 0.08)), with: .foreground)
                let big = Path(roundedRect: CGRect(x: w * 0.44, y: h * 0.06, width: w * 0.52, height: h * 0.88), cornerRadius: w * 0.08)
                context.stroke(big, with: .foreground, style: line)
                context.stroke(Path(ellipseIn: CGRect(x: w * 0.55, y: h * 0.44, width: w * 0.3, height: w * 0.3)), with: .foreground, style: line)
                context.fill(Path(ellipseIn: CGRect(x: w * 0.65, y: h * 0.18, width: w * 0.1, height: w * 0.1)), with: .foreground)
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
