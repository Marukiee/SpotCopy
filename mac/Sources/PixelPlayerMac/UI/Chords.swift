import SwiftUI
import PixelPlayerKit

/// Chords with the lyrics: on or off (remembered), and per song the capo and how far the sound is transposed.
@MainActor @Observable
final class ChordsModel {
    static let shared = ChordsModel()

    var on: Bool { didSet { if !Debug.active { UserDefaults.standard.set(on, forKey: "chords.on") } } }
    private var capos: [String: Int] = [:]
    private var transposes: [String: Int] = [:]
    /// The song whose chords are being pasted, while that sheet is open.
    var adding: Song?
    /// What Add chords opens with (a scripted run pastes a made-up page).
    var pasteText = ""
    var importing = false

    /// The colour of the chord names: Spotify's green, or the tint of the words (`PP_CHORD_COLOR=tint` in a scripted run).
    let green = ProcessInfo.processInfo.environment["PP_CHORD_COLOR"] != "tint"

    private init() {
        on = Debug.active ? false : UserDefaults.standard.bool(forKey: "chords.on")
    }

    func sheet(for song: Song) -> ChordSheet? {
        if Library.shared.isSample, song.title == "Blue Hour" { return ChordPro.parse(sampleChordPro) }
        return nil
    }

    func capo(for song: Song, sheet: ChordSheet) -> Int { capos[song.id] ?? sheet.capo }
    func transpose(for song: Song) -> Int { transposes[song.id] ?? 0 }
    func setCapo(_ value: Int, for song: Song) { capos[song.id] = min(max(value, 0), 11) }
    func setTranspose(_ value: Int, for song: Song) { transposes[song.id] = min(max(value, -11), 11) }

    /// The chords to play for a song, with its capo and transposition.
    func shapes(for song: Song) -> ChordSheet? {
        guard let sheet = sheet(for: song) else { return nil }
        return sheet.shapes(capo: capo(for: song, sheet: sheet), transpose: transpose(for: song))
    }
}

/// The made-up chords of the design shots, over the sample lyrics. The last line holds two lines of the lyrics, as
/// chord sites often write it.
let sampleChordPro = """
{key: G}
{capo: 2}

{comment: Intro}
[G] [D] [Em] [C]

{comment: Verse 1}
[G]The streetlights hum a [D]quiet tune
The [Em]city folds into the [C]blue
We [G]wait between the [D]day and night
[Em]Two coffees going [C]cold

{comment: Verse 2}
[Am]Your coat still on the [F]chair
The [C]radio is [G]low
And [Am]every[F]thing is [G]slow

{comment: Chorus}
[C]Stay a little [G]longer
Be[Am]fore the lights come [F]on
[C]Here in the [G]blue hour, we [Am]don't need a [F]song

{comment: Outro}
[G] [D] [Em] [C] x2
"""

/// The sample lyrics with times, four seconds apart, so the sample chords follow them as real ones follow LRC lines.
let sampleTimedLyrics = Lyrics(lines: sampleLyrics.enumerated().map { Lyrics.Line(time: 8 + Double($0.offset) * 4, text: $0.element) })

// MARK: The lines

/// Chord names in small over the words, each over the letter it is played on; the line played now in full colour, the
/// way the lyrics show it. Synced lyrics give the times; without them the sheet is shown whole.
struct ChordLines: View {
    let timeline: ChordTimeline
    let current: Int?
    var size: CGFloat = 30
    @LocalState private var placed = false

    var body: some View {
        let follow = timeline.synced
        ScrollViewReader { proxy in
            VStack(alignment: .leading, spacing: size * 0.42) {
                if follow {
                    Color.clear
                        .containerRelativeFrame(.vertical) { height, _ in max(0, height * 0.32 - size) }
                        .id(-1)
                }
                ForEach(timeline.rows.indices, id: \.self) { i in
                    let row = timeline.rows[i]
                    ChordRow(row: row, size: size,
                             state: !follow || i == current ? .now : i < (current ?? -1) ? .sung : .coming)
                        .id(i)
                }
            }
            .opacity(follow && !placed ? 0 : 1)
            .onAppear {
                guard follow else { placed = true; return }
                if let current { proxy.scrollTo(current, anchor: UnitPoint(x: 0, y: 0.32)) } else { proxy.scrollTo(-1, anchor: .top) }
                DispatchQueue.main.async { withAnimation(Motion.fade) { placed = true } }
            }
            .onChange(of: current) { _, row in
                guard follow else { return }
                withAnimation(Motion.panel) {
                    if let row { proxy.scrollTo(row, anchor: UnitPoint(x: 0, y: 0.32)) } else { proxy.scrollTo(-1, anchor: .top) }
                }
            }
        }
    }
}

enum LineState { case sung, now, coming }

/// One row of a chord sheet: a part's name, a line of chords, or words with their chords over them.
private struct ChordRow: View {
    let row: ChordTimeline.Row
    let size: CGFloat
    let state: LineState
    @Environment(PlayerModel.self) private var model
    @LocalState private var hovering = false

    private var chordSize: CGFloat { (size * 0.62).rounded() }

    var body: some View {
        content
            .contentShape(Rectangle())
            .onHover { inside in
                guard row.time != nil, !Debug.active else { return }
                hovering = inside
                if inside { NSCursor.pointingHand.push() } else { NSCursor.pop() }
            }
            .onTapGesture {
                guard let time = row.time else { return }
                model.seek(to: time)
                if !model.isPlaying { model.setPlaying(true) }
            }
            .animation(Motion.fade, value: hovering)
    }

    @ViewBuilder private var content: some View {
        let line = row.line
        switch line.kind {
        case .section:
            Text(line.text)
                .font(.mix(size * 0.5, .bold))
                .foregroundStyle(state == .now ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tertiary))
                .padding(.top, size * 0.35)
        case .blank:
            Color.clear.frame(height: 1)
        case .tab:
            Text(line.text)
                .font(.system(size: size * 0.45, design: .monospaced))
                .foregroundStyle(.secondary)
                .fixedSize()
        case .chords:
            FlowLayout(spacing: chordSize * 0.9, lineSpacing: 4) {
                ForEach(Array(line.parts.enumerated()), id: \.offset) { _, part in
                    if let chord = part.chord {
                        Text(chord).font(.mix(chordSize, .bold)).foregroundStyle(chordStyle)
                    }
                    let rest = part.text.trimmingCharacters(in: .whitespaces)
                    if !rest.isEmpty {
                        Text(rest).font(.mix(chordSize, .bold)).foregroundStyle(textStyle)
                    }
                }
            }
        case .words:
            let hasChords = !line.chords.isEmpty
            FlowLayout(spacing: size * 0.26, lineSpacing: size * 0.12) {
                ForEach(Array(ChordWords.split(line.parts).enumerated()), id: \.offset) { _, word in
                    HStack(alignment: .top, spacing: 0) {
                        ForEach(Array(word.enumerated()), id: \.offset) { _, piece in
                            VStack(alignment: .leading, spacing: 0) {
                                if hasChords {
                                    Text(piece.chord ?? " ")
                                        .font(.mix(chordSize, .bold))
                                        .foregroundStyle(chordStyle)
                                        .padding(.trailing, piece.chord == nil ? 0 : chordSize * 0.4)
                                        .fixedSize()
                                }
                                Text(piece.text)
                                    .font(.mix(size, .bold))
                                    .foregroundStyle(textStyle)
                                    .fixedSize()
                            }
                        }
                    }
                }
            }
        }
    }

    private var textStyle: AnyShapeStyle {
        switch state {
        case .now: AnyShapeStyle(.primary)
        case .sung: hovering ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tertiary)
        case .coming: hovering ? AnyShapeStyle(Color.primary.opacity(0.8)) : AnyShapeStyle(.secondary)
        }
    }

    private var chordStyle: AnyShapeStyle {
        guard ChordsModel.shared.green else { return textStyle }
        switch state {
        case .now: return AnyShapeStyle(PP.primary)
        case .sung: return AnyShapeStyle(PP.primary.opacity(0.45))
        case .coming: return AnyShapeStyle(PP.primary.opacity(0.75))
        }
    }
}

/// A line's words, each split where a chord falls inside it, so a word and its chords always wrap together.
enum ChordWords {
    struct Piece: Equatable {
        var chord: String?
        var text: String
    }

    static func split(_ parts: [ChordSheet.Part]) -> [[Piece]] {
        var words: [[Piece]] = []
        var word: [Piece] = []
        var pending: String?
        func end() { if !word.isEmpty { words.append(word); word = [] } }
        for part in parts {
            if let chord = part.chord {
                // Two chords with nothing between them: the first stands alone.
                if let earlier = pending { end(); words.append([Piece(chord: earlier, text: "")]) }
                pending = chord
            }
            for character in part.text {
                if character == " " {
                    end()
                } else if let chord = pending {
                    word.append(Piece(chord: chord, text: String(character)))
                    pending = nil
                } else if word.isEmpty {
                    word.append(Piece(text: String(character)))
                } else {
                    word[word.count - 1].text.append(character)
                }
            }
        }
        end()
        if let chord = pending { words.append([Piece(chord: chord, text: "")]) }
        return words
    }
}

/// Lays its views out left to right and starts a new line where the next one doesn't fit.
struct FlowLayout: Layout {
    var spacing: CGFloat
    var lineSpacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = arrange(width: proposal.width ?? .infinity, subviews: subviews)
        let width = rows.map(\.width).max() ?? 0
        let height = rows.map(\.height).reduce(0, +) + lineSpacing * CGFloat(max(0, rows.count - 1))
        return CGSize(width: proposal.width.map { min($0, width) } ?? width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in arrange(width: bounds.width, subviews: subviews) {
            var x = bounds.minX
            for index in row.items {
                let size = subviews[index].sizeThatFits(.unspecified)
                subviews[index].place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
                x += size.width + spacing
            }
            y += row.height + lineSpacing
        }
    }

    private struct Row { var items: [Int] = []; var width: CGFloat = 0; var height: CGFloat = 0 }

    private func arrange(width: CGFloat, subviews: Subviews) -> [Row] {
        var rows: [Row] = []
        var row = Row()
        for index in subviews.indices {
            let size = subviews[index].sizeThatFits(.unspecified)
            let needed = row.items.isEmpty ? size.width : row.width + spacing + size.width
            if !row.items.isEmpty, needed > width {
                rows.append(row)
                row = Row()
            }
            row.width = row.items.isEmpty ? size.width : row.width + spacing + size.width
            row.height = max(row.height, size.height)
            row.items.append(index)
        }
        if !row.items.isEmpty { rows.append(row) }
        return rows
    }
}

// MARK: Controls

/// Over the lyrics, on the right: Chords on or off, and while on the transposition and the capo. A song without chords
/// gets Add chords instead.
struct ChordControls: View {
    let song: Song
    @Environment(PlayerModel.self) private var model

    var body: some View {
        let chords = ChordsModel.shared
        HStack(spacing: 8) {
            if let sheet = chords.sheet(for: song) {
                if chords.on {
                    let capo = chords.capo(for: song, sheet: sheet)
                    let shift = chords.transpose(for: song)
                    ChordStepper(label: shift == 0 ? "Transpose" : "Transpose \(shift > 0 ? "+" : "")\(shift)",
                                 minus: { chords.setTranspose(shift - 1, for: song) }, plus: { chords.setTranspose(shift + 1, for: song) })
                    ChordStepper(label: capo == 0 ? "No capo" : "Capo \(capo)",
                                 minus: { chords.setCapo(capo - 1, for: song) }, plus: { chords.setCapo(capo + 1, for: song) })
                        .transition(.opacity)
                }
                // On, it is Spotify's chosen chip: green with black text.
                Button { withAnimation(Motion.morph) { chords.on.toggle() } } label: {
                    Text("Chords").font(.mix(14, .bold))
                        .foregroundStyle(chords.on ? AnyShapeStyle(Color.black) : AnyShapeStyle(.primary))
                        .padding(.horizontal, 18).frame(height: 40)
                        .background(Capsule().fill(chords.on ? PP.primary : Color.clear))
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .glassEffect(.regular.interactive(), in: Capsule())
                .help(chords.on ? "Hide chords" : "Show chords")
            } else {
                Button { chords.adding = song } label: {
                    HStack(spacing: 7) {
                        Image(systemName: "plus").font(.system(size: 13, weight: .semibold))
                        Text("Add chords").font(.mix(14, .bold))
                    }
                    .padding(.horizontal, 16).frame(height: 40).contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .glassEffect(.regular.interactive(), in: Capsule())
            }
        }
        .fixedSize()
    }
}

/// A label between a minus and a plus, as one glass capsule.
private struct ChordStepper: View {
    let label: String
    let minus: () -> Void
    let plus: () -> Void

    var body: some View {
        HStack(spacing: 2) {
            step("minus", action: minus)
            Text(label).font(.mix(14, .bold)).monospacedDigit().frame(minWidth: 76)
            step("plus", action: plus)
        }
        .padding(.horizontal, 4).frame(height: 40)
        .glassEffect(.regular, in: Capsule())
    }

    private func step(_ symbol: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 12, weight: .bold))
                .frame(width: 32, height: 32).contentShape(Circle())
        }
        .buttonStyle(.plain)
        .hoverHighlight(radius: 16)
    }
}

/// The song's chords in a row, as they are played now (after capo and transposition).
struct ChordStrip: View {
    let chords: [String]

    var body: some View {
        HStack(spacing: 8) {
            ForEach(chords, id: \.self) { chord in
                Text(chord)
                    .font(.mix(13, .bold))
                    .padding(.horizontal, 12).frame(height: 28)
                    .background(Capsule().fill(Color.primary.opacity(0.1)))
            }
        }
    }
}
