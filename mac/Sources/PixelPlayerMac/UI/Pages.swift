import SwiftUI
import Charts
import PixelPlayerKit

/// One margin for every page, so headers, rows and shelves start on the same line.
private let margin: CGFloat = 28

struct RouteContent: View {
    @Environment(PlayerModel.self) private var model

    var body: some View {
        if !Library.shared.hasMusic {
            // While the music is on its way at launch, grey shapes of Home, not "Connect your music" (Mark, 2026-12-13).
            if Library.shared.arriving { HomePlaceholders() } else if Library.shared.starting { Color.clear } else { ConnectPage() }
        } else if !model.searchText.isEmpty {
            SearchPage(term: model.searchText)
        } else {
            switch model.route {
            case .home:
                HomePage()
            case .search:
                SearchPage(term: "")
            case .songs:
                TrackListPage(header: TrackHeader(kind: "Library", title: "All Songs", meta: Library.shared.isSample ? "1,284 songs, 81 hr 12 min" : Library.summary(Library.shared.songs),
                                                  art: .songs, tint: Color(hex: 0x0058CA)),
                              songs: Library.shared.songs, firstOrder: .title)
            case .liked:
                TrackListPage(header: TrackHeader(kind: "Playlist", title: "Liked Songs", meta: Library.shared.isSample ? "141 songs, 9 hr 12 min" : Library.summary(Library.shared.liked),
                                                  art: .liked, tint: Color(hex: 0x5038A0)),
                              songs: Library.shared.liked, share: "Liked Songs")
                // The likes on Spotify read again when the page opens (at most once in five minutes).
                .task { await SpotifyAccount.shared.refreshLiked() }
            case .playlist(let id):
                let list = Library.shared.playlists.first { $0.id == id } ?? Playlist(id: id, title: "Playlist", songs: [])
                TrackListPage(header: TrackHeader(kind: "Playlist", title: list.title, meta: Library.summary(list.songs),
                                                  art: .collage(list.songs.map(\.album)), tint: Color(hex: list.songs.first?.album.tint ?? 0x23408F)),
                              songs: list.songs, orders: TrackOrder.allCases, firstOrder: .custom, share: list.title)
            case .album(let id):
                let album = Library.shared.albums.first { $0.id == id } ?? Library.shared.songs.first { $0.album.id == id }?.album
                    ?? Library.shared.album(at: 0)
                let songs = Library.shared.songs(for: .album(album.id))
                TrackListPage(header: TrackHeader(kind: "Album", title: album.title,
                                                  meta: [album.year > 0 ? String(album.year) : "", Library.summary(songs)].filter { !$0.isEmpty }.joined(separator: " • "),
                                                  art: .album(album), tint: Color(hex: album.tint), artist: album.artist),
                              songs: songs, showAlbum: false, showAdded: false, showCover: false, showSort: false, share: "\(album.title) by \(album.artist)",
                              more: Shelves.items("more-album:\(album.id)"), moreRoute: .artist(album.artist),
                              moreTitle: "More by \(album.artist)", moreLink: "See discography",
                              footer: album.year > 0 ? String(album.year) : nil)
            case .artist(let name) where !Library.shared.isSample:
                ArtistPage(name: name)
            case .artist(let name):
                // The name is the artist's own, also when no album has it as album artist; the cover comes from their songs.
                let album = Library.shared.albums.first { $0.artist == name } ?? Library.shared.songs.first { $0.artist == name }?.album
                    ?? Library.shared.album(at: 0)
                let albumCount = Set(Library.shared.songs(for: .artist(name)).map(\.album.id)).count
                TrackListPage(header: TrackHeader(kind: "Artist", title: name,
                                                  meta: [album.genre, albumCount == 1 ? "1 album" : "\(albumCount) albums"].filter { !$0.isEmpty }.joined(separator: " · "),
                                                  art: .artist(album), tint: Color(hex: album.tint)),
                              songs: Library.shared.songs(for: .artist(name)), showAdded: false, firstOrder: .album, share: album.artist,
                              more: Shelves.items("more-artist:\(name)"), moreRoute: .shelf("more-artist:\(name)"))
            case .genre(let name):
                let songs = Library.shared.songs(for: .genre(name))
                let album = songs.first?.album ?? Library.shared.album(at: 0)
                TrackListPage(header: TrackHeader(kind: "Genre", title: name, meta: Library.summary(songs),
                                                  art: .collage(Array(Set(songs.map(\.album))).prefix(4).map { $0 }), tint: Color(hex: album.tint)),
                              songs: songs, share: name)
            case .mix(let id):
                let mix = Library.shared.mix(id: id)
                let songs = mix.map { Library.shared.songs(for: $0) } ?? []
                TrackListPage(header: TrackHeader(kind: "Mix", title: mix?.title ?? "Mix",
                                                  meta: [mix?.subtitle ?? "", Library.summary(songs)].filter { !$0.isEmpty }.joined(separator: " • "),
                                                  art: mix?.artwork ?? .collage([]),
                                                  // A Daily Mix has its deep colour as the colour of the page, as in SpotCopy.
                                                  tint: Color(hex: mix?.pair.map { DailyMixCover.colours($0).deep } ?? mix?.covers.first?.tint ?? 0x23408F)),
                              // A Daily Mix is a playlist on Navidrome: first in its own order, as a playlist page.
                              songs: songs, orders: mix?.pair != nil ? TrackOrder.allCases : [.added, .title, .artist, .album],
                              firstOrder: mix?.pair != nil ? .custom : .added, share: mix?.title)
            case .shelf(let key):
                ShelfPage(key: key)
            case .chords:
                // The Liked Songs page in green: every song with chords, by artist, with when the folder was read and a
                // button that reads it again (SpotCopy's Songs with chords).
                let chords = ChordsModel.shared
                let songs = chords.songsWithChords
                // Without chords: what Generate chords can still do (Mark, 2026-12-02: "makkelijk kunnen zien als nummers geen
                // akkoorden hebben"); To approve: what the chord tool made, while there is any.
                let toApprove = chords.toApprove
                TrackListPage(header: TrackHeader(kind: "Playlist", title: "Songs with chords", meta: chords.withChordsLine(songs.count),
                                                  art: .chords, tint: Color(hex: 0x1B5E3C)),
                              songs: songs, firstOrder: .artist, refresh: { chords.reload() }, refreshing: chords.isReading,
                              alternatives: [("Without chords", chords.withoutChords)] + (toApprove.isEmpty ? [] : [("To approve", toApprove)]))
            }
        }
    }
}

// MARK: Home

struct HomePage: View {
    @LocalState private var width: CGFloat = 900

    private var quick: [LibraryItem] {
        // Always a full grid: the first eight things of the library, never a fixed position that may not exist.
        Array(LibraryItem.all.prefix(8))
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 36) {
                MixHeader()
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: width > 940 ? 4 : 2), spacing: 8) {
                    ForEach(quick) { QuickTile(item: $0) }
                }
                .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
                // A shelf with nothing on it is left out.
                if !Shelves.items("mixes").isEmpty {
                    Shelf(title: Shelves.title("mixes"), showAll: .shelf("mixes")) {
                        FittingRow(items: Shelves.items("mixes"), minWidth: 160) { ShelfCell(item: $0) }
                    }
                }
                if !Shelves.items("recent").isEmpty {
                    Shelf(title: Shelves.title("recent"), showAll: .shelf("recent")) {
                        FittingRow(items: Shelves.items("recent"), minWidth: 160) { ShelfCell(item: $0) }
                    }
                }
                // Listening time is only known for the sample music so far.
                if Library.shared.isSample { WeekCard() }
            }
            .padding(.horizontal, margin)
            .padding(.top, margin)
            .padding(.bottom, 24)
            // The covers' colour behind the top of the page, edge to edge, fading into it.
            .background(alignment: .top) { MixWash().frame(height: 380) }
        }
        // The same margin above as at the sides, whatever the title bar's safe area is at that moment.
        .ignoresSafeArea(.container, edges: .top)
    }
}

/// Home while the music is still on its way at launch, as Spotify's: grey shapes where Your Mix, the shortcuts and a shelf
/// come, each the size of what follows it.
struct HomePlaceholders: View {
    @LocalState private var width: CGFloat = 900
    private let tone = PP.adaptive(0xE8E8E8, 0x2A2A2A)
    private static let tiles: [CGFloat] = [96, 72, 110, 84, 64, 100, 78, 90]
    private static let cells: [(CGFloat, CGFloat)] = [(0.8, 0.55), (0.6, 0.7), (0.75, 0.5), (0.55, 0.65), (0.7, 0.45), (0.65, 0.6), (0.8, 0.5), (0.6, 0.55)]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 36) {
                VStack(alignment: .leading, spacing: 24) {
                    HStack(alignment: .bottom, spacing: 24) {
                        RoundedRectangle(cornerRadius: 4, style: .continuous).fill(tone).frame(width: 200, height: 200)
                        VStack(alignment: .leading, spacing: 14) {
                            bar(96, 12)
                            bar(300, 48)
                            bar(240, 12)
                        }
                        .padding(.bottom, 6)
                    }
                    HStack(spacing: 24) {
                        Circle().fill(tone).frame(width: 56, height: 56)
                        Circle().fill(tone).frame(width: 32, height: 32)
                        Circle().fill(tone).frame(width: 32, height: 32)
                    }
                }
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: width > 940 ? 4 : 2), spacing: 8) {
                    ForEach(0..<8, id: \.self) { index in
                        HStack(spacing: 8) {
                            tone.frame(width: 48, height: 48)
                            bar(Self.tiles[index], 12)
                            Spacer(minLength: 10)
                        }
                        .frame(height: 48)
                        .background(Color.primary.opacity(0.05))
                        .clipShape(RoundedRectangle(cornerRadius: 4, style: .continuous))
                    }
                }
                .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
                VStack(alignment: .leading, spacing: 14) {
                    bar(180, 22)
                    FittingRow(items: Array(Self.cells.indices), minWidth: 160) { index in
                        VStack(alignment: .leading, spacing: 10) {
                            RoundedRectangle(cornerRadius: 6, style: .continuous).fill(tone).aspectRatio(1, contentMode: .fit)
                            share(Self.cells[index].0, 12)
                            share(Self.cells[index].1, 10)
                        }
                    }
                }
            }
            .padding(.horizontal, margin)
            .padding(.top, margin)
            .padding(.bottom, 24)
        }
        .scrollDisabled(true)
        .ignoresSafeArea(.container, edges: .top)
    }

    private func bar(_ width: CGFloat, _ height: CGFloat) -> some View {
        Capsule().fill(tone).frame(width: width, height: height)
    }

    /// A grey line as long as that part of the cell.
    private func share(_ part: CGFloat, _ height: CGFloat) -> some View {
        Color.clear.frame(height: height).frame(maxWidth: .infinity)
            .overlay(alignment: .leading) {
                GeometryReader { room in Capsule().fill(tone).frame(width: room.size.width * part, height: height) }
            }
    }
}

/// The big round play button, in Spotify's green. With a list name it turns into pause while that list plays.
struct PlayCircle: View {
    var title: String = ""
    var songs: (() -> [Song])? = nil
    var action: () -> Void = {}
    var size: CGFloat = 56
    @Environment(PlayerModel.self) private var model

    var body: some View {
        let active = songs.map { model.isPlaying(from: title, songs: $0) } ?? false
        GreenPlayButton(size: size, playing: active && model.isPlaying, label: title.isEmpty ? "Play" : title) {
            if let songs { model.togglePlay(from: title, songs: songs) } else { action() }
        }
    }
}

/// Spotify's play button: a solid green round with a black play or pause, a little larger under the pointer.
struct GreenPlayButton: View {
    let size: CGFloat
    var playing = false
    var label = "Play"
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        Button(action: action) {
            // SpotCopy's green-button triangle from Android, a little right of the middle; pause as two bars.
            ZStack {
                if playing {
                    PauseGlyph().frame(width: size * 0.25, height: size * 0.32)
                } else {
                    SpotifyIcon(name: "play_green").fill(style: FillStyle(eoFill: true))
                        .frame(width: size * 0.32 * 39 / 45, height: size * 0.32).offset(x: size * 0.02)
                }
            }
                .foregroundStyle(PP.onPrimary)
                .contentTransition(.symbolEffect(.replace))
                .frame(width: size, height: size)
                // Spotify's: no shadow, #3BE477 under the pointer and 1.04 larger.
                .background(Circle().fill(hovering ? Color(hex: 0x3BE477) : PP.primary))
                .contentShape(Circle())
        }
        .buttonStyle(PressStyle())
        .scaleEffect(hovering ? 1.04 : 1)
        .onHover { hovering = $0 }
        .animation(Motion.fade, value: hovering)
        .help(playing ? "Pause \(label)" : "Play \(label)")
    }
}

/// Round glass buttons that stand together are one size (56): play in the accent, shuffle and more neutral,
/// so they read as one set.
struct RoundButton: View {
    let symbol: String
    let label: String
    var prominent = false
    var action: () -> Void = {}

    var body: some View {
        Button(action: action) {
            RoundIcon(symbol: symbol, prominent: prominent)
        }
        .buttonStyle(.plain)
        .glassEffect(prominent ? .regular.tint(PP.primary).interactive() : .regular.interactive(), in: Circle())
        .hoverLift(scale: 1.06)
        .help(label)
    }
}

struct RoundIcon: View {
    let symbol: String
    var prominent = false

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: 20, weight: .semibold))
            .foregroundStyle(prominent ? AnyShapeStyle(PP.onPrimary) : AnyShapeStyle(.primary))
            .frame(width: 56, height: 56)
            .contentShape(Circle())
    }
}

/// More actions, in the same round glass button.
struct RoundMenu: View {
    /// The songs the menu acts on, and the line that is shared.
    var songs: [Song] = []
    var share: String? = nil
    /// On an artist's page: Go to artist radio.
    var radioArtist: String? = nil
    /// On a coloured header (Your Mix): white instead of the text colour.
    var onColour = false
    @LocalState private var hovering = false

    var body: some View {
        MenuButton(entries: { entries }) {
            PlainIcon(symbol: "ellipsis", hovering: hovering, onColour: onColour)
        }
        .fixedSize()
        .onHover { hovering = $0 && !Debug.active }
        .help("More")
    }

    private var entries: [MenuEntry] {
        var entries: [MenuEntry] = [
            .item("Add to queue", icon: .svg("m_addqueue"), shortcut: "Q", disabled: songs.isEmpty) { PlayerModel.shared.addToQueue(songs) },
        ]
        if let radioArtist, !Library.shared.isSample {
            entries.append(.item("Go to artist radio", icon: .svg("m_radio")) { Task { await Library.shared.openRadio(artist: radioArtist) } })
        }
        if let share { entries.append(.item("Share", icon: .svg("share"), shortcut: "S") { Share.text(share) }) }
        // On your own playlist's page: Edit details and Delete.
        if case .playlist(let id) = PlayerModel.shared.route { entries += PlaylistPrompts.entries(for: id) }
        return entries
    }
}

/// Shuffle and more beside the big play button, as in Spotify: just the symbol, no circle, lighter under the pointer.
struct PlainIconButton: View {
    let symbol: String
    let label: String
    var onColour = false
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        Button(action: action) { PlainIcon(symbol: symbol, hovering: hovering, onColour: onColour) }
            .buttonStyle(PressStyle())
            .onHover { hovering = $0 && !Debug.active }
            .help(label)
    }
}

/// Reads the chords folder again (Songs with chords): round arrows, turning while it reads.
struct RefreshButton: View {
    let reading: Bool
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        Button(action: action) {
            PlainIcon(symbol: "arrow.clockwise", hovering: hovering)
                .symbolEffect(.rotate, isActive: reading)
        }
        .buttonStyle(PressStyle())
        .onHover { hovering = $0 && !Debug.active }
        .help("Read the chords folder again")
    }
}

/// Shuffle on a list, as in Spotify and SpotCopy: a switch for shuffle, green with a dot under it while on. On a list that
/// doesn't play it is that list's own, for when it starts; what plays now stays as it is. The dot hangs below the icon, so
/// the icon stays exactly where it is.
struct ShuffleToggle: View {
    let title: String
    let songs: () -> [Song]
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false

    var body: some View {
        let on = model.shuffleOn(for: title, songs: songs)
        Button { model.toggleShuffle(for: title, songs: songs) } label: {
            Glyph(kind: .shuffle).sized(height: 24)
                .foregroundStyle(on ? AnyShapeStyle(PP.primary) : AnyShapeStyle(hovering ? PP.iconHover : PP.icon))
                .overlay(alignment: .bottom) {
                    Circle().fill(PP.primary).frame(width: 4, height: 4).offset(y: 9).opacity(on ? 1 : 0)
                }
                .frame(width: 44, height: 56)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .onHover { hovering = $0 }
        .animation(Motion.fade, value: on)
        .animation(Motion.fade, value: hovering)
        .help(on ? "Disable shuffle" : "Enable shuffle")
    }
}

struct PlainIcon: View {
    let symbol: String
    let hovering: Bool
    var onColour = false

    var body: some View {
        let style = onColour ? AnyShapeStyle(.white.opacity(hovering ? 1 : 0.75)) : (hovering ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.subdued))
        Group {
            if symbol == "shuffle" {
                // The same drawn shuffle as in the player: square, with a fine line, like Spotify's.
                Glyph(kind: .shuffle).sized(height: 24).foregroundStyle(style)
            } else {
                PlayerIconImage(symbol: symbol, size: 26).foregroundStyle(style)
            }
        }
            .frame(width: 44, height: 56)
            .contentShape(Rectangle())
            .animation(Motion.fade, value: hovering)
    }
}

/// A small tile with the cover flush left, so its corners follow the tile.
struct QuickTile: View {
    let item: LibraryItem
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false
    /// False for the first moment after the tile appears: nothing in it animates then, so its play button and bars never
    /// fly into place while the page is still being laid out at the start of the app (Mark, 2026-12-01).
    @LocalState private var settled = false

    /// Spotify's shortcut tiles, measured on Mark's screenshots side by side: 47 high with the cover square and flush (artists
    /// too), the title bold, a lighter grey than the page, a small corner. While it plays: green bars, the button on hover.
    var body: some View {
        let active = model.isPlaying(from: item.title) { Library.shared.songs(for: item.route) }
        HStack(spacing: 8) {
            // Square for an artist too, as Spotify's shortcuts are.
            Group {
                if case .artist(let album) = item.art { CoverArt(album: album, radius: 0) } else { ArtworkView(art: item.art, radius: 0) }
            }
                .frame(width: 48, height: 48)
            Text(item.title).font(.mix(14, .bold)).lineLimit(2)
            Spacer(minLength: 10)
        }
        // The play button lies over the end of the tile, so the title has the whole width when it is not shown.
        .overlay(alignment: .trailing) {
            ZStack {
                // Only on the tile that plays: hidden bars on the other tiles kept a 60 fps clock running (review).
                if active {
                    PlayingBars(playing: model.isPlaying && !hovering)
                        .opacity(hovering ? 0 : 1)
                }
                GreenPlayButton(size: 32, playing: active && model.isPlaying, label: item.title) {
                    model.togglePlay(from: item.title) { Library.shared.songs(for: item.route) }
                }
                .opacity(hovering ? 1 : 0)
                .allowsHitTesting(hovering)
            }
            .padding(.trailing, 8)
        }
        .frame(minWidth: 0, maxWidth: .infinity)
        .frame(height: 48)
        .background(Color.primary.opacity(hovering ? 0.2 : 0.1))
        .clipShape(RoundedRectangle(cornerRadius: 4, style: .continuous))
        // A click on the tile opens it; the play button plays it.
        .contentShape(RoundedRectangle(cornerRadius: 4, style: .continuous))
        .onTapGesture { model.go(item.route) }
        .onHover { hovering = $0 && !Debug.active }
        .onAppear {
            if Debug.hovered(item.title) { hovering = true }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { settled = true }
        }
        .animation(settled ? Motion.fade : nil, value: hovering)
        .transaction { if !settled { $0.animation = nil } }
    }
}

/// "Show all" as in Spotify: grey and bold, white with an underline under the pointer. Not the system's blue link.
struct ShowAllButton: View {
    var title = "Show all"
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.mix(14, .bold))
                .foregroundStyle(hovering ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.subdued))
                .underline(hovering)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .pointerStyle(.link)
    }
}

struct Shelf<Content: View>: View {
    let title: String
    /// The page with everything on the shelf.
    var showAll: Route? = nil
    /// The link's words: Show all, or See discography under an album.
    var showAllTitle = "Show all"
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .firstTextBaseline) {
                Text(title).titleFont(24)
                Spacer()
                if let showAll {
                    ShowAllButton(title: showAllTitle) { PlayerModel.shared.go(showAll) }
                }
            }
            content
        }
    }
}

/// One row of equal cells: as many as fit at their smallest width, never a half row.
struct FittingRow<Item, Cell: View>: View {
    let items: [Item]
    let minWidth: CGFloat
    var spacing: CGFloat = 20
    @ViewBuilder let cell: (Item) -> Cell
    @LocalState private var width: CGFloat = 800

    var body: some View {
        let columns = max(1, Int((width + spacing) / (minWidth + spacing)))
        let cellWidth = max(0, (width - spacing * CGFloat(columns - 1)) / CGFloat(columns))
        HStack(alignment: .top, spacing: spacing) {
            ForEach(0..<min(items.count, columns), id: \.self) { index in
                cell(items[index]).frame(width: cellWidth, alignment: .leading)
            }
        }
        // Never ask for more room than the column has, or the sidebar gets pushed shut.
        .frame(minWidth: 0, maxWidth: .infinity, alignment: .leading)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    }
}

struct CoverCell: View {
    let art: Artwork
    let title: String
    let subtitle: String
    var round = false
    /// The songs the play button plays; no button without them.
    var songs: (() -> [Song])? = nil
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false

    var body: some View {
        // While this plays, the button stays on the cover as a pause button, as in Spotify.
        let active = songs.map { model.isPlaying(from: title, songs: $0) } ?? false
        let showButton = hovering || active
        VStack(alignment: round ? .center : .leading, spacing: 8) {
            ArtworkView(art: art, radius: 6)
                .shadow(color: .black.opacity(0.12), radius: 8, y: 4)
                .overlay(alignment: .bottomTrailing) {
                    if let songs {
                        GreenPlayButton(size: 48, playing: active && model.isPlaying, label: title) {
                            model.togglePlay(from: title, songs: songs)
                        }
                        .shadow(color: .black.opacity(0.3), radius: 8, y: 8)
                        .padding(8)
                        .opacity(showButton ? 1 : 0)
                        .offset(y: showButton ? 0 : 8)
                        .allowsHitTesting(showButton)
                        .animation(Motion.card, value: showButton)
                    }
                }
            VStack(alignment: round ? .center : .leading, spacing: 2) {
                Text(title).font(.mix(16))
                Text(subtitle).font(.mix(14)).foregroundStyle(PP.subdued)
            }
            .lineLimit(1)
        }
        // A grey card around cover and text on hover, as in Spotify (12 inside, corner 6, in 0.2 s). It reaches 12 past
        // the edges, so the grid stays put.
        .padding(12)
        .background {
            RoundedRectangle(cornerRadius: 6, style: .continuous).fill(Color.primary.opacity(hovering ? 0.06 : 0))
                .animation(.easeInOut(duration: 0.2), value: hovering)
        }
        .padding(-12)
        .contentShape(Rectangle())
        .onHover { hovering = $0 && !Debug.active }
        .onAppear { if Debug.hovered(title) { hovering = true } }
    }
}

/// This week's listening in one card across the width.
struct WeekCard: View {
    private let days = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]

    var body: some View {
        HStack(alignment: .center, spacing: 32) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Listened this week").font(.mix(16, .bold))
                Text("6 h 49 m").titleFont(32)
                Text("12% more than last week").font(.mix(14)).foregroundStyle(PP.subdued)
            }
            .frame(width: 210, alignment: .leading)
            Chart {
                ForEach(Library.shared.week.indices, id: \.self) { i in
                    BarMark(x: .value("Day", days[i]), y: .value("Minutes", Library.shared.week[i]), width: .ratio(0.5))
                        .foregroundStyle(i == 5 ? AnyShapeStyle(.tint) : AnyShapeStyle(.tint.opacity(0.35)))
                        .clipShape(RoundedRectangle(cornerRadius: 3))
                }
            }
            .chartYAxis(.hidden)
            .frame(minWidth: 60)
            .frame(height: 96)
            VStack(spacing: 6) {
                ArtworkView(art: .artist(Library.shared.album(at: 0))).frame(width: 64, height: 64)
                Text("Kestrel Bay").font(.mix(16))
                Text("Most played").font(.mix(14)).foregroundStyle(PP.subdued)
            }
            .frame(width: 130)
        }
        .padding(20)
        .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

// MARK: Lists of songs

struct TrackHeader {
    let kind: String
    let title: String
    let meta: String
    let art: Artwork
    let tint: Color
    /// A name at the start of the meta line that opens its artist, as on an album page.
    var artist: String? = nil
}

/// Whose music this is, for the lists the app makes ("Made for Mark"), as Spotify and SpotCopy name them. SpotCopy asks at
/// the first start; the Mac knows the name of whoever is logged in.
@MainActor
enum Owner {
    /// Never a name in the code: the Navidrome account's, otherwise the first name of this Mac's user.
    static var firstName: String {
        if let set = UserDefaults.standard.string(forKey: "owner.name"), !set.isEmpty { return set }
        if let account = Library.shared.account { return account.firstName }
        return NSFullUserName().split(separator: " ").first.map(String.init) ?? "you"
    }
}

/// "1 song", "12 songs".
func songCount(_ count: Int) -> String { count == 1 ? "1 song" : "\(count.formatted()) songs" }

/// A playlist, album or artist: a large header in the colour of its cover, then roomy rows.
struct TrackListPage: View {
    let header: TrackHeader
    let songs: [Song]
    var showAlbum = true
    var showAdded = true
    var showCover = true
    var showSort = true
    /// The orders the sort menu offers, and the one the page opens in.
    var orders: [TrackOrder] = [.added, .title, .artist, .album]
    var firstOrder: TrackOrder = .added
    /// The line Share sends; no Share without it.
    var share: String? = nil
    /// Albums to show under the songs, so a short album does not leave the page empty.
    var more: [ShelfItem] = []
    var moreRoute: Route? = nil
    /// The shelf's title and its link: an album has "More by <artist>" and "See discography", as on Spotify.
    var moreTitle = "More like this"
    var moreLink = "Show all"
    /// A grey line under the songs: an album's release year, as Spotify's release date.
    var footer: String? = nil
    /// Songs with chords: a button beside the others that reads the chords folder again, turning while it reads.
    var refresh: (() -> Void)? = nil
    var refreshing = false
    /// Other lists of the page as chips in place of the genres: a chip shows that list instead (Songs with chords ›
    /// Without chords and To approve).
    var alternatives: [(title: String, songs: [Song])] = []
    @Environment(PlayerModel.self) private var model
    @Environment(\.colorScheme) private var colorScheme
    @LocalState private var width: CGFloat = 900
    /// List rows with covers, or compact lines without them (View as, as in Spotify). Remembered for every list.
    @AppStorage("tracks.view") private var viewMode = "list"
    /// Date added as "ago" or the date, read here once for all rows (a click on a date turns it round).
    @AppStorage("tracks.addedRelative") private var addedFlipped = false
    /// A genre chip that filters the list, and the search in it, as on Spotify's Liked Songs.
    @LocalState private var genre: String?
    @LocalState private var alternative: String?
    @LocalState private var filterText = ""
    @LocalState private var searching = false
    /// Whether the list is scrolled past the play button and past the column titles: then Spotify's bar with play and title
    /// comes in at the top, and the column titles stay under it. Only these two change while scrolling, not the offset
    /// itself, so the page (and its sorting) is not drawn again on every frame (review, 2026-11-29).
    @LocalState private var past = ScrolledFlags()
    @LocalState private var playRowY: CGFloat = 320
    @LocalState private var columnsY: CGFloat = 420
    @LocalState private var position = ScrollPosition()
    /// The place in your own playlist a dragged song would land before (the end: the number of songs).
    @LocalState private var dropTarget: Int?

    var body: some View {
        let wide = width > 760
        let compact = viewMode == "compact"
        // The sorted songs, their genres and their rows, kept per page between drawings and visits.
        let memo = TrackListMemo.of(model.route)
        let order = model.trackOrders[model.route] ?? firstOrder
        let reversed = model.trackReversed[model.route] ?? false
        let base = alternatives.first { $0.title == alternative }?.songs ?? self.songs
        let sorted = memo.sorted(base, order: showSort ? order : nil, reversed: reversed)
        // What a genre chip and the search leave of it; play and shuffle take that part, as on Spotify.
        // A list can show only the songs you like, or only those also in one of your own playlists, chosen above the
        // saved checks.
        // On every list of songs (Mark, 2026-12-13: a mix, All Songs, Songs with chords, an album, an artist, a genre), but
        // not on Liked Songs: everything there is liked, and filtering it by a playlist read as liked songs missing.
        let filterChoice: ListFilterChoice? = switch model.route {
        case .playlist(let id): ListFilterChoice(current: model.listFilters[model.route], playlist: id).offered
        case .liked, .home, .search, .shelf: nil
        default: ListFilterChoice(current: model.listFilters[model.route], playlist: nil).offered
        }
        let listFilter = filterChoice?.current
        let keep: Set<String>? = switch listFilter {
        case .liked: model.likedIDs
        case .playlist(let id): Set(Library.shared.songs(for: .playlist(id)).map(\.id))
        case nil: nil
        }
        let songs = sorted.filter { song in
            (genre.map { song.genres.contains($0) } ?? true) && (filterText.isEmpty || song.matches(filterText))
                && (keep?.contains(song.id) ?? true)
        }
        let indexWidth = TrackRow.indexWidth(for: songs.count)
        let genres = memo.genres(of: self.songs)
        // Your own playlist, and whether the page shows its own order: only then do songs drag to another place, as on
        // Spotify (sorted or filtered, a place on the page is not a place in the playlist).
        let editable: String? = if case .playlist(let id) = model.route, Library.shared.canEdit(playlistID: id) { id } else { nil }
        let ownOrder = showSort && order == .custom && !reversed && genre == nil && filterText.isEmpty && alternative == nil && listFilter == nil
        // As on Spotify (measured at 100%, the app's zoom does the rest): the cover grows with the page from 128 to 232,
        // 232 at a panel of 1116 and 156 at 716. (A factor of 0.75 from before the zoom made it a quarter too small.)
        let cover = min(232, max(128, 128 + (width - 600) / 424 * 104))
        let dark = colorScheme == .dark
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .bottom, spacing: 24) {
                    ArtworkView(art: header.art, radius: 4)
                        .frame(width: cover, height: cover)
                        // One shadow for the whole cover, not one for the heart on it as well.
                        .compositingGroup()
                        .shadow(color: .black.opacity(0.5), radius: 30, y: 4)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(header.kind).font(.mix(14))
                        SteppedTitle(text: header.title, largest: width >= 900 ? 96 : 72)
                            .padding(.top, 2)
                        HStack(spacing: 0) {
                            if let artist = header.artist {
                                LinkText(artist) { PlayerModel.shared.go(.artist(artist)) }.font(.mix(14, .bold))
                                    .foregroundStyle(dark ? AnyShapeStyle(Color.white) : AnyShapeStyle(.primary))
                                if !header.meta.isEmpty { Text(" • ") }
                            }
                            Text(header.meta)
                        }
                        .font(.mix(14))
                        .foregroundStyle(dark ? AnyShapeStyle(Color.white.opacity(0.7)) : AnyShapeStyle(PP.subdued))
                        .padding(.top, 10)
                        .padding(.bottom, 4)
                    }
                    .foregroundStyle(dark ? AnyShapeStyle(Color.white) : AnyShapeStyle(.primary))
                }
                .padding(.horizontal, margin)
                .padding(.top, margin)
                .padding(.bottom, 24)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(alignment: .top) {
                    // Dark: the header in its own colour, darker towards the bottom, then a short fall to the page under the
                    // buttons, as on Spotify. Light keeps the soft wash.
                    if dark {
                        VStack(spacing: 0) {
                            header.tint.overlay(LinearGradient(colors: [.black.opacity(0), .black.opacity(0.5)], startPoint: .top, endPoint: .bottom))
                            // One layer, from the darkened colour to the page: with the colour under a fading overlay, its last
                            // row of pixels showed through as a thin purple line across the first song (Mark, 2026-11-29).
                            // Mixed as Spotify lays black 60% over it (.device): the perceptual mix came out far darker under
                            // the buttons (Mark, 2026-12-03: "op spotify minder donker").
                            LinearGradient(colors: [header.tint.mix(with: .black, by: 0.6, in: .device), PP.page], startPoint: .top, endPoint: .bottom)
                                .frame(height: 232)
                        }
                        .padding(.bottom, -232)
                        .ignoresSafeArea()
                    }
                }
                HStack(spacing: 24) {
                    PlayCircle(title: header.title, songs: { songs })
                        .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named("tracklist")).minY } action: { playRowY = $0 }
                    ShuffleToggle(title: header.title) { songs }
                    DownloadedMark(songs: self.songs)
                    RoundMenu(songs: songs, share: share)
                    if let refresh { RefreshButton(reading: refreshing, action: refresh) }
                    Spacer()
                    ListSearch(text: $filterText, open: $searching, placeholder: "Search in \(header.kind.lowercased())")
                    // Sort by and View as in one menu, as in Spotify; the column titles sort too.
                    ViewAsMenu(viewMode: $viewMode, orders: showSort ? orders : [], order: order) { key in
                        withAnimation(Motion.panel) {
                            model.trackOrders[model.route] = key
                            model.trackReversed[model.route] = false
                        }
                    }
                }
                .padding(.horizontal, margin)
                .padding(.top, 24)
                .padding(.bottom, genres.count > 1 || !alternatives.isEmpty ? 16 : 24)
                if !alternatives.isEmpty {
                    GenreChips(genres: alternatives.map(\.title), chosen: $alternative)
                        .padding(.horizontal, margin)
                        .padding(.bottom, 14)
                        .onAppear {
                            // A scripted run opens on a chip: `PP_LIST_CHIP=Without chords`.
                            if Debug.active, let chip = ProcessInfo.processInfo.environment["PP_LIST_CHIP"], alternatives.contains(where: { $0.title == chip }) {
                                alternative = chip
                            }
                        }
                } else if genres.count > 1 {
                    GenreChips(genres: genres, chosen: $genre)
                        .padding(.horizontal, margin)
                        .padding(.bottom, 14)
                }
                columns(order: order, reversed: reversed, compact: compact, wide: wide, indexWidth: indexWidth, filter: filterChoice)
                    .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named("tracklist")).minY } action: { columnsY = $0 }
                // Spotify's line under the column titles: 1, white 10%, then 16 to the first row.
                Rectangle().fill(Color.primary.opacity(0.1)).frame(height: 1)
                    .padding(.horizontal, margin)
                    .padding(.bottom, 16)
                LazyVStack(spacing: 0) {
                    ForEach(memo.rows(of: songs)) { row in
                        TrackRow(index: row.index + 1, song: row.song, context: songs, showAlbum: showAlbum, showAdded: showAdded && wide, showCover: showCover,
                                 compact: compact, indexWidth: indexWidth, addedFlipped: addedFlipped,
                                 playlist: editable.map { PlaylistPlace(id: $0, place: ownOrder ? row.index : nil) })
                            .modifier(PlaylistDrag(playlistID: ownOrder ? editable : nil, place: row.index, song: row.song, target: $dropTarget))
                    }
                    if let editable, ownOrder, !songs.isEmpty {
                        // Room under the last song to drop one at the end.
                        Color.clear.frame(height: 14).contentShape(Rectangle())
                            .modifier(PlaylistDrag(playlistID: editable, place: songs.count, song: nil, target: $dropTarget))
                    }
                    if songs.isEmpty && (genre != nil || !filterText.isEmpty || listFilter != nil) {
                        Text(genre != nil || !filterText.isEmpty ? "No songs match" : listFilter.map(ListFilterChoice.emptyText) ?? "No songs match")
                            .font(.mix(14)).foregroundStyle(PP.subdued).padding(.vertical, 32)
                    }
                }
                .padding(.horizontal, margin - 12)
                if let footer {
                    Text(footer).font(.mix(14)).foregroundStyle(PP.subdued)
                        .padding(.horizontal, margin)
                        .padding(.top, 24)
                }
                if !more.isEmpty {
                    Shelf(title: moreTitle, showAll: moreRoute, showAllTitle: moreLink) {
                        FittingRow(items: more, minWidth: 160) { ShelfCell(item: $0) }
                    }
                    .padding(.horizontal, margin)
                    .padding(.top, 36)
                }
            }
            .padding(.bottom, 24)
            .coordinateSpace(.named("tracklist"))
        }
        .scrollPosition($position)
        .onScrollPhaseChange { _, phase in ListScroll.shared.moving = phase != .idle }
        // Where the list is, noted for coming back from the lyrics; not a state, so the page is not drawn again for it.
        .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y + $0.contentInsets.top } action: { _, y in ListPlace.shared.y = y }
        .onAppear {
            // Back from the lyrics: where it was, not the top (Mark, 2026-12-04).
            // The search in the list, its genre chip and its place come back with it (Mark, 2026-12-05).
            if let back = ListPlace.shared.comingBack(to: model.route) {
                filterText = back.filter
                searching = back.searching
                genre = back.genre
                alternative = back.alternative
                if back.y > 0 { position.scrollTo(y: back.y) }
            }
        }
        .onDisappear {
            ListScroll.shared.moving = false
            if model.fullPlayer {
                ListPlace.shared.leave(ListPlace.Left(route: model.route, y: ListPlace.shared.y, filter: filterText, searching: searching,
                                                      genre: genre, alternative: alternative))
            }
        }
        .onChange(of: model.debugScroll) { _, y in if y >= 0 { position.scrollTo(y: y) } }
        .onScrollGeometryChange(for: ScrolledPast.self) { geometry in
            let y = geometry.contentOffset.y + geometry.contentInsets.top
            return ScrolledPast(bar: y > playRowY, columns: y > columnsY - 64)
        } action: { _, now in
            // Only the bar below reads these, so the page itself (and its thousands of rows) is not drawn again.
            if past.bar != now.bar { past.bar = now.bar }
            if past.columns != now.columns { past.columns = now.columns }
        }
        .ignoresSafeArea(.container, edges: .top)
        .background(alignment: .top) {
            if !dark {
                LinearGradient(colors: [header.tint.opacity(0.55), header.tint.opacity(0)], startPoint: .top, endPoint: .bottom)
                    .frame(height: 440)
                    .ignoresSafeArea()
            }
        }
        // Spotify's bar when the header has gone by (measured: 64 high in the header's colour under black 60%, play 48
        // 16 from the edge, the title 24 bold 8 beside it), and the column titles held under it on #1F1F1F.
        .overlay(alignment: .top) {
            TrackListBar(past: past, header: header, songs: songs,
                         columns: columns(order: order, reversed: reversed, compact: compact, wide: wide, indexWidth: indexWidth, filter: filterChoice))
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .onChange(of: model.findRequest) { withAnimation(Motion.panel) { searching = true } }
    }

    private func columns(order: TrackOrder, reversed: Bool, compact: Bool, wide: Bool, indexWidth: CGFloat, filter: ListFilterChoice? = nil) -> some View {
        TrackColumns(showAlbum: showAlbum, showAdded: showAdded && wide, compact: compact,
                     order: showSort ? order : nil, reversed: reversed, own: firstOrder, indexWidth: indexWidth, filter: filter,
                     onFilter: { chosen in
                         let route = model.route
                         withAnimation(Motion.panel) { model.listFilters[route] = chosen }
                     }) { key in
            withAnimation(Motion.panel) { model.sortTracks(by: key, current: order, default: firstOrder) }
        }
        .padding(.horizontal, margin - 12)
    }
}

/// Whether a list of songs is scrolling now (dragged, flung or gliding), so its rows leave the pointer alone meanwhile.
@MainActor @Observable
final class ListScroll {
    static let shared = ListScroll()
    var moving = false
    /// The same for the queue, for its animations: not observed, so the queue is not built again as it starts and stops.
    @ObservationIgnored var queueMoving = false
}

/// The same frames as `TrackRow`, so every title sits above its column. As in Spotify a click on a title sorts the list by
/// it and a second click turns it round, with a small green arrow on the title that sorts; `#` goes back to the list's own order.
struct TrackColumns: View {
    var showAlbum = true
    var showAdded = true
    var compact = false
    /// The order the list is in; nil where the titles do not sort (an album).
    var order: TrackOrder? = nil
    var reversed = false
    /// The list's own order: no arrow while it is in that order, as Spotify (Liked Songs shows none until you sort).
    var own: TrackOrder? = nil
    /// As wide as the rows' numbers, so the titles stay above their columns.
    var indexWidth: CGFloat = 24
    /// On a list of songs: what it shows besides all songs; nil where nothing can be chosen (Liked Songs).
    var filter: ListFilterChoice? = nil
    var onFilter: (PlayerModel.ListFilter?) -> Void = { _ in }
    var onSort: (TrackOrder) -> Void = { _ in }
    /// The pointer anywhere on the titles: only then does the liked filter's check show (Mark, 2026-12-10).
    @LocalState private var barHover = false

    var body: some View {
        HStack(spacing: 16) {
            header("#", .custom).frame(width: indexWidth)
            header("Title", .title).frame(maxWidth: .infinity, alignment: .leading)
            if compact { header("Artist", .artist).frame(maxWidth: .infinity, alignment: .leading) }
            if showAlbum { header("Album", .album).frame(maxWidth: .infinity, alignment: .leading) }
            if showAdded { header("Date added", .added).frame(width: 130, alignment: .leading) }
            // Above the saved checks: on a list the choice to show only some songs, else room. Then the clock
            // centred over the times, then room for the more button.
            if let filter {
                ListFilterHeader(choice: filter, barHover: barHover, set: onFilter).frame(width: 24)
            } else {
                Color.clear.frame(width: 24)
            }
            header(nil, .duration).frame(width: 44, alignment: .center)
            Color.clear.frame(width: 24)
        }
        .font(.mix(14))
        .padding(.horizontal, 12)
        .frame(height: 36)
        .contentShape(Rectangle())
        // A scripted run keeps the pointer it was given (PP_HOVER), whatever the real one does meanwhile. Not onHover: under
        // the window's zoom that misses the right part of the bar, where the check is.
        .background(PointerInside { inside in if !Debug.active { barHover = inside } })
        .onAppear { if Debug.hovered("liked-filter") { barHover = true } }
    }

    private func header(_ title: String?, _ key: TrackOrder) -> some View {
        // Newest first is the natural way for dates, smallest first for the rest; the arrow points up for A to Z.
        let active = order == key && key != .custom
        let ascending = key == .added ? reversed : !reversed
        return SortHeader(title: title, active: active, ascending: ascending, sortable: order != nil) { onSort(key) }
    }
}

/// What a list's filter above the saved checks can show, and what it shows now.
struct ListFilterChoice {
    let current: PlayerModel.ListFilter?
    /// The playlist whose page it is, left out of the choices.
    let playlist: String?

    /// Your own playlists to filter by (Mark, 2026-12-10): not the automatic ones (mixes, smart playlists) nor someone
    /// else's, and not this one.
    @MainActor var own: [Playlist] {
        Library.shared.playlists.filter { $0.id != playlist && Library.shared.canEdit(playlistID: $0.id) }
    }

    /// What can be chosen besides all songs.
    @MainActor var choices: [PlayerModel.ListFilter] {
        [.liked] + own.map { .playlist($0.id) }
    }

    /// Itself, with a choice that is no longer there (a playlist since deleted) let go.
    @MainActor var offered: ListFilterChoice? {
        let choices = self.choices
        return ListFilterChoice(current: current.flatMap { choices.contains($0) ? $0 : nil }, playlist: playlist)
    }

    @MainActor static func emptyText(_ filter: PlayerModel.ListFilter) -> String {
        switch filter {
        case .liked: "No songs you like here"
        case .playlist(let id): "None of these songs are in \(Library.shared.playlists.first { $0.id == id }?.title ?? "that playlist")"
        }
    }
}

/// Above a list's saved checks (Mark, 2026-12-10): nothing until the pointer is on the column titles, then the round
/// check, grey. With more than one thing to choose it opens a menu: all songs, the ones you like, or those also in one of
/// your playlists. With one there is nothing to choose, so a click shows only those songs, and a second all of them.
/// While it filters, the check stays there in green to say so.
private struct ListFilterHeader: View {
    let choice: ListFilterChoice
    let barHover: Bool
    let set: (PlayerModel.ListFilter?) -> Void
    @LocalState private var hovering = false

    var body: some View {
        let own = choice.own
        let choices = choice.choices
        Group {
            if choices.count == 1, let only = choices.first {
                Button { set(choice.current == nil ? only : nil) } label: { icon }
                    .buttonStyle(.plain)
            } else {
                MenuButton(entries: { entries(own) }) { icon }
                    .fixedSize()
            }
        }
        // White under the pointer with the clock's fade, as the column titles (Mark, 2026-12-13).
        .background(PointerInside { inside in if !Debug.active { hovering = inside } })
        .onAppear { if Debug.hovered("liked-filter-icon") { hovering = true } }
        .animation(Motion.fade, value: hovering)
        .animation(Motion.fade, value: barHover)
        .help(choice.current != nil ? "Show all songs" : choices.count == 1 ? onlyHelp(choices[0], own) : "Show only some songs")
    }

    private func onlyHelp(_ only: PlayerModel.ListFilter, _ own: [Playlist]) -> String {
        switch only {
        case .liked: "Show only the songs you like"
        case .playlist(let id): "Show only the songs also in \(own.first { $0.id == id }?.title ?? "your playlist")"
        }
    }

    private func entries(_ own: [Playlist]) -> [MenuEntry] {
        [
            .header("Show"),
            .item("All songs", icon: .svg("library"), checked: choice.current == nil) { set(nil) },
            .item("Liked songs", icon: .likedCover, checked: choice.current == .liked) { set(.liked) },
        ] + own.map { list in
            .item(list.title, icon: .custom(AnyView(ArtworkView(art: .collage(list.songs.map(\.album)), radius: 2))),
                  checked: choice.current == .playlist(list.id)) { set(.playlist(list.id)) }
        }
    }

    @ViewBuilder private var icon: some View {
            // Under the pointer an open circle with a check, drawn as the clock beside it; filled green only while it filters
            // (Mark, 2026-12-13).
            let mark = CheckCircleIcon().stroke(style: StrokeStyle(lineWidth: 1.5, lineCap: .round, lineJoin: .round)).frame(width: 16, height: 16)
            ZStack {
                if choice.current != nil {
                    PlayerIconImage(symbol: "checkmark.circle.fill", size: 16).foregroundStyle(PP.primary)
                } else if barHover || hovering {
                    // Grey as the column titles, white under the pointer, as they are.
                    mark.foregroundStyle(hovering ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.subdued))
                }
            }
            .frame(width: 24, height: 36)
            .contentShape(Rectangle())
    }
}

private struct SortHeader: View {
    let title: String?
    let active: Bool
    let ascending: Bool
    let sortable: Bool
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        Button(action: action) {
            HStack(spacing: 4) {
                if let title { Text(title).lineLimit(1) } else { ClockIcon().stroke(style: StrokeStyle(lineWidth: 1.5, lineCap: .round)).frame(width: 16, height: 16) }
                if active {
                    // Spotify's green triangle, 11 by 6, a little after the word.
                    SortCaret(up: ascending).fill(PP.primary).frame(width: 11, height: 6).padding(.leading, 4)
                }
            }
            .foregroundStyle(active || (hovering && sortable) ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.subdued))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!sortable)
        .onHover { hovering = $0 }
        .animation(Motion.fade, value: hovering)
        .help(sortable ? (title.map { "Sort by \($0.lowercased())" } ?? "Sort by length") : "")
    }
}

/// View as, as in Spotify: List (rows with covers) or Compact (plain lines), in a small grey menu.
struct ViewAsMenu: View {
    @Binding var viewMode: String
    /// The orders it offers under Sort by; none where the list keeps its own order (an album).
    var orders: [TrackOrder] = []
    var order: TrackOrder = .custom
    var onSort: (TrackOrder) -> Void = { _ in }
    @LocalState private var hovering = false

    var body: some View {
        let compact = viewMode == "compact"
        MenuButton(entries: { entries }) {
            HStack(spacing: 8) {
                // As on Spotify: the order the list is in, or how it looks where it cannot be sorted.
                Text(orders.isEmpty ? (compact ? "Compact" : "List") : order.label).font(.mix(14))
                ViewModeGlyph(compact: compact)
                    .stroke(style: StrokeStyle(lineWidth: 1.5, lineCap: .round))
                    .frame(width: 15, height: 12)
            }
            .foregroundStyle(hovering ? PP.iconHover : PP.icon)
            .contentShape(Rectangle())
        }
        .fixedSize()
        .onHover { hovering = $0 }
        .help("View as")
    }

    /// As Spotify's: Sort by and View as under small grey headings, the chosen one green with a check.
    private var entries: [MenuEntry] {
        var entries: [MenuEntry] = []
        if !orders.isEmpty {
            entries.append(.header("Sort by"))
            for option in orders { entries.append(.item(option.label, checked: option == order) { onSort(option) }) }
            entries.append(.divider)
        }
        entries.append(.header("View as"))
        for (mode, title) in [("compact", "Compact"), ("list", "List")] {
            entries.append(.item(title, icon: .custom(AnyView(ViewModeGlyph(compact: mode == "compact").stroke(style: StrokeStyle(lineWidth: 1.5, lineCap: .round)).padding(.vertical, 2))),
                                 checked: viewMode == mode) { viewMode = mode })
        }
        return entries
    }
}

/// Before the artist while the song's chords are being made: a small green ring that fills, or a dotted one while it waits
/// its turn. Nothing otherwise (a chord icon per row was ugly: Mark, 2026-12-02); songs without chords are in Songs with
/// chords › Without chords.
struct ChordBadge: View {
    let song: Song

    var body: some View {
        let maker = ChordMaker.shared
        if maker.current?.id == song.id {
            ZStack {
                Circle().stroke(PP.subdued.opacity(0.35), lineWidth: 2)
                Circle().trim(from: 0, to: max(0.04, maker.progress)).stroke(PP.primary, style: StrokeStyle(lineWidth: 2, lineCap: .round))
                    .rotationEffect(.degrees(-90))
            }
            .frame(width: 13, height: 13)
            .padding(1)
            .help("Generating chords")
        } else if maker.isMaking(song) {
            Circle().stroke(PP.subdued.opacity(0.5), style: StrokeStyle(lineWidth: 2, dash: [2, 2.6])).frame(width: 13, height: 13).padding(1)
                .help("Waiting to generate chords")
        }
    }
}

struct TrackRow: View {
    let index: Int
    let song: Song
    /// The list the row is in: what plays after it when it is started.
    var context: [Song] = []
    var showAlbum = true
    var showAdded = true
    var showCover = true
    /// Compact: one line, no cover, the artist in a column of its own.
    var compact = false
    /// The play count in a column of its own, as Spotify's Popular on an artist page.
    var showPlays = false
    /// The width of the number in front, the same on every row of the list: see `indexWidth(for:)`.
    var indexWidth: CGFloat = 24
    /// Date added as "ago" or as the date, the other way round (tracks.addedRelative, read by the list).
    var addedFlipped = false
    /// On the page of your own playlist: Remove from this playlist in its menu.
    var playlist: PlaylistPlace? = nil
    @Environment(PlayerModel.self) private var model

    /// Room for the largest number of a list on one line: 24 up to 99 songs, then wider for each digit, as Spotify's column
    /// grows. In 24 a number from 100 on broke over two lines (Mark, 2026-12-04).
    static func indexWidth(for count: Int) -> CGFloat {
        max(24, CGFloat(String(max(count, 1)).count) * 10 + 2)
    }
    /// The pointer is over the row. It only counts once the list stands still: see `hovering`.
    @LocalState private var pointer = false
    @LocalState private var showPlaylists = false

    var body: some View {
        let playing = song == model.current
        let saved = model.likedIDs.contains(song.id) || Library.shared.inPlaylist(song)
        let selected = model.selectedSong == song.id
        // On Liked Songs everything is saved: the check only under the pointer, as Spotify.
        let showCheck = saved && (model.route != .liked || lit)
        HStack(spacing: 16) {
            ZStack {
                if hovering {
                    // The play mark under the pointer plays this song, as in Spotify; on the song that plays it pauses.
                    Button {
                        if playing { model.setPlaying(!model.isPlaying) } else { model.play(song, in: context) }
                    } label: {
                        PlayerIconImage(symbol: playing && model.isPlaying ? "pause.fill" : "play.fill", size: 14)
                            .frame(width: 24, height: 24)
                    }
                    .buttonStyle(PressStyle())
                    .help(playing && model.isPlaying ? "Pause" : "Play \(song.title)")
                } else if playing {
                    NowPlayingMark()
                } else {
                    // Plain digits as Spotify's, no thousands dot (2994, not 2.994).
                    Text(verbatim: String(index)).font(.mix(16, tabular: true)).foregroundStyle(PP.subdued)
                        .lineLimit(1).fixedSize()
                }
            }
            .frame(width: indexWidth)
            HStack(spacing: 12) {
                if showCover && !compact { CoverArt(album: song.album, radius: 4).frame(width: 40, height: 40) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(song.title).font(.mix(16)).foregroundStyle(playing ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
                    if !compact {
                        HStack(spacing: 6) {
                            ChordBadge(song: song)
                            LinkText(song.artist, live: live) { model.go(.artist(song.artist)) }.font(.mix(14)).foregroundStyle(lit || selected ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.subdued))
                        }
                    }
                }
                .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            // Artist and album go white under the pointer, as Spotify's; the date and the time stay grey.
            if compact {
                HStack(spacing: 6) {
                    ChordBadge(song: song)
                    LinkText(song.artist, live: live) { model.go(.artist(song.artist)) }.font(.mix(14)).foregroundStyle(lit || selected ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.subdued)).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            if showAlbum {
                LinkText(song.album.title, live: live) { model.go(.album(song.album.id)) }.font(.mix(14)).foregroundStyle(lit || selected ? AnyShapeStyle(.primary) : AnyShapeStyle(PP.subdued)).lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            if showAdded {
                AddedDate(song: song, flipped: addedFlipped, live: live)
                    .frame(width: 130, alignment: .leading)
            }
            if showPlays {
                Text(song.playCount > 0 ? song.playCount.formatted() : "").font(.mix(14, tabular: true)).foregroundStyle(PP.subdued).lineLimit(1)
                    .frame(width: 130, alignment: .leading)
            }
            // As in Spotify: a green check when the song is saved (liked or in a playlist), a plus under the pointer to
            // save it. The plus saves it to Liked Songs and opens the list of playlists; the check opens that list too.
            ZStack {
                if showCheck && !live {
                    // The same check, as a button only under the pointer.
                    PlayerIconImage(symbol: "checkmark.circle.fill", size: 17).foregroundStyle(PP.primary)
                } else if showCheck {
                    Button { showPlaylists = true } label: {
                        PlayerIconImage(symbol: "checkmark.circle.fill", size: 17).foregroundStyle(PP.primary)
                    }
                    .buttonStyle(PressStyle())
                    .help("Saved. Change where")
                } else if !saved && (hovering || showPlaylists) {
                    Button {
                        model.setLiked(song, true)
                        showPlaylists = true
                    } label: {
                        PlayerIconImage(symbol: "plus.circle", size: 17).foregroundStyle(PP.subdued)
                    }
                    .buttonStyle(PressStyle())
                    .help("Save to Liked Songs")
                }
            }
            .frame(width: 24)
            // The list of playlists hangs here only on the row under the pointer, or while it is open.
            .background {
                if live || showPlaylists {
                    Color.clear.popover(isPresented: $showPlaylists, arrowEdge: .bottom) { AddToPlaylistView(song: song) }
                }
            }
            Text(song.duration).font(.mix(14, tabular: true)).foregroundStyle(PP.subdued).frame(width: 44, alignment: .center)
            ZStack {
                if lit {
                    MenuButton(owner: menuOwner, entries: { SongMenu.entries(for: song, playlist: playlist) }) {
                        PlayerIconImage(symbol: "ellipsis", size: 15).foregroundStyle(PP.subdued)
                            .frame(width: 24, height: 24).contentShape(Rectangle())
                    }
                    .fixedSize()
                    .help("More for \(song.title)")
                }
            }
            .frame(width: 24)
        }
        .padding(.horizontal, 12)
        .frame(height: compact ? 34 : 56)
        // Spotify's rows: white 10% under the pointer, 30% when chosen, a corner of 4.
        .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(selected ? 0.3 : lit ? 0.1 : 0)))
        .contentShape(Rectangle())
        .onTapGesture(count: 2) { model.play(song, in: context) }
        // One click chooses the row, as in Spotify (the arrow keys move it, Enter plays it); two play it.
        .simultaneousGesture(TapGesture().onEnded { TrackSelection.select(song, in: context) })
        .onHover { pointer = $0 && !Debug.active }
        .onAppear {
            if Debug.hovered(song.title) { pointer = true }
            // A scripted run presses the plus: saved to Liked Songs, and the list of playlists open.
            if Debug.active, ProcessInfo.processInfo.environment["PP_SHOW_PLAYLISTS"] == song.title {
                model.setLiked(song, true)
                showPlaylists = true
            }
        }
        .animation(nil, value: lit)
        .spotContextMenu(owner: menuOwner, enabled: live) {
            // A right click chooses the row too.
            TrackSelection.select(song, in: context)
            return SongMenu.entries(for: song, playlist: playlist)
        }
    }

    private var menuOwner: String { "track:\(index):" + song.id }
    /// Lit under the pointer and while its menu is open, as Spotify's rows.
    private var lit: Bool { hovering || MenuPresenter.shared.owner == menuOwner }
    /// Under the pointer, but not while the list scrolls: each row passing under a still pointer would light up and build
    /// its buttons and menu for one frame. When the list stops, the row under the pointer lights up.
    private var hovering: Bool { pointer && !ListScroll.shared.moving }
    /// Its links, date, check, playlist list and right click are there to use: under the pointer or with its menu open.
    /// The other rows draw the same without them, so scrolling a big list builds and checks far less (Mark, 2026-12-04:
    /// "niet per se heel soepel"). A scripted run has no pointer: every row is live then, unless it measures (PP_PERF).
    private var live: Bool { lit || Debug.liveRows }
}

/// A big title in Spotify's steps: the largest of 96, 72, 48 and 32 that fits on one line (a long title steps down
/// instead of shrinking little by little); at 32 it is cut off.
struct SteppedTitle: View {
    let text: String
    var largest: CGFloat = 96

    var body: some View {
        ViewThatFits(in: .horizontal) {
            if largest >= 96 { TitleFont.text(text, size: 96).lineLimit(1).fixedSize() }
            if largest >= 72 { TitleFont.text(text, size: 72).lineLimit(1).fixedSize() }
            TitleFont.text(text, size: 48).lineLimit(1).fixedSize()
            TitleFont.text(text, size: 32).lineLimit(1)
        }
    }
}

/// The clock over the times, as Spotify's: a round, and the hands straight up and straight to the right.
struct ClockIcon: Shape {
    func path(in rect: CGRect) -> Path {
        var p = Path()
        let r = min(rect.width, rect.height) / 2 - 0.75
        let c = CGPoint(x: rect.midX, y: rect.midY)
        p.addEllipse(in: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r))
        p.move(to: CGPoint(x: c.x, y: c.y - r * 0.6))
        p.addLine(to: c)
        p.addLine(to: CGPoint(x: c.x + r * 0.45, y: c.y))
        return p
    }
}

/// The list filter's mark above the saved checks: a circle with a check in it, in the clock's line.
struct CheckCircleIcon: Shape {
    func path(in rect: CGRect) -> Path {
        var p = Path()
        let r = min(rect.width, rect.height) / 2 - 0.75
        let c = CGPoint(x: rect.midX, y: rect.midY)
        p.addEllipse(in: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r))
        p.move(to: CGPoint(x: c.x - r * 0.42, y: c.y + r * 0.02))
        p.addLine(to: CGPoint(x: c.x - r * 0.1, y: c.y + r * 0.34))
        p.addLine(to: CGPoint(x: c.x + r * 0.46, y: c.y - r * 0.3))
        return p
    }
}

/// The small green triangle beside the column that sorts.
struct SortCaret: Shape {
    let up: Bool
    func path(in rect: CGRect) -> Path {
        var p = Path()
        if up {
            p.move(to: CGPoint(x: rect.midX, y: rect.minY)); p.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY)); p.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
        } else {
            p.move(to: CGPoint(x: rect.minX, y: rect.minY)); p.addLine(to: CGPoint(x: rect.maxX, y: rect.minY)); p.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
        }
        p.closeSubpath()
        return p
    }
}

/// The chosen song row, as in Spotify: a click chooses, the up and down arrows move the choice through the same list,
/// Enter plays it, Esc lets go. Another page lets go too.
@MainActor
enum TrackSelection {
    private static var context: [Song] = []
    private static var keys: Any?

    static func select(_ song: Song, in context: [Song]) {
        PlayerModel.shared.selectedSong = song.id
        self.context = context.isEmpty ? [song] : context
        guard keys == nil else { return }
        keys = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
            // With Command, Option or Control the keys belong to the menus: Command arrow down turns the volume down, also
            // while a song is selected (Mark, 2026-11-29).
            let plain = event.modifierFlags.intersection([.command, .option, .control]).isEmpty
            let used = plain && MainActor.assumeIsolated { TrackSelection.key(event.keyCode) }
            return used ? nil : event
        }
    }

    static func clear() { PlayerModel.shared.selectedSong = nil }

    private static func key(_ code: UInt16) -> Bool {
        let model = PlayerModel.shared
        guard let id = model.selectedSong, let index = context.firstIndex(where: { $0.id == id }) else { return false }
        // The list stays under the lyrics, hidden: the keys are not its own then.
        if model.fullPlayer || model.fullScreen { return false }
        // Typing in a field keeps its own keys.
        if let editor = NSApp.keyWindow?.firstResponder as? NSTextView, editor.isFieldEditor { return false }
        switch code {
        case 125: model.selectedSong = context[min(context.count - 1, index + 1)].id; return true
        case 126: model.selectedSong = context[max(0, index - 1)].id; return true
        case 36, 76: model.play(context[index], in: context); return true
        case 53: clear(); return true
        default: return false
        }
    }
}

/// The kinds of release on an artist page, by the number of songs (Navidrome does not say): seven or more an album,
/// four to six an EP, one to three a single.
enum ReleaseKind: CaseIterable {
    case popular, albums, singles

    var title: String {
        switch self {
        case .popular: "Popular releases"
        case .albums: "Albums"
        case .singles: "Singles and EPs"
        }
    }

    @MainActor static func of(_ album: Album) -> ReleaseKind {
        Library.shared.songs(for: .album(album.id)).count >= 7 ? .albums : .singles
    }

    /// The word under a cover.
    var single: String { self == .albums ? "Album" : "Single" }
}

/// A heart, drawn.
struct HeartShape: Shape {
    func path(in rect: CGRect) -> Path {
        var p = Path()
        let w = rect.width, h = rect.height
        p.move(to: CGPoint(x: rect.midX, y: rect.maxY))
        p.addCurve(to: CGPoint(x: rect.minX, y: rect.minY + h * 0.3), control1: CGPoint(x: rect.minX + w * 0.2, y: rect.maxY - h * 0.25), control2: CGPoint(x: rect.minX, y: rect.minY + h * 0.55))
        p.addArc(center: CGPoint(x: rect.minX + w * 0.25, y: rect.minY + h * 0.3), radius: w * 0.25, startAngle: .degrees(180), endAngle: .degrees(0), clockwise: false)
        p.addArc(center: CGPoint(x: rect.minX + w * 0.75, y: rect.minY + h * 0.3), radius: w * 0.25, startAngle: .degrees(180), endAngle: .degrees(0), clockwise: false)
        p.addCurve(to: CGPoint(x: rect.midX, y: rect.maxY), control1: CGPoint(x: rect.maxX, y: rect.minY + h * 0.55), control2: CGPoint(x: rect.maxX - w * 0.2, y: rect.maxY - h * 0.25))
        p.closeSubpath()
        return p
    }
}

/// The date a song was added: as Spotify, "3 days ago" for four weeks, then the date ("26 Oct 2026"). A click shows the
/// other way of saying it, and a click again goes back (Mark, 2026-11-29).
struct AddedDate: View {
    let song: Song
    /// "ago" and the date turned round, one setting for all rows (tracks.addedRelative), read by the list once rather
    /// than by every row.
    var flipped = false
    /// The click and its hint only under the pointer, as the row's links.
    var live = true

    var body: some View {
        let label = Text(text)
            .font(.mix(14))
            .foregroundStyle(PP.subdued)
            .lineLimit(1)
        if live {
            label
                .contentShape(Rectangle())
                .onTapGesture { UserDefaults.standard.set(!flipped, forKey: "tracks.addedRelative") }
                .help(flipped ? "Show the date" : "Show how long ago")
        } else {
            label
        }
    }

    private var text: String {
        guard let added = song.addedAt else { return song.added }
        let date = Date(timeIntervalSince1970: added)
        let recent = Date.now.timeIntervalSince(date) < 28 * 86_400
        // Recent ones say "ago", older ones the date; a click turns that round.
        return recent != flipped ? Self.relative.localizedString(for: date, relativeTo: .now) : Self.day.string(from: date)
    }

    private static let relative: RelativeDateTimeFormatter = {
        let f = RelativeDateTimeFormatter()
        f.locale = Locale(identifier: "en_GB")
        f.unitsStyle = .full
        return f
    }()
    private static let day: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_GB")
        f.dateFormat = "d MMM yyyy"
        return f
    }()
}

// MARK: Search

struct SearchPage: View {
    let term: String
    /// The chip that is on: All, or one kind.
    @LocalState private var filter: ResultFilter = .all

    var body: some View {
        ScrollView { content }
        // The same margin above as at the sides, whatever the title bar's safe area is at that moment.
        .ignoresSafeArea(.container, edges: .top)
        .onChange(of: term) { filter = .all }
        // Spotify is asked once the typing has stopped for half a second.
        .task(id: term) {
            try? await Task.sleep(for: .milliseconds(500))
            if !Task.isCancelled { await SpotifyAccount.shared.search(term) }
        }
    }

    /// The page without its scrolling (a script draws it like this off screen).
    var content: some View {
        // Everything found, best first, as the panel under the field ranks it; then what Spotify has that the library has not.
        let found = term.isEmpty ? [] : SearchPanel.results(for: term, limit: 60)
        let spotify = term.isEmpty ? [] : SpotifyAccount.shared.results(for: term).map { SearchPanelRow.song($0) }
        return VStack(alignment: .leading, spacing: 36) {
            // In someone's Jam: what the host has comes first, as on the phone; a song picked there is added to the Jam.
            if JamGuest.shared.active, !term.isEmpty { JamSearchSection(term: term) }
            if term.isEmpty { browse } else if found.isEmpty && spotify.isEmpty { NoResults(term: term) } else { results(found, spotify: spotify) }
        }
        .padding(.horizontal, margin)
        // The chips 16 under the top, as Spotify's (the browse page keeps the page margin).
        .padding(.top, term.isEmpty ? margin : 16)
        .padding(.bottom, 24)
    }

    private var genres: [Album] {
        var seen = Set<String>()
        return Array(Library.shared.albums.filter { !$0.genre.isEmpty && seen.insert($0.genre).inserted }.prefix(8))
    }

    private let moods: [(String, Int)] = [("Focus", 6), ("Late Night", 0), ("Sunday Morning", 3), ("Rainy Days", 7)]

    private var browse: some View {
        VStack(alignment: .leading, spacing: 36) {
            RecentSearches()
            if !genres.isEmpty {
                VStack(alignment: .leading, spacing: 14) {
                    Text("Browse all").titleFont(24)
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 24), count: 4), spacing: 24) {
                        ForEach(genres) { album in BrowseTile(title: album.genre, album: album) }
                    }
                }
            }
            // The moods are made up: only the sample music has them.
            if Library.shared.isSample {
                VStack(alignment: .leading, spacing: 14) {
                    Text("Moods").titleFont(24)
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 16), count: 4), spacing: 16) {
                        ForEach(moods, id: \.0) { mood in BrowseTile(title: mood.0, album: Library.shared.album(at: mood.1)) }
                    }
                }
            }
        }
    }

    /// Spotify's results page (measured on open.spotify.com, 2026-11-27): one column of at most 1152 in the middle; the
    /// chips; the best match as a wide card (104 high, 10% white, corner 6); then every other match as a row of 80 with
    /// its kind in a small grey tag.
    private func results(_ found: [SearchPanelRow], spotify: [SearchPanelRow]) -> some View {
        let shown = filter == .spotify ? spotify : filter == .all ? found : found.filter(filter.matches)
        let songs = found.compactMap { row -> Song? in if case .song(let song) = row { song } else { nil } }
        return VStack(alignment: .leading, spacing: 16) {
            ResultChips(filter: $filter, found: found, hasSpotify: !spotify.isEmpty)
            if filter == .all, let top = shown.first {
                TopResultCard(row: top)
            }
            VStack(spacing: 0) {
                ForEach(filter == .all ? Array(shown.dropFirst()) : shown) { row in
                    SearchResultRow(row: row, songs: songs)
                }
            }
            if filter == .all, !spotify.isEmpty {
                SpotifyResultsHeader().padding(.top, found.isEmpty ? 0 : 20)
                VStack(spacing: 0) {
                    ForEach(spotify) { row in SearchResultRow(row: row, songs: []) }
                }
            }
        }
        .frame(maxWidth: 1152, alignment: .leading)
        .frame(maxWidth: .infinity)
    }
}

/// The host's library in a search while in their Jam: asked once the typing stops, at most 50 songs, each added to the Jam
/// with a click.
private struct JamSearchSection: View {
    let term: String
    @LocalState private var songs: [Song] = []
    @LocalState private var asked = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("In \(JamWire.title(JamGuest.shared.host ?? ""))").titleFont(24)
            if songs.isEmpty {
                Text(asked == term ? "Nothing found there" : "Looking\u{2026}").font(.mix(14)).foregroundStyle(PP.subdued)
            }
            VStack(spacing: 0) {
                ForEach(KeyedSong.rows(songs)) { row in SearchResultRow(row: .song(row.song), songs: []) }
            }
        }
        .frame(maxWidth: 1152, alignment: .leading)
        .frame(maxWidth: .infinity)
        .task(id: term) {
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled, let results = await JamGuest.shared.search(term) else { return }
            songs = results.songs.map { JamGuest.song(for: $0, place: -2, library: false) }
            asked = term
        }
    }
}

/// A row of a song list by an id that is unique in the list: a playlist can hold the same song twice, and one id twice in
/// a ForEach makes SwiftUI draw rows wrongly. The first time a song is its own id, a second time the id and its number.
struct KeyedSong: Identifiable {
    let id: String
    let index: Int
    let song: Song

    static func rows(_ songs: [Song]) -> [KeyedSong] {
        var seen: [String: Int] = [:]
        return songs.enumerated().map { index, song in
            let earlier = seen[song.id, default: 0]
            seen[song.id] = earlier + 1
            return KeyedSong(id: earlier == 0 ? song.id : "\(song.id)#\(earlier)", index: index, song: song)
        }
    }
}

/// Spotify's bar when the header has gone by (measured: 64 high in the header's colour under black 60%, play 48 16 from
/// the edge, the title 24 bold 8 beside it), and the column titles held under it on #1F1F1F. A view of its own that reads
/// `past`, so they come and go without the list page being drawn again.
private struct TrackListBar<Columns: View>: View {
    let past: ScrolledFlags
    let header: TrackHeader
    let songs: [Song]
    let columns: Columns

    var body: some View {
        VStack(spacing: 0) {
            if past.bar {
                HStack(spacing: 8) {
                    PlayCircle(title: header.title, songs: { songs }, size: 48)
                    Text(header.title).titleFont(24).lineLimit(1).foregroundStyle(.white)
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 16)
                .frame(height: 64)
                .background(header.tint.overlay(Color.black.opacity(0.6)))
                .transition(.opacity)
            }
            if past.columns {
                columns.background(PP.adaptive(0xF2F2F2, 0x1F1F1F))
            }
        }
        .animation(.easeOut(duration: 0.15), value: past.bar)
    }
}

/// Whether a list is scrolled past its play button and past its column titles: Spotify's bar comes in at the top then.
@MainActor @Observable
final class ScrolledFlags {
    var bar = false
    var columns = false
}

/// How the list page was left when the lyrics opened over it: where it was scrolled, and what was searched or filtered
/// in it. Closing the lyrics builds the page anew, which started at the top with the whole list (Mark, 2026-12-04 and
/// 2026-12-05: a song searched for and started, then the lyrics, and the search was gone).
@MainActor
final class ListPlace {
    static let shared = ListPlace()
    /// How far the list on screen is scrolled now.
    var y: CGFloat = 0

    struct Left {
        var route: Route
        var y: CGFloat
        var filter: String
        var searching: Bool
        var genre: String?
        var alternative: String?
    }

    private var left: Left?

    func leave(_ left: Left) { self.left = left }

    /// How to come back, once, when it is that page coming back.
    func comingBack(to route: Route) -> Left? {
        defer { left = nil }
        guard let left, left.route == route else { return nil }
        return left
    }
}

/// What a list page works out from its songs, kept until the songs or the order change. The page is drawn again when the
/// window gets wider, the lyrics open and close or the list is sorted; sorting a few thousand songs by name each time
/// took a tenth of a second and made those moments stutter (2026-12-04).
@MainActor
final class TrackListMemo {
    /// One per page, so a page built again (back from the lyrics, say) does not sort again.
    private static var pages: [Route: TrackListMemo] = [:]

    static func of(_ route: Route) -> TrackListMemo {
        if let memo = pages[route] { return memo }
        if pages.count > 12 { pages.removeAll() }
        let memo = TrackListMemo()
        pages[route] = memo
        return memo
    }

    private var base: [Song] = []
    private var order: TrackOrder?
    private var reversed = false
    private var sortedSongs: [Song] = []
    private var genreSource: [Song]?
    private var genreList: [String] = []
    private var rowSource: [Song]?
    private var rowList: [KeyedSong] = []

    func sorted(_ base: [Song], order: TrackOrder?, reversed: Bool) -> [Song] {
        guard order != self.order || reversed != self.reversed || base != self.base else { return sortedSongs }
        self.base = base
        self.order = order
        self.reversed = reversed
        sortedSongs = order.map { $0.sorted(base, reversed: reversed, fields: \.orderFields) } ?? base
        return sortedSongs
    }

    /// The genres in the list from the songs' own tags, the one with most songs first.
    func genres(of songs: [Song]) -> [String] {
        if songs == genreSource { return genreList }
        var counts: [String: Int] = [:]
        for song in songs { for genre in song.genres { counts[genre, default: 0] += 1 } }
        genreSource = songs
        genreList = counts.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.prefix(15).map(\.key)
        return genreList
    }

    func rows(of songs: [Song]) -> [KeyedSong] {
        if songs == rowSource { return rowList }
        rowSource = songs
        rowList = KeyedSong.rows(songs)
        return rowList
    }
}

/// A song dragged to another place in your own playlist, as Spotify's: picked up with the queue's little label, Spotify's
/// green line where it will land, saved on Navidrome when let go (Library.movePlaylistSong). `song` nil is the room
/// under the last song, which only takes a drop.
private struct PlaylistDrag: ViewModifier {
    let playlistID: String?
    let place: Int
    let song: Song?
    @Binding var target: Int?

    func body(content: Content) -> some View {
        if let playlistID {
            content
                .modifier(PickUp(song: song, place: place))
                .dropDestination(for: String.self) { items, _ in
                    target = nil
                    guard let payload = items.first, payload.hasPrefix("playlist:"), let from = Int(payload.dropFirst("playlist:".count)) else { return false }
                    // Let go on itself: nothing moves, but the drop counts, so the label goes at once.
                    if from != place { Task { await Library.shared.movePlaylistSong(playlistID: playlistID, from: from, before: place) } }
                    return true
                } isTargeted: { inside in
                    if inside { target = place } else if target == place { target = nil }
                }
                .overlay(alignment: .top) { DropLine(visible: target == place) }
        } else {
            content
        }
    }

    private struct PickUp: ViewModifier {
        let song: Song?
        let place: Int

        func body(content: Content) -> some View {
            if let song { content.draggable("playlist:\(place)") { QueueDragPreview(song: song) } } else { content }
        }
    }
}

/// Where a list is scrolled to, as far as its bar and column titles care.
private struct ScrolledPast: Equatable {
    var bar: Bool
    var columns: Bool
}

/// The kinds the chips filter on.
enum ResultFilter: CaseIterable {
    case all, songs, albums, artists, playlists, spotify

    var title: String {
        switch self {
        case .all: "All"
        case .songs: "Songs"
        case .albums: "Albums"
        case .artists: "Artists"
        case .playlists: "Playlists"
        case .spotify: "Spotify"
        }
    }

    func matches(_ row: SearchPanelRow) -> Bool {
        switch (self, row) {
        case (.all, _), (.songs, .song), (.albums, .album), (.artists, .artist), (.playlists, .playlist): true
        default: false
        }
    }
}

/// Spotify's chips over the results: 32 high, 8 apart, 14; the one that is on white with black, the others 10% white.
/// A kind with nothing found has no chip.
private struct ResultChips: View {
    @Binding var filter: ResultFilter
    let found: [SearchPanelRow]
    var hasSpotify = false

    var body: some View {
        HStack(spacing: 8) {
            ForEach(ResultFilter.allCases.filter { kind in
                kind == .all || (kind == .spotify ? hasSpotify : found.contains(where: kind.matches))
            }, id: \.self) { kind in
                Button { filter = kind } label: {
                    Text(kind.title)
                        .font(.mix(14))
                        .foregroundStyle(filter == kind ? Color.black : Color.primary)
                        .padding(.horizontal, 12)
                        .frame(height: 32)
                        .background(Capsule().fill(filter == kind ? Color.white : Color.primary.opacity(0.1)))
                        .contentShape(Capsule())
                }
                .buttonStyle(PressStyle())
            }
        }
    }
}

/// The best match, as Spotify's wide card: cover 72, title 24 bold, the kind and the artist in 14 under it, and on the
/// right the menu, the save check and a green play of 48.
private struct TopResultCard: View {
    let row: SearchPanelRow
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false

    var body: some View {
        HStack(spacing: 24) {
            ResultPicture(row: row, size: 72)
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title).font(.mix(24, .bold)).lineLimit(1)
                Text(row.kindAndArtist).font(.mix(14)).foregroundStyle(PP.subdued).lineLimit(1)
            }
            Spacer(minLength: 16)
            HStack(spacing: 24) {
                if case .song(let song) = row {
                    QueueMore(song: song, owner: "top:" + song.id).opacity(hovering ? 1 : 0)
                    ResultSave(song: song, hovering: hovering)
                }
                GreenPlayButton(size: 48, label: "Play \(row.title)") { play() }
            }
        }
        .padding(16)
        .frame(height: 104)
        .background(RoundedRectangle(cornerRadius: 6, style: .continuous).fill(Color.primary.opacity(hovering ? 0.14 : 0.1)))
        .contentShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
        .onTapGesture { open() }
        .onHover { hovering = $0 && !Debug.active }
        .animation(Motion.fade, value: hovering)
    }

    /// A song plays; anything else opens, as from the panel.
    private func open() {
        if case .song = row { play() } else { SearchPanel.shared.open(row) }
    }

    private func play() {
        switch row {
        case .song: SearchPanel.shared.open(row)
        case .album(let album):
            SearchHistory.shared.remember(SearchHistory.code(album: album))
            model.play(Library.shared.songs(for: .album(album.id)))
        case .artist(let name, _):
            SearchHistory.shared.remember(SearchHistory.code(artist: name))
            model.play(Library.shared.songs(for: .artist(name)))
        case .playlist(let playlist):
            model.play(playlist.songs)
        case .suggestion:
            break
        }
    }
}

/// One match below the card: 80 high, cover 64 (round for an artist), title 16 and artist 14, the kind in a tag in the
/// last 282 of the row, and for a song the menu and the save check at the end. Lighter under the pointer, a play on the
/// cover; a double click plays a song, a click opens anything else.
private struct SearchResultRow: View {
    let row: SearchPanelRow
    let songs: [Song]
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false

    var body: some View {
        HStack(spacing: 12) {
            Button { play() } label: {
                ResultPicture(row: row, size: 64)
                    .overlay {
                        if hovering {
                            ZStack {
                                Color.black.opacity(0.5)
                                PlayGlyph().fill(Color.white).frame(width: 17, height: 20).offset(x: 1)
                            }
                            .clipShape(row.isArtist ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: 4, style: .continuous)))
                        }
                    }
            }
            .buttonStyle(PressStyle())
            .help("Play \(row.title)")
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title).font(.mix(16)).lineLimit(1)
                if let artist = row.artistLine {
                    Text(artist).font(.mix(14)).foregroundStyle(PP.subdued).lineLimit(1)
                }
            }
            Spacer(minLength: 12)
            HStack(spacing: 24) {
                Text(row.kind)
                    .font(.mix(12, .bold))
                    .foregroundStyle(PP.subdued)
                    .padding(.horizontal, 4)
                    .frame(height: 16)
                    .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(0.1)))
                Spacer(minLength: 0)
                if case .song(let song) = row {
                    QueueMore(song: song, owner: "result:" + song.id).opacity(hovering ? 1 : 0)
                    ResultSave(song: song, hovering: hovering)
                }
            }
            .frame(width: 282)
        }
        .padding(.horizontal, 12)
        .frame(height: 80)
        .background(RoundedRectangle(cornerRadius: 6, style: .continuous).fill(Color.primary.opacity(hovering ? 0.1 : 0)))
        .contentShape(Rectangle())
        .onTapGesture(count: 2) { if case .song = row { play() } }
        .onTapGesture { if case .song = row {} else { SearchPanel.shared.open(row) } }
        .onHover { hovering = $0 && !Debug.active }
        .animation(nil, value: hovering)
        .spotContextMenu(owner: "resultrow:" + row.id) {
            if case .song(let song) = row { SongMenu.entries(for: song) } else { [] }
        }
    }

    private func play() {
        switch row {
        case .song(let song):
            SearchHistory.shared.remember(SearchHistory.code(song: song))
            model.playFromSearch(song)
        case .album(let album):
            SearchHistory.shared.remember(SearchHistory.code(album: album))
            model.play(Library.shared.songs(for: .album(album.id)))
        case .artist(let name, _):
            SearchHistory.shared.remember(SearchHistory.code(artist: name))
            model.play(Library.shared.songs(for: .artist(name)))
        case .playlist(let playlist):
            model.play(playlist.songs)
        case .suggestion:
            break
        }
    }
}

/// The cover of a match: round for an artist, a corner of 4 for the rest.
private struct ResultPicture: View {
    let row: SearchPanelRow
    let size: CGFloat

    var body: some View {
        switch row {
        case .song(let song): CoverArt(album: song.album, radius: 4).frame(width: size, height: size)
        case .album(let album): CoverArt(album: album, radius: 4).frame(width: size, height: size)
        case .artist(_, let album): CoverArt(album: album, radius: 0).frame(width: size, height: size).clipShape(Circle())
        case .playlist(let playlist):
            if let album = playlist.songs.first?.album {
                CoverArt(album: album, radius: 4).frame(width: size, height: size)
            } else {
                RoundedRectangle(cornerRadius: 4).fill(Color.primary.opacity(0.1)).frame(width: size, height: size)
            }
        case .suggestion: Color.clear.frame(width: size, height: size)
        }
    }
}

/// Spotify's save mark at the end of a song: the green check when it is saved, a plus under the pointer when not.
private struct ResultSave: View {
    let song: Song
    let hovering: Bool
    @Environment(PlayerModel.self) private var model

    var body: some View {
        let saved = model.likedIDs.contains(song.id) || Library.shared.inPlaylist(song)
        // A Spotify song can't be saved here: it would have to go to Navidrome.
        if !song.isSpotify {
        Button { model.setLiked(song, !saved) } label: {
            PlayerIconImage(symbol: saved ? "checkmark.circle.fill" : "plus.circle", size: 16)
                .foregroundStyle(saved ? AnyShapeStyle(PP.primary) : AnyShapeStyle(PP.subdued))
                .frame(width: 16, height: 32)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .opacity(saved || hovering ? 1 : 0)
        .help(saved ? "Remove from Liked Songs" : "Save to Liked Songs")
        } else {
            Color.clear.frame(width: 16, height: 32)
        }
    }
}

extension SearchPanelRow {
    var title: String {
        switch self {
        case .suggestion(let text): text
        case .song(let song): song.title
        case .album(let album): album.title
        case .artist(let name, _): name
        case .playlist(let playlist): playlist.title
        }
    }

    /// The tag: Song, Album, Artist or Playlist; Spotify for a song from Spotify.
    var kind: String {
        switch self {
        case .suggestion: ""
        case .song(let song): song.isSpotify ? "Spotify" : "Song"
        case .album: "Album"
        case .artist: "Artist"
        case .playlist: "Playlist"
        }
    }

    /// The grey line under a row's title; an artist has none.
    var artistLine: String? {
        switch self {
        case .song(let song): song.artist
        case .album(let album): album.artist
        case .playlist(let playlist): "\(playlist.songs.count) songs"
        case .artist, .suggestion: nil
        }
    }

    /// Under the card's title: the kind and the artist, as "Song • Thomas Stenström".
    var kindAndArtist: String {
        if let artist = artistLine { "\(kind) • \(artist)" } else { kind }
    }

    var isArtist: Bool { if case .artist = self { true } else { false } }
}

/// Nothing found, as Spotify says it: the search in the title, a tip under it, in the middle of the page.
private struct NoResults: View {
    let term: String

    var body: some View {
        VStack(spacing: 12) {
            Text("No results found for \u{201C}\(term)\u{201D}")
                .titleFont(24)
                .multilineTextAlignment(.center)
            Text("Please make sure your words are spelled correctly, or use fewer or different keywords.")
                .font(.mix(16))
                .foregroundStyle(PP.subdued)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: 480)
        .frame(maxWidth: .infinity)
        .padding(.top, 120)
    }
}

/// Recent searches on the search page while nothing is typed, as in Spotify: what was opened from a search, newest first,
/// each with a cross under the pointer, and a way to clear them all. Works as SpotCopy's on Android.
struct RecentSearches: View {
    private var history: SearchHistory { SearchHistory.shared }

    var body: some View {
        let recent = history.codes.compactMap(RecentSearch.init(code:))
        if !recent.isEmpty {
            VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .firstTextBaseline) {
                    Text("Recent searches").titleFont(24)
                    Spacer()
                    ShowAllButton(title: "Clear recent searches") { withAnimation(Motion.panel) { history.clear() } }
                }
                FittingRow(items: Array(recent.prefix(12)), minWidth: 150, spacing: 12) { item in
                    RecentSearchCard(item: item)
                }
            }
            .transition(.opacity)
        }
    }
}

private struct RecentSearchCard: View {
    let item: RecentSearch
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Group {
                switch item {
                case .album(let album): CoverArt(album: album, radius: 6)
                case .song(let song): CoverArt(album: song.album, radius: 6)
                case .artist(_, let album): CoverArt(album: album, radius: 0).clipShape(Circle())
                }
            }
            .aspectRatio(1, contentMode: .fit)
            .shadow(color: .black.opacity(0.3), radius: 8, y: 4)
            Text(title).font(.mix(16)).lineLimit(1)
            Text(subtitle).font(.mix(14)).foregroundStyle(PP.subdued).lineLimit(1)
        }
        .padding(10)
        .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(Color.primary.opacity(hovering ? 0.08 : 0)))
        // The cross in the corner, under the pointer, takes it out of the list.
        .overlay(alignment: .topTrailing) {
            Button { withAnimation(Motion.panel) { SearchHistory.shared.forget(item.id) } } label: {
                PlayerIconImage(symbol: "xmark", size: 10)
                    .foregroundStyle(.white)
                    .frame(width: 24, height: 24)
                    .background(Circle().fill(Color.black.opacity(0.7)))
            }
            .buttonStyle(PressStyle())
            .padding(14)
            .opacity(hovering ? 1 : 0)
            .help("Remove from recent searches")
        }
        .contentShape(Rectangle())
        .onTapGesture(perform: open)
        .onHover { hovering = $0 }
        .animation(Motion.fade, value: hovering)
    }

    private var title: String {
        switch item {
        case .album(let album): album.title
        case .song(let song): song.title
        case .artist(let name, _): name
        }
    }

    private var subtitle: String {
        switch item {
        case .album(let album): "Album • \(album.artist)"
        case .song(let song): "Song • \(song.artist)"
        case .artist: "Artist"
        }
    }

    /// As from the results: an album or artist opens, a song plays with its album after it.
    private func open() {
        SearchHistory.shared.remember(item.id)
        switch item {
        case .album(let album): model.go(.album(album.id))
        case .artist(let name, _): model.go(.artist(name))
        case .song(let song): model.play(song, in: Library.shared.songs(for: .album(song.album.id)))
        }
    }
}

/// A coloured tile with its cover tipped into the corner, for genres and moods.
struct BrowseTile: View {
    let title: String
    let album: Album

    var body: some View {
        ZStack(alignment: .topLeading) {
            Color(hex: album.tint)
            // As Spotify's Browse all (measured): 140 high, corner 8, the title 24 bold 16 in, the cover with a corner of 4
            // turned 25 degrees in the bottom right.
            CoverArt(album: album, radius: 4)
                .frame(width: 100, height: 100)
                .rotationEffect(.degrees(25))
                .shadow(color: .black.opacity(0.2), radius: 4, y: 2)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                .offset(x: 18, y: 4)
            Text(title).titleFont(24).foregroundStyle(.white).padding(16)
        }
        .frame(height: 140)
        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .hoverLift()
        .contentShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .onTapGesture { PlayerModel.shared.go(.genre(title)) }
    }
}

/// Before there is any music: what PixelPlayer needs, and the one step to get there.
struct ConnectPage: View {
    @Environment(PlayerModel.self) private var model
    @Environment(\.openSettings) private var openSettings

    var body: some View {
        let library = Library.shared
        VStack(spacing: 20) {
            // Spotify's own house, the one of Home in the top bar.
            SpotifyIcon(name: "home_on")
                .fill(PP.primary, style: FillStyle(eoFill: true))
                .frame(width: 44, height: 44)
                .frame(width: 96, height: 96)
                .background(Circle().fill(Color.primary.opacity(0.06)))
            VStack(spacing: 6) {
                Text(library.scanning ? "Reading your music" : "Connect your music").titleFont(24)
                Text(library.scanning ? "The first time takes a moment for a large folder. Your songs appear here by themselves."
                     : "\(AppName.shown) plays your Navidrome library, with the music on this Mac first.")
                    .foregroundStyle(PP.subdued)
                    .multilineTextAlignment(.center)
            }
            if library.scanning {
                ProgressView().controlSize(.small)
            }
            switch library.status {
            case .loading(let what):
                HStack(spacing: 8) { ProgressView().controlSize(.small); Text(what).foregroundStyle(PP.subdued) }
            case .failed(let message):
                Text(message).foregroundStyle(.red).multilineTextAlignment(.center)
            default:
                EmptyView()
            }
            HStack(spacing: 12) {
                Button("Connect to Navidrome…") {
                    model.settingsTab = .sources
                    openSettings()
                }
                .buttonStyle(PillButtonStyle(kind: .primary))
                Button("Choose Music Folder…") { _ = MusicFolder.choose() }
                    .buttonStyle(PillButtonStyle(kind: .outline))
            }
        }
        .frame(maxWidth: 440)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

// MARK: Shelves

extension Mix {
    /// A Daily Mix from Navidrome gets its two-colour cover, the other mixes four covers.
    var artwork: Artwork {
        if let pair { return .dailyMix(title, pair, covers.first) }
        return .collage(covers + covers.reversed())
    }
}

/// One thing on a shelf: an album, an artist (round) or a mix.
enum ShelfItem {
    /// `release`: an album of the artist whose page this is, with the year as its second line.
    case album(Album), artist(Album), mix(Mix), release(Album)
}

/// What each shelf holds, the same in its row and on its Show all page.
@MainActor
enum Shelves {
    static func title(_ key: String) -> String {
        if key == "mixes" { return "Mixes for you" }
        if key == "recent" { return "Recently played" }
        if key.hasPrefix("albums:") { return "Albums for \u{201C}\(key.dropFirst("albums:".count))\u{201D}" }
        return "More like this"
    }

    static func items(_ key: String) -> [ShelfItem] {
        let library = Library.shared
        let parts = key.split(separator: ":", maxSplits: 1).map(String.init)
        let value = parts.count > 1 ? parts[1] : ""
        switch parts.first ?? "" {
        case "mixes":
            return library.mixes.map(ShelfItem.mix)
        case "recent":
            // Every third one as its artist, the way a list of recent things reads.
            return library.recentAlbums.enumerated().map { $0.offset % 3 == 2 ? .artist($0.element) : .album($0.element) }
        case "more-album":
            // The other albums of the same artist, newest first, with the year under them (Spotify's "More by").
            let artist = library.albums.first { $0.id == value }?.artist ?? ""
            return library.albums.filter { $0.artist == artist && $0.id != value }.sorted { $0.year > $1.year }.map(ShelfItem.release)
        case "more-artist":
            let album = library.albums.first { $0.artist == value } ?? library.album(at: 0)
            return library.albums.filter { ($0.artist == value || $0.genre == album.genre) && $0.id != album.id }.map(ShelfItem.album)
        case "albums":
            return library.albums.filter { [$0.title, $0.artist].contains { $0.looselyContains(value) } }.map(ShelfItem.album)
        default:
            return []
        }
    }
}

/// A cover on a shelf. A click opens the album or the artist, or plays the mix.
struct ShelfCell: View {
    let item: ShelfItem

    var body: some View {
        Group {
            switch item {
            case .album(let album):
                CoverCell(art: .album(album), title: album.title, subtitle: album.artist) { Library.shared.songs(for: .album(album.id)) }
            case .release(let album):
                CoverCell(art: .album(album), title: album.title, subtitle: album.year > 0 ? String(album.year) : "Album") { Library.shared.songs(for: .album(album.id)) }
            case .artist(let album):
                CoverCell(art: .artist(album), title: album.artist, subtitle: "Artist", round: true) { Library.shared.songs(for: .artist(album.artist)) }
            case .mix(let mix):
                CoverCell(art: mix.artwork, title: mix.title, subtitle: mix.subtitle) { Library.shared.songs(for: mix) }
            }
        }
        // A click on the cover opens it; the green button on the cover plays it.
        .onTapGesture {
            let model = PlayerModel.shared
            switch item {
            case .album(let album), .release(let album): model.go(.album(album.id))
            case .artist(let album): model.go(.artist(album.artist))
            case .mix(let mix): model.go(.mix(mix.id))
            }
        }
    }
}

/// Everything on one shelf, from its Show all: the covers in a grid, as many across as fit.
struct ShelfPage: View {
    let key: String

    var body: some View {
        let items = Shelves.items(key)
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                Text(Shelves.title(key)).titleFont(32)
                if items.isEmpty {
                    Text("Nothing here yet").foregroundStyle(PP.subdued)
                }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 160), spacing: 20, alignment: .top)], alignment: .leading, spacing: 28) {
                    ForEach(items.indices, id: \.self) { ShelfCell(item: items[$0]) }
                }
            }
            .padding(.horizontal, margin)
            .padding(.top, margin)
            .padding(.bottom, 24)
        }
        // The same margin above as at the sides, whatever the title bar's safe area is at that moment.
        .ignoresSafeArea(.container, edges: .top)
    }
}

extension String {
    /// A search that ignores capitals and accents, so "stenstrom" finds "Stenström" and "cafe" finds "Café".
    func looselyContains(_ other: String) -> Bool {
        range(of: other, options: [.caseInsensitive, .diacriticInsensitive]) != nil
    }
}

extension Song {
    /// The genres in the song's tags; several in one tag are split at a semicolon, comma or bar.
    var genres: [String] {
        album.genre.split(whereSeparator: { ";,|".contains($0) }).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    /// Whether the search in a list finds it: in the title, the artist or the album.
    func matches(_ text: String) -> Bool {
        title.looselyContains(text) || artist.looselyContains(text) || album.title.looselyContains(text)
    }
}

/// Spotify's download button: a green disc with the arrow cut out once every song in the list is on this Mac (Mark,
/// 2026-11-26: filled, not a green ring). The grey ring while some still come from the server only.
struct DownloadedMark: View {
    let songs: [Song]

    var body: some View {
        let streaming = songs.filter { !$0.isLocal }.count
        Group {
            // Spotify's size, measured: a 32 box with the circle 22 of 24 across (29.3), so the traced icon (circle 57.5 of 59)
            // is 30 across.
            if streaming == 0 && !songs.isEmpty {
                // Downloaded: Spotify's green disc with the arrow cut out of it.
                SpotifyIcon(name: "downloaded").fill(PP.primary, style: FillStyle(eoFill: true)).frame(width: 30, height: 30)
            } else {
                PlayerIconImage(symbol: "arrow.down.circle", size: 30 / 1.05).foregroundStyle(PP.icon)
            }
        }
        .font(.system(size: 27, weight: .light))
        .frame(width: 36, height: 56)
        .help(streaming == 0 ? "Downloaded: every song is on this Mac" : streaming == 1 ? "1 song plays from your server" : "\(streaming) songs play from your server")
    }
}

/// The magnifier beside the sort menu: it opens a field that searches the list, as on Spotify. Esc or the magnifier again
/// closes it and shows the whole list.
struct ListSearch: View {
    @Binding var text: String
    @Binding var open: Bool
    var placeholder = "Search in playlist"
    @FocusState private var focused: Bool
    @LocalState private var hovering = false

    var body: some View {
        HStack(spacing: 4) {
            Button {
                withAnimation(Motion.panel) { open.toggle() }
                if open { focused = true } else { text = "" }
            } label: {
                PlayerIconImage(symbol: "magnifyingglass", size: 15)
                    .foregroundStyle(hovering || open ? PP.iconHover : PP.icon)
                    .frame(width: 30, height: 30)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .onHover { hovering = $0 }
            .help(open ? "Close search" : placeholder)
            if open {
                TextField(placeholder, text: $text)
                    .textFieldStyle(.plain)
                    .font(.mix(14))
                    .frame(width: 170)
                    .focused($focused)
                    .onExitCommand { withAnimation(Motion.panel) { open = false }; text = "" }
                    // In from the right edge of the box as it grows to the left, out the same way: the words go along
                    // with the magnifier, both ways the same. From the left they ran through the magnifier, the other
                    // way than the box (Mark, 2026-12-05).
                    .transition(.move(edge: .trailing).combined(with: .opacity))
            }
        }
        .padding(.trailing, open ? 10 : 0)
        .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(open ? 0.1 : 0)))
        // The words only show inside the box, never over the sort menu beside it.
        .clipShape(RoundedRectangle(cornerRadius: 4, style: .continuous))
    }
}

/// The genres under the buttons, as Spotify's: one row of at most 15, the most common first, and only as many as fit whole,
/// without scrolling or an arrow (Mark, 2026-11-26). A click filters the list to that genre; again shows all.
struct GenreChips: View {
    let genres: [String]
    @Binding var chosen: String?

    var body: some View {
        ChipRow(spacing: 8) {
            ForEach(genres.prefix(15), id: \.self) { genre in
                GenreChip(title: genre, chosen: chosen == genre) {
                    withAnimation(Motion.fade) { chosen = chosen == genre ? nil : genre }
                }
            }
        }
        .clipped()
    }
}

/// Measured on Mark's screenshot against the play button (56 pt in both): 32 high, 12 at the sides, text 14.
private struct GenreChip: View {
    let title: String
    let chosen: Bool
    let action: () -> Void
    @LocalState private var hovering = false

    var body: some View {
        Text(title)
            .font(.mix(14))
            .lineLimit(1)
            .fixedSize()
            .foregroundStyle(chosen ? Color.black : Color.primary)
            .padding(.horizontal, 12)
            .frame(height: 32)
            .background(Capsule().fill(chosen ? AnyShapeStyle(Color.white) : AnyShapeStyle(Color.primary.opacity(hovering ? 0.16 : 0.1))))
            .contentShape(Capsule())
            .onTapGesture(perform: action)
            .onHover { hovering = $0 }
            .animation(Motion.fade, value: hovering)
    }
}

/// One row, left to right, that leaves out whatever does not fit whole at the end instead of cutting it off or scrolling.
struct ChipRow: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let sizes = subviews.map { $0.sizeThatFits(.unspecified) }
        let natural = sizes.reduce(0) { $0 + $1.width } + spacing * CGFloat(max(0, sizes.count - 1))
        let width = proposal.width.map { $0.isFinite ? $0 : natural } ?? natural
        return CGSize(width: width, height: sizes.map(\.height).max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX
        var full = false
        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if !full && x + size.width <= bounds.maxX + 0.5 {
                subview.place(at: CGPoint(x: x, y: bounds.midY), anchor: .leading, proposal: ProposedViewSize(size))
                x += size.width + spacing
            } else {
                // Out of sight, past the clipped end of the row.
                full = true
                subview.place(at: CGPoint(x: bounds.maxX + 10_000, y: bounds.midY), anchor: .leading, proposal: ProposedViewSize(size))
            }
        }
    }
}

extension TrackOrder {
    /// The words in the sort menu.
    var label: String {
        switch self {
        case .custom: "Custom order"
        case .added: "Recently added"
        case .title: "Title"
        case .artist: "Artist"
        case .album: "Album"
        case .duration: "Length"
        }
    }
}

/// An artist, the way Spotify shows one: a wide picture with the name large over it, play and shuffle, the songs played
/// most, and the albums.
struct ArtistPage: View {
    let name: String
    @Environment(PlayerModel.self) private var model
    @LocalState private var showMore = false

    private var songs: [Song] { Library.shared.songs(for: .artist(name)) }

    /// Most played first (Navidrome counts the plays of every device); without counts, liked songs and then album order.
    private var popular: [Song] {
        let liked = model.likedIDs
        return songs.enumerated().sorted { a, b in
            if a.element.playCount != b.element.playCount { return a.element.playCount > b.element.playCount }
            let la = liked.contains(a.element.id), lb = liked.contains(b.element.id)
            if la != lb { return la }
            return a.offset < b.offset
        }.map(\.element)
    }

    private var albums: [Album] {
        var seen = Set<String>()
        return songs.map(\.album).filter { seen.insert($0.id).inserted }.sorted { $0.year > $1.year }
    }

    /// Other artists in the same genre, one album each for their round picture.
    private func similar(to genre: String) -> [Album] {
        guard !genre.isEmpty else { return [] }
        var seen: Set<String> = [name]
        return Array(Library.shared.albums.filter { $0.genre == genre && seen.insert($0.artist).inserted }.prefix(12))
    }

    @LocalState private var width: CGFloat = 900
    private let bannerHeight: CGFloat = 360
    /// Whether the page is scrolled past the play button: then Spotify's bar with play and the name comes in at the top.
    /// Only this flag changes while scrolling, so the page is not drawn again on every frame.
    @LocalState private var barOn = false
    /// Which releases Discography shows, by its chips.
    @LocalState private var releases: ReleaseKind = .popular

    var body: some View {
        let songs = songs
        let albums = albums
        let own = albums.filter { $0.artist == name }
        let appearsOn = albums.filter { $0.artist != name }
        let cover = own.first ?? albums.first ?? Library.shared.album(at: 0)
        let liked = songs.filter { model.likedIDs.contains($0.id) }
        let similar = similar(to: cover.genre)
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                banner(cover: cover, songs: songs, albums: albums)
                HStack(spacing: 24) {
                    PlayCircle(title: name, songs: { popular })
                    PlainIconButton(symbol: "shuffle", label: "Shuffle") { model.play(songs, shuffled: true) }
                    RoundMenu(songs: songs, share: name, radioArtist: name)
                }
                .padding(.horizontal, margin)
                .padding(.top, 24)
                .padding(.bottom, 20)
                VStack(alignment: .leading, spacing: 44) {
                    // Popular, and beside it on a wide window the songs you liked by this artist, as in Spotify.
                    HStack(alignment: .top, spacing: 36) {
                        popularList(songs: songs)
                        if !liked.isEmpty && width >= 1000 {
                            likedCard(liked, cover: cover).frame(width: 300)
                        }
                    }
                    if !liked.isEmpty && width < 1000 {
                        likedCard(liked, cover: cover).frame(maxWidth: 420, alignment: .leading)
                    }
                    if !own.isEmpty {
                        discography(own)
                    }
                    if !appearsOn.isEmpty {
                        Shelf(title: "Appears On") {
                            FittingRow(items: appearsOn, minWidth: 160) { album in ShelfCell(item: .album(album)) }
                        }
                    }
                    if !similar.isEmpty {
                        Shelf(title: "More \(cover.genre)") {
                            FittingRow(items: similar, minWidth: 150) { album in ShelfCell(item: .artist(album)) }
                        }
                    }
                }
                .padding(.horizontal, margin)
                .padding(.bottom, 110)
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            // The artist's colour behind the top of the page: the cover far blurred, running on from the banner and
            // fading into the page, so the page is not one flat grey under a picture.
            .background(alignment: .top) {
                // Under the banner only: a dark glow in the colour of the cover that fades into the plain page.
                // Long and eased, so it never ends in a visible line.
                CoverArt(album: cover, radius: 0)
                    .scaledToFill()
                    .frame(height: 520)
                    .frame(maxWidth: .infinity)
                    .clipped()
                    .blur(radius: 80, opaque: true)
                    .overlay(PP.page.opacity(0.62))
                    .mask(LinearGradient(stops: [.init(color: .black, location: 0), .init(color: .black.opacity(0.75), location: 0.3),
                                                 .init(color: .black.opacity(0.35), location: 0.6), .init(color: .black.opacity(0.1), location: 0.82),
                                                 .init(color: .clear, location: 1)],
                                         startPoint: .top, endPoint: .bottom))
                    .padding(.top, bannerHeight)
                    .allowsHitTesting(false)
            }
        }
        .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top > bannerHeight + 24 } action: { _, past in barOn = past }
        .background(PP.page)
        .ignoresSafeArea(.container, edges: .top)
        .overlay(alignment: .top) {
            let on = barOn
            ZStack {
                if on {
                    HStack(spacing: 8) {
                        PlayCircle(title: name, songs: { popular }, size: 48)
                        Text(name).titleFont(24).lineLimit(1).foregroundStyle(.white)
                        Spacer(minLength: 0)
                    }
                    .padding(.horizontal, 16)
                    .frame(height: 64)
                    .background(Color(hex: cover.tint).overlay(Color.black.opacity(0.6)))
                    .transition(.opacity)
                }
            }
            .animation(.easeOut(duration: 0.15), value: on)
        }
    }

    private func popularList(songs: [Song]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Popular").titleFont(24)
            VStack(spacing: 0) {
                let shown = Array(popular.prefix(showMore ? 10 : 5))
                ForEach(Array(shown.enumerated()), id: \.element.id) { index, song in
                    TrackRow(index: index + 1, song: song, context: popular, showAlbum: false, showAdded: false, showPlays: width >= 700)
                        .transition(.opacity)
                }
            }
            if songs.count > 5 {
                Button(showMore ? "Show less" : "See more") { withAnimation(Motion.panel) { showMore.toggle() } }
                    .buttonStyle(.plain)
                    .font(.mix(14, .bold))
                    .foregroundStyle(Color.primary.opacity(0.7))
                    .padding(.top, 6)
                    .padding(.leading, 12)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// "Liked songs": the artist's picture with a green heart, and how many of their songs you saved. Plays them.
    private func likedCard(_ liked: [Song], cover: Album) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Liked Songs").titleFont(24)
            Button { model.play(liked, from: "Liked Songs by \(name)") } label: {
                HStack(spacing: 14) {
                    ArtworkView(art: .artist(cover), radius: 0)
                        .frame(width: 64, height: 64)
                        .clipShape(Circle())
                        .overlay(alignment: .bottomTrailing) {
                            HeartShape().fill(.white).frame(width: 10, height: 9)
                                .frame(width: 22, height: 22)
                                .background(Circle().fill(PP.primary))
                                .overlay(Circle().stroke(PP.page, lineWidth: 2))
                        }
                    VStack(alignment: .leading, spacing: 3) {
                        Text(liked.count == 1 ? "You\u{2019}ve liked 1 song" : "You\u{2019}ve liked \(liked.count) songs")
                            .font(.mix(16, .bold))
                        Text("By \(name)").font(.mix(14)).foregroundStyle(PP.subdued)
                    }
                    Spacer(minLength: 0)
                }
                .padding(12)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .hoverHighlight(radius: 10)
            .help("Play the songs you liked by \(name)")
        }
    }

    /// Every album of the artist, newest first, with its year, as many rows as it takes (two at most, then Show all).
    /// Spotify's Discography: chips for Popular releases, Albums and Singles and EPs (a kind with nothing has no chip),
    /// then one row of covers with the year and the kind under them, and Show all.
    private func discography(_ own: [Album]) -> some View {
        let kinds = ReleaseKind.allCases.filter { kind in kind == .popular || own.contains { ReleaseKind.of($0) == kind } }
        let chosen = kinds.contains(releases) ? releases : .popular
        let shown: [Album] = switch chosen {
        case .popular:
            own.sorted { plays(of: $0) > plays(of: $1) }
        default:
            own.filter { ReleaseKind.of($0) == chosen }
        }
        return VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .firstTextBaseline) {
                Text("Discography").titleFont(24)
                Spacer()
                ShowAllButton { model.go(.shelf("more-artist:\(name)")) }
            }
            if kinds.count > 2 {
                HStack(spacing: 8) {
                    ForEach(kinds, id: \.self) { kind in
                        Button { releases = kind } label: {
                            Text(kind.title)
                                .font(.mix(14))
                                .foregroundStyle(chosen == kind ? Color.black : Color.primary)
                                .padding(.horizontal, 12)
                                .frame(height: 32)
                                .background(Capsule().fill(chosen == kind ? Color.white : Color.primary.opacity(0.1)))
                                .contentShape(Capsule())
                        }
                        .buttonStyle(PressStyle())
                    }
                }
            }
            FittingRow(items: shown, minWidth: 160) { album in
                CoverCell(art: .album(album), title: album.title,
                          subtitle: [album.year > 0 ? String(album.year) : "", ReleaseKind.of(album).single].filter { !$0.isEmpty }.joined(separator: " • ")) {
                    Library.shared.songs(for: .album(album.id))
                }
                .onTapGesture { model.go(.album(album.id)) }
            }
        }
    }

    private func plays(of album: Album) -> Int {
        Library.shared.songs(for: .album(album.id)).reduce(0) { $0 + $1.playCount }
    }

    /// The cover across the whole width, fading at the bottom into the blurred colour behind the page, with the name on it.
    private func banner(cover: Album, songs: [Song], albums: [Album]) -> some View {
        let plays = songs.reduce(0) { $0 + $1.playCount }
        return ZStack(alignment: .bottomLeading) {
            GeometryReader { geo in
                CoverArt(album: cover, radius: 0)
                    .scaledToFill()
                    .frame(width: geo.size.width, height: geo.size.height)
                    .clipped()
            }
            // A sharp picture to the edge, darker towards the bottom so the name reads; no blurred band.
            LinearGradient(stops: [.init(color: .black.opacity(0), location: 0.4), .init(color: .black.opacity(0.55), location: 1)],
                           startPoint: .top, endPoint: .bottom)
            // As Spotify's: no "Artist" over the name, the name in the same steps as a list's title (96 on a wide page).
            VStack(alignment: .leading, spacing: 4) {
                SteppedTitle(text: name, largest: 96)
                    .foregroundStyle(.white)
                    .shadow(color: .black.opacity(0.35), radius: 16, y: 4)
                Text([songCount(songs.count), albums.count == 1 ? "1 album" : "\(albums.count) albums",
                      plays > 0 ? (plays == 1 ? "1 play" : "\(plays.formatted()) plays") : "", cover.genre]
                        .filter { !$0.isEmpty }.joined(separator: " • "))
                    .font(.mix(16))
                    .foregroundStyle(.white.opacity(0.9))
                    .shadow(color: .black.opacity(0.4), radius: 8)
            }
            .padding(.horizontal, margin)
            .padding(.bottom, 20)
        }
        .frame(height: bannerHeight)
        .clipped()
    }
}

/// Where a song is saved, as Spotify asks it: Liked Songs and every playlist, each with a circle to tick. Changes go to
/// Navidrome at once. A playlist can be found by name and a new one made here.
struct AddToPlaylistView: View {
    let song: Song
    @Environment(PlayerModel.self) private var model
    @LocalState private var search = ""
    @LocalState private var newName = ""
    @LocalState private var naming = false
    @LocalState private var busy: String?

    private var library: Library { .shared }
    private var onServer: Bool { song.source.serverID != nil && library.client != nil }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Add to playlist").font(.mix(14, .bold))
            // A plain field on a soft fill: no blue focus ring, and not focused before you click it.
            HStack(spacing: 6) {
                PlayerIconImage(symbol: "magnifyingglass", size: 13).foregroundStyle(PP.subdued)
                TextField("Find a playlist", text: $search).textFieldStyle(.plain)
            }
            .padding(.horizontal, 10).frame(height: 30)
            .background(Color.primary.opacity(0.07), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            .focusEffectDisabled()
            if naming {
                HStack {
                    TextField("Playlist name", text: $newName).textFieldStyle(.roundedBorder)
                        .onSubmit(create)
                    Button("Create", action: create).disabled(newName.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            } else {
                Button { naming = true } label: { Label("New playlist", systemImage: "plus") }
                    .buttonStyle(.plain)
                    .disabled(!onServer)
                    .help(onServer ? "" : noServerNote)
            }
            Divider()
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 2) {
                    Text("Saved in").font(.mix(12, .bold)).foregroundStyle(PP.subdued).padding(.top, 2)
                    row(title: "Liked Songs", subtitle: songCount(model.likedIDs.count), art: .liked,
                        on: model.likedIDs.contains(song.id), busy: false) { model.setLiked(song, !model.likedIDs.contains(song.id)) }
                    let lists = library.playlists.filter { search.isEmpty || $0.title.looselyContains(search) }
                    if !lists.isEmpty {
                        Text("Playlists").font(.mix(12, .bold)).foregroundStyle(PP.subdued).padding(.top, 8)
                    }
                    ForEach(lists) { list in
                        let inList = list.songs.contains { $0.id == song.id }
                        row(title: list.title, subtitle: songCount(list.songs.count),
                            art: .collage(list.songs.isEmpty ? [library.album(at: 0)] : list.songs.map(\.album)),
                            on: inList, busy: busy == list.id) {
                            busy = list.id
                            Task {
                                await library.setInPlaylist(song, playlistID: list.id, on: !inList)
                                busy = nil
                            }
                        }
                        .disabled(!onServer)
                        .help(onServer ? "" : noServerNote)
                    }
                }
            }
            .frame(height: 300)
        }
        .padding(16)
        // A fixed size, so the popover opens at once instead of measuring every playlist first.
        .frame(width: 320, height: 470)
    }

    private var noServerNote: String { "This song is only on this Mac, so it can't go into a Navidrome playlist." }

    private func create() {
        let name = newName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return }
        naming = false
        newName = ""
        Task { await library.createPlaylist(named: name, with: song) }
    }

    private func row(title: String, subtitle: String, art: Artwork, on: Bool, busy: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                ArtworkView(art: art, radius: 4).frame(width: 36, height: 36)
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).font(.mix(14)).lineLimit(1)
                    Text(subtitle).font(.mix(12)).foregroundStyle(PP.subdued)
                }
                Spacer(minLength: 8)
                if busy {
                    ProgressView().controlSize(.small)
                } else {
                    Image(systemName: on ? "checkmark.circle.fill" : "circle")
                        .font(.system(size: 18))
                        .foregroundStyle(on ? AnyShapeStyle(PP.primary) : AnyShapeStyle(PP.subdued))
                }
            }
            .padding(.vertical, 4).padding(.horizontal, 6)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
