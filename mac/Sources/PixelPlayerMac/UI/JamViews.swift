import SwiftUI
import PixelPlayerKit

// The Jam's screens on the Mac, after the Android ones Mark approved on 2026-12-10: Jams nearby and Start a Jam in
// Connect, the card that asks about someone joining or an invite, the Jam window, and the round letter of who added a
// song in the queue. Mac controls, Spotify's look.

/// A round letter for someone in a Jam, its colour from the name, as Spotify shows an account without a photo.
struct JamAvatar: View {
    let name: String
    var size: CGFloat = 36
    private static let colours: [UInt32] = [0xF59B23, 0x509BF5, 0xAF2896, 0x1ED760, 0xE8115B, 0x27856A, 0xE1118C]

    var body: some View {
        let colour = Self.colours[name.unicodeScalars.reduce(0) { $0 + Int($1.value) } % Self.colours.count]
        Text(String(name.prefix(1)).uppercased())
            .font(.mix(size * 0.5, .bold))
            .foregroundStyle(.black)
            .frame(width: size, height: size)
            .background(Circle().fill(Color(hex: colour)))
    }
}

/// The card at the top right that asks something about a Jam: someone asking to join the Jam this Mac hosts (name, device
/// and app, as agreed), or an invite to someone's Jam. One at a time; the rest wait their turn. As the update card.
struct JamCard: View {
    private var host: JamHost { .shared }
    private var guest: JamGuest { .shared }

    var body: some View {
        Group {
            if let asking = host.asking.first {
                card(who: asking.who, title: "\(asking.who) wants to join your Jam",
                     detail: "\(asking.name.isEmpty ? asking.who : asking.name) \u{00B7} \(JamWire.appName(asking.app))",
                     yes: "Let in", no: "No") { host.letIn(asking) } decline: { host.refuse(asking) }
                    .id("ask:" + asking.gid)
            } else if let invite = guest.invited {
                card(who: invite.who, title: "\(invite.who) invites you to a Jam",
                     detail: "\(invite.name.isEmpty ? invite.who : invite.name) \u{00B7} \(JamWire.appName(invite.app))",
                     yes: "Join", no: "Not now") { guest.acceptInvite() } decline: { guest.declineInvite() }
                    .id("invite:" + invite.token)
            }
        }
        .animation(Motion.panel, value: host.asking.first?.gid)
        .animation(Motion.panel, value: guest.invited)
    }

    private func card(who: String, title: String, detail: String, yes: String, no: String,
                      accept: @escaping () -> Void, decline: @escaping () -> Void) -> some View {
        HStack(spacing: 12) {
            JamAvatar(name: who, size: 40)
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.mix(14, .bold)).lineLimit(1)
                Text(detail).font(.mix(12)).foregroundStyle(PP.subdued).lineLimit(1)
            }
            Spacer(minLength: 8)
            HStack(spacing: 6) {
                Button(no, action: decline)
                    .buttonStyle(.plain)
                    .foregroundStyle(PP.subdued)
                    .padding(.horizontal, 8)
                Button(action: accept) {
                    Text(yes).font(.mix(12, .bold)).foregroundStyle(PP.onPrimary)
                        .frame(width: 96, height: 30)
                        .background(PP.primary, in: Capsule())
                        .contentShape(Capsule())
                }
                .buttonStyle(PressStyle())
            }
        }
        .padding(.leading, 12).padding(.trailing, 14).padding(.vertical, 10)
        .frame(width: 420)
        .glassEffect(.regular, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        .padding(.top, 20)
        .padding(.trailing, 20)
        .transition(.move(edge: .top).combined(with: .opacity))
    }
}

/// The Jam in Connect: Jams nearby at the top, and at the bottom the Jam you're in, or Start a Jam.
struct JamNearbyRows: View {
    private var guest: JamGuest { .shared }

    var body: some View {
        let jams = JamNearby.shared.jams
        if !JamHost.shared.on, !guest.active, !jams.isEmpty || guest.waiting != nil {
            VStack(alignment: .leading, spacing: 0) {
                Text("Jams nearby").font(.mix(14, .bold)).padding(.horizontal, 12).padding(.bottom, 6)
                ForEach(jams) { device in
                    let waiting = guest.waiting?.key == device.id
                    JamRow(who: device.who, title: JamWire.title(device.who),
                           detail: waiting ? "Waiting for \(device.who) to let you in" : "\(device.name.isEmpty ? device.who : device.name) \u{00B7} \(JamWire.appName(device.app))") {
                        if waiting {
                            Button("Cancel") { guest.leave() }.buttonStyle(PillButtonStyle(kind: .outline, height: 32))
                        } else {
                            Button("Join") { guest.join(.init(key: device.id, who: device.who, name: device.name, app: device.app, endpoint: device.endpoint)) }
                                .buttonStyle(PillButtonStyle(kind: .outline, height: 32))
                        }
                    }
                }
            }
            .padding(.horizontal, 8)
            .padding(.top, 16)
        }
    }
}

/// One person or Jam: a round letter, a name and a grey line, and what can be done on the right.
struct JamRow<Trailing: View>: View {
    let who: String
    var title: String? = nil
    let detail: String
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        HStack(spacing: 12) {
            JamAvatar(name: who)
            VStack(alignment: .leading, spacing: 2) {
                Text(title ?? who).font(.mix(15)).lineLimit(1)
                Text(detail).font(.mix(13)).foregroundStyle(PP.subdued).lineLimit(1)
            }
            Spacer(minLength: 8)
            trailing()
        }
        .padding(.horizontal, 12)
        .frame(height: 60)
    }
}

/// Whether the Jam window shows (a scripted run opens it too).
@MainActor @Observable
final class JamScreen {
    static let shared = JamScreen()
    var sheet = false
}

/// At the bottom of Connect: the Jam you're in, with who is in it, or a card to start one, where Spotify has it.
struct JamConnectFooter: View {
    private var showSheet: Binding<Bool> { Binding(get: { JamScreen.shared.sheet }, set: { JamScreen.shared.sheet = $0 }) }
    private var host: JamHost { .shared }
    private var guest: JamGuest { .shared }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if host.on || guest.active {
                Button { JamScreen.shared.sheet = true } label: {
                    HStack(spacing: 12) {
                        HStack(spacing: -10) {
                            ForEach(Array(names.prefix(3).enumerated()), id: \.offset) { _, name in
                                JamAvatar(name: name, size: 32).overlay(Circle().stroke(PP.libraryPanel, lineWidth: 2))
                            }
                        }
                        VStack(alignment: .leading, spacing: 2) {
                            Text("In this Jam").font(.mix(15)).foregroundStyle(PP.primary)
                            Text(names.joined(separator: ", ")).font(.mix(13)).foregroundStyle(PP.subdued).lineLimit(1)
                        }
                        Spacer(minLength: 0)
                        PlayerIconImage(symbol: "chevron.right", size: 14).foregroundStyle(PP.subdued)
                    }
                    .padding(.horizontal, 12)
                    .frame(height: 60)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Start a Jam").font(.mix(16, .bold))
                    Text("Friends on this Wi-Fi add songs to your queue. You decide the rest.").font(.mix(14)).foregroundStyle(PP.subdued)
                    Button("Start a Jam") {
                        host.start()
                        if host.on { JamScreen.shared.sheet = true }
                    }
                    .buttonStyle(PillButtonStyle(kind: .primary, height: 32))
                    .disabled(Following.active)
                    .help(Following.active ? "Not while you follow \(Following.current?.followedName ?? "another device")" : "")
                    .padding(.top, 4)
                }
                .padding(16)
                .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(PP.adaptive(0xF2F2F2, 0x242424)))
            }
        }
        .padding(.horizontal, 8)
        .padding(.top, 16)
        .sheet(isPresented: showSheet) { JamSheet() }
    }

    private var names: [String] {
        if host.on { return ["You"] + host.guests.map(\.who) }
        return guest.people.map { $0.gid == guest.you ? "You" : $0.who }
    }
}

/// The Jam window: who is in it; for the host inviting people nearby, whether guests may control playback, taking someone
/// out and ending it; for a guest leaving it.
struct JamSheet: View {
    @Environment(\.dismiss) private var dismiss
    private var host: JamHost { .shared }
    private var guest: JamGuest { .shared }

    var body: some View {
        let hosting = host.on
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(hosting ? "Your Jam" : JamWire.title(guest.host ?? "")).font(.mix(22, .bold))
                    Text(hosting ? "Everyone adds to your queue. You decide the rest." : "Add songs to the queue. \(guest.host ?? "The host") decides the rest.")
                        .font(.mix(14)).foregroundStyle(PP.subdued)
                }
                Spacer()
                BarIcon(symbol: "xmark", label: "Close") { dismiss() }
            }
            .padding(.horizontal, 20).padding(.top, 18)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    heading("In this Jam")
                    if hosting {
                        JamRow(who: JamNearby.me, detail: "You \u{00B7} host") { EmptyView() }
                        ForEach(host.guests) { person in
                            JamRow(who: person.who, detail: "\(person.name.isEmpty ? person.who : person.name) \u{00B7} \(JamWire.appName(person.app))") {
                                BarIcon(symbol: "xmark", label: "Remove \(person.who) from the Jam") { host.kick(person) }
                            }
                        }
                        if host.guests.isEmpty {
                            note("Nobody yet. Invite someone, or they find your Jam in Connect.")
                        }
                        heading("Invite people nearby")
                        let invitable = JamNearby.shared.devices.filter { device in
                            device.jam == nil && !host.guests.contains { $0.who == device.who && $0.name == device.name }
                        }
                        if invitable.isEmpty { note("Nobody with SpotCopy or PixelPlayer open on this Wi-Fi.") }
                        ForEach(invitable) { device in
                            JamRow(who: device.who, detail: "\(device.name.isEmpty ? device.who : device.name) \u{00B7} \(JamWire.appName(device.app))") {
                                if host.invitedNow.contains(device.id) {
                                    Text("Invited").font(.mix(13, .bold)).foregroundStyle(PP.subdued).padding(.trailing, 8)
                                } else {
                                    Button("Invite") { host.invite(device) }.buttonStyle(PillButtonStyle(kind: .outline, height: 32))
                                }
                            }
                        }
                        Toggle(isOn: Binding(get: { host.control }, set: { host.setControl($0) })) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Guests can control playback").font(.mix(15))
                                Text("Play, pause, skip and take out any song").font(.mix(13)).foregroundStyle(PP.subdued)
                            }
                        }
                        .toggleStyle(.switch)
                        .tint(PP.primary)
                        .padding(.horizontal, 12)
                        .padding(.top, 20)
                    } else {
                        ForEach(guest.people, id: \.gid) { person in
                            JamRow(who: person.who, detail: person.gid == "h" ? "Host" : person.gid == guest.you ? "You" : JamWire.appName(person.app)) { EmptyView() }
                        }
                    }
                }
                .padding(.horizontal, 8)
            }
            HStack {
                Spacer()
                Button(hosting ? "End Jam" : "Leave Jam") {
                    if hosting { host.end() } else { guest.leave() }
                    dismiss()
                }
                .buttonStyle(PillButtonStyle(kind: .outline, height: 36))
                Spacer()
            }
            .padding(.vertical, 18)
        }
        .frame(width: 440, height: 560)
        .background(PP.libraryPanel)
        .onAppear { JamNearby.shared.look(true) }
        .onDisappear { JamNearby.shared.look(false) }
    }

    private func heading(_ title: String) -> some View {
        Text(title).font(.mix(16, .bold)).padding(.horizontal, 12).padding(.top, 22).padding(.bottom, 4)
    }

    private func note(_ text: String) -> some View {
        Text(text).font(.mix(14)).foregroundStyle(PP.subdued).padding(.horizontal, 12).padding(.vertical, 8)
    }
}

/// Who added a song of a Jam's queue: their round letter at the end of its row.
struct JamAddedMark: View {
    let by: JamBy?

    var body: some View {
        if let by {
            JamAvatar(name: by.who, size: 20).help("Added by \(by.who)")
        }
    }
}
