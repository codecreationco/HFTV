import SwiftUI
import UIKit

enum Theme {
    static let base = Color(red: 0x0D / 255, green: 0x0E / 255, blue: 0x11 / 255)
    static let card = Color(red: 0x1C / 255, green: 0x1D / 255, blue: 0x22 / 255)
    static let surface = Color(red: 0x1A / 255, green: 0x1B / 255, blue: 0x20 / 255)
    static let ink = Color(red: 0xF4 / 255, green: 0xF1 / 255, blue: 0xEC / 255)
    static let ivory = Color(red: 0xE9 / 255, green: 0xE3 / 255, blue: 0xD8 / 255)
    static let onInk = Color(red: 0x15 / 255, green: 0x16 / 255, blue: 0x1A / 255)
    static let dim = Color.white.opacity(0.6)
    static let faint = Color.white.opacity(0.38)
    static let error = Color(red: 1, green: 0xB4 / 255, blue: 0xAB / 255)

    static func applyAppearance() {
        let nav = UINavigationBarAppearance()
        nav.configureWithTransparentBackground()
        nav.titleTextAttributes = [.font: UIFont(name: "IBMPlexSansArabic-Medium", size: 17) ?? .systemFont(ofSize: 17), .foregroundColor: UIColor.white]
        nav.largeTitleTextAttributes = [.font: UIFont(name: "IBMPlexSansArabic-Bold", size: 30) ?? .boldSystemFont(ofSize: 30), .foregroundColor: UIColor.white]
        UINavigationBar.appearance().standardAppearance = nav
        UINavigationBar.appearance().scrollEdgeAppearance = nav
        let scrolled = UINavigationBarAppearance()
        scrolled.configureWithDefaultBackground()
        scrolled.titleTextAttributes = nav.titleTextAttributes
        UINavigationBar.appearance().compactAppearance = scrolled

        let tab = UITabBarAppearance()
        tab.configureWithDefaultBackground()
        let item = UITabBarItemAppearance()
        let f = UIFont(name: "IBMPlexSansArabic-Medium", size: 10) ?? .systemFont(ofSize: 10)
        item.normal.titleTextAttributes = [.font: f]
        item.selected.titleTextAttributes = [.font: f]
        tab.stackedLayoutAppearance = item
        UITabBar.appearance().standardAppearance = tab
        UITabBar.appearance().scrollEdgeAppearance = tab
    }
}

extension Font {
    /** IBM Plex Sans Arabic, bundled with the app. */
    static func plex(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        let name: String
        switch weight {
        case .bold, .heavy, .black, .semibold: name = "IBMPlexSansArabic-Bold"
        case .medium: name = "IBMPlexSansArabic-Medium"
        case .light, .thin, .ultraLight: name = "IBMPlexSansArabic-Light"
        default: name = "IBMPlexSansArabic-Regular"
        }
        return .custom(name, size: size)
    }
}

/** Year · rating · length, as one short line. */
func metaLine(_ i: BaseItem) -> String {
    var parts: [String] = []
    if let y = i.productionYear { parts.append("\(y)") }
    if let r = i.communityRating, r > 0 { parts.append(String(format: "★ %.1f", r)) }
    if i.isSeries, let n = i.childCount, n > 0 { parts.append(n == 1 ? "موسم" : (n == 2 ? "موسمين" : "\(n) مواسم")) }
    if !i.isSeries, let t = i.runTimeTicks, t > 0 {
        let m = Int(Double(t) / ticksPerSecond / 60)
        parts.append(m >= 60 ? "\(m / 60)س \(m % 60)د" : "\(m)د")
    }
    if let o = i.officialRating, !o.isEmpty { parts.append(o) }
    return parts.joined(separator: "  ·  ")
}
