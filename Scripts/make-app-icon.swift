// Draws the 1Pod app icons: the default and the ones people can pick in Settings › App icon.
// Run from the repository root to regenerate every icon and its preview:
//
//   swiftc -O Scripts/make-app-icon.swift -o /tmp/make-app-icon && /tmp/make-app-icon all
//
// Or one variant to a file:  /tmp/make-app-icon steel /tmp/steel.png
//
// Variants:
//   launch  the default: the name as the player shows it when it starts, on a lit LCD
//   night   backlight off: pale type on the dark ink
//   black   white on black
//   white   black on white
//   steel   the polished back, engraved, with the hairline scratches every one picked up
//   row     the highlighted row from the menu
//   cord    the white earphone cord, drawn as a 1
//   wheel   no wheel drawn at all: four marks where it would be. wheel-pink and the other
//           wheel- variants are the same icon in the colors of the shells and wheels
//
// Icons are 1024×1024 with no alpha channel, which is what App Store Connect takes.
// The lettering is Source Sans 3 Bold, read from iOS/1Pod/Fonts.
import CoreGraphics
import CoreText
import Foundation
import ImageIO
import UniformTypeIdentifiers

let arguments = CommandLine.arguments
let request = arguments.count > 1 ? arguments[1] : "all"
let fontFile = URL(fileURLWithPath: "iOS/1Pod/Fonts/SourceSans3-Bold.ttf")
let catalog = "iOS/1Pod/Assets.xcassets"

/// Name in the asset catalog for each variant. The default is plain `AppIcon`.
let variants: [(key: String, set: String)] = [
    ("launch", "AppIcon"), ("night", "AppIcon-Night"), ("black", "AppIcon-Black"), ("white", "AppIcon-White"),
    ("steel", "AppIcon-Steel"), ("row", "AppIcon-Row"), ("cord", "AppIcon-Cord"), ("wheel", "AppIcon-Wheel"),
    ("wheel-silver", "AppIcon-Wheel-Silver"), ("wheel-black", "AppIcon-Wheel-Black"), ("wheel-violet", "AppIcon-Wheel-Violet"),
    ("wheel-green", "AppIcon-Wheel-Green"), ("wheel-blue", "AppIcon-Wheel-Blue"), ("wheel-orange", "AppIcon-Wheel-Orange"),
    ("wheel-pink", "AppIcon-Wheel-Pink"), ("wheel-plum", "AppIcon-Wheel-Plum"),
]

/// The colors of a wheel icon: the face at the top and the bottom, and the print.
typealias Wheel = (top: UInt32, bottom: UInt32, mark: UInt32)

/// The wheel icon comes in the colors the housing and its wheel come in. Each sits between how
/// a finish looks in plastic and in metal, so one icon goes with both.
let wheels: [String: Wheel] = [
    "wheel": (0xFCFCFD, 0xE9E9EC, 0x8E8E95),
    "wheel-silver": (0xD3D5D9, 0xBABDC3, 0x5C5F66),
    "wheel-black": (0x303034, 0x1D1D20, 0xE8E8EB),
    "wheel-violet": (0xAE88E2, 0x956ED0, 0xFFFFFF),
    "wheel-green": (0x68C6AB, 0x4CB095, 0xFFFFFF),
    "wheel-blue": (0x638FF0, 0x4673DE, 0xFFFFFF),
    "wheel-orange": (0xF0935A, 0xE07640, 0xFFFFFF),
    "wheel-pink": (0xFF9DC1, 0xF47CA8, 0xFFFFFF),
    "wheel-plum": (0x6C4B73, 0x523858, 0xEDE4EF),
]

let side = 1024
let space = CGColorSpace(name: CGColorSpace.sRGB)!
var ctx: CGContext!
let full = CGRect(x: 0, y: 0, width: side, height: side)

func color(_ hex: UInt32, _ a: CGFloat = 1) -> CGColor {
    CGColor(colorSpace: space, components: [CGFloat((hex >> 16) & 0xFF) / 255, CGFloat((hex >> 8) & 0xFF) / 255, CGFloat(hex & 0xFF) / 255, a])!
}

func gradient(_ stops: [(CGFloat, CGColor)]) -> CGGradient {
    CGGradient(colorsSpace: space, colors: stops.map(\.1) as CFArray, locations: stops.map(\.0))!
}

func vertical(_ stops: [(CGFloat, CGColor)], in rect: CGRect? = nil) {
    let r = rect ?? full
    ctx.drawLinearGradient(gradient(stops), start: CGPoint(x: r.minX, y: r.minY), end: CGPoint(x: r.minX, y: r.maxY), options: [])
}

guard let descriptor = (CTFontManagerCreateFontDescriptorsFromURL(fontFile as CFURL) as? [CTFontDescriptor])?.first else {
    fatalError("cannot read \(fontFile.path). Run from the repository root.")
}

/// The outline of a string, with its origin at the top left and y running down.
func outline(_ text: String, size: CGFloat, tracking: CGFloat = 0) -> CGPath {
    let font = CTFontCreateWithFontDescriptor(descriptor, size, nil)
    let path = CGMutablePath()
    var x: CGFloat = 0
    for scalar in text.unicodeScalars {
        var character = UniChar(scalar.value)
        var glyph = CGGlyph()
        CTFontGetGlyphsForCharacters(font, &character, &glyph, 1)
        var advance = CGSize.zero
        CTFontGetAdvancesForGlyphs(font, .horizontal, &glyph, &advance, 1)
        if let shape = CTFontCreatePathForGlyph(font, glyph, nil) {
            path.addPath(shape, transform: CGAffineTransform(translationX: x, y: 0).scaledBy(x: 1, y: -1))
        }
        x += advance.width + tracking
    }
    return path
}

func placed(_ path: CGPath, centerX: CGFloat, centerY: CGFloat, width: CGFloat? = nil) -> CGPath {
    let box = path.boundingBoxOfPath
    let scale = width.map { $0 / box.width } ?? 1
    var transform = CGAffineTransform(translationX: centerX - box.midX * scale, y: centerY - box.midY * scale).scaledBy(x: scale, y: scale)
    return path.copy(using: &transform)!
}

/// The name, `width` points wide, centered.
func wordmark(width: CGFloat, centerY: CGFloat = 512) -> CGPath {
    placed(outline("1Pod", size: 400, tracking: -9), centerX: 512, centerY: centerY, width: width)
}

func fill(_ path: CGPath, _ paint: CGColor) {
    ctx.addPath(path)
    ctx.setFillColor(paint)
    ctx.fillPath()
}

/// The wheel with no wheel drawn: four marks where it would be, on a face lit from above.
func wheelFace(_ face: Wheel) {
    vertical([(0, color(face.top)), (1, color(face.bottom))])
    let mark = color(face.mark)
    let reach: CGFloat = 318
    fill(placed(outline("MENU", size: 118, tracking: 7), centerX: 512, centerY: 512 - reach), mark)
    for forward in [false, true] {
        let height: CGFloat = 78, triangle: CGFloat = 64, bar: CGFloat = 15
        let total = triangle * 2 + bar
        let glyph = CGMutablePath()
        for index in 0..<2 {
            let x = -total / 2 + CGFloat(index) * triangle
            glyph.move(to: CGPoint(x: x, y: -height / 2))
            glyph.addLine(to: CGPoint(x: x + triangle, y: 0))
            glyph.addLine(to: CGPoint(x: x, y: height / 2))
            glyph.closeSubpath()
        }
        glyph.addRect(CGRect(x: total / 2 - bar, y: -height / 2, width: bar, height: height))
        var move = CGAffineTransform(translationX: forward ? 512 + reach : 512 - reach, y: 512).scaledBy(x: forward ? 1 : -1, y: 1)
        fill(glyph.copy(using: &move)!, mark)
    }
    let play = CGMutablePath()
    let height: CGFloat = 78
    play.move(to: CGPoint(x: -72, y: -height / 2))
    play.addLine(to: CGPoint(x: -4, y: 0))
    play.addLine(to: CGPoint(x: -72, y: height / 2))
    play.closeSubpath()
    play.addRect(CGRect(x: 18, y: -height / 2, width: 20, height: height))
    play.addRect(CGRect(x: 54, y: -height / 2, width: 20, height: height))
    var move = CGAffineTransform(translationX: 512, y: 512 + reach)
    fill(play.copy(using: &move)!, mark)
}

func draw(_ variant: String) {
    ctx = CGContext(data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    // Origin at the top left, like the rest of the app.
    ctx.translateBy(x: 0, y: CGFloat(side))
    ctx.scaleBy(x: 1, y: -1)
    var seed: UInt64 = 0x1234_5678_9ABC_DEF1
    func random() -> CGFloat {
        seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
        return CGFloat(seed >> 40) / CGFloat(1 << 24)
    }

    switch variant {
    case "launch":
        // The LCD with its backlight on: brightest in the middle, falling off toward the corners.
        vertical([(0, color(0xEFF3E8)), (1, color(0xE1E7D8))])
        ctx.drawRadialGradient(gradient([(0, color(0xFFFFFF, 0.55)), (1, color(0xFFFFFF, 0))]), startCenter: CGPoint(x: 512, y: 540), startRadius: 0, endCenter: CGPoint(x: 512, y: 540), endRadius: 600, options: [])
        ctx.drawRadialGradient(gradient([(0, color(0x25322C, 0)), (1, color(0x25322C, 0.13))]), startCenter: CGPoint(x: 512, y: 512), startRadius: 420, endCenter: CGPoint(x: 512, y: 512), endRadius: 780, options: [])
        let word = wordmark(width: 730)
        // Liquid crystal sits a hair above the reflector behind it, so the type throws a faint shadow.
        var drop = CGAffineTransform(translationX: 5, y: 6)
        fill(word.copy(using: &drop)!, color(0x25322C, 0.13))
        fill(word, color(0x202C26))
    case "night":
        vertical([(0, color(0x2A3832)), (1, color(0x1A2420))])
        fill(wordmark(width: 730), color(0xE9EDE1))
    case "black":
        ctx.setFillColor(color(0x000000))
        ctx.fill(full)
        fill(wordmark(width: 730), color(0xFFFFFF))
    case "white":
        vertical([(0, color(0xFFFFFF)), (1, color(0xF1F1F3))])
        fill(wordmark(width: 730), color(0x111113))
    case "steel":
        // Polished steel mirrors the room: light above, a dark horizon, light again below.
        // The horizon sits below the lettering, so the engraving stays on the bright part.
        vertical([(0, color(0xFAFBFC)), (0.42, color(0xD3D6DB)), (0.655, color(0x8A9098)), (0.70, color(0x363A40)), (0.745, color(0xA2A8B0)), (0.90, color(0xDADDE2)), (1, color(0xF4F5F7))])
        ctx.drawRadialGradient(gradient([(0, color(0xFFFFFF, 0.35)), (1, color(0xFFFFFF, 0))]), startCenter: CGPoint(x: 300, y: 200), startRadius: 0, endCenter: CGPoint(x: 300, y: 200), endRadius: 620, options: [])
        for _ in 0..<520 {
            let start = CGPoint(x: random() * 1024, y: random() * 1024)
            let angle = random() * 2 * .pi
            let length = 30 + random() * 230
            ctx.move(to: start)
            ctx.addQuadCurve(
                to: CGPoint(x: start.x + cos(angle) * length, y: start.y + sin(angle) * length),
                control: CGPoint(x: start.x + cos(angle + 0.3) * length * 0.5, y: start.y + sin(angle + 0.3) * length * 0.5)
            )
            ctx.setLineWidth(0.6 + random() * 1.1)
            ctx.setStrokeColor(random() > 0.5 ? color(0xFFFFFF, 0.10 + random() * 0.16) : color(0x000000, 0.05 + random() * 0.09))
            ctx.strokePath()
        }
        // Engraving: dark where it is cut, with a bright lower edge where the cut catches light.
        let word = wordmark(width: 700, centerY: 410)
        var lip = CGAffineTransform(translationX: 0, y: 3.5)
        fill(word.copy(using: &lip)!, color(0xFFFFFF, 0.75))
        fill(word, color(0x22252A, 0.86))
    case "row":
        vertical([(0, color(0xEEF2E8)), (1, color(0xDFE5D6))])
        let rowHeight: CGFloat = 1024 / 3.6
        let top = (1024 - rowHeight) / 2
        for line in [top - rowHeight, top + rowHeight * 2] {
            ctx.setFillColor(color(0x9CA9A3, 0.55))
            ctx.fill(CGRect(x: 0, y: line, width: 1024, height: 3))
        }
        for (y, text) in [(top - rowHeight / 2, "Music"), (top + rowHeight * 1.5, "Extras")] {
            let label = outline(text, size: 150, tracking: -2)
            let box = label.boundingBoxOfPath
            var move = CGAffineTransform(translationX: 84 - box.minX, y: y - box.midY)
            fill(label.copy(using: &move)!, color(0x25322C, 0.9))
        }
        let bar = CGRect(x: 0, y: top, width: 1024, height: rowHeight)
        ctx.saveGState()
        ctx.clip(to: bar)
        vertical([(0, color(0x7DBEF0)), (0.5, color(0x3F8BD4)), (1, color(0x2A6BB8))], in: bar)
        ctx.restoreGState()
        ctx.setFillColor(color(0xFFFFFF, 0.35))
        ctx.fill(CGRect(x: 0, y: top, width: 1024, height: 3))
        ctx.setFillColor(color(0x14406F, 0.5))
        ctx.fill(CGRect(x: 0, y: top + rowHeight - 3, width: 1024, height: 3))
        let label = outline("1Pod", size: 176, tracking: -3)
        let box = label.boundingBoxOfPath
        var move = CGAffineTransform(translationX: 84 - box.minX, y: top + rowHeight / 2 - box.midY)
        fill(label.copy(using: &move)!, color(0xFFFFFF))
        let chevron = CGMutablePath()
        let cx: CGFloat = 890, cy = top + rowHeight / 2
        chevron.move(to: CGPoint(x: cx - 26, y: cy - 58))
        chevron.addLine(to: CGPoint(x: cx + 30, y: cy))
        chevron.addLine(to: CGPoint(x: cx - 26, y: cy + 58))
        ctx.addPath(chevron)
        ctx.setStrokeColor(color(0xFFFFFF))
        ctx.setLineWidth(30)
        ctx.setLineCap(.round)
        ctx.setLineJoin(.round)
        ctx.strokePath()
    case "cord":
        vertical([(0, color(0xC3E34B)), (1, color(0x96C227))])
        let cord = CGMutablePath()
        cord.move(to: CGPoint(x: 322, y: 404))
        cord.addLine(to: CGPoint(x: 548, y: 236))
        cord.addQuadCurve(to: CGPoint(x: 590, y: 262), control: CGPoint(x: 590, y: 206))
        cord.addLine(to: CGPoint(x: 590, y: 720))
        ctx.saveGState()
        ctx.setShadow(offset: CGSize(width: 0, height: -10), blur: 22, color: color(0x35500A, 0.35))
        ctx.addPath(cord)
        ctx.setStrokeColor(color(0xFFFFFF))
        ctx.setLineWidth(50)
        ctx.setLineCap(.round)
        ctx.setLineJoin(.round)
        ctx.strokePath()
        ctx.translateBy(x: 300, y: 420)
        ctx.rotate(by: -0.64)
        ctx.setFillColor(color(0xFFFFFF))
        ctx.fillEllipse(in: CGRect(x: -86, y: -62, width: 172, height: 124))
        ctx.restoreGState()
        ctx.saveGState()
        ctx.translateBy(x: 300, y: 420)
        ctx.rotate(by: -0.64)
        ctx.setFillColor(color(0xB9BDC2))
        ctx.fillEllipse(in: CGRect(x: -62, y: -30, width: 60, height: 60))
        ctx.setFillColor(color(0x8A8E94))
        ctx.fillEllipse(in: CGRect(x: -52, y: -20, width: 40, height: 40))
        ctx.restoreGState()
        ctx.saveGState()
        ctx.setShadow(offset: CGSize(width: 0, height: -8), blur: 16, color: color(0x35500A, 0.3))
        fill(CGPath(roundedRect: CGRect(x: 560, y: 690, width: 60, height: 96), cornerWidth: 12, cornerHeight: 12, transform: nil), color(0xFFFFFF))
        ctx.restoreGState()
        fill(CGPath(roundedRect: CGRect(x: 577, y: 780, width: 26, height: 96), cornerWidth: 12, cornerHeight: 12, transform: nil), color(0xD9DCE0))
        for y in [808.0, 832.0] {
            ctx.setFillColor(color(0x2C2F33))
            ctx.fill(CGRect(x: 577, y: y, width: 26, height: 5))
        }
    case let key where wheels[key] != nil:
        wheelFace(wheels[key]!)
    default:
        fatalError("unknown variant \(variant)")
    }
}

func write(_ image: CGImage, to path: String) {
    let url = URL(fileURLWithPath: path)
    try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    let destination = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil)!
    CGImageDestinationAddImage(destination, image, nil)
    guard CGImageDestinationFinalize(destination) else { fatalError("could not write \(path)") }
}

func scaled(_ image: CGImage, to pixels: Int) -> CGImage {
    let small = CGContext(data: nil, width: pixels, height: pixels, bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    small.interpolationQuality = .high
    small.draw(image, in: CGRect(x: 0, y: 0, width: pixels, height: pixels))
    return small.makeImage()!
}

func json(_ text: String, to path: String) {
    try! text.write(toFile: path, atomically: true, encoding: .utf8)
}

if request == "all" {
    for variant in variants {
        draw(variant.key)
        let image = ctx.makeImage()!
        let iconSet = "\(catalog)/\(variant.set).appiconset"
        write(image, to: "\(iconSet)/\(variant.set).png")
        json("""
            {"images":[{"filename":"\(variant.set).png","idiom":"universal","platform":"ios","size":"1024x1024"}],"info":{"author":"xcode","version":1}}

            """, to: "\(iconSet)/Contents.json")
        // A small copy the Settings page can show. An app cannot load its own icon sets as images.
        let preview = "\(catalog)/IconPreview-\(variant.key).imageset"
        write(scaled(image, to: 180), to: "\(preview)/\(variant.key).png")
        json("""
            {"images":[{"idiom":"universal","filename":"\(variant.key).png","scale":"1x"}],"info":{"author":"xcode","version":1}}

            """, to: "\(preview)/Contents.json")
        print("wrote \(variant.set)")
    }
} else {
    draw(request)
    write(ctx.makeImage()!, to: arguments.count > 2 ? arguments[2] : "AppIcon.png")
    print("wrote \(arguments.count > 2 ? arguments[2] : "AppIcon.png")")
}
