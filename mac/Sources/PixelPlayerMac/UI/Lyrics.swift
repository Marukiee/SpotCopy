import SwiftUI
import PixelPlayerKit

/// The made-up lyrics of the design shots. Only the sample music shows them.
let sampleLyrics = [
    "The streetlights hum a quiet tune",
    "The city folds into the blue",
    "We wait between the day and night",
    "Two coffees going cold",
    "Your coat still on the chair",
    "The radio is low",
    "And everything is slow",
    "Stay a little longer",
    "Before the lights come on",
    "Here in the blue hour",
    "We don't need a song",
]

/// Where the lyrics of a song come from, in PixelPlayer on Android's order: synced lyrics from LRCLIB that fit the song's
/// length first (those in a file are often timed to another release), then a .lrc file beside the local file, the lyrics
/// inside the file, the server (only read, never written), and plain lyrics from LRCLIB last. Looked up once per song while
/// the app runs.
@MainActor
enum LyricsLoader {
    private static var known: [String: Lyrics?] = [:]

    /// Settings' "Look up lyrics online", on unless turned off, as on Android: off, LRCLIB is never asked.
    static var online: Bool { UserDefaults.standard.object(forKey: "lyrics.online") as? Bool ?? true }

    /// A change of the setting looks again for every song.
    static func forget() { known = [:] }

    static func lyrics(for song: Song) async -> Lyrics? {
        if let lyrics = known[song.id] { return lyrics }
        var found: Lyrics?
        let online = Self.online ? await LRCLib.lookup(title: song.title, artist: song.artist, album: song.album.title, seconds: Double(song.seconds)) : nil
        if let online, let lyrics = Lyrics(lrclib: online), lyrics.isSynced { found = lyrics }
        if found == nil, let file = song.source.localURL { found = await LocalLyrics.lyrics(for: file) }
        if found == nil, let id = song.source.serverID, let client = Library.shared.client {
            found = await fromServer(client, id: id, artist: song.artist, title: song.title)
        }
        if found == nil, let online { found = Lyrics(lrclib: online) }
        // A line whose break the source lost ("ungDet") is two lines again.
        found = found?.mendingLostBreaks()
        // A lookup cut off halfway (skipping on while it reads) finds nothing; that is not kept as "no lyrics", or the
        // song would show none for the rest of the session.
        if !Task.isCancelled { known[song.id] = .some(found) }
        return found
    }

    /// OpenSubsonic lyrics by song id first, then the older search by artist and title.
    nonisolated private static func fromServer(_ client: SubsonicClient, id: String, artist: String, title: String) async -> Lyrics? {
        if let list = try? await client.lyrics(songID: id), let lyrics = Lyrics(structured: list) { return lyrics }
        if let text = try? await client.lyrics(artist: artist, title: title).value {
            let lyrics = LRC.parse(text)
            if !lyrics.isEmpty { return lyrics }
        }
        return nil
    }
}

/// Lyrics in large type: the line sung now in full colour, the ones before it faded, the ones after it waiting.
/// Synced lyrics follow the song and keep the current line in view; plain lyrics are shown whole. A song with chords
/// has them on the lyrics' own lines (synced lyrics), or shows its chord sheet in their place (no synced lyrics).
struct LyricsLines: View {
    var size: CGFloat = 40
    @Environment(PlayerModel.self) private var model
    @LocalState private var loaded: Loaded?
    /// Synced lyrics stay hidden until they are scrolled to the line sung now, so opening the panel never shows a jump.
    @LocalState private var placed = false

    private struct Loaded: Equatable {
        let songID: String
        let lyrics: Lyrics?
    }

    var body: some View {
        let song = model.current
        let chords = ChordsModel.shared
        VStack(alignment: .leading, spacing: 0) {
            if Library.shared.isSample {
                if ProcessInfo.processInfo.environment["PP_SAMPLE_SYNCED"] != nil {
                    // A scripted check of opening synced lyrics halfway through a song: a line every 12 seconds.
                    let timed = Lyrics(lines: sampleLyrics.enumerated().map { Lyrics.Line(time: Double($0.offset * 12), text: $0.element) })
                    lines(timed, current: timed.index(at: model.position + 0.1), follow: true)
                } else if Self.debugPlain == nil, let laid = chords.laid(for: song, lyrics: sampleTimedLyrics) {
                    // The sample chords on the sample lyrics, halfway through the song, for the design shots (a scripted run
                    // can pick another moment with PP_SAMPLE_AT, in seconds).
                    let at = Self.debugAt ?? 21
                    lines(sampleTimedLyrics, current: sampleTimedLyrics.index(at: at), follow: true, chords: laid, fixed: at)
                } else if Self.debugPlain != nil {
                    // A scripted check that the lines with chords off stand exactly where plain lyrics stand: PP_PLAIN_LINES.
                    lines(sampleTimedLyrics, current: sampleTimedLyrics.index(at: 21), follow: true, fixed: 21)
                } else {
                    lines(Lyrics(lines: sampleLyrics.map { Lyrics.Line(text: $0) }), current: 3, follow: false)
                        .transition(.opacity)
                }
            } else if song.id.isEmpty {
                empty
            } else if let loaded, loaded.songID == song.id {
                if let lyrics = loaded.lyrics, let laid = chords.laid(for: song, lyrics: lyrics) {
                    // The same lines with chords on or off: switching only opens or closes room above them.
                    lines(lyrics, current: lyrics.index(at: model.position + 0.1), follow: true, chords: laid)
                        .transition(.opacity)
                } else if chords.on, let timeline = chords.timeline(for: song, lyrics: loaded.lyrics) {
                    // No synced lyrics to lay the chords on: the sheet on its own, scrolling along with the song.
                    ChordLines(timeline: timeline, current: timeline.index(at: model.position + 0.1),
                               progress: song.seconds > 0 ? (model.position + 0.1) / Double(song.seconds) : 0, size: size)
                        .transition(.opacity)
                } else if let lyrics = loaded.lyrics {
                    lines(lyrics, current: lyrics.index(at: model.position + 0.1), follow: lyrics.isSynced)
                        .transition(.opacity)
                } else {
                    empty
                }
            } else {
                // Still reading: nothing yet, rather than a flash of the empty state.
                Color.clear.frame(height: 1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: song.id) {
            guard !Library.shared.isSample, !song.id.isEmpty else { return }
            let lyrics = await LyricsLoader.lyrics(for: song)
            loaded = Loaded(songID: song.id, lyrics: lyrics)
        }
    }

    /// A pause in the singing (a timed empty line, shown as ♪) in which the sheet plays a part of only chords or tab, an
    /// instrumental or a solo: that part says it already, so the ♪ goes (Mark, 2026-12-04). The part hangs over the next
    /// line, or after the pause when it is the last line.
    static func playedPause(_ i: Int, lyrics: Lyrics, chords: ChordLyrics?) -> Bool {
        pausePart(i, lyrics: lyrics, chords: chords) != nil
    }

    /// The first row of only chords or tab played in pause `i`, when it is such a pause: it lights up from the start of the
    /// pause, as the ♪ did, and not only from its own time.
    static func pausePart(_ i: Int, lyrics: Lyrics, chords: ChordLyrics?) -> ChordLyrics.RowSpot? {
        guard let chords, lyrics.lines.indices.contains(i), lyrics.lines[i].text.isEmpty, lyrics.lines[i].time != nil else { return nil }
        let played: (ChordLyrics.Extra) -> Bool = { $0.kind == .chords || $0.kind == .tab }
        if let n = chords[i]?.after.firstIndex(where: played) { return ChordLyrics.RowSpot(line: i, after: true, index: n) }
        if let n = chords[i + 1]?.before.firstIndex(where: played) { return ChordLyrics.RowSpot(line: i + 1, after: false, index: n) }
        return nil
    }

    private static let debugAt = Debug.active ? ProcessInfo.processInfo.environment["PP_SAMPLE_AT"].flatMap(Double.init) : nil
    private static let debugPlain = Debug.active ? ProcessInfo.processInfo.environment["PP_PLAIN_LINES"] : nil

    private var empty: some View {
        Text("No lyrics for this song")
            .font(.mix(size * 0.6, .bold))
            .foregroundStyle(.secondary)
    }

    /// The lines. With `chords`, each line has its chords over its own words and the sheet's extra rows around it; they
    /// open and close with the chords. `fixed` is the moment shown instead of the song's (the design shots).
    private func lines(_ lyrics: Lyrics, current: Int?, follow: Bool, chords: ChordLyrics? = nil, fixed: Double? = nil) -> some View {
        // Plain lyrics have no line that is sung now: all of it reads in full colour.
        let plain = !lyrics.isSynced && current == nil
        // With chords on, an intro or a line of only chords lights up in its turn: then it is the row played now and held
        // in view, not the lyric line before it.
        var lit = follow && ChordsModel.shared.on ? chords?.extraNow(at: fixed ?? model.position + 0.1, lyrics: lyrics, current: current) : nil
        if lit == nil, follow, ChordsModel.shared.on, let current { lit = Self.pausePart(current, lyrics: lyrics, chords: chords) }
        let held = ChordHeld(current: current, lit: lit, withChords: chords != nil)
        let litTime = lit.flatMap { chords?.extra(at: $0)?.time }
        let sungNow = lit == nil ? current : nil
        return ScrollViewReader { proxy in
            VStack(alignment: .leading, spacing: size * 0.55) {
                if follow {
                    // Room above the first line, so before the singing starts it waits where the sung line will be,
                    // not at the very top.
                    LyricsTopRoom(size: size, withChords: chords != nil)
                        .id(-1)
                }
                ForEach(lyrics.lines.indices, id: \.self) { i in
                    let state: LyricLine.State = plain || i == sungNow ? .now : i <= (current ?? -1) ? .sung : .coming
                    if let chords, Self.playedPause(i, lyrics: lyrics, chords: chords) {
                        // The ♪ goes: the sheet's part played in the pause shows it already. A pause at the very end has
                        // that part after it; otherwise it hangs over the next line, which moves up into the pause's place.
                        let after = chords[i]?.after ?? []
                        Group {
                            if after.isEmpty {
                                Color.clear.frame(height: 0)
                            } else {
                                ChordExtraRows(extras: after, line: i, after: true, size: size, sung: (current ?? -1) >= i,
                                               litTime: lit?.line == i ? litTime : nil, litSpot: lit, tabChars: chords.tabChars)
                            }
                        }
                        .id(LyricLineID(index: i))
                    } else if let laid = chords?[i], !laid.isEmpty {
                        let sung = (current ?? -1) >= i
                        VStack(alignment: .leading, spacing: 0) {
                            ChordExtraRows(extras: laid.before, line: i, size: size, sung: sung,
                                           litTime: lit?.line == i ? litTime : nil, litSpot: lit, tabChars: chords?.tabChars ?? 0)
                            if !laid.chords.isEmpty { ChordRoom(size: size) }
                            LyricLine(line: lyrics.lines[i], size: size, state: state, chords: laid.chords)
                                .id(LyricLineID(index: i))
                            ChordExtraRows(extras: laid.after, line: i, after: true, size: size, sung: sung,
                                           litTime: lit?.line == i ? litTime : nil, litSpot: lit, tabChars: chords?.tabChars ?? 0)
                        }
                        // Into the place of the ♪ before it, without a gap twice as tall.
                        .padding(.top, i > 0 && Self.playedPause(i - 1, lyrics: lyrics, chords: chords) ? -size * 0.55 : 0)
                    } else {
                        LyricLine(line: lyrics.lines[i], size: size, state: state)
                            .id(LyricLineID(index: i))
                    }
                }
            }
            .opacity(follow && !placed ? 0 : 1)
            // While the chords open or close, the row held before stays where it is.
            .background {
                if follow, chords != nil { ChordHold(proxy: proxy, held: held) }
            }
            .onAppear {
                guard follow else { placed = true; return }
                placed = false
                // The line sung at that moment, read again each time: the panel is still sliding in at first, and a scroll
                // asked for before it is laid out is lost, so the lyrics started at the top (Mark, 2026-11-29).
                let land = {
                    let at = fixed ?? model.position + 0.1
                    let line = lyrics.index(at: at)
                    let lit = ChordsModel.shared.on ? chords?.extraNow(at: at, lyrics: lyrics, current: line) : nil
                    ChordHeld(current: line, lit: lit, withChords: chords != nil).scroll(proxy)
                }
                land()
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.06) {
                    land()
                    // Then the lines fade in where they belong; once more when the slide has ended, in case it moved.
                    DispatchQueue.main.async { withAnimation(Motion.fade) { placed = true } }
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { land() }
                }
            }
            .onDisappear { placed = false }
            .onChange(of: held) { _, row in
                // While a chord card is open the lines hold still, so the card stays by its chord; while the chords
                // open or close, ChordHold keeps them in place.
                guard follow, ChordsModel.shared.openCards == 0, !ChordsModel.shared.switching else { return }
                withAnimation(Motion.panel) { row.scroll(proxy) }
            }
            // And catch up when a card closes.
            .onChange(of: ChordsModel.shared.openCards) { _, open in
                guard follow, open == 0 else { return }
                withAnimation(Motion.panel) { held.scroll(proxy) }
            }
        }
    }
}

/// One line of lyrics. A timed line is a place in the song: a click goes there, and under the pointer it lights up a little.
/// With chords, its words are laid out with the chords over them; the words stay exactly where they are as the chords come
/// and go.
private struct LyricLine: View {
    enum State { case sung, now, coming }
    let line: Lyrics.Line
    let size: CGFloat
    let state: State
    var chords: [ChordLyrics.Placed] = []
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false

    var body: some View {
        if chords.isEmpty {
            // A timed empty line is a pause in the singing.
            Text(line.text.isEmpty && line.time != nil ? "\u{266A}" : line.text)
                .font(.mix(size, .bold))
                .foregroundStyle(color)
                .fixedSize(horizontal: false, vertical: true)
                .contentShape(Rectangle())
                .onHover(perform: hover)
                .onTapGesture(perform: seek)
                .animation(Motion.fade, value: hovering)
        } else {
            // The words take the pointer and clicks as a plain line does; a chord shows how to play it.
            ChordLyricText(text: line.text, chords: chords, size: size, color: color, chordStyle: chordStyle)
                .background {
                    Color.clear
                        .contentShape(Rectangle())
                        .onHover(perform: hover)
                        .onTapGesture(perform: seek)
                }
                .animation(Motion.fade, value: hovering)
        }
    }

    private func hover(_ inside: Bool) {
        guard line.time != nil, !Debug.active else { return }
        hovering = inside
        if inside { NSCursor.pointingHand.push() } else { NSCursor.pop() }
    }

    private func seek() {
        guard let time = line.time else { return }
        model.seek(to: time)
        if !model.isPlaying { model.setPlaying(true) }
    }

    private var color: AnyShapeStyle {
        switch state {
        case .now: AnyShapeStyle(.primary)
        case .sung: hovering ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tertiary)
        case .coming: hovering ? AnyShapeStyle(Color.primary.opacity(0.8)) : AnyShapeStyle(.secondary)
        }
    }

    /// As on the chord sheet: the chords in the colour of the words and green on the line sung now, or all green (Settings).
    private var chordStyle: AnyShapeStyle {
        guard ChordsModel.shared.allGreen else { return state == .now ? AnyShapeStyle(PP.primary) : color }
        switch state {
        case .now: return AnyShapeStyle(PP.primary)
        case .sung: return AnyShapeStyle(PP.primary.opacity(0.45))
        case .coming: return AnyShapeStyle(PP.primary.opacity(0.75))
        }
    }
}
