import SwiftUI
import PixelPlayerKit
import CoreImage

// MARK: Player bar

/// The song that plays: cover, title and artist. A click on the cover opens the large cover with the lyrics beside it.
struct NowPlayingInfo: View {
    var cover: CGFloat = 48
    var round = false
    @Environment(PlayerModel.self) private var model

    var body: some View {
        // The old song and the new one lie on top of each other while they change (side by side they pushed the row
        // about). The new one comes in a little from the side the change went, next from the right and back from the
        // left, and stays inside its own place: nothing slides over the controls.
        ZStack(alignment: .leading) {
            song
                .id(model.current.id)
                .transition(.asymmetric(insertion: .offset(x: 14 * CGFloat(model.songStep)).combined(with: .opacity),
                                        removal: .opacity))
        }
        .clipShape(Rectangle().inset(by: -4))
        .animation(.easeOut(duration: 0.22), value: model.current.id)
        .spotContextMenu { SongMenu.entries(for: PlayerModel.shared.current) }
    }

    private var song: some View {
        HStack(spacing: 12) {
            Button { model.setFullScreen(!model.fullScreen, window: false) } label: {
                CoverArt(album: model.current.album, radius: round ? cover / 2 : 6)
                    .frame(width: cover, height: cover)
            }
            .buttonStyle(.plain)
            .hoverLift(scale: 1.06)
            .help("Cover and lyrics")
            // A title or artist too long for its place runs, as in Spotify, so all of it can be read.
            VStack(alignment: .leading, spacing: 2) {
                Marquee { LinkText(model.current.title) { model.go(.album(model.current.album.id)) }.font(.mix(14)) }
                Marquee { LinkText(model.current.artist) { model.go(.artist(model.current.artist)) }.font(.mix(12)).foregroundStyle(PP.subdued) }
            }
        }
    }
}

/// The player's song while the music is on its way at launch and nothing played before: a grey round and two grey lines
/// where the cover, title and artist come, as Your Library's rows meanwhile.
struct NowPlayingPlaceholder: View {
    var withTitle = true
    private let tone = PP.adaptive(0xE8E8E8, 0x2A2A2A)

    var body: some View {
        HStack(spacing: 12) {
            Circle().fill(tone).frame(width: 48, height: 48)
            if withTitle {
                VStack(alignment: .leading, spacing: 10) {
                    Capsule().fill(tone).frame(width: 110, height: 12)
                    Capsule().fill(tone).frame(width: 76, height: 10)
                }
            }
        }
    }
}

/// An icon button in the player: a soft round under the pointer, the accent when it is on.
struct BarIcon: View {
    let symbol: String
    let label: String
    var active = false
    /// The dot under it, as Spotify marks what is open (the lyrics, the queue, Connect). Without it the button follows
    /// `active`; Connect is green while it plays elsewhere too, but has the dot only while its panel is open.
    var open: Bool? = nil
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        Button(action: action) {
            PlayerIconImage(symbol: symbol, size: 15)
                .foregroundStyle(active ? PP.primary : hovering ? PP.iconHover : PP.icon)
                .frame(width: 32, height: 32)
                .overlay(alignment: .bottom) {
                    if open ?? active { Circle().fill(PP.primary).frame(width: 4, height: 4).offset(y: -2) }
                }
                .background(Circle().fill(Color.primary.opacity(hovering ? 0.1 : 0)))
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 && !Debug.active }
        .animation(Motion.hover, value: hovering)
        .help(label)
    }
}

/// Lyrics, where it plays, what plays next and full screen, on the right of the player.
/// The lyrics button's symbol. PP_LYRICS_SYMBOL tries another one in a scripted run.
let lyricsSymbol = ProcessInfo.processInfo.environment["PP_LYRICS_SYMBOL"] ?? "music.mic"

struct PlayerSideButtons: View {
    /// The volume slider between Up Next and full screen, as in Spotify; left out where room is short.
    var volume = false
    @Environment(PlayerModel.self) private var model

    var body: some View {
        @Bindable var model = model
        HStack(spacing: 4) {
            if SleepTimer.shared.isOn { SleepTimerBadge() }
            BarIcon(symbol: lyricsSymbol, label: "Lyrics", active: model.fullPlayer) { model.setFullPlayer(!model.fullPlayer) }
            // Spotify's order: the queue, then Connect.
            BarIcon(symbol: "list.bullet", label: "Up Next", active: model.showQueue) {
                withAnimation(Motion.panel) { model.showQueue.toggle() }
            }
            BarIcon(symbol: RemoteController.shared.isActive || PhoneFollower.shared.active ? "device.phone" : "hifispeaker", label: "Connect · \(model.groupName)", active: model.showDevices || !model.group.isEmpty || RemoteController.shared.isActive || SonosOutput.shared.controlsPlayback
                        || Following.active, open: model.showDevices) {
                withAnimation(Motion.panel) { model.showDevices.toggle() }
            }
            if volume { BarVolume().padding(.horizontal, 4) }
            BarIcon(symbol: "arrow.up.left.and.arrow.down.right", label: "Full screen") { model.setFullScreen(true) }
        }
    }
}

/// A green moon in the player while the sleep timer runs: its time left on hover, and the timer's menu on a click.
struct SleepTimerBadge: View {
    @LocalState private var hovering = false

    var body: some View {
        let timer = SleepTimer.shared
        MenuButton(entries: { SleepTimerMenu.choices }) {
            PlayerIconImage(symbol: "moon.fill", size: 13)
                .foregroundStyle(PP.primary)
                .frame(width: 32, height: 32)
                .contentShape(Rectangle())
        }
        .fixedSize()
        .help("Sleep timer: \(timer.label ?? "")")
        .transition(.opacity)
    }
}

/// The volume in the player, as in Spotify: a speaker that mutes with a click and a thin bar that turns green under the
/// pointer, with its knob while it is dragged.
struct BarVolume: View {
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false
    @LocalState private var dragging = false
    /// The volume before muting, for the second click.
    @LocalState private var beforeMute: Double = 50

    var body: some View {
        let volume = model.groupVolume
        HStack(spacing: 6) {
            Button {
                if volume > 0 { beforeMute = volume; model.groupVolume = 0 } else { model.groupVolume = max(beforeMute, 10) }
            } label: {
                VolumeIcon(volume: volume)
                    .frame(width: 16, height: 16)
                    .foregroundStyle(PP.icon)
                    .frame(width: 22, height: 28, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .help(volume == 0 ? "Unmute" : "Mute")
            GeometryReader { geo in
                let width = max(1, geo.size.width)
                let filled = CGFloat(volume / 100) * width
                ZStack(alignment: .leading) {
                    Capsule().fill(Color.primary.opacity(0.2)).frame(height: 3)
                    Capsule().fill(hovering || dragging ? AnyShapeStyle(PP.primary) : AnyShapeStyle(Color.primary.opacity(0.8)))
                        .frame(width: filled, height: 3)
                }
                .frame(height: 3)
                .overlay(alignment: .leading) {
                    // As in Spotify: the knob shows as soon as the pointer is over the bar.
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
                        .onChanged { value in
                            dragging = true
                            model.groupVolume = Double(min(max(value.location.x / width, 0), 1) * 100).rounded()
                        }
                        .onEnded { _ in dragging = false }
                )
            }
            .frame(width: 92, height: 16)
            .animation(.easeOut(duration: 0.12), value: hovering || dragging)
            // `PP_VOLUME_HOVER=1` shows the bar as under the pointer, for screenshots.
            .onAppear { if Debug.active, ProcessInfo.processInfo.environment["PP_VOLUME_HOVER"] != nil { hovering = true } }
        }
        .help("Volume")
    }
}

/// The player: a glass capsule floating at the bottom of the content, laid out like Spotify's bar: the song on the left,
/// the controls with the position under them in the middle, and the buttons and volume on the right. The cover is round
/// so it sits concentric in the capsule: 68 high, 10 in, so a circle of 48. When the column is narrow (the queue open)
/// the volume and then the title step aside, so the capsule never runs over the queue.
struct FloatingPlayer: View {
    var body: some View {
        ViewThatFits(in: .horizontal) {
            capsule(volume: true)
            capsule(volume: false)
            capsule(volume: false, withTitle: false)
            capsule(volume: false, withTitle: false, narrow: true)
        }
    }

    private func capsule(volume: Bool, withTitle: Bool = true, narrow: Bool = false) -> some View {
        HStack(spacing: 18) {
            HStack(spacing: 12) {
                if PlayerModel.shared.current.id.isEmpty && Library.shared.arriving {
                    // Nothing from last time and the music still on its way: grey, not Not playing; the plus stays
                    // (Mark, 2026-12-13).
                    NowPlayingPlaceholder(withTitle: withTitle)
                } else if withTitle {
                    NowPlayingInfo(cover: 48, round: true)
                } else {
                    CoverArt(album: PlayerModel.shared.current.album, radius: 24).frame(width: 48, height: 48)
                }
                LikeButton(size: 17)
            }
            // Always as wide, whatever the song is called: the capsule never grows or shrinks with the title.
            .frame(width: withTitle ? 240 : nil, alignment: .leading)
            .frame(maxWidth: withTitle ? nil : 240, alignment: .leading)
            VStack(spacing: 2) {
                TransportButtons(modes: !narrow, roundPlay: true)
                InlinePosition()
            }
            .frame(width: narrow ? 230 : 340)
            PlayerSideButtons(volume: volume)
        }
        .padding(.leading, 10)
        .padding(.trailing, 14)
        .frame(height: 68)
        // Glass with a dark tint in dark mode (a light one in light), so the icons read over bright covers, closer to
        // Spotify's black bar.
        .glassEffect(.regular.tint(PP.adaptive(0xFFFFFF, 0x000000, opacityLight: 0.25, opacityDark: 0.45)), in: .capsule)
        .fixedSize(horizontal: true, vertical: false)
    }
}

// MARK: Lyrics

/// The lyrics over the content, across its whole width. The cover and the song are already in the player.
struct NowPlayingView: View {
    @Environment(PlayerModel.self) private var model
    /// With the sidebar gone the view starts under the traffic lights, so it keeps more room at the top and side.
    @AppStorage("lyrics.hideSidebar") private var sidebarHidden = true

    /// The song's chords as they are played now, for the row under the title.
    private var chordStrip: [String]? { ChordsModel.shared.shapes(for: model.current)?.chords }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 14) {
                Button { model.setFullPlayer(false) } label: {
                    PlayerIconImage(symbol: "chevron.down", size: 16).foregroundStyle(.primary)
                        .frame(width: 40, height: 40).contentShape(Circle())
                }
                .buttonStyle(.plain)
                .glassEffect(.regular.interactive(), in: Circle())
                .help("Close lyrics")
                // The song itself, title over artist, rather than the word Lyrics over both.
                VStack(alignment: .leading, spacing: 1) {
                    Text(model.current.title).font(.mix(14))
                    Text(model.current.artist).font(.mix(12)).foregroundStyle(PP.subdued)
                }
                .lineLimit(1)
                Spacer(minLength: 16)
                ChordControls(song: model.current)
                LyricsMore(song: model.current)
            }
            .padding(.bottom, 28)
            .onAppear { ChordsModel.shared.reload() }
            ScrollView {
                LyricsLines(size: 40)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.top, 12)
                    .padding(.bottom, 48)
            }
            .scrollIndicators(.never)
            // Lines fade out under the title (and under the row of chords) instead of being cut off by it.
            .mask {
                VStack(spacing: 0) {
                    if ChordsModel.shared.on, chordStrip != nil { Color.clear.frame(height: 30) }
                    LinearGradient(colors: [.clear, .black], startPoint: .top, endPoint: .bottom).frame(height: 36)
                    Color.black
                }
                .animation(.easeOut(duration: 0.22 * Motion.slow), value: ChordsModel.shared.on)
            }
            // The song's chords over the top of the lines, not above them, so turning chords on moves no line.
            .overlay(alignment: .topLeading) {
                if ChordsModel.shared.on, let chordStrip {
                    ChordStrip(chords: chordStrip).transition(.opacity)
                }
            }
        }
        // One column, left aligned inside but in the middle of the window, as in Spotify; on a narrow window it fills it.
        .frame(maxWidth: 820, alignment: .leading)
        .padding(.horizontal, sidebarHidden ? 56 : 28)
        .padding(.top, 28)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .ignoresSafeArea(.container, edges: .top)
        .background { CoverBackdrop(album: model.current.album).ignoresSafeArea(.all, edges: [.top, .bottom]).allowsHitTesting(false) }
    }
}

/// The cover, blurred far, under a material: the colour of the song without the picture.
struct CoverBackdrop: View {
    let album: Album
    @LocalState private var blurred: NSImage?

    var body: some View {
        ZStack {
            if album.art != nil {
                // The drawn covers of the sample music: blurred live, as before.
                CoverArt(album: album, radius: 0).scaledToFill().blur(radius: 70).opacity(0.5)
                Rectangle().fill(.regularMaterial)
            } else {
                // A blurred picture made once per cover (small, then stretched), over a solid ground: nothing is blurred
                // while the view opens or the lyrics run. A live blur of the whole window and a glass layer over what lay
                // behind it made opening stutter (Mark, 2026-11-27).
                PP.page
                if let blurred {
                    Image(nsImage: blurred).resizable().interpolation(.high).scaledToFill()
                        .opacity(0.55)
                        .transition(.opacity)
                }
                Color.black.opacity(0.25)
            }
        }
        .animation(Motion.fade, value: blurred == nil)
        .task(id: album.id) {
            guard album.art == nil, let cover = await CoverCache.shared.image(for: album) else { blurred = nil; return }
            blurred = await BlurredCover.make(from: cover, key: CoverCache.key(for: album))
        }
        .clipped()
        // Up to the top and bottom of the window, behind the floating player too, but not under the sidebar: the sidebar
        // keeps its own colour.
        .ignoresSafeArea(.all, edges: [.top, .bottom])
    }
}

/// A cover blurred into a soft wash for behind the full screen player: drawn small with Core Image, kept per cover.
enum BlurredCover {
    private nonisolated(unsafe) static let made = NSCache<NSString, NSImage>()

    static func make(from cover: NSImage, key: String) async -> NSImage? {
        if let done = made.object(forKey: key as NSString) { return done }
        guard let cg = cover.cgImage(forProposedRect: nil, context: nil, hints: nil) else { return nil }
        let image = await Task.detached(priority: .userInitiated) { () -> CGImage? in
            // 96 pixels across is plenty for something this soft, and quick to blur.
            let side: CGFloat = 96
            let small = CIImage(cgImage: cg).transformed(by: CGAffineTransform(scaleX: side / CGFloat(cg.width), y: side / CGFloat(cg.height)))
            let soft = small.clampedToExtent().applyingGaussianBlur(sigma: 7).cropped(to: small.extent)
            return CIContext(options: [.useSoftwareRenderer: false]).createCGImage(soft, from: small.extent)
        }.value
        guard let image else { return nil }
        let result = NSImage(cgImage: image, size: NSSize(width: image.width, height: image.height))
        made.setObject(result, forKey: key as NSString)
        return result
    }
}

// MARK: Full screen

/// The player for full screen: the cover large with everything you need under it, and the lyrics beside it.
struct FullScreenPlayer: View {
    @Environment(PlayerModel.self) private var model
    /// Lyrics beside the cover, or only the cover, large in the middle. Remembered for next time.
    @AppStorage("fullscreen.lyrics") private var showLyrics = true
    /// Whether the song that plays has lyrics; nil while that is being looked up.
    @LocalState private var hasLyrics: Bool?
    /// Holds keyboard focus while open, so the search field in the sidebar beneath does not draw its ring on top.
    @FocusState private var focused: Bool

    /// A song without lyrics shows the cover alone, as if the lyrics were switched off.
    private var lyricsShown: Bool { showLyrics && hasLyrics != false }

    var body: some View {
        let showLyrics = lyricsShown
        GeometryReader { geo in
            // With lyrics the cover shares the screen; without, it grows and moves to the middle.
            let cover = showLyrics ? min(geo.size.height * 0.52, geo.size.width * 0.34, 520) : min(geo.size.height * 0.62, geo.size.width * 0.5, 680)
            HStack(alignment: .center, spacing: showLyrics ? 72 : 0) {
                VStack(alignment: .leading, spacing: 22) {
                    CoverArt(album: model.current.album, radius: 12)
                        .frame(width: cover, height: cover)
                        .shadow(color: .black.opacity(0.3), radius: 30, y: 14)
                    // The check sits level with the artist, large like in Spotify's full screen player.
                    HStack(alignment: .bottom) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(model.current.title).titleFont(30)
                            Text(model.current.artist).font(.mix(16)).foregroundStyle(PP.subdued)
                        }
                        .lineLimit(1)
                        Spacer()
                        LikeButton(size: 30)
                    }
                    PositionSlider()
                    HStack {
                        Spacer()
                        TransportButtons(large: true)
                        Spacer()
                    }
                }
                .frame(width: cover)
                if showLyrics {
                    ScrollView {
                        LyricsLines(size: 36)
                            .padding(.vertical, 40)
                    }
                    .scrollIndicators(.never)
                    .frame(maxWidth: 620, maxHeight: cover + 180)
                    .mask(LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.1),
                                                 .init(color: .black, location: 0.9), .init(color: .clear, location: 1)],
                                         startPoint: .top, endPoint: .bottom))
                    .transition(.asymmetric(insertion: .move(edge: .trailing).combined(with: .opacity),
                                            removal: .move(edge: .trailing).combined(with: .opacity)))
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .background { CoverBackdrop(album: model.current.album) }
        .focusable()
        .focused($focused)
        .onAppear { focused = true }
        .onKeyPress(.escape) { model.setFullScreen(false); return .handled }
        .task(id: model.current.id) {
            let song = model.current
            let found: Bool = Library.shared.isSample ? true : (song.id.isEmpty ? false : await LyricsLoader.lyrics(for: song) != nil)
            withAnimation(Motion.morph) { hasLyrics = found }
        }
        .overlay(alignment: .topTrailing) {
            HStack(spacing: 10) {
                // Chords over the lyrics, as in the lyrics view, and the lyrics' own menu.
                if lyricsShown {
                    ChordControls(song: model.current).transition(.opacity)
                    LyricsMore(song: model.current).transition(.opacity)
                }
                // Lyrics on or off, in the accent while they show, like the lyrics button in the player.
                Button { withAnimation(Motion.morph) { self.showLyrics.toggle() } } label: {
                    PlayerIconImage(symbol: lyricsSymbol, size: 15, weight: .semibold)
                        .foregroundStyle(showLyrics ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
                        .frame(width: 40, height: 40).contentShape(Circle())
                }
                .buttonStyle(.plain)
                .glassEffect(.regular.interactive(), in: Circle())
                .disabled(hasLyrics == false)
                .opacity(hasLyrics == false ? 0.5 : 1)
                .help(hasLyrics == false ? "No lyrics for this song" : showLyrics ? "Hide lyrics" : "Show lyrics")
                Button { model.setFullScreen(false) } label: {
                    Image(systemName: "arrow.down.right.and.arrow.up.left").font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.primary).frame(width: 40, height: 40).contentShape(Circle())
                }
                .buttonStyle(.plain)
                .glassEffect(.regular.interactive(), in: Circle())
                .keyboardShortcut(.escape, modifiers: [])
                .help("Exit full screen")
            }
            // As far from the top of the window as from its side, whatever the title bar takes.
            .padding(24)
            .ignoresSafeArea(.container, edges: .top)
        }
    }
}

// MARK: Queue

/// What plays next, as a column on the right: a title with a close button, then roomy rows without lines.
/// The queue, as a column beside the page in the colour of the sidebar. Up Next shows the song that plays, the songs you
/// added and the rest of the list it came from; History the songs played before. Rows can be played, removed and dragged
/// into another order, and every change moves the rows around instead of jumping.
struct QueueInspector: View {
    @Environment(PlayerModel.self) private var model
    /// A scripted run can open on Recently played: PP_QUEUE_TAB=history.
    @LocalState private var tab: Tab = Debug.active && ProcessInfo.processInfo.environment["PP_QUEUE_TAB"] == "history" ? .history : .upNext
    /// Where a dragged song would land, for the green line Spotify shows there: "user:<id>" or "next:<id>" before that
    /// song, "user:end" or "next:end" at the end of that part.
    @LocalState private var dropTarget: String?
    /// Where the rows are, for the one right click area and the one drop area of the list.
    @LocalState private var places = RowPlaces()
    /// Places in Recently played opened past their first four songs, by day and place.
    @LocalState private var opened = Set<String>()

    enum Tab: String, CaseIterable, Identifiable {
        case upNext = "Queue", history = "Recently played"
        var id: String { rawValue }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            header
            Group {
                switch tab {
                case .upNext: upNext
                case .history: history
                }
            }
            .transition(.opacity)
        }
        .background(PP.libraryPanel)
        .animation(Motion.fade, value: tab)
    }

    /// As in Spotify: the two tabs are the title, with the more menu and the close button beside them.
    private var header: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 4) {
                QueueTabs(tab: $tab)
                Spacer()
                BarMenu(symbol: "ellipsis", label: "More") {
                    [
                        // A speaker taken over: not shuffled from here; Clear queue takes what comes after on the speaker.
                        .item("Shuffle Up Next", icon: .svg("shuffle"), disabled: model.upNext.count < 2 || Following.active) {
                            withAnimation(Motion.panel) { model.upNext.shuffle() }
                        },
                        .item("Clear queue", icon: .svg("trash"), disabled: model.userQueue.isEmpty && model.upNext.isEmpty) {
                            if let followed = Following.current { followed.clear(); return }
                            withAnimation(Motion.panel) { model.userQueue = []; model.upNext = [] }
                        },
                    ]
                }
                BarIcon(symbol: "xmark", label: "Close") { withAnimation(Motion.panel) { model.showQueue = false } }
            }
        }
        .padding(.leading, 20).padding(.trailing, 12)
        .padding(.top, 10)
        .padding(.bottom, 10)
    }

    // MARK: Up Next

    private var upNext: some View {
        // A list of our own rather than the system's: no blue frame around a row on a right click, and the rows move
        // with the same animation as everything else. Drag a song onto another to put it there.
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 2) {
                // Nothing to show until something plays, as in Spotify.
                if !model.current.id.isEmpty {
                    QueueHeading(text: "Now playing")
                    NowPlayingCard()
                }
                if !model.userQueue.isEmpty {
                    QueueHeading(text: "Next in queue") {
                        ShowAllButton(title: "Clear") { withAnimation(Motion.panel) { model.userQueue = [] } }
                            .help("Remove the songs you added")
                    }
                    ForEach(model.userQueue) { song in
                        QueueRow(song: song, remove: { remove(song, from: \.userQueue) },
                                 by: JamHost.shared.on ? model.userQueue.firstIndex(where: { $0.id == song.id }).flatMap { JamHost.shared.addedBy[$0] } : nil)
                            .draggable("user:" + song.id) { QueueDragPreview(song: song) }
                            .rowPlace("user:" + song.id, in: places, owner: QueueRow.owner(song)) {
                                SongMenu.entries(for: song, remove: { remove(song, from: \.userQueue) })
                            }
                            .overlay(alignment: .top) { DropLine(visible: dropTarget == "user:" + song.id) }
                    }
                    dropEnd("user:end")
                }
                if !model.upNext.isEmpty {
                    // Autoplay's songs come under Next up, as in Spotify, not under the list that ended; so does the queue
                    // of a speaker taken over, whose list has no name here.
                    QueueHeading(text: Following.active || model.playingFrom.isEmpty || model.autoplaying ? "Next up" : "Next from: \(model.playingFrom)")
                    ForEach(model.upNext) { song in
                        // On a speaker taken over a move or removal goes to the speaker's own queue (SonosFollower).
                        QueueRow(song: song, remove: { remove(song, from: \.upNext) }, by: JamGuest.shared.active ? guestBy(song) : nil)
                            .draggable("next:" + song.id) { QueueDragPreview(song: song) }
                            .rowPlace("next:" + song.id, in: places, owner: QueueRow.owner(song)) {
                                SongMenu.entries(for: song, remove: { remove(song, from: \.upNext) })
                            }
                            .overlay(alignment: .top) { DropLine(visible: dropTarget == "next:" + song.id) }
                    }
                    dropEnd("next:end")
                }
                if model.userQueue.isEmpty && model.upNext.isEmpty {
                    if let followed = Following.current {
                        QueueEmpty(symbol: "queue", title: followed.emptyQueue.title, text: followed.emptyQueue.text)
                    } else {
                        QueueEmpty(symbol: "queue", title: "Add to your queue",
                                   text: "Tap \u{2018}Add to queue\u{2019} from a track\u{2019}s menu to see it here", findButton: true)
                    }
                }
            }
            .onDrop(of: [.utf8PlainText], delegate: QueueDrop(landing: landing, target: $dropTarget, drop: drop))
            .rowMenus(places)
            .padding(.horizontal, 12)
            .padding(.bottom, 90)
            .background(SteadySideways())
        }
        .modifier(QueueScrolling())
        .scrollIndicators(.automatic)
        // A song let go anywhere else in the queue (between rows, on a heading) stays where it was, and the drop counts:
        // a drop nothing takes makes macOS slide the little label back to where it came from before it goes, which
        // looked like it hung on after letting go (Mark, 2026-12-06).
        .dropDestination(for: String.self) { items, _ in
            dropTarget = nil
            return items.first.map { $0.hasPrefix("user:") || $0.hasPrefix("next:") } ?? false
        }
        // Not while it scrolls: the next song starting then left a hole at the top and slid rows over each other.
        .transaction(value: model.userQueue) { $0.animation = ListScroll.shared.queueMoving ? nil : Motion.panel }
        .transaction(value: model.upNext) { $0.animation = ListScroll.shared.queueMoving ? nil : Motion.panel }
    }

    /// Who added a song of the Jam this Mac is in, by its place under Next up.
    private func guestBy(_ song: Song) -> JamBy? {
        guard let index = model.upNext.firstIndex(where: { $0.id == song.id }), JamGuest.shared.aheadBy.indices.contains(index) else { return nil }
        return JamGuest.shared.aheadBy[index]
    }

    /// A dragged song lands before the song it was dropped on, in that part of the queue, or at its end.
    private func move(_ payload: String?, before target: Song?, in list: ReferenceWritableKeyPath<PlayerModel, [Song]>) -> Bool {
        dropTarget = nil
        guard let payload, let colon = payload.firstIndex(of: ":") else { return false }
        let from: ReferenceWritableKeyPath<PlayerModel, [Song]> = payload.hasPrefix("user:") ? \.userQueue : \.upNext
        let id = String(payload[payload.index(after: colon)...])
        // Let go on itself: nothing moves, but the drop counts, so the label goes at once.
        if id == target?.id { return true }
        // A speaker taken over: the speaker's queue changes, and the app that filled it follows.
        if let followed = Following.current {
            followed.move(id, before: target?.id)
            return true
        }
        guard let song = model[keyPath: from].first(where: { $0.id == id }) else { return false }
        // A short, firm move into place: a slow spring here made the drop feel sluggish.
        withAnimation(.easeOut(duration: 0.18)) {
            model[keyPath: from].removeAll { $0.id == id }
            let index = target.flatMap { t in model[keyPath: list].firstIndex { $0.id == t.id } } ?? model[keyPath: list].count
            model[keyPath: list].insert(song, at: index)
        }
        return true
    }

    /// The part of the queue a song can land in at a height in the list: "user:<id>" or "next:<id>" before that song,
    /// "user:end" or "next:end" at the end of that part; nil on a heading.
    private func landing(at y: CGFloat) -> String? {
        places.row(at: y, gap: 2) { $0.hasPrefix("user:") || $0.hasPrefix("next:") }?.key
    }

    /// Let go at a landing.
    private func drop(_ payload: String?, at landing: String) -> Bool {
        let list: ReferenceWritableKeyPath<PlayerModel, [Song]> = landing.hasPrefix("user:") ? \.userQueue : \.upNext
        let id = String(landing.dropFirst(5))
        return move(payload, before: id == "end" ? nil : model[keyPath: list].first { $0.id == id }, in: list)
    }

    /// Room under the last song of a part to drop a song at its end, with the line at its top.
    private func dropEnd(_ key: String) -> some View {
        Color.clear
            .frame(height: 14)
            .rowPlace(key, in: places)
            .overlay(alignment: .top) { DropLine(visible: dropTarget == key) }
    }

    private func remove(_ song: Song, from list: ReferenceWritableKeyPath<PlayerModel, [Song]>) {
        if let followed = Following.current, list == \PlayerModel.upNext { followed.remove(song.id); return }
        withAnimation(Motion.panel) { model[keyPath: list].removeAll { $0.id == song.id } }
    }

    // MARK: History

    /// Everything you played, kept over launches: each song once, at its last play here or in another app (Navidrome),
    /// by day, newest first, as SpotCopy's Recents (Mark, 2026-12-02). Songs played from a playlist, album, mix or radio
    /// show under it that day, four at first and the rest behind "more songs"; songs played on their own stand alone.
    /// A click on a song plays it from its album, a click on a place opens it.
    private var history: some View {
        let listened = ListenHistory.shared
        let entries = listened.entries
        let songs = Dictionary(entries.map { ($0.song.id, $0.song) }, uniquingKeysWith: { first, _ in first })
        // Each place looked up once; one that is gone (a playlist removed, a radio of another day) leaves its songs alone.
        var sources: [String: HistorySource] = [:]
        var missing = Set<String>()
        let days = PlayHistory.blocks(entries.map { PlayHistory.Entry(id: $0.song.id, at: $0.at) }) { id in
            guard let key = listened.source(of: id), !missing.contains(key) else { return nil }
            if sources[key] != nil { return key }
            guard let place = HistorySource.find(key) else { missing.insert(key); return nil }
            sources[key] = place
            return key
        }
        // One flat list with one view for each row, so only the rows in sight are made: with a list in a list for every day
        // and place, scrolling fast had to work out everything above it first.
        var rows: [HistoryRow] = []
        for day in days {
            rows.append(.heading(day.day))
            for block in day.blocks {
                let found = block.entries.compactMap { songs[$0.id] }
                guard let key = block.source, let place = sources[key], !found.isEmpty else {
                    rows += found.map { .song($0, tree: .none) }
                    continue
                }
                let blockKey = day.day + "|" + key
                let shown = opened.contains(blockKey) ? found : Array(found.prefix(4))
                let more = found.count - shown.count
                rows.append(.place(place, key: blockKey))
                rows += shown.enumerated().map { .song($1, tree: more == 0 && $0 == shown.count - 1 ? .last : .middle) }
                if more > 0 { rows.append(.more(more, key: blockKey)) }
            }
        }
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: HistoryRow.gap) {
                if rows.isEmpty {
                    QueueEmpty(symbol: "queue", title: "Nothing played yet", text: "Songs you played show up here.")
                } else {
                    ForEach(rows) { row in
                        VStack(alignment: .leading, spacing: 0) { historyRow(row) }
                    }
                }
            }
            .rowMenus(places)
            .padding(.horizontal, 12)
            .padding(.bottom, 90)
            .background(SteadySideways())
        }
        .modifier(QueueScrolling())
    }

    @ViewBuilder private func historyRow(_ row: HistoryRow) -> some View {
        switch row {
        case .heading(let day): QueueHeading(text: day)
        case .place(let place, _):
            // No menu of its own: a right click does nothing, rather than opening it as a click does.
            HistorySourceRow(place: place).rowPlace(row.id, in: places) { [] }
        case .song(let song, let tree):
            QueueRow(song: song, play: { playFromAlbum(song) }, playing: song.id == model.current.id, tree: tree, songLabel: tree == .none)
                .rowPlace(row.id, in: places, owner: QueueRow.owner(song)) { SongMenu.entries(for: song) }
        case .more(let count, let key): MoreSongsButton(count: count) { opened.insert(key) }
        }
    }

    /// From its album, so what comes after is the rest of the album, as on Android.
    private func playFromAlbum(_ song: Song) {
        let album = Library.shared.songs(for: .album(song.album.id))
        model.play(song, in: album.contains { $0.id == song.id } ? album : [song])
    }
}

private extension View {
    /// The queue's lists: no separators, no backgrounds of their own, rows close to the edges of the column.
    func queueListStyle() -> some View {
        self.listStyle(.plain)
            .scrollContentBackground(.hidden)
            .listSectionSeparator(.hidden)
            .environment(\.defaultMinListRowHeight, 1)
    }
}

/// The one drop area of the queue. It follows a dragged song from row to row for the green line, and lets it land there.
private struct QueueDrop: DropDelegate {
    let landing: (CGFloat) -> String?
    @Binding var target: String?
    let drop: (String?, String) -> Bool

    func dropEntered(info: DropInfo) { follow(info) }

    func dropUpdated(info: DropInfo) -> DropProposal? {
        follow(info)
        return DropProposal(operation: .copy)
    }

    func dropExited(info: DropInfo) { target = nil }

    func performDrop(info: DropInfo) -> Bool {
        let place = landing(info.location.y)
        target = nil
        guard let provider = info.itemProviders(for: [.utf8PlainText]).first else { return false }
        // On a heading it stays where it was, and the drop counts (see the drop on the whole queue).
        guard let place else { return true }
        _ = provider.loadObject(ofClass: String.self) { payload, _ in
            Task { @MainActor in _ = drop(payload, place) }
        }
        return true
    }

    private func follow(_ info: DropInfo) {
        let place = landing(info.location.y)
        if place != target { target = place }
    }
}

/// Notes that the queue or Recently played scrolls, so its rows leave the pointer alone meanwhile (as the big lists do).
private struct QueueScrolling: ViewModifier {
    func body(content: Content) -> some View {
        content
            .onScrollPhaseChange { _, phase in
                ListScroll.shared.queueMoving = phase != .idle
                ListScroll.shared.moving = phase != .idle
            }
            .onDisappear {
                ListScroll.shared.queueMoving = false
                ListScroll.shared.moving = false
            }
    }
}

/// One row of Recently played: a day, a place songs were played from, a song (joined to the place above it, or on its own)
/// or the button for the rest of a place's songs.
private enum HistoryRow: Identifiable {
    case heading(String)
    case place(HistorySource, key: String)
    case song(Song, tree: TreeLine)
    case more(Int, key: String)

    /// The room between two rows.
    static let gap: CGFloat = 2

    var id: String {
        switch self {
        case .heading(let day): "day:" + day
        case .place(_, let key): "place:" + key
        // Every song is in the list once.
        case .song(let song, _): "song:" + song.id
        case .more(_, let key): "more:" + key
        }
    }
}

private extension TreeLines {
    /// In Recently played: down from the middle of the place's cover (48, 8 in from the edge) to the covers under it.
    static func history(_ kind: TreeLine) -> TreeLines {
        TreeLines(kind: kind, x: 32, from: 60, to: HistorySource.indent + 4, middle: nil, gap: HistoryRow.gap)
    }
}

/// A heading between the parts of the queue. A list row, not a section header: those stay on top with a band of their own.
struct QueueHeading<Trailing: View>: View {
    let text: String
    var trailing: Trailing

    init(text: String, @ViewBuilder trailing: () -> Trailing) {
        self.text = text
        self.trailing = trailing()
    }

    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            // As in Spotify: the headings bold and white.
            Text(text).font(.mix(16, .bold)).lineLimit(1)
            Spacer(minLength: 8)
            trailing.font(.mix(14, .bold))
        }
        .padding(.top, 16).padding(.bottom, 6).padding(.horizontal, 8)
        .listRowSeparator(.hidden)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets(top: 0, leading: 12, bottom: 0, trailing: 12))
        .moveDisabled(true)
    }
}

extension QueueHeading where Trailing == EmptyView {
    init(text: String) { self.init(text: text) { EmptyView() } }
}

/// The song that plays now, a little larger than the rows under it, on a soft card.
struct NowPlayingCard: View {
    @Environment(PlayerModel.self) private var model

    @LocalState private var hovering = false

    /// As in Spotify: a row like the ones under it, the title green; the more button under the pointer.
    var body: some View {
        let song = model.current
        // Lit under the pointer and while its menu is open.
        let lit = hovering || MenuPresenter.shared.owner == "now:" + song.id
        HStack(spacing: 12) {
            CoverArt(album: song.album, radius: 4).frame(width: 48, height: 48)
            VStack(alignment: .leading, spacing: 2) {
                Text(song.title).font(.mix(16)).foregroundStyle(.tint)
                LinkText(song.artist) { model.go(.artist(song.artist)) }.font(.mix(14)).foregroundStyle(PP.subdued)
            }
            .lineLimit(1)
            Spacer(minLength: 4)
            if !song.id.isEmpty { QueueMore(song: song, owner: "now:" + song.id).opacity(lit ? 1 : 0) }
        }
        // Its own identity, so a song that plays and is also queued shows in both places instead of one blank row.
        .id("now-" + song.id)
        .transition(.opacity)
        .padding(.horizontal, 8).padding(.vertical, 8)
        .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(lit ? 0.1 : 0)))
        .contentShape(Rectangle())
        .onHover { hovering = $0 && !Debug.active }
        // At once under the pointer, as Spotify's rows.
        .animation(nil, value: lit)
        .spotContextMenu(owner: "now:" + song.id) { song.id.isEmpty ? [] : SongMenu.entries(for: song) }
        .animation(Motion.fade, value: song.id)
        .listRowSeparator(.hidden)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets(top: 2, leading: 12, bottom: 2, trailing: 12))
        .moveDisabled(true)
    }
}

/// One song in the queue, as in Spotify: cover, title, artist. Under the pointer a light grey round, a play triangle on the
/// cover and the more button at the end (with Remove from Queue). A double click plays it too; drag it to move it.
struct QueueRow: View {
    let song: Song
    var remove: (() -> Void)? = nil
    var play: (() -> Void)? = nil
    /// In Recently played: the song that plays now has a green title.
    var playing = false
    /// In Recently played, under the place it was played from: set in and smaller, with the line that joins it to the place.
    var tree: TreeLine = .none
    /// In Recently played, a song played on its own: "Song • artist".
    var songLabel = false
    /// In a Jam: who added it, as a round letter at the end of the row.
    var by: JamBy? = nil
    @Environment(PlayerModel.self) private var model
    @LocalState private var pointer = false

    private var under: Bool { tree != .none }
    /// The name of its menu, which keeps the row lit while it is open.
    static func owner(_ song: Song) -> String { "queue:" + song.id }
    private var menuOwner: String { Self.owner(song) }
    /// Under the pointer, but not while the queue scrolls: then every row passing by would light up for a moment.
    private var hovering: Bool { pointer && !ListScroll.shared.moving }
    /// Lit under the pointer and while its menu is open, as Spotify's rows.
    private var lit: Bool { hovering || MenuPresenter.shared.owner == menuOwner }
    /// Its link, more button and tooltip are there only to use, as in the big lists (TrackRow): the other rows look the same
    /// without them and scroll far lighter.
    private var live: Bool { lit || Debug.liveRows }

    var body: some View {
        HStack(spacing: 12) {
            Button(action: playIt) {
                CoverArt(album: song.album, radius: 4).frame(width: under ? 40 : 48, height: under ? 40 : 48)
                    .overlay {
                        if hovering {
                            ZStack {
                                Color.black.opacity(0.5)
                                PlayGlyph().fill(Color.white).frame(width: 15, height: 17.5).offset(x: 1)
                            }
                            .clipShape(RoundedRectangle(cornerRadius: 4, style: .continuous))
                            .transition(.opacity)
                        }
                    }
            }
            .buttonStyle(PressStyle())
            .help(live ? "Play \(song.title)" : "")
            VStack(alignment: .leading, spacing: 2) {
                Text(song.title).font(.mix(under ? 15 : 16)).foregroundStyle(playing ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
                HStack(spacing: 0) {
                    if songLabel { Text("Song \u{2022} ") }
                    LinkText(song.artist, live: live) { model.go(.artist(song.artist)) }
                }
                .font(.mix(under ? 13 : 14)).foregroundStyle(PP.subdued)
            }
            .lineLimit(1)
            Spacer(minLength: 4)
            JamAddedMark(by: by)
            ZStack { if live { QueueMore(song: song, remove: remove, owner: menuOwner).opacity(lit ? 1 : 0) } }
                .frame(width: 26, height: 26)
        }
        .padding(.horizontal, 8).padding(.vertical, under ? 4 : 8)
        .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(lit ? 0.1 : 0)))
        .contentShape(Rectangle())
        .padding(.leading, under ? HistorySource.indent : 0)
        .background { TreeLines.history(tree) }
        .onTapGesture(count: 2, perform: playIt)
        .onHover { pointer = $0 && !Debug.active }
        .onAppear { if Debug.hovered(song.title) { pointer = true } }
        // At once under the pointer, as Spotify's rows.
        .animation(nil, value: hovering)
        // Its right click is the list's (rowPlace).
        // A song taken out slides away to the right; one that comes in only fades, so a row scrolled into view while the
        // queue changes does not come sliding from the side.
        .transition(.asymmetric(insertion: .opacity, removal: .move(edge: .trailing).combined(with: .opacity)))
        .listRowSeparator(.hidden)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets(top: 1, leading: 12, bottom: 1, trailing: 12))
    }

    /// A song in the queue plays from its place in the queue, so what lies before it counts as passed.
    private func playIt() {
        if let play { play() } else { Playback.shared.jump(to: song.id) }
    }
}

/// A place songs were played from, as Recently played shows it above them: a playlist, album, artist, mix or radio.
struct HistorySource {
    let route: Route
    let title: String
    let subtitle: String
    let art: Artwork

    /// How far the songs under it are set in.
    static let indent: CGFloat = 40

    /// The place of a route key, as Your Library shows it, or a mix or radio; nil when it is gone.
    @MainActor static func find(_ key: String) -> HistorySource? {
        if let item = LibraryItem.all.first(where: { $0.route.key == key }) {
            return HistorySource(route: item.route, title: item.title, subtitle: item.subtitle, art: item.art)
        }
        let library = Library.shared
        if let mix = library.historyMixes.first(where: { Route.mix($0.id).key == key }) {
            return HistorySource(route: .mix(mix.id), title: mix.title, subtitle: mix.id.hasPrefix("radio-") ? "Radio" : "Mix", art: mix.artwork)
        }
        // An album or artist that is not in Your Library.
        switch Route(script: key) {
        case .album(let id)?:
            guard let album = library.albums.first(where: { $0.id == id }) else { return nil }
            return HistorySource(route: .album(id), title: album.title, subtitle: "Album \u{2022} \(album.artist)", art: .album(album))
        case .artist(let name)?:
            guard let album = library.albums.first(where: { $0.artist == name }) ?? library.songs.first(where: { $0.artist == name })?.album else { return nil }
            return HistorySource(route: .artist(name), title: name, subtitle: "Artist", art: .artist(album))
        default:
            return nil
        }
    }
}

/// The line of a place in Recently played: its cover, name and kind, as the rows under it. A click opens it, a double
/// click plays it.
struct HistorySourceRow: View {
    let place: HistorySource
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false
    /// Not while the list scrolls, as the songs under it.
    private var lit: Bool { hovering && !ListScroll.shared.moving }

    var body: some View {
        HStack(spacing: 12) {
            ArtworkView(art: place.art, radius: 4).frame(width: 48, height: 48)
            VStack(alignment: .leading, spacing: 2) {
                Text(place.title).font(.mix(16))
                Text(place.subtitle).font(.mix(14)).foregroundStyle(PP.subdued)
            }
            .lineLimit(1)
            Spacer(minLength: 4)
        }
        .padding(.horizontal, 8).padding(.vertical, 8)
        .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(lit ? 0.1 : 0)))
        .background { TreeLines.history(.group) }
        .contentShape(Rectangle())
        .onTapGesture(count: 2) { model.play(Library.shared.songs(for: place.route)) }
        .onTapGesture { model.go(place.route) }
        .onHover { hovering = $0 && !Debug.active }
        .animation(nil, value: lit)
        .help(lit ? place.title : "")
    }
}

/// "+ 3 more songs" under the first four songs of a place in Recently played: shows the rest.
struct MoreSongsButton: View {
    let count: Int
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        Button(action: action) {
            Text("+ \(count) more " + (count == 1 ? "song" : "songs"))
                .font(.mix(14))
                .foregroundStyle(hovering ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.subdued))
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 && !Debug.active }
        .frame(height: 28)
        .padding(.leading, HistorySource.indent + 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background { TreeLines.history(.last) }
        .padding(.bottom, 4)
    }
}

/// Spotify's green line between the rows where a dragged song will land.
struct DropLine: View {
    let visible: Bool

    var body: some View {
        Capsule()
            .fill(PP.primary)
            .frame(height: 2)
            .padding(.horizontal, 8)
            .offset(y: -1)
            .opacity(visible ? 1 : 0)
            .animation(.easeOut(duration: 0.08), value: visible)
            .allowsHitTesting(false)
    }
}

/// What hangs under the pointer while a song is dragged in the queue: small and light, as Spotify's, instead of a picture
/// of the whole row.
struct QueueDragPreview: View {
    let song: Song

    var body: some View {
        HStack(spacing: 8) {
            CoverArt(album: song.album, radius: 3).frame(width: 24, height: 24)
            Text(song.title).font(.mix(12, .bold)).lineLimit(1)
        }
        .padding(.leading, 5).padding(.trailing, 10).padding(.vertical, 5)
        .background(RoundedRectangle(cornerRadius: 6, style: .continuous).fill(Color(white: 0.16)))
        .foregroundStyle(.white)
    }
}

/// The three dots at the end of a queue row: the song's menu, and Remove from Queue where it can be taken out.
struct QueueMore: View {
    let song: Song
    var remove: (() -> Void)? = nil
    var owner: String? = nil
    @LocalState private var hovering = false

    var body: some View {
        MenuButton(owner: owner, entries: { SongMenu.entries(for: song, remove: remove) }) {
            PlayerIconImage(symbol: "ellipsis", size: 14)
                .foregroundStyle(hovering ? PP.iconHover : PP.icon)
                .frame(width: 26, height: 26)
                .contentShape(Rectangle())
        }
        .fixedSize()
        .onHover { hovering = $0 }
        .help("More options for \(song.title)")
    }
}

/// What an empty part of the queue says, calmly, in the middle of the column.
struct QueueEmpty: View {
    let symbol: String
    let title: String
    let text: String
    /// Spotify's white button under it: Find something to play goes to Search.
    var findButton = false

    var body: some View {
        VStack(spacing: 8) {
            SpotifyIcon(name: symbol).fill(style: FillStyle(eoFill: true)).frame(width: 32, height: 32).foregroundStyle(PP.subdued)
                .padding(.bottom, 8)
            Text(title).font(.mix(24, .bold)).multilineTextAlignment(.center)
            Text(text).font(.mix(16)).foregroundStyle(PP.subdued).multilineTextAlignment(.center)
            if findButton {
                Button("Find something to play") { PlayerModel.shared.go(.search) }
                    .buttonStyle(FindButtonStyle())
                    .padding(.top, 16)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 40).padding(.horizontal, 16)
        .listRowSeparator(.hidden)
        .listRowBackground(Color.clear)
        .moveDisabled(true)
    }
}

/// Spotify's white pill: 48 high, 16 bold black, a little larger under the pointer.
struct FindButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.mix(16, .bold))
            .foregroundStyle(Color.black)
            .padding(.horizontal, 32)
            .frame(height: 48)
            .background(Capsule().fill(Color.white))
            .contentShape(Capsule())
            .hoverLift()
            .scaleEffect(configuration.isPressed ? pressedScale : 1)
    }
}

// MARK: Right click and song info

/// What you can do with a song, on a right click anywhere a song is shown and behind its three dots.
@MainActor
enum SongMenu {
    /// Mark's order, the same as SpotCopy's on Android: Liked Songs, a playlist, the queue, the album, the artist, Share
    /// and the sleep timer. Song Info, which only the Mac has, comes last, then Remove from Queue in the queue. Spotify's
    /// letters on the right.
    static func entries(for song: Song, remove: (() -> Void)? = nil, lyrics: Bool = false, playlist: PlaylistPlace? = nil) -> [MenuEntry] {
        let model = PlayerModel.shared
        let liked = model.likedIDs.contains(song.id)
        let onServer = song.source.serverID != nil && Library.shared.client != nil
        // In someone's Jam: Add to the Jam first, for any song (the host's, or one of yours they may have).
        let jam: [MenuEntry] = JamGuest.shared.active && !song.isSpotify
            ? [.item("Add to \(JamWire.title(JamGuest.shared.host ?? ""))", icon: .svg("m_addqueue"), shortcut: "Q") { JamGuest.shared.add([song]) }] : []
        // A song a taken-over speaker plays, not in the library: only Share and the sleep timer.
        if song.isFromSpeaker {
            return jam + [.item("Share", icon: .svg("share"), shortcut: "S") { Share.text(Share.text(for: song)) }, SleepTimerMenu.entry]
        }
        if !jam.isEmpty {
            return jam + [
                .item(liked ? "Remove from Liked Songs" : "Add to Liked Songs", icon: .likedCover, shortcut: "L") { model.setLiked(song, !liked) },
                .item("Go to album", icon: .svg("album"), shortcut: "A") { model.go(.album(song.album.id)) },
                .item("Go to artist", icon: .svg("artist"), shortcut: "⌥A") { model.go(.artist(song.artist)) },
                .item("Share", icon: .svg("share"), shortcut: "S") { Share.text(Share.text(for: song)) },
            ]
        }
        // A Spotify song has no album, artist or likes here, and never goes to Navidrome: only the queue and Share.
        if song.isSpotify {
            var entries: [MenuEntry] = [
                .item("Add to queue", icon: .svg("m_addqueue"), shortcut: "Q") { model.addToQueue([song]) },
                .item("Share", icon: .svg("share"), shortcut: "S") { Share.text(Share.text(for: song)) },
                SleepTimerMenu.entry,
            ]
            if let remove { entries += [.divider, .item("Remove from queue", icon: .svg("trash"), shortcut: "⌥Q", action: remove)] }
            return entries
        }
        var entries: [MenuEntry] = [
            .item(liked ? "Remove from Liked Songs" : "Add to Liked Songs", icon: .likedCover, shortcut: "L") { model.setLiked(song, !liked) },
            // Shown, but greyed: adding would change the playlists on the server.
            .submenu("Add to playlist", icon: .svg("add"), shortcut: "P", disabled: !onServer,
                     help: song.source.serverID == nil ? "This song is only on this Mac, so it can't go into a Navidrome playlist." : nil) {
                playlists(for: song)
            },
        ]
        // On the page of your own playlist, as Spotify's song menu there.
        if let playlist, Library.shared.canEdit(playlistID: playlist.id) {
            entries.append(.item("Remove from this playlist", icon: .svg("trash")) {
                Task { await Library.shared.removeFromPlaylist(song, playlistID: playlist.id, place: playlist.place) }
            })
        }
        entries += [
            .item("Add to queue", icon: .svg("m_addqueue"), shortcut: "Q") { model.addToQueue([song]) },
            .item("Go to album", icon: .svg("album"), shortcut: "A") { model.go(.album(song.album.id)) },
            .item("Go to artist", icon: .svg("artist"), shortcut: "⌥A") { model.go(.artist(song.artist)) },
            // As SpotCopy's: a radio made from this song, from your own library.
            .item("Go to song radio", icon: .svg("m_radio"), disabled: Library.shared.isSample || Library.shared.song(id: song.id) == nil) {
                Task { await Library.shared.openRadio(song: song) }
            },
            .item("Share", icon: .svg("share"), shortcut: "S") { Share.text(Share.text(for: song)) },
            SleepTimerMenu.entry,
            .divider,
        ]
        // Generate chords in the three dots of every song without chords, not only in the lyrics' menu (Mark, 2026-12-02:
        // "per nummer in de drie puntjes"): the chord tool on this Mac makes them in the background.
        let maker = ChordMaker.shared
        if maker.canMake(song), ChordsModel.shared.entry(for: song) == nil {
            if maker.isMaking(song) {
                entries.append(.item("Stop generating chords", icon: .custom(AnyView(Image(systemName: "stop.circle").font(.system(size: 13, weight: .medium))))) {
                    maker.stop(song)
                })
            } else {
                entries.append(.item("Generate chords", icon: .custom(AnyView(Image(systemName: "wand.and.stars").font(.system(size: 13, weight: .medium))))) {
                    maker.make(song)
                })
            }
        }
        // The other chords items only in the menu of the lyrics (Mark, 2026-11-30), and one of two: a song without chords
        // has Add chords; a song with chords has Edit chords, its history and Remove chords.
        if lyrics {
            // Chords the chord tool made wait for your yes before they are in Songs with chords (as on the phone).
            if ChordsModel.shared.entry(for: song)?.auto == true {
                entries.append(.item("Approve chords", icon: .custom(AnyView(Image(systemName: "checkmark.square").font(.system(size: 13, weight: .medium))))) {
                    ChordsModel.shared.approve(song)
                })
            }
            if ChordsModel.shared.sheet(for: song) != nil {
                // Ultimate Guitar's Simplify: the plain chords instead of sevenths, sus and slash chords, on or off, kept
                // per song (Mark, 2026-12-26), whenever the song has chords (in this menu rather than as a button: Mark, 2026-12-01). Its own
                // icon, not a check, so Off never looks on (Mark, 2026-12-02); while it is on the row is green with a check
                // on the right, as Spotify marks the chosen one.
                let simple = ChordsModel.shared.simplify(for: song)
                entries.append(.item(simple ? "Simplify chords \u{2022} On" : "Simplify chords \u{2022} Off",
                                     icon: .custom(AnyView(Image(systemName: "line.3.horizontal.decrease").font(.system(size: 13, weight: .medium)))),
                                     checked: simple) {
                    ChordsModel.shared.setSimplify(!simple, for: song)
                })
            }
            if ChordsModel.shared.entry(for: song) != nil {
                entries.append(.item("Edit chords", icon: .svg("add")) { ChordsModel.shared.edit(song) })
                if !ChordsModel.shared.versions(for: song).isEmpty {
                    entries.append(.item("Chord history", icon: .custom(AnyView(Image(systemName: "clock.arrow.circlepath").font(.system(size: 13, weight: .medium))))) {
                        ChordsModel.shared.history = song
                    })
                }
                entries.append(.item("Remove chords", icon: .svg("trash")) { ChordsModel.shared.remove(for: song) })
            } else {
                entries.append(.item("Add chords", icon: .svg("plus")) { ChordsModel.shared.edit(song) })
            }
        }
        entries += [
            .divider,
            .item("Song Info", icon: .svg("info")) { model.infoSong = song },
        ]
        if let remove {
            entries += [.divider, .item("Remove from queue", icon: .svg("trash"), shortcut: "⌥Q", action: remove)]
        }
        return entries
    }

    /// As Spotify's: New playlist first, then the playlists; one that has the song already is greyed.
    private static func playlists(for song: Song) -> [MenuEntry] {
        var entries: [MenuEntry] = [.item("New playlist", icon: .svg("plus")) { NewPlaylistPrompt.ask(for: song) }]
        let lists = Library.shared.playlists
        if !lists.isEmpty { entries.append(.divider) }
        for list in lists {
            entries.append(.item(list.title, disabled: list.songs.contains { $0.id == song.id }) {
                Task { await Library.shared.setInPlaylist(song, playlistID: list.id, on: true) }
            })
        }
        return entries
    }
}

/// The sleep timer's choices, in the song menu and behind the moon in the player: Spotify's minutes and End of track, and
/// Turn off with the time left while it runs.
@MainActor
enum SleepTimerMenu {
    static var entry: MenuEntry {
        .submenu(SleepTimer.shared.label.map { "Sleep timer: \($0)" } ?? "Sleep timer", icon: .svg("m_sleep")) { choices }
    }

    static var choices: [MenuEntry] {
        let timer = SleepTimer.shared
        var entries: [MenuEntry] = []
        if let left = timer.label {
            entries += [.item("Turn off timer (\(left))") { timer.off() }, .divider]
        }
        for minutes in SleepTimer.minutes {
            entries.append(.item(minutes == 60 ? "1 hour" : "\(minutes) minutes") { timer.start(minutes: minutes) })
        }
        entries.append(.item("End of track") { timer.endOfTrack() })
        return entries
    }
}

/// A song's place in a playlist of the page it is on: the playlist, and its place there when the page shows the
/// playlist's own order (otherwise found by the song).
struct PlaylistPlace: Hashable {
    let id: String
    let place: Int?
}

/// Spotify's Edit details and Delete for your own playlist, asked in the system's own small sheets, as New playlist is.
@MainActor
enum PlaylistPrompts {
    static func editDetails(id: String) {
        guard let details = Library.shared.details(ofPlaylist: id) else { return }
        let alert = NSAlert()
        alert.messageText = "Edit details"
        let name = NSTextField(string: details.name)
        name.placeholderString = "Add a name"
        let comment = NSTextField(string: details.comment)
        comment.placeholderString = "Add an optional description"
        let stack = NSStackView(views: [name, comment])
        stack.orientation = .vertical
        stack.spacing = 8
        stack.frame = NSRect(x: 0, y: 0, width: 260, height: 56)
        for field in [name, comment] { field.widthAnchor.constraint(equalToConstant: 260).isActive = true }
        alert.accessoryView = stack
        alert.addButton(withTitle: "Save")
        alert.addButton(withTitle: "Cancel")
        alert.window.initialFirstResponder = name
        guard alert.runModal() == .alertFirstButtonReturn else { return }
        let newName = name.stringValue.trimmingCharacters(in: .whitespaces)
        let newComment = comment.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !newName.isEmpty, newName != details.name || newComment != details.comment else { return }
        Task { await Library.shared.editPlaylist(id: id, name: newName, comment: newComment) }
    }

    /// Asks first: on Navidrome it is gone for good, in every app.
    static func delete(id: String) {
        guard let details = Library.shared.details(ofPlaylist: id) else { return }
        let alert = NSAlert()
        alert.messageText = "Delete \u{201C}\(details.name)\u{201D}?"
        alert.informativeText = "It is deleted on your Navidrome server, so it is gone in every app. This can\u{2019}t be undone."
        alert.addButton(withTitle: "Delete").hasDestructiveAction = true
        alert.addButton(withTitle: "Cancel")
        guard alert.runModal() == .alertFirstButtonReturn else { return }
        Task { await Library.shared.deletePlaylist(id: id) }
    }

    /// The two items, for the menus of your own playlist.
    static func entries(for id: String) -> [MenuEntry] {
        guard Library.shared.canEdit(playlistID: id) else { return [] }
        return [
            .item("Edit details", icon: .svg("pencil")) { editDetails(id: id) },
            .item("Delete", icon: .svg("trash")) { delete(id: id) },
        ]
    }
}

/// Asks for a name, then makes a playlist on Navidrome with the song in it.
@MainActor
enum NewPlaylistPrompt {
    static func ask(for song: Song) {
        let alert = NSAlert()
        alert.messageText = "New playlist"
        alert.informativeText = "With \(song.title) in it."
        let field = NSTextField(frame: NSRect(x: 0, y: 0, width: 240, height: 24))
        field.placeholderString = "Playlist name"
        alert.accessoryView = field
        alert.addButton(withTitle: "Create")
        alert.addButton(withTitle: "Cancel")
        alert.window.initialFirstResponder = field
        guard alert.runModal() == .alertFirstButtonReturn else { return }
        let name = field.stringValue.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return }
        Task { await Library.shared.createPlaylist(named: name, with: song) }
    }
}

/// The details of one song, in a sheet with the system's own form rows.
struct SongInfoSheet: View {
    let song: Song
    @Environment(\.dismiss) private var dismiss

    private var trackNumber: String {
        let songs = Library.shared.songs.filter { $0.album.id == song.album.id }
        let index = song.track ?? (songs.firstIndex(of: song) ?? 0) + 1
        return "\(index) of \(songs.count)"
    }

    // What the file really is. The sample music keeps the made-up values of the design shots.
    private var sample: Bool { Library.shared.isSample }
    private var format: String? {
        if sample { return "MP3 · 192 kbps · 44.1 kHz" }
        let parts = [song.source.suffix?.uppercased(), song.source.bitRate.map { "\($0) kbps" }].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
    private var source: String {
        if sample || !song.isLocal { return "Navidrome" }
        return song.source.serverID == nil ? "This Mac" : "This Mac and Navidrome"
    }
    private var location: String? {
        if sample { return "~/Music/\(song.artist)/\(song.album.title)" }
        if let file = song.source.localURL { return (file.deletingLastPathComponent().path as NSString).abbreviatingWithTildeInPath }
        return song.source.serverPath
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 16) {
                CoverArt(album: song.album, radius: 6).frame(width: 72, height: 72)
                VStack(alignment: .leading, spacing: 2) {
                    Text(song.title).font(.title2.weight(.bold))
                    Text(song.artist).foregroundStyle(.secondary)
                }
                Spacer()
            }
            .padding(.horizontal, 20).padding(.top, 20)
            Form {
                Section {
                    LabeledContent("Album", value: song.album.title)
                    LabeledContent("Artist", value: song.artist)
                    if song.album.year > 0 { LabeledContent("Year", value: String(song.album.year)) }
                    if !song.album.genre.isEmpty { LabeledContent("Genre", value: song.album.genre) }
                    LabeledContent("Track", value: trackNumber)
                    LabeledContent("Duration", value: song.duration)
                }
                Section("File") {
                    if let format { LabeledContent("Format", value: format) }
                    LabeledContent("Source", value: source)
                    if let location { LabeledContent("Location", value: location) }
                }
                if sample || !song.added.isEmpty {
                    Section("Listening") {
                        if sample { LabeledContent("Plays", value: "37") }
                        if !song.added.isEmpty { LabeledContent("Added", value: song.added) }
                    }
                }
            }
            .formStyle(.grouped)
            HStack {
                Spacer()
                Button("Done") { dismiss() }.keyboardShortcut(.defaultAction)
            }
            .padding(.horizontal, 20).padding(.bottom, 16)
        }
        .frame(width: 460, height: 680)
    }
}

// MARK: Devices

/// Up Next and History: two tabs with a soft round under the pointer and a blue pill that slides to the chosen one,
/// instead of the system's segmented control, which only lit up on a click and flashed grey before it turned blue.
/// Queue and Recently played as Spotify shows them: the chosen one in full white with a green line under it that slides to
/// the other, the other grey until the pointer is on it. Sizes as in Mark's screenshot of Spotify, measured against the close
/// button beside them: the words a little under four times its width, the line a sixth of it.
struct QueueTabs: View {
    @Binding var tab: QueueInspector.Tab
    @Namespace private var line
    @LocalState private var hovered: QueueInspector.Tab?

    var body: some View {
        HStack(spacing: 26) {
            ForEach(QueueInspector.Tab.allCases) { item in
                let chosen = item == tab
                Text(item.rawValue)
                    .font(.mix(14.5, .bold))
                    .foregroundStyle(chosen || hovered == item ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.icon))
                    .padding(.top, 8)
                    .padding(.bottom, 12)
                    .overlay(alignment: .bottom) {
                        if chosen {
                            Capsule().fill(PP.primary).frame(height: 2).matchedGeometryEffect(id: "line", in: line)
                        }
                    }
                    .contentShape(Rectangle())
                    .onHover { inside in if inside { hovered = item } else if hovered == item { hovered = nil } }
                    .onTapGesture { withAnimation(Motion.panel) { tab = item } }
            }
        }
        .animation(Motion.fade, value: hovered)
    }
}

/// A menu in the player's icon style: the same soft round under the pointer as the icon buttons beside it.
struct BarMenu: View {
    let symbol: String
    let label: String
    let entries: () -> [MenuEntry]
    @LocalState private var hovering = false

    var body: some View {
        MenuButton(entries: entries) {
            PlayerIconImage(symbol: symbol, size: 15)
                .frame(width: 32, height: 32)
                .background(Circle().fill(Color.primary.opacity(hovering ? 0.1 : 0)))
                .contentShape(Circle())
        }
        .fixedSize()
        .onHover { hovering = $0 && !Debug.active }
        .animation(Motion.fade, value: hovering)
        .help(label)
    }
}

/// The three dots of the lyrics: the song's menu with the chords in it (Add chords, or Edit chords, Chord history and
/// Remove chords), as the lyrics page on the phone has it. Glass, as the buttons beside it.
struct LyricsMore: View {
    let song: Song

    var body: some View {
        MenuButton(owner: "lyrics:" + song.id, entries: { song.id.isEmpty ? [] : SongMenu.entries(for: song, lyrics: true) }) {
            Image(systemName: "ellipsis")
                .font(.system(size: 16, weight: .bold))
                .foregroundStyle(.primary)
                .frame(width: 40, height: 40).contentShape(Circle())
        }
        .glassEffect(.regular.interactive(), in: Circle())
        .help("More options for \(song.title)")
    }
}
