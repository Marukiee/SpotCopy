import SwiftUI
import PixelPlayerKit

/// Tab as a staff in the app's own look (Mark approved it on the phone, 2026-12-01): thin string lines with their names
/// small on the left, thin bar lines, the frets in the app's letter on their string with the line broken around each, and
/// remarks such as "PM" as a small label with a dotted line under the stretch they cover. A tab too wide for the width is
/// broken at its bar lines into rows, each starting with the strings' names again. Every measure is SpotCopy's (in dp at
/// lyrics of 20.7), grown with the size of the lyrics here, so it keeps the proportions Mark saw.
struct TabStaffView: View {
    let staff: TabStaff
    /// The size of the lyrics around it.
    let size: CGFloat
    let style: AnyShapeStyle
    @LocalState private var width: CGFloat = 640

    /// The staffs read so far, by their text: drawn again on every frame while the chords open, read once.
    @MainActor private static var known: [String: TabStaff?] = [:]

    @MainActor static func staff(_ text: String) -> TabStaff? {
        if let found = known[text] { return found }
        let made = TabStaff.parse(text)
        known[text] = .some(made)
        return made
    }

    var body: some View {
        let u = size / 20.7
        let gapLine = 15 * u
        let lane: CGFloat = staff.marks.isEmpty ? 0 : 18 * u
        let rowGap = 26 * u
        let pad = 6 * u
        let small = Font.mix(10 * u, .bold)
        let fret = Font.mix(12 * u, .bold)
        // The names' column: the longest name in the small letter, and room after it.
        let namesW = CGFloat(staff.names.map(\.count).max() ?? 1) * 10 * u * 0.62 + 10 * u
        let room = width - namesW
        let rows = staff.rows(room: Double(room), minUnit: Double(7.5 * u), pad: Double(pad))
        let strings = staff.names.count
        let rowH = CGFloat(strings - 1) * gapLine + lane
        let height = CGFloat(rows.count) * rowH + CGFloat(max(0, rows.count - 1)) * rowGap + 10 * u
        let firstColumns = staff.firstColumns
        Canvas { context, _ in
            var lines = context
            lines.opacity = 0.35
            let stroke = StrokeStyle(lineWidth: 1)
            for (r, onRow) in rows.enumerated() {
                let top = 5 * u + CGFloat(r) * (rowH + rowGap)
                let columns = onRow.reduce(0) { $0 + staff.bars[$1].columns }
                let unit = min(12 * u, (room - CGFloat(onRow.count) * 2 * pad) / CGFloat(max(columns, 1)))
                // The names of the strings at the start of every row.
                var names = context
                names.opacity = 0.7
                for (s, name) in staff.names.enumerated() {
                    var text = names.resolve(Text(name).font(small))
                    text.shading = .style(style)
                    names.draw(text, at: CGPoint(x: 0, y: top + CGFloat(s) * gapLine), anchor: .leading)
                }
                // Where each note goes, so the string lines stop around it.
                var gaps = Array(repeating: [(CGFloat, CGFloat)](), count: strings)
                var drawn: [(GraphicsContext.ResolvedText, CGPoint)] = []
                var x = namesW
                var barX = [x]
                var barStart: [Int: CGFloat] = [:]
                for b in onRow {
                    let bar = staff.bars[b]
                    barStart[b] = x + pad
                    for note in bar.notes {
                        let sign = note.text.count == 1 && !(note.text.first?.isNumber ?? false)
                        var text = context.resolve(Text(note.text).font(sign ? small : fret))
                        text.shading = .style(style)
                        let measured = text.measure(in: CGSize(width: 400, height: 400))
                        let center = CGPoint(x: x + pad + (CGFloat(note.column) + CGFloat(note.span) / 2) * unit,
                                             y: top + CGFloat(note.string) * gapLine)
                        let half = measured.width / 2 + 2 * u
                        if gaps.indices.contains(note.string) { gaps[note.string].append((center.x - half, center.x + half)) }
                        drawn.append((text, center))
                    }
                    x += CGFloat(bar.columns) * unit + 2 * pad
                    barX.append(x)
                }
                let end = x
                for s in 0..<strings {
                    let y = top + CGFloat(s) * gapLine
                    var from = namesW
                    var path = Path()
                    for (a, b) in gaps[s].sorted(by: { $0.0 < $1.0 }) {
                        if a > from {
                            path.move(to: CGPoint(x: from, y: y))
                            path.addLine(to: CGPoint(x: a, y: y))
                        }
                        from = max(from, b)
                    }
                    if end > from {
                        path.move(to: CGPoint(x: from, y: y))
                        path.addLine(to: CGPoint(x: end, y: y))
                    }
                    lines.stroke(path, with: .style(style), style: stroke)
                }
                var bars = Path()
                for bx in barX {
                    bars.move(to: CGPoint(x: bx, y: top))
                    bars.addLine(to: CGPoint(x: bx, y: top + CGFloat(strings - 1) * gapLine))
                }
                lines.stroke(bars, with: .style(style), style: stroke)
                for (text, center) in drawn { context.draw(text, at: center, anchor: .center) }
                // Remarks under the strings, over the stretch they cover on this row.
                var labels = context
                labels.opacity = 0.8
                for mark in staff.marks {
                    for b in onRow {
                        guard let bx = barStart[b], firstColumns.indices.contains(b) else { continue }
                        let first = firstColumns[b]
                        let last = first + staff.bars[b].columns - 1
                        let a = max(mark.from, first)
                        let z = min(mark.to, last)
                        // A remark that runs a column or two past a bar line (tab is often off by one) doesn't spill over.
                        if a > z || (mark.from < first && z - a < 2) { continue }
                        let y = top + CGFloat(strings - 1) * gapLine + lane * 0.7
                        let x0 = bx + CGFloat(a - first) * unit
                        let x1 = bx + CGFloat(z - first + 1) * unit
                        var lineFrom = x0
                        if mark.from >= first {
                            var text = labels.resolve(Text(mark.label).font(small))
                            text.shading = .style(style)
                            labels.draw(text, at: CGPoint(x: x0, y: y), anchor: .leading)
                            lineFrom = x0 + text.measure(in: CGSize(width: 400, height: 400)).width + 4 * u
                        }
                        if x1 > lineFrom {
                            var dots = Path()
                            dots.move(to: CGPoint(x: lineFrom, y: y))
                            dots.addLine(to: CGPoint(x: x1, y: y))
                            lines.stroke(dots, with: .style(style), style: StrokeStyle(lineWidth: 1, dash: [3 * u, 3 * u]))
                        }
                    }
                }
            }
        }
        .frame(height: height)
        .frame(maxWidth: .infinity)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { if $0 > 0 { width = $0 } }
        .padding(.top, 4 * u)
        .padding(.bottom, 12 * u)
    }
}
