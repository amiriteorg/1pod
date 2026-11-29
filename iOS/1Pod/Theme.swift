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

/// Lengths and fractions measured from the player master `5:337` (400×671),
/// the three portrait screens, and the three landscape screens.
/// `Scripts/check-native-design.py` reads these names and compares them with the SVG exports.
/// `landscapeWheelTrailing` is a fraction of the landscape width.
enum Measured {
    static let sideMargin: Double = 8
    static let masterWidth: Double = 400
    static let masterHeight: Double = 671
    static let navHeight: Double = 52
    static let finishHeight: Double = 44
    static let finishWidth: Double = 100
    static let finishTrailing: Double = 8
    static let shellAboveIndicator: Double = 90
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
    static let wheelX: Double = 0.1835
    static let wheelY: Double = 0.5078
    static let wheelW: Double = 0.6297
    static let cornerRatio: Double = 0.092
    static let minHit: Double = 44
    static let playerTabWidth: Double = 69
    static let libraryTabWidth: Double = 79
    static let tabTrailing: Double = 6
    static let tabGap: Double = 1
    static let underlineWidth: Double = 47
    static let underlineHeight: Double = 2
    static let markSide: Double = 24
    static let landscapeWheelTop: Double = 75
    static let landscapeBezelTop: Double = 70
    static let landscapeWheelGapBelow: Double = 86
    static let landscapeWheelTrailing: Double = 0.1054
    static let landscapeBezelLeading: Double = 80
    static let landscapeBezelExtra: Double = 10
    static let landscapeBezelAspect: Double = 1.333
    static let landscapeBezelInset: Double = 5
    static let libraryCover: Double = 122
    static let libraryRow: Double = 58
    static let referenceWidth: Double = 440
}

struct DeviceLayout: Equatable {
    var landscape: Bool
    var nav: CGRect
    var playerTab: CGRect
    var libraryTab: CGRect
    var faceplate: CGRect
    var lcd: CGRect
    var wheel: CGRect
    var finish: CGRect
    var library: CGRect

    static func measure(
        canvas: CGSize,
        safeTop: CGFloat,
        safeBottom: CGFloat,
        safeLeading: CGFloat = 0,
        safeTrailing: CGFloat = 0
    ) -> DeviceLayout {
        let landscape = canvas.width > canvas.height
        if landscape {
            return landscapeLayout(
                canvas: canvas,
                safeTop: safeTop,
                safeBottom: safeBottom,
                safeLeading: safeLeading,
                safeTrailing: safeTrailing
            )
        }
        return portraitLayout(canvas: canvas, safeTop: safeTop, safeBottom: safeBottom)
    }

    private static func portraitLayout(canvas: CGSize, safeTop: CGFloat, safeBottom: CGFloat) -> DeviceLayout {
        let margin = CGFloat(Measured.sideMargin)
        let nav = CGRect(x: 0, y: safeTop, width: canvas.width, height: CGFloat(Measured.navHeight))
        let tabs = tabFrames(nav: nav)
        var faceW = canvas.width - margin * 2
        var faceH = faceW * CGFloat(Measured.masterHeight / Measured.masterWidth)
        let faceBottom = canvas.height - safeBottom - CGFloat(Measured.shellAboveIndicator)
        var faceY = faceBottom - faceH
        let minY = nav.maxY + 12
        if faceY < minY {
            faceH = max(0, faceBottom - minY)
            faceW = faceH * CGFloat(Measured.masterWidth / Measured.masterHeight)
            faceY = minY
        }
        let face = CGRect(x: (canvas.width - faceW) / 2, y: faceY, width: faceW, height: faceH)
        let scaleX = face.width / CGFloat(Measured.masterWidth)
        let scaleY = face.height / CGFloat(Measured.masterHeight)
        let lcd = CGRect(
            x: face.minX + CGFloat(Measured.lcdX) * scaleX,
            y: face.minY + CGFloat(Measured.lcdY) * scaleY,
            width: CGFloat(Measured.lcdW) * scaleX,
            height: CGFloat(Measured.lcdH) * scaleY
        )
        let wheelSide = face.width * CGFloat(Measured.wheelW)
        let wheel = CGRect(
            x: face.minX + face.width * CGFloat(Measured.wheelX),
            y: face.minY + face.height * CGFloat(Measured.wheelY),
            width: wheelSide,
            height: wheelSide
        )
        let finish = CGRect(
            x: canvas.width - CGFloat(Measured.finishTrailing) - CGFloat(Measured.finishWidth),
            y: face.maxY,
            width: CGFloat(Measured.finishWidth),
            height: CGFloat(Measured.finishHeight)
        )
        let library = CGRect(x: 0, y: nav.maxY, width: canvas.width, height: max(0, canvas.height - safeBottom - nav.maxY))
        return DeviceLayout(
            landscape: false,
            nav: nav,
            playerTab: tabs.player,
            libraryTab: tabs.library,
            faceplate: face,
            lcd: lcd,
            wheel: wheel,
            finish: finish,
            library: library
        )
    }

    private static func landscapeLayout(
        canvas: CGSize,
        safeTop: CGFloat,
        safeBottom: CGFloat,
        safeLeading: CGFloat,
        safeTrailing: CGFloat
    ) -> DeviceLayout {
        let nav = CGRect(x: 0, y: safeTop, width: canvas.width, height: CGFloat(Measured.navHeight))
        let tabs = tabFrames(nav: nav)
        let indicatorTop = canvas.height - safeBottom
        let wheelTop = safeTop + CGFloat(Measured.landscapeWheelTop)
        let wheelBottom = indicatorTop - CGFloat(Measured.landscapeWheelGapBelow)
        let diameter = max(CGFloat(Measured.minHit), wheelBottom - wheelTop)
        let trailing = max(canvas.width * CGFloat(Measured.landscapeWheelTrailing), safeTrailing + 8)
        let wheel = CGRect(
            x: canvas.width - trailing - diameter,
            y: wheelTop,
            width: diameter,
            height: diameter
        )
        let bezelH = diameter + CGFloat(Measured.landscapeBezelExtra)
        var bezelW = bezelH * CGFloat(Measured.landscapeBezelAspect)
        let bezelX = max(CGFloat(Measured.landscapeBezelLeading), safeLeading + 8)
        let gap: CGFloat = 16
        if bezelX + bezelW > wheel.minX - gap {
            bezelW = max(0, wheel.minX - gap - bezelX)
        }
        let bezel = CGRect(
            x: bezelX,
            y: safeTop + CGFloat(Measured.landscapeBezelTop),
            width: bezelW,
            height: bezelH
        )
        let inset = CGFloat(Measured.landscapeBezelInset)
        let lcd = bezel.insetBy(dx: inset, dy: inset)
        let face = CGRect(x: 0, y: nav.maxY, width: canvas.width, height: max(0, indicatorTop - nav.maxY))
        let finish = CGRect(
            x: canvas.width - CGFloat(Measured.finishTrailing) - CGFloat(Measured.finishWidth),
            y: indicatorTop - CGFloat(Measured.finishHeight) - 8,
            width: CGFloat(Measured.finishWidth),
            height: CGFloat(Measured.finishHeight)
        )
        return DeviceLayout(
            landscape: true,
            nav: nav,
            playerTab: tabs.player,
            libraryTab: tabs.library,
            faceplate: face,
            lcd: lcd,
            wheel: wheel,
            finish: finish,
            library: face
        )
    }

    private static func tabFrames(nav: CGRect) -> (player: CGRect, library: CGRect) {
        let library = CGRect(
            x: nav.maxX - CGFloat(Measured.tabTrailing) - CGFloat(Measured.libraryTabWidth),
            y: nav.minY,
            width: CGFloat(Measured.libraryTabWidth),
            height: nav.height
        )
        let player = CGRect(
            x: library.minX - CGFloat(Measured.tabGap) - CGFloat(Measured.playerTabWidth),
            y: nav.minY,
            width: CGFloat(Measured.playerTabWidth),
            height: nav.height
        )
        return (player, library)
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
    static let board = Color(red: 0.09, green: 0.08, blue: 0.10)
    static let copper = Color(red: 0.72, green: 0.45, blue: 0.28)

    static func shell(_ finish: ShellFinish) -> Color {
        switch finish {
        case .violet: return violet
        case .smoke: return smoke
        case .glacier: return glacier
        }
    }

    static func shellFill(_ finish: ShellFinish) -> Color {
        switch finish {
        case .violet: return violet.opacity(0.16)
        case .smoke: return smoke.opacity(0.22)
        case .glacier: return glacier.opacity(0.18)
        }
    }

    static func selection(_ accent: LCDAccent) -> Color {
        switch accent {
        case .blue: return lcdSelection
        case .violet: return accentViolet
        case .green: return accentGreen
        }
    }

    static func progress(_ accent: LCDAccent) -> Color {
        switch accent {
        case .blue: return lcdProgress
        case .violet: return accentVioletLight
        case .green: return accentGreenLight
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

/// Circle with three rectangular cutouts. Geometry is the 48×48 brand master `3:30`.
struct EqualizerMark: Shape {
    func path(in rect: CGRect) -> Path {
        let sx = rect.width / 48
        let sy = rect.height / 48
        var path = Path()
        path.addEllipse(in: CGRect(x: 2.625 * sx, y: 2.625 * sy, width: 42.75 * sx, height: 42.75 * sy))
        path.addRect(CGRect(x: 13.875 * sx, y: 21.75 * sy, width: 4.5 * sx, height: 12 * sy))
        path.addRect(CGRect(x: 21.75 * sx, y: 14.25 * sy, width: 4.5 * sx, height: 19.5 * sy))
        path.addRect(CGRect(x: 29.625 * sx, y: 18 * sy, width: 4.5 * sx, height: 15.75 * sy))
        return path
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
