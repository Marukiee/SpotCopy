import SwiftUI
import QuartzCore
import CoreText
import PixelPlayerKit

// Chords over the lyrics' own lines (Mark, 2026-11-30: "zorg dat je nergens een duidelijke overgang ziet"): with synced
// lyrics the lines stay exactly where they are when the chords are switched on. Room opens above each row of words and
// the chords come into it, over the letter they are played on; part names and lines of only chords open between the
// lines. Nothing crossfades. How far the chords are in (`ChordsModel.reveal`, 0 to 1) is set frame by frame by a clock,
// not by a SwiftUI animation, so every view reads a plain number and the line sung now can be held in place each frame.
// The same rules as Android (ChordsUi.kt and More.kt, since a45f020).

/// The sizes of the chords over the lyrics, from the size of the words: in the same proportion as on the phone (chord
/// 15 and room 20 to words of 20.7), where smaller chords read too small on the line sung now (Mark, 2026-11-30). The
/// sheet's own chords use the same size.
enum ChordLyricStyle {
    static func chordSize(_ size: CGFloat) -> CGFloat { (size * 15 / 20.7).rounded() }
    /// The room above each row of words when the chords are in: a little more than the chords are high, so there is air
    /// between a chord and its word (24 on the phone since 2026-12-01, was 20).
    static func room(_ size: CGFloat) -> CGFloat { (size * 24 / 20.7).rounded() }
}

/// Calls a step on every frame of the screen for a while, with how far along it is (0 to 1).
@MainActor
final class FrameClock: NSObject {
    private var link: CADisplayLink?
    private var start: CFTimeInterval = 0
    private var duration: Double = 0
    private var step: ((Double) -> Void)?

    func run(duration: Double, _ step: @escaping (Double) -> Void) {
        stop()
        guard duration > 0, let link = NSScreen.main?.displayLink(target: self, selector: #selector(tick(_:))) else {
            step(1)
            return
        }
        self.duration = duration
        self.step = step
        start = CACurrentMediaTime()
        link.add(to: .main, forMode: .common)
        self.link = link
        step(0)
    }

    func stop() {
        link?.invalidate()
        link = nil
        step = nil
    }

    @objc private func tick(_ link: CADisplayLink) {
        let t = min(1, (CACurrentMediaTime() - start) / duration)
        let step = self.step
        if t >= 1 { stop() }
        step?(t)
    }
}

// MARK: Rows between the lines

/// The room above a lyric line's first row of words, where its chords come in: nothing while the chords are off.
struct ChordRoom: View {
    let size: CGFloat

    var body: some View {
        Color.clear.frame(height: ChordLyricStyle.room(size) * ChordsModel.shared.reveal)
    }
}

/// What only the sheet has, before or after a lyric line: a part's name, a line of only chords, tab, a line the lyrics
/// don't have. It opens from nothing as the chords come in and closes as they go. An intro or a line of only chords
/// lights up in its turn (`lit`), as the line sung now does.
struct ChordExtraRows: View {
    let extras: [ChordLyrics.Extra]
    /// The lyric line they go with, and whether they come after it (the last line) rather than before it.
    let line: Int
    var after = false
    let size: CGFloat
    /// Before the line sung now (or the line itself): faded as the lines already sung.
    let sung: Bool
    /// The time of the row played now, when it is one of these: every row with that time lights up with it (a tab's
    /// lines share one time).
    var litTime: Double? = nil
    /// The row played now by its place, for a row that lights up before its own time (the part played in a pause).
    var litSpot: ChordLyrics.RowSpot? = nil
    /// The longest tab line of the sheet, for the one size all its tab lines share.
    var tabChars = 0

    var body: some View {
        if !extras.isEmpty {
            let k = ChordsModel.shared.reveal
            GrowLayout(progress: k) {
                VStack(alignment: .leading, spacing: size * 0.3) {
                    ForEach(extras.indices, id: \.self) { n in
                        let lit = (litTime != nil && extras[n].time == litTime) || litSpot == ChordLyrics.RowSpot(line: line, after: after, index: n)
                        ChordRow(line: extras[n].line, time: extras[n].time, size: size,
                                 state: lit ? .now : sung ? .sung : .coming, playing: lit, tabChars: tabChars)
                            .id(ChordLyrics.RowSpot(line: line, after: after, index: n))
                    }
                }
                .padding(after ? .top : .bottom, size * 0.4)
            }
            .opacity(k * k)
            .allowsHitTesting(k >= 1)
        }
    }
}

// MARK: A lyric line with its chords

/// What a view in a lyric line with chords is: a piece of a word (the words split where a chord falls inside one, with
/// where it starts and ends in the line's text), or a chord over a piece.
enum ChordFlowRole: Equatable {
    case piece(word: Int, start: Int, end: Int)
    /// Over the start of piece `piece`, or after its end (`end`); a little further after the line's last word (`last`).
    case chord(piece: Int, end: Bool, last: Bool)
}

struct ChordFlowKey: LayoutValueKey {
    static let defaultValue = ChordFlowRole.piece(word: 0, start: 0, end: 0)
}

/// A lyric line with its chords over it: the line's words as the lyrics show them (same size, wrapping and place), the
/// room above its second and later rows of words opening as the chords come in (the room above the first row is the
/// `ChordRoom` before it), and the chords in that room. Each chord is a real chord name, so the pointer on it shows how to
/// play it.
struct ChordLyricText: View {
    let text: String
    let chords: [ChordLyrics.Placed]
    let size: CGFloat
    let color: AnyShapeStyle
    let chordStyle: AnyShapeStyle

    var body: some View {
        let k = ChordsModel.shared.reveal
        let flow = ChordFlow.make(text, chords: chords)
        let chordSize = ChordLyricStyle.chordSize(size)
        let room = ChordLyricStyle.room(size)
        ChordLineLayout(room: room * k, full: room, gap: (chordSize * 0.4).rounded(), offsets: Self.offsets(text, size: size)) {
            ForEach(flow.pieces.indices, id: \.self) { p in
                let piece = flow.pieces[p]
                Text(verbatim: piece.text)
                    .font(.mix(size, .bold))
                    .foregroundStyle(color)
                    .fixedSize()
                    // The line takes the pointer and clicks, as a plain lyric line does; only the chords take their own.
                    .allowsHitTesting(false)
                    .layoutValue(key: ChordFlowKey.self, value: .piece(word: piece.word, start: piece.start, end: piece.start + piece.text.count))
            }
            if k > 0 {
                ForEach(flow.spots, id: \.id) { spot in
                    ChordName(name: spot.chord, font: .mix(chordSize, .bold), style: chordStyle)
                        .opacity(k * k)
                        .layoutValue(key: ChordFlowKey.self, value: .chord(piece: spot.piece, end: spot.end, last: spot.last))
                }
            }
        }
    }

    /// Where each character of the line starts when the line is set as one text in the lyrics' letter (and where it ends,
    /// last), so the words stand exactly where a plain lyric line has them: measured word by word, every word and space was
    /// rounded up and the words crept right (2026-12-01). Kept per line and size.
    @MainActor private static var known: [String: [CGFloat]] = [:]

    @MainActor static func offsets(_ text: String, size: CGFloat) -> [CGFloat] {
        let key = "\(size)|\(text)"
        if let found = known[key] { return found }
        let font: CTFont = FontStore.shared.font(size: size, weight: .bold) ?? (NSFont.systemFont(ofSize: size, weight: .bold) as CTFont)
        let line = CTLineCreateWithAttributedString(NSAttributedString(string: text, attributes: [.font: font]))
        var out: [CGFloat] = [0]
        var utf16 = 0
        for character in text {
            utf16 += character.utf16.count
            out.append(CTLineGetOffsetForStringIndex(line, utf16, nil))
        }
        if known.count > 2000 { known.removeAll() }
        known[key] = out
        return out
    }
}

/// Lays out a lyric line's words as text wraps (a word goes to the next row when it doesn't fit), at the places the line
/// set as one text gives them (`offsets`, per character), with `room` above every row but the first, and its chords in
/// the upper part of the room above their row (`full` is the room when open, so a chord comes down with its words while
/// the room grows). Two chords never overlap: the later one moves right, and what would run off the edge moves back left
/// (`ChordPlaces`); the words never move for them. The chords take no room of their own.
struct ChordLineLayout: Layout {
    var room: CGFloat
    var full: CGFloat
    var gap: CGFloat
    var offsets: [CGFloat]

    private struct Arranged {
        var frames: [CGRect] = []
        var rowOf: [Int] = []
        var rowTops: [CGFloat] = []
        var size: CGSize = .zero
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let arranged = arrange(width: proposal.width ?? .infinity, subviews: subviews)
        return CGSize(width: min(arranged.size.width, proposal.width ?? arranged.size.width), height: arranged.size.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        // Wrapped at the width offered, as in sizeThatFits, so the rows are the same.
        let arranged = arrange(width: proposal.width ?? .infinity, subviews: subviews)
        var piece = 0
        // The chords of each row, placed together once all are known.
        var chords: [Int: [(subview: LayoutSubview, x: CGFloat, size: CGSize)]] = [:]
        for subview in subviews {
            switch subview[ChordFlowKey.self] {
            case .piece:
                let frame = arranged.frames.indices.contains(piece) ? arranged.frames[piece] : .zero
                piece += 1
                subview.place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY), proposal: ProposedViewSize(frame.size))
            case .chord(let over, let end, let last):
                guard arranged.frames.indices.contains(over) else {
                    subview.place(at: bounds.origin, proposal: .unspecified)
                    continue
                }
                let frame = arranged.frames[over]
                let row = arranged.rowOf[over]
                chords[row, default: []].append((subview, end ? frame.maxX + (last ? gap : 0) : frame.minX, subview.sizeThatFits(.unspecified)))
            }
        }
        for (row, list) in chords {
            let places = ChordPlaces.row(list.map { ($0.x, $0.size.width) }, gap: gap, width: proposal.width ?? .infinity)
            for (chord, x) in zip(list, places) {
                // In the upper part of its room, so there is air between a chord and its word.
                let y = arranged.rowTops[row] - full + (full - chord.size.height) * 0.25
                chord.subview.place(at: CGPoint(x: bounds.minX + x, y: bounds.minY + y), anchor: .topLeading, proposal: ProposedViewSize(chord.size))
            }
        }
    }

    private func offset(_ i: Int) -> CGFloat {
        guard !offsets.isEmpty else { return 0 }
        return offsets[min(max(i, 0), offsets.count - 1)]
    }

    private func arrange(width: CGFloat, subviews: Subviews) -> Arranged {
        var sizes: [CGSize] = []
        var wordOf: [Int] = []
        var starts: [Int] = []
        var ends: [Int] = []
        for subview in subviews {
            if case .piece(let word, let start, let end) = subview[ChordFlowKey.self] {
                sizes.append(subview.sizeThatFits(.unspecified))
                wordOf.append(word)
                starts.append(start)
                ends.append(end)
            }
        }
        var out = Arranged()
        out.frames = Array(repeating: .zero, count: sizes.count)
        out.rowOf = Array(repeating: 0, count: sizes.count)
        guard !sizes.isEmpty else { return out }
        // The words, each the run of its pieces.
        var words: [Range<Int>] = []
        var first = 0
        while first < sizes.count {
            var end = first + 1
            while end < sizes.count, wordOf[end] == wordOf[first] { end += 1 }
            words.append(first..<end)
            first = end
        }
        // Rows: a word goes to the next row when the row up to its end would be wider than the width, as text breaks.
        var rows: [[Range<Int>]] = [[]]
        var rowStart = starts[0]
        for word in words {
            let wordStart = starts[word.lowerBound], wordEnd = ends[word.upperBound - 1]
            if !rows[rows.count - 1].isEmpty, offset(wordEnd) - offset(rowStart) > width {
                rows.append([])
                rowStart = wordStart
            }
            rows[rows.count - 1].append(word)
        }
        var y: CGFloat = 0
        var widest: CGFloat = 0
        for (r, row) in rows.enumerated() {
            if r > 0 { y += room }
            out.rowTops.append(y)
            guard let firstWord = row.first, let lastWord = row.last else { continue }
            let origin = offset(starts[firstWord.lowerBound])
            var height: CGFloat = 0
            for word in row {
                for p in word {
                    out.frames[p] = CGRect(origin: CGPoint(x: offset(starts[p]) - origin, y: y), size: sizes[p])
                    out.rowOf[p] = r
                    height = max(height, sizes[p].height)
                }
            }
            widest = max(widest, offset(ends[lastWord.upperBound - 1]) - origin, out.frames[lastWord.upperBound - 1].maxX)
            y += height
        }
        out.size = CGSize(width: widest, height: y)
        return out
    }
}

/// A lyric line as a place to scroll to. Its own kind of id: the list's rows are numbered too (each row holds the line
/// with the sheet's rows around it), and scrolling to that number held the whole growing row, so the line sank about
/// 25 pt while the chords opened (frames, 2026-12-01).
struct LyricLineID: Hashable {
    let index: Int
}

/// The row the lyrics hold in view: the line sung now, or the extra row played now (an intro, a line of only chords).
struct ChordHeld: Equatable {
    var current: Int?
    var lit: ChordLyrics.RowSpot?
    /// Whether the song has its chords laid on these lines: then the line rests higher as the chords come in.
    var withChords = false

    /// Where the line sung now rests, as a share of the lyrics' height from the top: more of what comes than of what has
    /// been (Mark, 2026-12-02: "wat geweest is hoef je niet per se terug te zien, wat komt is handig"). Without chords a
    /// third of the way down, as before (already higher than the phone's new place); with chords, whose rows are taller,
    /// a quarter. In between while they open or close, so the line glides along.
    static let plainRest = 0.35
    static let chordsRest = 0.25
    @MainActor static func rest(withChords: Bool) -> Double {
        withChords ? plainRest + (chordsRest - plainRest) * ChordsModel.shared.reveal : plainRest
    }

    /// Scrolls it to where the line sung now rests; before the singing, the top.
    @MainActor func scroll(_ proxy: ScrollViewProxy) {
        let anchor = UnitPoint(x: 0, y: Self.rest(withChords: withChords))
        if let lit { proxy.scrollTo(lit, anchor: anchor) }
        else if let current { proxy.scrollTo(LyricLineID(index: current), anchor: anchor) }
        else { proxy.scrollTo(-1, anchor: .top) }
    }
}

/// The room above the first lyric line, so before the singing starts it waits where the line sung now will rest, not
/// at the very top. With chords it follows the line's resting place as they open or close.
struct LyricsTopRoom: View {
    let size: CGFloat
    let withChords: Bool

    var body: some View {
        let rest = ChordHeld.rest(withChords: withChords)
        Color.clear
            .containerRelativeFrame(.vertical) { height, _ in max(0, height * rest - size * 0.55) }
    }
}

/// While the chords open or close, keeps the row held before the switch where it is: each frame the lines are scrolled
/// back to it, in the same frame as the rooms grew. When the switch is over, the lines glide to the row held now (which
/// can differ: an intro lights up only with chords on).
struct ChordHold: View {
    let proxy: ScrollViewProxy
    let held: ChordHeld
    /// The row held when no switch was going on, and the one kept during a switch.
    @LocalState private var settled: ChordHeld?
    @LocalState private var pinned: ChordHeld?

    var body: some View {
        Color.clear
            .frame(width: 0, height: 0)
            .onAppear { settled = held }
            .onChange(of: held) { _, now in
                if !ChordsModel.shared.switching { settled = now }
            }
            .onChange(of: ChordsModel.shared.reveal) { _, k in
                if pinned == nil { pinned = settled ?? held }
                var transaction = Transaction()
                transaction.disablesAnimations = true
                withTransaction(transaction) { pinned?.scroll(proxy) }
                if k <= 0 || k >= 1 {
                    pinned = nil
                    settled = held
                    withAnimation(Motion.panel) { held.scroll(proxy) }
                }
            }
    }
}
