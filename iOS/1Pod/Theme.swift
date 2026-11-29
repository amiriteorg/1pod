import SwiftUI
import OnePodCore

enum Theme {
    static let paper = Color(red: 0.9372549057006836, green: 0.9333333373069763, blue: 0.9176470637321472)
    static let ink = Color(red: 0.14509804546833038, green: 0.13725490868091583, blue: 0.16470588743686676)
    static let lcdSurface = Color(red: 0.9137254953384399, green: 0.929411768913269, blue: 0.8823529481887817)
    static let lcdInk = Color(red: 0.14509804546833038, green: 0.19607843458652496, blue: 0.1725490242242813)
    static let lcdSecondary = Color(red: 0.29019609093666077, green: 0.35686275362968445, blue: 0.3137255012989044)
    static let lcdTitle = Color(red: 0.7960784435272217, green: 0.8352941274642944, blue: 0.8392156958580017)
    static let lcdSelection = Color(red: 0.21568627655506134, green: 0.49803921580314636, blue: 0.6980392336845398)
    static let legend = Color(red: 0.9607843160629272, green: 0.9529411792755127, blue: 0.9411764740943909)
    static let violet = Color(red: 0.6784313917160034, green: 0.529411792755127, blue: 0.7921568751335144)
    static let smoke = Color(red: 0.5372549295425415, green: 0.5411764979362488, blue: 0.5490196347236633)
    static let glacier = Color(red: 146.0 / 255, green: 187.0 / 255, blue: 170.0 / 255)
    static let gold = Color(red: 0.78, green: 0.63, blue: 0.36)

    static func shell(_ finish: ShellFinish) -> Color {
        switch finish {
        case .violet: return violet
        case .smoke: return smoke
        case .glacier: return glacier
        }
    }
}

func clock(_ seconds: TimeInterval) -> String {
    let whole = Int(max(0, seconds.isFinite ? seconds.rounded(.down) : 0))
    return "\(whole / 60):" + String(format: "%02d", whole % 60)
}
