import OnePodCore
import SwiftUI

/// Colors copied from `Figma/design-tokens.json` mode `3:0`.
/// Glacier is absent from that file. It stays `#92bbaa`, the browser shell color.
struct TokenRGB: Equatable {
    var r: Double
    var g: Double
    var b: Double

    var color: Color { Color(red: r, green: g, blue: b) }
}

enum Tokens {
    static let paper = TokenRGB(r: 0.9372549057006836, g: 0.9333333373069763, b: 0.9176470637321472)
    static let ink = TokenRGB(r: 0.14509804546833038, g: 0.13725490868091583, b: 0.16470588743686676)
    static let muted = TokenRGB(r: 0.3843137323856354, g: 0.3686274588108063, b: 0.4000000059604645)
    static let hairline = TokenRGB(r: 0.7921568751335144, g: 0.7843137383460999, b: 0.7647058963775635)
    static let lcdSurface = TokenRGB(r: 0.9137254953384399, g: 0.929411768913269, b: 0.8823529481887817)
    static let lcdInk = TokenRGB(r: 0.14509804546833038, g: 0.19607843458652496, b: 0.1725490242242813)
    static let lcdSecondary = TokenRGB(r: 0.29019609093666077, g: 0.35686275362968445, b: 0.3137255012989044)
    static let lcdTitle = TokenRGB(r: 0.7960784435272217, g: 0.8352941274642944, b: 0.8392156958580017)
    static let lcdSelection = TokenRGB(r: 0.21568627655506134, g: 0.49803921580314636, b: 0.6980392336845398)
    static let lcdProgress = TokenRGB(r: 0.40784314274787903, g: 0.6431372761726379, b: 0.8235294222831726)
    static let lcdRule = TokenRGB(r: 0.6117647290229797, g: 0.6627451181411743, b: 0.6392157077789307)
    static let violet = TokenRGB(r: 0.6784313917160034, g: 0.529411792755127, b: 0.7921568751335144)
    static let smoke = TokenRGB(r: 0.5372549295425415, g: 0.5411764979362488, b: 0.5490196347236633)
    static let legend = TokenRGB(r: 0.9607843160629272, g: 0.9529411792755127, b: 0.9411764740943909)
    static let glacier = TokenRGB(r: 146.0 / 255, g: 187.0 / 255, b: 170.0 / 255)
}

/// LCD interior lengths from the player master `5:337`, whose screen is 326×242.
/// `Scripts/check-native-design.py` reads these names and compares them with the SVG export.
enum Measured {
    static let lcdX: Double = 37.3
    static let lcdY: Double = 36.1001
    static let lcdW: Double = 326
    static let lcdH: Double = 242
    static let statusH: Double = 29
    static let coverX: Double = 50.3
    static let coverY: Double = 102.1
    static let coverSide: Double = 105
    static let progressX: Double = 50.3
    static let progressY: Double = 231.1
    static let progressW: Double = 299
    static let progressH: Double = 9
    static let minHit: Double = 44
    /// A menu row on the 242-tall master screen. The click wheel is the control; rows are not sized as touch targets.
    static let menuRow: Double = 27
    /// Black kept on each side of the housing, so it has room to tip toward the eye without being cut by the screen.
    static let sideInset: Double = 10
}

/// Pixel landmarks in the `Faceplate` photograph, 1024×1536.
/// The shell edges are where the picture stops being transparent, so its center is the housing's center.
enum Art {
    static let width: Double = 1024
    static let height: Double = 1536
    static let shellLeft: Double = 60
    static let shellRight: Double = 964
    static let shellTop: Double = 10
    static let shellBottom: Double = 1523
    static let shellCorner: Double = 72
    static let glassX: Double = 146
    static let glassY: Double = 93
    static let glassW: Double = 731
    static let glassH: Double = 541
    static let wheelX: Double = 511
    static let wheelY: Double = 1067
    static let wheelR: Double = 283
    static let capR: Double = 100
    /// The opening in the housing that the circuit board shows through.
    static let boardX: Double = 114
    static let boardY: Double = 802
    static let boardW: Double = 797
    static let boardH: Double = 660
}

/// Pixel landmarks in the `Classic` photograph, 1690×2810: a silver sixth-generation player
/// seen front on. Photograph by Michał Sulik, CC BY 3.0, cropped. See CREDITS.md.
enum Classic {
    static let width: Double = 1690
    static let height: Double = 2810
    static let bodyLeft: Double = 43
    static let bodyRight: Double = 1644
    static let bodyTop: Double = 45
    static let bodyBottom: Double = 2764
    static let bodyCorner: Double = 122
    /// The black glass over the display.
    static let windowX: Double = 158
    static let windowY: Double = 159
    static let windowW: Double = 1370
    static let windowH: Double = 1054
    static let windowCorner: Double = 24
    static let wheelX: Double = 843
    static let wheelY: Double = 1967
    static let wheelR: Double = 499
    static let capR: Double = 181
    /// How much of the window's width the lit display fills, as on the player itself.
    static let displayShare: Double = 0.955
}

/// The photographed player at its own proportions, as wide as the phone allows.
/// It is never cropped or stretched. What the phone has left over, above and below, stays black,
/// which on an OLED panel is simply off.
///
/// The LCD is placed from the clear housing and stays exactly there in metal. The metal
/// photograph is then laid around it, so its black window frames the same screen.
struct DeviceLayout: Equatable {
    var canvas: CGSize
    var scale: CGFloat
    var material: ShellMaterial
    /// Where the whole photograph lands.
    var art: CGRect
    /// The housing's outline inside it.
    var shell: CGRect
    var lcd: CGRect
    var wheel: CGRect
    var capRadius: CGFloat
    var cornerRadius: CGFloat

    /// The opening in the clear housing that the circuit board shows through.
    var boardWindow: CGRect {
        CGRect(
            x: art.minX + CGFloat(Art.boardX) * scale,
            y: art.minY + CGFloat(Art.boardY) * scale,
            width: CGFloat(Art.boardW) * scale,
            height: CGFloat(Art.boardH) * scale
        )
    }

    /// Where a player laid out here has to be put to sit where `seat` says: how much smaller, and how far over.
    struct Place: Equatable {
        var scale: CGFloat = 1
        var offset = CGSize.zero
    }

    func place(at seat: DeviceLayout) -> Place {
        let ratio = seat.scale / scale
        // Whole points, so the LCD's dots stay on the screen's.
        return Place(
            scale: ratio,
            offset: CGSize(
                width: (seat.shell.minX - shell.minX * ratio).rounded(),
                height: (seat.shell.minY - shell.minY * ratio).rounded()
            )
        )
    }

    static func measure(
        canvas: CGSize,
        safeTop: CGFloat,
        safeBottom: CGFloat,
        material: ShellMaterial = .clear,
        lowered: Bool = false
    ) -> DeviceLayout {
        let shellW = CGFloat(Art.shellRight - Art.shellLeft)
        let shellH = CGFloat(Art.shellBottom - Art.shellTop)
        let top = max(safeTop, 8)
        let bottom = max(safeBottom, 8)
        let room = CGSize(
            width: max(1, canvas.width - CGFloat(Measured.sideInset) * 2),
            height: max(1, canvas.height - top - bottom)
        )
        let scale = min(room.width / shellW, room.height / shellH)
        // Centered between the insets, or resting on the bottom one to bring the wheel lower.
        let slack = room.height - shellH * scale
        let shell = CGRect(
            x: (canvas.width - shellW * scale) / 2,
            y: top + (lowered ? slack : slack / 2),
            width: shellW * scale,
            height: shellH * scale
        )
        let art = CGRect(
            x: shell.minX - CGFloat(Art.shellLeft) * scale,
            y: shell.minY - CGFloat(Art.shellTop) * scale,
            width: CGFloat(Art.width) * scale,
            height: CGFloat(Art.height) * scale
        )
        let lcd = CGRect(
            x: art.minX + CGFloat(Art.glassX) * scale,
            y: art.minY + CGFloat(Art.glassY) * scale,
            width: CGFloat(Art.glassW) * scale,
            height: CGFloat(Art.glassH) * scale
        ).snapped()
        guard material == .metal else {
            let radius = CGFloat(Art.wheelR) * scale
            let center = CGPoint(x: art.minX + CGFloat(Art.wheelX) * scale, y: art.minY + CGFloat(Art.wheelY) * scale)
            return DeviceLayout(
                canvas: canvas,
                scale: scale,
                material: .clear,
                art: art,
                shell: shell,
                lcd: lcd,
                wheel: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2),
                capRadius: CGFloat(Art.capR) * scale,
                cornerRadius: CGFloat(Art.shellCorner) * scale
            )
        }
        // The same LCD, centered in the black window of the metal photograph.
        let metal = lcd.width / CGFloat(Classic.displayShare * Classic.windowW)
        let window = CGSize(width: CGFloat(Classic.windowW) * metal, height: CGFloat(Classic.windowH) * metal)
        let classic = CGRect(
            x: lcd.midX - window.width / 2 - CGFloat(Classic.windowX) * metal,
            y: lcd.midY - window.height / 2 - CGFloat(Classic.windowY) * metal,
            width: CGFloat(Classic.width) * metal,
            height: CGFloat(Classic.height) * metal
        )
        let radius = CGFloat(Classic.wheelR) * metal
        let center = CGPoint(x: classic.minX + CGFloat(Classic.wheelX) * metal, y: classic.minY + CGFloat(Classic.wheelY) * metal)
        return DeviceLayout(
            canvas: canvas,
            scale: metal,
            material: .metal,
            art: classic,
            shell: CGRect(
                x: classic.minX + CGFloat(Classic.bodyLeft) * metal,
                y: classic.minY + CGFloat(Classic.bodyTop) * metal,
                width: CGFloat(Classic.bodyRight - Classic.bodyLeft) * metal,
                height: CGFloat(Classic.bodyBottom - Classic.bodyTop) * metal
            ),
            lcd: lcd,
            wheel: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2),
            capRadius: CGFloat(Classic.capR) * metal,
            cornerRadius: CGFloat(Classic.bodyCorner) * metal
        )
    }
}

private extension CGRect {
    /// Whole points, so the LCD pixel grid lands on device pixels.
    func snapped() -> CGRect {
        let x = minX.rounded(), y = minY.rounded()
        return CGRect(x: x, y: y, width: (maxX - x).rounded(), height: (maxY - y).rounded())
    }
}

enum Theme {
    static var paper: Color { Tokens.paper.color }
    static var ink: Color { Tokens.ink.color }
    static var muted: Color { Tokens.muted.color }
    static var hairline: Color { Tokens.hairline.color }
    static var lcdSurface: Color { Tokens.lcdSurface.color }
    static var lcdInk: Color { Tokens.lcdInk.color }
    static var lcdSecondary: Color { Tokens.lcdSecondary.color }
    static var lcdTitle: Color { Tokens.lcdTitle.color }
    static var lcdSelection: Color { Tokens.lcdSelection.color }
    static var lcdProgress: Color { Tokens.lcdProgress.color }
    static var lcdRule: Color { Tokens.lcdRule.color }
    static var violet: Color { Tokens.violet.color }
    static var smoke: Color { Tokens.smoke.color }
    static var glacier: Color { Tokens.glacier.color }
    static var legend: Color { Tokens.legend.color }
    /// No gold token exists. The center cap stays this contact color.
    static var gold: Color { Color(red: 0.78, green: 0.63, blue: 0.36) }
    static let carbon = Color(red: 16.0 / 255, green: 17.0 / 255, blue: 23.0 / 255)
    static let plum = Color(red: 89.0 / 255, green: 56.0 / 255, blue: 92.0 / 255)
    static let accentViolet = Color(red: 101.0 / 255, green: 75.0 / 255, blue: 145.0 / 255)
    static let accentVioletLight = Color(red: 175.0 / 255, green: 153.0 / 255, blue: 206.0 / 255)
    static let accentGreen = Color(red: 56.0 / 255, green: 113.0 / 255, blue: 94.0 / 255)
    static let accentGreenLight = Color(red: 135.0 / 255, green: 179.0 / 255, blue: 155.0 / 255)
    static let accentPink = Color(red: 196.0 / 255, green: 62.0 / 255, blue: 116.0 / 255)
    static let accentPinkLight = Color(red: 232.0 / 255, green: 146.0 / 255, blue: 180.0 / 255)
    static let board = Color(red: 0.09, green: 0.08, blue: 0.10)
    static let copper = Color(red: 0.72, green: 0.45, blue: 0.28)

    /// What the silver photograph is multiplied by to give each anodized color. Silver is left alone.
    static func anodize(_ finish: ShellFinish) -> Color {
        switch finish {
        case .violet: return Color(red: 0.78, green: 0.66, blue: 1.0)
        case .smoke: return Color(red: 0.33, green: 0.33, blue: 0.35)
        case .glacier: return Color(red: 0.62, green: 0.95, blue: 0.86)
        case .cobalt: return Color(red: 0.36, green: 0.58, blue: 1.0)
        case .ember: return Color(red: 1.0, green: 0.58, blue: 0.34)
        // Over 1 lightens. A pink that only darkened the silver came out dusty.
        case .rose: return Color(red: 1.24, green: 0.66, blue: 0.86)
        case .bone: return Color(red: 1.0, green: 1.0, blue: 1.0)
        }
    }

    static func selection(_ accent: LCDAccent) -> Color {
        switch accent {
        case .blue: return lcdSelection
        case .violet: return accentViolet
        case .green: return accentGreen
        case .pink: return accentPink
        }
    }

    static func progress(_ accent: LCDAccent) -> Color {
        switch accent {
        case .blue: return lcdProgress
        case .violet: return accentVioletLight
        case .green: return accentGreenLight
        case .pink: return accentPinkLight
        }
    }

    static func wheelTint(_ tint: WheelTint) -> Color? {
        switch tint {
        case .original: return nil
        case .carbon: return carbon.opacity(0.55)
        case .plum: return plum.opacity(0.55)
        }
    }
}

extension Font {
    /// The player's typeface: Source Sans 3, the open successor to the Myriad these players were set in.
    /// It runs a little small for its point size next to the system face, so it is set slightly larger.
    static func lcd(_ size: CGFloat, strong: Bool = true) -> Font {
        .custom(strong ? "SourceSans3-Bold" : "SourceSans3-Semibold", size: size * 1.09)
    }
}

func clock(_ seconds: TimeInterval) -> String {
    let whole = Int(max(0, seconds.isFinite ? seconds.rounded(.down) : 0))
    return "\(whole / 60):" + String(format: "%02d", whole % 60)
}

func shownTitle(_ title: String) -> String {
    let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
    return trimmed.isEmpty ? "Untitled" : trimmed
}

func shownArtist(_ artist: String) -> String {
    let trimmed = artist.trimmingCharacters(in: .whitespacesAndNewlines)
    return trimmed.isEmpty ? "Unknown artist" : trimmed
}
