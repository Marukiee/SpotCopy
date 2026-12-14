// The SpotCopy icon from the Android app (app/src/main/res/drawable/ic_fg.xml): the green round with three arcs on
// black, on the macOS icon grid (1024 canvas, a rounded square of 824 with room for its shadow). The Android layer is
// 108 across with 72 of it showing, so those 72 fill the square here.
//   swift scripts/make-icon.swift <out.png> [size]
import AppKit

let out = CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : "icon.png"
let size = CommandLine.arguments.count > 2 ? Int(CommandLine.arguments[2]) ?? 1024 : 1024

func color(_ hex: UInt32, _ alpha: CGFloat = 1) -> CGColor {
    CGColor(srgbRed: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255, blue: CGFloat(hex & 0xFF) / 255, alpha: alpha)
}

let space = CGColorSpace(name: CGColorSpace.sRGB)!
guard let ctx = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { exit(1) }
let s = CGFloat(size) / 1024
ctx.scaleBy(x: s, y: s)
ctx.translateBy(x: 0, y: 1024)
ctx.scaleBy(x: 1, y: -1)

// The black tile with the soft shadow every macOS icon has.
let tile = CGPath(roundedRect: CGRect(x: 100, y: 100, width: 824, height: 824), cornerWidth: 186, cornerHeight: 186, transform: nil)
ctx.saveGState()
ctx.setShadow(offset: CGSize(width: 0, height: -12), blur: 28, color: color(0x000000, 0.28))
// #121212, as Spotify's own icon (measured from its AppIcon.icns), not pure black.
ctx.addPath(tile); ctx.setFillColor(color(0x121212)); ctx.fillPath()
ctx.restoreGState()

// The Android foreground in its own units: 72 of its 108 fill the 824 tile, centred. The round is then made as big as
// Spotify's beside it in the Dock and Launchpad: 71 % of the tile across, not 78 % (measured on Mark's Mac, 2026-12-14).
let k: CGFloat = 824 / 72 * 0.9123
ctx.saveGState()
ctx.addPath(tile); ctx.clip()
ctx.translateBy(x: 512 - 54 * k, y: 512 - 54 * k)
ctx.scaleBy(x: k, y: k)
ctx.addEllipse(in: CGRect(x: 26, y: 26, width: 56, height: 56))
ctx.setFillColor(color(0x1ED760)); ctx.fillPath()
ctx.setStrokeColor(color(0x121212))
ctx.setLineCap(.round)
for (start, control, end, width) in [((36.18, 44.67), (54.0, 50.61), (71.82, 44.67), 5.6),
                                     ((39.58, 54.42), (54.0, 59.52), (68.42, 54.42), 4.92),
                                     ((43.39, 64.18), (54.0, 68.42), (64.61, 64.18), 4.24)] {
    ctx.move(to: CGPoint(x: start.0, y: start.1))
    ctx.addQuadCurve(to: CGPoint(x: end.0, y: end.1), control: CGPoint(x: control.0, y: control.1))
    ctx.setLineWidth(width)
    ctx.strokePath()
}
ctx.restoreGState()

guard let image = ctx.makeImage() else { exit(1) }
let rep = NSBitmapImageRep(cgImage: image)
try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: out))
