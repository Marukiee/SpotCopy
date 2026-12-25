import SwiftUI
import AppKit

// Round 2: everything here is a thin wrapper around the system's own controls.

/// The small mark for songs the listener queued: they play first.
struct QueuedMark: View {
    var body: some View {
        Image(systemName: "text.line.first.and.arrowtriangle.forward")
            .foregroundStyle(.tint)
            .help("Added by you, plays first")
    }
}

/// The speaker that shows which song is playing, moving while it plays.
struct NowPlayingMark: View {
    @Environment(PlayerModel.self) private var model

    var body: some View {
        // Spotify's green bars instead of a speaker, still while it pauses.
        PlayingBars(playing: model.isPlaying).frame(width: 14, height: 14)
    }
}

/// A song in a plain list (queue, menu bar): cover, title and artist, in the system's row layout.
struct SongLine: View {
    let song: Song
    var playing = false
    var queued = false
    var cover: CGFloat = 32

    var body: some View {
        HStack(spacing: 10) {
            CoverArt(album: song.album, radius: 4).frame(width: cover, height: cover)
            VStack(alignment: .leading, spacing: 1) {
                Text(song.title).font(.mix(13))
                Text(song.artist).font(.mix(12)).foregroundStyle(PP.subdued)
            }
            .lineLimit(1)
            Spacer(minLength: 4)
            if playing { NowPlayingMark() } else if queued { QueuedMark() }
        }
    }
}

/// The song's position: the system slider with the times under it.
struct PositionSlider: View {
    var small = false
    var showQuality = false
    @Environment(PlayerModel.self) private var model

    var body: some View {
        VStack(spacing: 2) {
            ScrubBar()
            HStack {
                Text(timeString(model.position))
                Spacer()
                if showQuality { Text("44.1 kHz · 192 kbps · MP3") }
                Spacer()
                RemainingTime()
            }
            .font(.mix(12, tabular: true))
            .foregroundStyle(PP.subdued)
        }
    }
}

/// The song's position as a thin bar with a round knob, like the system slider, with what Spotify adds: under the pointer
/// the bar turns green with its knob, the time at the pointer shows above it, and the stretch up to the pointer lights up.
struct ScrubBar: View {
    @Environment(PlayerModel.self) private var model
    /// Where the pointer is over the bar, and where it is held while dragging the knob.
    @LocalState private var hoverX: CGFloat?
    @LocalState private var dragX: CGFloat?

    var body: some View {
        GeometryReader { geo in
            let width = max(1, geo.size.width)
            let duration = max(1, model.duration)
            let played = min(max(dragX ?? CGFloat(model.position / duration) * width, 0), width)
            // Nothing to show or move while no song is chosen.
            let hasSong = model.duration > 0
            let active = hasSong && (hoverX != nil || dragX != nil)
            let pointer = hasSong ? (dragX ?? hoverX) : nil
            // Each part has its own height: in a ZStack a shape takes the height of the largest part, which made it thick.
            ZStack(alignment: .leading) {
                Capsule().fill(Color.primary.opacity(0.2)).frame(height: 3)
                // Up to the pointer, lighter, where a click would go.
                if hasSong, let hoverX, dragX == nil, hoverX > played {
                    Capsule().fill(Color.primary.opacity(0.4)).frame(width: hoverX, height: 3)
                }
                Capsule().fill(active ? AnyShapeStyle(PP.primary) : AnyShapeStyle(Color.primary.opacity(0.8))).frame(width: played, height: 3)
            }
            .frame(height: 3)
            // The knob at the end of what played, while the pointer is over the bar or drags it, as in Spotify.
            .overlay(alignment: .leading) {
                Circle().fill(.white)
                    .shadow(color: .black.opacity(0.3), radius: 1.5, y: 0.5)
                    .frame(width: 12, height: 12)
                    .offset(x: played - 6)
                    .opacity(active ? 1 : 0)
            }
            .frame(maxHeight: .infinity)
            .overlay(alignment: .topLeading) {
                if let pointer {
                    Text(timeString(Double(min(max(pointer, 0), width) / width) * duration))
                        .font(.mix(12, .bold, tabular: true))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 7)
                        .padding(.vertical, 3)
                        .background(RoundedRectangle(cornerRadius: 5, style: .continuous).fill(Color(hex: 0x2A2A2A)))
                        .shadow(color: .black.opacity(0.25), radius: 4, y: 2)
                        .fixedSize()
                        .position(x: min(max(pointer, 18), width - 18), y: -12)
                        .allowsHitTesting(false)
                }
            }
            .contentShape(Rectangle())
            .onContinuousHover { phase in
                switch phase {
                case .active(let point): hoverX = min(max(point.x, 0), width)
                case .ended: hoverX = nil
                }
            }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { dragX = min(max($0.location.x, 0), width) }
                    .onEnded { value in
                        let x = min(max(value.location.x, 0), width)
                        model.seek(to: Double(x / width) * duration)
                        dragX = nil
                    }
            )
            .onAppear {
                // `PP_SCRUB_HOVER=0.6` shows the pointer at 60% of the bar, for screenshots.
                if Debug.active, let at = Double(ProcessInfo.processInfo.environment["PP_SCRUB_HOVER"] ?? "") { hoverX = width * at }
            }
        }
        .frame(height: 16)
        .animation(.easeOut(duration: 0.12), value: hoverX != nil || dragX != nil)
    }
}

/// The time to go, or with a click the length of the whole song, as in Spotify. Remembered.
struct RemainingTime: View {
    @Environment(PlayerModel.self) private var model
    @AppStorage("player.totalTime") private var total = false

    var body: some View {
        Text(total ? timeString(model.duration) : "-" + timeString(max(0, model.duration - model.position)))
            .contentShape(Rectangle())
            .onTapGesture { total.toggle() }
            .help(total ? "Show time left" : "Show song length")
    }
}

/// Position in one line, times on either side, for the player bar.
struct InlinePosition: View {
    @Environment(PlayerModel.self) private var model

    var body: some View {
        HStack(spacing: 8) {
            Text(timeString(model.position)).frame(width: 36, alignment: .trailing)
            ScrubBar()
            RemainingTime().frame(width: 40, alignment: .leading)
        }
        .font(.mix(12, tabular: true))
        .foregroundStyle(PP.subdued)
    }
}

/// Shuffle, previous, play or pause, next, repeat: borderless buttons as in every Mac player.
struct TransportButtons: View {
    var large = false
    /// Shuffle and repeat on either side; left out where room is short.
    var modes = true
    /// Play in a filled round, white in dark and black in light, as in Spotify's bar.
    var roundPlay = false
    @Environment(PlayerModel.self) private var model

    var body: some View {
        // Spotify's set: single skip arrows with a bar, grey until the pointer is on them, shuffle and repeat green with a
        // dot under them while on.
        let size: CGFloat = large ? 22 : 15
        HStack(spacing: large ? 30 : 22) {
            if modes { TransportIcon(glyph: .shuffle, label: "Shuffle", size: size, on: model.shownShuffle) { model.pressShuffle() } }
            TransportIcon(glyph: .back, label: "Previous", size: size) { Playback.shared.previous() }
            Button { model.setPlaying(!model.isPlaying) } label: {
                if roundPlay {
                    // Spotify's proportions: the triangle 0.44 of the round high, a little right of the middle.
                    ZStack {
                        if model.isPlaying {
                            PauseGlyph().fill(PP.page).frame(width: 10.5, height: 12.5)
                        } else {
                            PlayGlyph().fill(PP.page).frame(width: 12.5, height: 14).offset(x: 1.1)
                        }
                    }
                        .frame(width: 32, height: 32)
                        // A solid colour: the text colour on glass is blended with what lies under it and came out grey.
                        .background(Circle().fill(PP.adaptive(0x000000, 0xFFFFFF)))
                } else {
                    PlayerIconImage(symbol: model.isPlaying ? "pause.fill" : "play.fill", size: large ? 34 : 24)
                        // A quick swap, no bounce: the button answers at once.
                        .contentTransition(.opacity)
                        .frame(width: large ? 40 : 28)
                        .foregroundStyle(.primary)
                }
            }
            .buttonStyle(PressStyle())
            .help(model.isPlaying ? "Pause" : "Play")
            TransportIcon(glyph: .forward, label: "Next", size: size) { Playback.shared.next() }
            if modes {
                TransportIcon(glyph: model.shownRepeat == .one ? .loopOne : .loop,
                              label: model.shownRepeat == .off ? "Enable repeat" : model.shownRepeat == .all ? "Enable repeat one" : "Disable repeat",
                              size: size, on: model.shownRepeat != .off) { model.cycleRepeat() }
            }
        }
    }
}

enum TransportGlyph { case back, forward, loop, loopOne, shuffle }

/// The drawn icons as template images, for menus, which only take pictures.
@MainActor
enum GlyphImage {
    static func make<V: View>(_ view: V, size: CGSize) -> NSImage {
        let renderer = ImageRenderer(content: view.foregroundStyle(Color.black).frame(width: size.width, height: size.height).padding(1))
        renderer.scale = 2
        let image = renderer.nsImage ?? NSImage(size: size)
        image.isTemplate = true
        return image
    }

    static let addToQueue = make(Glyph(kind: .addQueue), size: CGSize(width: 15, height: 14))
    /// The Liked Songs cover in colour, as the icon of Add to Liked Songs (as in Spotify on Android).
    static let likedCover: NSImage = {
        let renderer = ImageRenderer(content: ArtworkView(art: .liked, radius: 2).frame(width: 15, height: 15))
        renderer.scale = 2
        return renderer.nsImage ?? NSImage(size: NSSize(width: 15, height: 15))
    }()
    static let listView = make(ViewModeGlyph(compact: false).stroke(style: StrokeStyle(lineWidth: 1.5, lineCap: .butt)), size: CGSize(width: 15, height: 12))
    static let compactView = make(ViewModeGlyph(compact: true).stroke(style: StrokeStyle(lineWidth: 1.5, lineCap: .butt)), size: CGSize(width: 15, height: 12))
}

/// A player icon by name: the drawn ones where the system symbol is too busy, else the symbol.
struct PlayerIconImage: View {
    let symbol: String
    let size: CGFloat
    var weight: Font.Weight = .medium

    var body: some View {
        if symbol == "music.mic" {
            Glyph(kind: .mic).sized(height: size * 1.05)
        } else if symbol == "hifispeaker" {
            Glyph(kind: .connect).sized(height: size * 0.95)
        } else if symbol == "device.phone" || symbol == "device.speaker" || symbol == "device.group" {
            // The traced devices of Connect, the same as on the phone.
            DeviceIcon(kind: symbol == "device.phone" ? .phone : symbol == "device.group" ? .speakers : .speaker)
                .frame(width: size * 1.2, height: size * 1.2)
        } else if symbol == "list.bullet" {
            Glyph(kind: .queue).sized(height: size * 0.92)
        } else if symbol == "ellipsis" {
            MoreDots().frame(width: size * 1.15, height: size * 1.15 * 10 / 52)
        } else if symbol == "plus.circle" {
            AddCircle().frame(width: size * 1.05, height: size * 1.05)
        } else if symbol == "pause.fill" {
            PauseGlyph().frame(width: size * 0.62, height: size * 0.8)
        } else if symbol == "chevron.left" || symbol == "chevron.right" {
            // A thin chevron, as Spotify's on the Mac (back, forward, the arrow in Connect); the Android arrow has a stem.
            ChevronShape().stroke(style: StrokeStyle(lineWidth: max(1.4, size * 0.11), lineCap: .round, lineJoin: .round))
                .frame(width: size * 0.45, height: size * 0.85)
                .scaleEffect(x: symbol == "chevron.right" ? -1 : 1)
        } else if symbol == "arrow.up.left.and.arrow.down.right" {
            SpotifyIcon(name: "expand").fill(style: FillStyle(eoFill: true)).frame(width: size * 0.85, height: size * 0.85)
        } else if symbol == "arrow.down.right.and.arrow.up.left" {
            InwardArrows().stroke(style: StrokeStyle(lineWidth: size * 0.11, lineCap: .round, lineJoin: .round))
                .frame(width: size * 0.85, height: size * 0.85)
        } else if symbol.hasPrefix("view.") {
            ViewModeIcon(kind: symbol).frame(width: size, height: size)
        } else if let icon = AndroidIcon.byName[symbol] {
            SpotifyIcon(name: icon.file).fill(style: FillStyle(eoFill: true))
                .frame(width: size * icon.height * icon.aspect, height: size * icon.height)
        } else {
            Image(systemName: symbol).font(.system(size: size, weight: weight))
        }
    }
}

/// A chevron pointing left, drawn.
struct ChevronShape: Shape {
    func path(in rect: CGRect) -> Path {
        var p = Path()
        p.move(to: CGPoint(x: rect.maxX, y: rect.minY))
        p.addLine(to: CGPoint(x: rect.minX, y: rect.midY))
        p.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
        return p
    }
}

/// Two arrows pointing in, for folding Your Library back (Spotify draws them in thin lines).
struct InwardArrows: Shape {
    func path(in rect: CGRect) -> Path {
        var p = Path()
        let w = rect.width, h = rect.height, x = rect.minX, y = rect.minY
        // Bottom left: from the corner in to the middle, with its head at the inner end.
        p.move(to: CGPoint(x: x, y: y + h)); p.addLine(to: CGPoint(x: x + w * 0.42, y: y + h * 0.58))
        p.move(to: CGPoint(x: x + w * 0.12, y: y + h * 0.58)); p.addLine(to: CGPoint(x: x + w * 0.42, y: y + h * 0.58)); p.addLine(to: CGPoint(x: x + w * 0.42, y: y + h * 0.88))
        // Top right.
        p.move(to: CGPoint(x: x + w, y: y)); p.addLine(to: CGPoint(x: x + w * 0.58, y: y + h * 0.42))
        p.move(to: CGPoint(x: x + w * 0.88, y: y + h * 0.42)); p.addLine(to: CGPoint(x: x + w * 0.58, y: y + h * 0.42)); p.addLine(to: CGPoint(x: x + w * 0.58, y: y + h * 0.12))
        return p
    }
}

/// The View as icons of Your Library, drawn in Spotify's thin style: lines for compact, lines with small blocks for the
/// list, nine small squares for the grid, Spotify's four for the large grid.
struct ViewModeIcon: View {
    let kind: String

    var body: some View {
        GeometryReader { geo in
            let s = geo.size.width
            switch kind {
            case "view.compact":
                VStack(spacing: s * 0.18) { ForEach(0..<3, id: \.self) { _ in Capsule().frame(height: s * 0.1) } }
                    .frame(width: s, height: s)
            case "view.list":
                VStack(spacing: s * 0.18) {
                    ForEach(0..<3, id: \.self) { _ in
                        HStack(spacing: s * 0.12) {
                            RoundedRectangle(cornerRadius: s * 0.04).frame(width: s * 0.2, height: s * 0.2)
                            Capsule().frame(height: s * 0.1)
                        }
                    }
                }
                .frame(width: s, height: s)
            case "view.grid":
                VStack(spacing: s * 0.12) {
                    ForEach(0..<3, id: \.self) { _ in
                        HStack(spacing: s * 0.12) { ForEach(0..<3, id: \.self) { _ in RoundedRectangle(cornerRadius: s * 0.05).frame(width: s * 0.25, height: s * 0.25) } }
                    }
                }
                .frame(width: s, height: s)
            default:
                SpotifyIcon(name: "grid").fill(style: FillStyle(eoFill: true)).frame(width: s * 0.9, height: s * 0.9).frame(width: s, height: s)
            }
        }
    }
}

/// The speaker beside the volume, drawn as Spotify's: a small speaker and one to three waves, a cross when muted.
struct VolumeIcon: View {
    let volume: Double

    var body: some View {
        Canvas { context, size in
            let w = size.width, h = size.height
            var body = Path()
            body.move(to: CGPoint(x: 0, y: h * 0.36)); body.addLine(to: CGPoint(x: w * 0.2, y: h * 0.36))
            body.addLine(to: CGPoint(x: w * 0.45, y: h * 0.12)); body.addLine(to: CGPoint(x: w * 0.45, y: h * 0.88))
            body.addLine(to: CGPoint(x: w * 0.2, y: h * 0.64)); body.addLine(to: CGPoint(x: 0, y: h * 0.64)); body.closeSubpath()
            context.fill(body, with: .foreground)
            let line = StrokeStyle(lineWidth: max(1.2, w * 0.09), lineCap: .round)
            if volume <= 0 {
                var cross = Path()
                cross.move(to: CGPoint(x: w * 0.62, y: h * 0.34)); cross.addLine(to: CGPoint(x: w * 0.94, y: h * 0.66))
                cross.move(to: CGPoint(x: w * 0.94, y: h * 0.34)); cross.addLine(to: CGPoint(x: w * 0.62, y: h * 0.66))
                context.stroke(cross, with: .foreground, style: line)
            } else {
                let waves = volume < 34 ? 1 : volume < 67 ? 2 : 3
                for i in 0..<waves {
                    var arc = Path()
                    let r = w * (0.2 + 0.17 * CGFloat(i))
                    arc.addArc(center: CGPoint(x: w * 0.45, y: h * 0.5), radius: r, startAngle: .degrees(-45), endAngle: .degrees(45), clockwise: false)
                    context.stroke(arc, with: .foreground, style: line)
                }
            }
        }
    }
}

/// SpotCopy's icons from Android (Resources/Icons, traced over Spotify's), by the system symbol each stands in for, so
/// both apps show the same ones (Mark, 2026-11-26). Height is a share of the symbol's size; aspect is the file's own.
enum AndroidIcon {
    static let byName: [String: (file: String, aspect: CGFloat, height: CGFloat)] = [
        "xmark": ("close", 47.0 / 48.0, 0.8),
        "magnifyingglass": ("search_field", 1, 0.95),
        "plus": ("plus", 56.0 / 58.0, 0.9),
        "chevron.down": ("down", 51.0 / 29.0, 0.5),
        "moon.fill": ("m_sleep", 53.0 / 63.0, 1),
        "pin.fill": ("pin", 1, 1),
        "arrow.down.circle": ("download", 1, 1.05),
        "checkmark.circle.fill": ("like_on", 1, 1.05),
        "play.fill": ("play", 49.0 / 57.0, 0.85),
    ]
}

/// Spotify's three dots, laid on their side: SpotCopy's upright ones (more_vert) turned a quarter.
struct MoreDots: Shape {
    func path(in rect: CGRect) -> Path {
        let upright = SpotifyIcon(name: "more_vert").path(in: CGRect(x: 0, y: 0, width: rect.height, height: rect.width))
        return upright.applying(CGAffineTransform(a: 0, b: -1, c: 1, d: 0, tx: rect.minX, ty: rect.minY + rect.height))
    }
}

/// Add as on Android: a ring with a plus in it, ring and plus 5 of 59 thick, the plus 24 of 59 long.
struct AddCircle: Shape {
    func path(in rect: CGRect) -> Path {
        let side = min(rect.width, rect.height), unit = side / 59
        let origin = CGPoint(x: rect.midX - side / 2, y: rect.midY - side / 2)
        var lines = Path()
        lines.addEllipse(in: CGRect(x: origin.x + 3 * unit, y: origin.y + 3 * unit, width: 53 * unit, height: 53 * unit))
        lines.move(to: CGPoint(x: origin.x + 29.5 * unit, y: origin.y + 17.5 * unit)); lines.addLine(to: CGPoint(x: origin.x + 29.5 * unit, y: origin.y + 41.5 * unit))
        lines.move(to: CGPoint(x: origin.x + 17.5 * unit, y: origin.y + 29.5 * unit)); lines.addLine(to: CGPoint(x: origin.x + 41.5 * unit, y: origin.y + 29.5 * unit))
        return lines.strokedPath(StrokeStyle(lineWidth: 5 * unit))
    }
}

/// The two ways a list of songs can look, for the View as menu: list rows with a mark in front, or plain compact lines.
struct ViewModeGlyph: Shape {
    var compact: Bool

    func path(in rect: CGRect) -> Path {
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: rect.minX + x * rect.width, y: rect.minY + y * rect.height) }
        var path = Path()
        for y in [0.15, 0.5, 0.85] as [CGFloat] {
            if compact {
                path.move(to: p(0.05, y)); path.addLine(to: p(0.95, y))
            } else {
                path.move(to: p(0.05, y)); path.addLine(to: p(0.17, y))
                path.move(to: p(0.38, y)); path.addLine(to: p(0.95, y))
            }
        }
        return path
    }
}

/// Play in the round button, after Spotify's: a triangle with rounded corners, a little right of the middle.
struct PlayGlyph: Shape {
    /// SpotCopy's play triangle from Android, as Spotify's.
    func path(in rect: CGRect) -> Path { SpotifyIcon(name: "play").path(in: rect) }
}

/// Pause in the round button: two bars with rounded corners.
struct PauseGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        // As SpotCopy's pause on Android: two bars 4 wide and 6 apart, on the grid of play.
        var path = Path()
        let bar = rect.width * 4 / 14
        let corner = CGSize(width: bar * 0.175, height: bar * 0.175)
        path.addRoundedRect(in: CGRect(x: rect.minX, y: rect.minY, width: bar, height: rect.height), cornerSize: corner)
        path.addRoundedRect(in: CGRect(x: rect.maxX - bar, y: rect.minY, width: bar, height: rect.height), cornerSize: corner)
        return path
    }
}

extension Path {
    /// A closed triangle whose corners are rounded with the given radius.
    mutating func addRoundedTriangle(_ points: [CGPoint], radius: CGFloat) {
        guard points.count == 3 else { return }
        let a = points[0], b = points[1], c = points[2]
        move(to: CGPoint(x: (a.x + c.x) / 2, y: (a.y + c.y) / 2))
        addArc(tangent1End: a, tangent2End: b, radius: radius)
        addArc(tangent1End: b, tangent2End: c, radius: radius)
        addArc(tangent1End: c, tangent2End: a, radius: radius)
        closeSubpath()
    }
}

/// One of the small player buttons: grey, white under the pointer, and for shuffle and repeat green with a dot while on.
struct TransportIcon: View {
    var symbol = ""
    /// A drawn icon instead of a symbol: the system's skip bars are thick, and its repeat arrows sit off centre.
    var glyph: TransportGlyph? = nil
    let label: String
    let size: CGFloat
    /// Nil for a plain button; true or false for a mode that can be on.
    var on: Bool? = nil
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        let colour = on == true ? PP.primary : hovering ? PP.iconHover : PP.icon
        Button(action: action) {
            Group {
                switch glyph {
                case .back?: Glyph(kind: .previous).sized(height: size * 0.8)
                case .forward?: Glyph(kind: .next).sized(height: size * 0.8)
                case .shuffle?: Glyph(kind: .shuffle).sized(height: size * 0.95)
                case .loop?: Glyph(kind: .loop).sized(height: size * 0.95)
                case .loopOne?:
                    // Repeat one, as Spotify's: the arrows with a small 1 on them.
                    Glyph(kind: .loop).sized(height: size * 0.95)
                        .overlay(alignment: .topTrailing) {
                            Text("1").font(.system(size: size * 0.42, weight: .heavy))
                                .foregroundStyle(PP.page)
                                .frame(width: size * 0.55, height: size * 0.55)
                                .background(Circle().fill(PP.primary))
                                .offset(x: size * 0.18, y: -size * 0.18)
                        }
                case nil:
                    Image(systemName: symbol)
                        .font(.system(size: size, weight: on == nil ? .regular : .medium))
                }
            }
                .foregroundStyle(colour)
                .frame(width: size + 12, height: size + 12)
                .overlay(alignment: .bottom) {
                    if on == true {
                        Circle().fill(PP.primary).frame(width: 4, height: 4).offset(y: 3)
                    }
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .onHover { hovering = $0 && !Debug.active }
        .animation(Motion.fade, value: hovering)
        .help(label)
    }
}

/// Save the song that plays, as in Spotify: a plus that saves it to Liked Songs and opens the list of playlists, or a green
/// check when it is saved, which opens that list to change where.
/// As in Spotify and SpotCopy: the plus saves the song to Liked Songs with a little pop; the green check opens Saved in,
/// to change where it is kept.
struct LikeButton: View {
    /// The icon's size: 16 in the player, as Spotify's.
    var size: CGFloat = 16
    @Environment(PlayerModel.self) private var model
    @LocalState private var showPlaylists = false
    @LocalState private var pop = false

    var body: some View {
        let song = model.current
        let saved = model.likedIDs.contains(song.id) || Library.shared.inPlaylist(song)
        Button {
            guard !song.id.isEmpty else { return }
            if saved {
                showPlaylists = true
            } else {
                model.setLiked(song, true)
                withAnimation(.spring(response: 0.22, dampingFraction: 0.45)) { pop = true }
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.16) {
                    withAnimation(.spring(response: 0.3, dampingFraction: 0.6)) { pop = false }
                }
            }
        } label: {
            PlayerIconImage(symbol: saved ? "checkmark.circle.fill" : "plus.circle", size: size)
                .foregroundStyle(saved ? AnyShapeStyle(PP.primary) : AnyShapeStyle(PP.subdued))
                .contentTransition(.opacity)
                .scaleEffect(pop ? 1.3 : 1)
        }
        .buttonStyle(PressStyle())
        .disabled(song.id.isEmpty || song.isSpotify || song.isFromSpeaker)
        // A Spotify song can't be saved here (it would have to go to Navidrome), nor what a taken-over speaker plays:
        // the place stays, empty.
        .opacity(song.isSpotify || song.isFromSpeaker ? 0 : 1)
        .help(saved ? "Saved. Change where" : "Save to Liked Songs")
        .popover(isPresented: $showPlaylists, arrowEdge: .top) { AddToPlaylistView(song: song) }
        .animation(.easeOut(duration: 0.15), value: saved)
    }
}

/// Volume with the system slider between a quiet and a loud speaker.
struct VolumeSlider: View {
    var width: CGFloat? = 100
    @Environment(PlayerModel.self) private var model

    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: "speaker.fill").font(.caption).foregroundStyle(PP.subdued)
            Slider(value: Binding(get: { model.groupVolume }, set: { model.groupVolume = $0 }), in: 0...100)
                .controlSize(.mini)
                .frame(width: width)
            Image(systemName: "speaker.wave.3.fill").font(.caption).foregroundStyle(PP.subdued)
        }
        .help("Volume")
    }
}

/// Text that leads somewhere, like a link on the web: underlined and a pointing hand under the pointer.
struct LinkText: View {
    let text: String
    let action: () -> Void
    /// False: plain text, without the pointer and the click. A list row makes its links live only under the pointer, so
    /// scrolling a big list has no hover areas of every row to check on each frame.
    var live = true
    @LocalState private var hovering = false

    init(_ text: String, live: Bool = true, action: @escaping () -> Void) {
        self.text = text
        self.live = live
        self.action = action
    }

    var body: some View {
        if live {
            Text(text)
                .underline(hovering)
                .onHover { inside in
                    hovering = inside && !Debug.active
                    if inside { NSCursor.pointingHand.push() } else { NSCursor.pop() }
                }
                .onTapGesture(perform: action)
                // Gone while under the pointer (the row scrolled away): the hand goes with it.
                .onDisappear { if hovering { hovering = false; NSCursor.pop() } }
        } else {
            Text(text)
        }
    }
}

/// One line of text that runs when it is too long for its place, as Spotify's title in the player: it waits, glides to
/// its end, waits, glides back, and so on. It fades at the edge it runs under. Text that fits stands still, as wide as
/// it is (so what follows sits right after it).
struct Marquee<Content: View>: View {
    @ViewBuilder var content: Content
    @LocalState private var textWidth: CGFloat = 0
    @LocalState private var boxWidth: CGFloat = 0
    @LocalState private var offset: CGFloat = 0

    private var overflow: CGFloat { max(0, textWidth - boxWidth) }

    var body: some View {
        content
            .lineLimit(1)
            .fixedSize()
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { textWidth = $0 }
            .offset(x: offset)
            .frame(minWidth: 0, idealWidth: textWidth, maxWidth: textWidth > 0 ? textWidth : nil, alignment: .leading)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { boxWidth = $0 }
            .clipped()
            .mask {
                HStack(spacing: 0) {
                    LinearGradient(colors: [.clear, .black], startPoint: .leading, endPoint: .trailing)
                        .frame(width: offset < 0 ? 12 : 0)
                    Rectangle()
                    LinearGradient(colors: [.black, .clear], startPoint: .leading, endPoint: .trailing)
                        .frame(width: overflow > 0 && offset > -overflow ? 12 : 0)
                }
            }
            .task(id: overflow) { await run() }
    }

    private func run() async {
        offset = 0
        guard overflow > 0, !Debug.active || Debug.marquee else { return }
        // About as fast as Spotify's: a long title takes a few seconds to go by.
        let duration = max(1.5, Double(overflow) / 30)
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(2.5))
            guard !Task.isCancelled else { return }
            withAnimation(.linear(duration: duration)) { offset = -overflow }
            try? await Task.sleep(for: .seconds(duration + 2))
            guard !Task.isCancelled else { return }
            withAnimation(.linear(duration: duration)) { offset = 0 }
            try? await Task.sleep(for: .seconds(duration))
        }
    }
}

/// The green bars Spotify shows on a tile that plays: four thin bars that move while the music plays and rest when it
/// pauses.
struct PlayingBars: View {
    var playing: Bool
    @LocalState private var started = Date.now

    /// Measured from Spotify (STIJL.md, 60 frames a second): three bars, each going in straight lines through five set
    /// heights, one every 0.258 s (a round of 1.29 s); the heights in four levels (a block, 1/3, 2/3, full). Paused: three
    /// blocks. Every start of playing begins the round again.
    private static let steps: [[Double]] = [[0, 2, 1, 3, 1.75], [2, 1, 2, 0, 3], [2, 0, 3, 2, 1]]
    private static let block = 0.18

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 60, paused: !playing)) { context in
            let t = context.date.timeIntervalSince(started)
            GeometryReader { geo in
                let barWidth = geo.size.width * 0.22
                HStack(alignment: .bottom, spacing: (geo.size.width - 3 * barWidth) / 2) {
                    ForEach(0..<3, id: \.self) { bar in
                        RoundedRectangle(cornerRadius: barWidth * 0.2, style: .continuous)
                            .fill(PP.primary)
                            .frame(width: barWidth, height: geo.size.height * (playing ? Self.level(bar: bar, at: t) : Self.block))
                    }
                }
                .frame(width: geo.size.width, height: geo.size.height, alignment: .bottom)
            }
        }
        // A size of their own: without it they took all the room, and the play button on a Home tile moved to its middle.
        .frame(width: 14, height: 14)
        .onChange(of: playing) { _, now in if now { started = .now } }
        .accessibilityLabel(playing ? "Playing" : "Paused")
    }

    private static func level(bar: Int, at t: Double) -> Double {
        let step = 0.258, heights = steps[bar]
        let place = (max(0, t).truncatingRemainder(dividingBy: step * 5)) / step
        let i = Int(place) % 5, f = place - Double(Int(place))
        let a = heights[i], b = heights[(i + 1) % 5]
        let value = a + (b - a) * f
        return block + (1 - block) * value / 3
    }
}

/// Whether the pointer is over a view (Mark, 2026-12-13). The window's zoom is a scale effect, and under it SwiftUI's
/// onHover and AppKit's tracking areas put a view's hover too small and off to the top left: at 83% the right part of a
/// column bar, with the filter's check, never counted as under the pointer. So this follows the pointer itself, on every
/// move and scroll in the window, and measures it against where the view really is. Put it in a background.
struct PointerInside: NSViewRepresentable {
    let changed: (Bool) -> Void

    func makeNSView(context: Context) -> TrackingView {
        let view = TrackingView()
        view.changed = changed
        return view
    }

    func updateNSView(_ view: TrackingView, context: Context) { view.changed = changed }

    final class TrackingView: NSView {
        var changed: (Bool) -> Void = { _ in }
        private var inside = false
        private var monitor: Any?

        // Only watches: clicks go to what lies on top.
        override func hitTest(_ point: NSPoint) -> NSView? { nil }

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            if let monitor { NSEvent.removeMonitor(monitor) }
            monitor = nil
            guard let window else { return set(false) }
            window.acceptsMouseMovedEvents = true
            monitor = NSEvent.addLocalMonitorForEvents(matching: [.mouseMoved, .scrollWheel, .mouseExited]) { [weak self] event in
                self?.check()
                return event
            }
            check()
        }

        /// In this view, in its window, with no other window in front there.
        private func check() {
            guard let window, window.isVisible, NSApp.isActive else { return set(false) }
            let point = convert(window.mouseLocationOutsideOfEventStream, from: nil)
            set(bounds.contains(point)
                && NSWindow.windowNumber(at: NSEvent.mouseLocation, belowWindowWithWindowNumber: 0) == window.windowNumber)
        }

        private func set(_ value: Bool) {
            guard value != inside else { return }
            inside = value
            changed(value)
        }
    }
}

/// Keeps a list from creeping sideways while it scrolls (Mark, 2026-12-25: "soms gaat de wachtrij een klein beetje naar
/// links"). Under the window's zoom AppKit rounds every scroll step to a pixel, and at 83% the rounding adds up: the list
/// drifted up to a pixel to the left and jumped back, over and over. This holds it where it was at rest. Put it in the
/// background of what scrolls.
struct SteadySideways: NSViewRepresentable {
    func makeNSView(context: Context) -> HolderView { HolderView() }
    func updateNSView(_ view: HolderView, context: Context) {}

    final class HolderView: NSView {
        private weak var clip: NSClipView?
        /// Putting it back is a move of its own, and lands on a whole pixel, so not always on exactly 0: without this it
        /// kept calling itself.
        private var holding = false

        override func hitTest(_ point: NSPoint) -> NSView? { nil }

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            if let clip { NotificationCenter.default.removeObserver(self, name: NSView.boundsDidChangeNotification, object: clip) }
            clip = window == nil ? nil : enclosingScrollView?.contentView
            guard let clip else { return }
            clip.postsBoundsChangedNotifications = true
            NotificationCenter.default.addObserver(self, selector: #selector(moved), name: NSView.boundsDidChangeNotification, object: clip)
            moved()
        }

        /// Sent within the scroll step itself, so the step is drawn in its place.
        @objc private func moved() {
            guard !holding, let clip, clip.bounds.origin.x != 0 else { return }
            holding = true
            clip.setBoundsOrigin(NSPoint(x: 0, y: clip.bounds.origin.y))
            holding = false
        }
    }
}
