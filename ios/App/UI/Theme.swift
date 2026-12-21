import SwiftUI
import UIKit

enum Theme {
    static let base = Color(red: 9/255, green: 13/255, blue: 21/255)
    static let signal = Color(red: 89/255, green: 169/255, blue: 1)
    static let navy = Color(red: 27/255, green: 51/255, blue: 81/255)
    static let deep = Color(red: 14/255, green: 32/255, blue: 54/255)
    static let card = Color(red: 24/255, green: 35/255, blue: 49/255)
    static let surface = Color(red: 16/255, green: 25/255, blue: 37/255)
    static let bone = Color(red: 34/255, green: 55/255, blue: 82/255)
    static let ink = Color(red: 245/255, green: 247/255, blue: 253/255)
    static let ivory = Color(red: 232/255, green: 241/255, blue: 1)
    static let onInk = base
    static let dim = Color.white.opacity(0.74)
    static let faint = Color.white.opacity(0.58)
    static let fade = LinearGradient(stops: [.init(color: navy, location: 0),
        .init(color: deep, location: 0.16), .init(color: base, location: 0.66)], startPoint: .topTrailing, endPoint: .bottom)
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
@MainActor
func metaLine(_ i: BaseItem) -> String {
    var parts: [String] = []
    if let y = i.productionYear { parts.append("\(y)") }
    if let r = shownRating(i) { parts.append(r) }
    if i.isSeries, let n = i.childCount, n > 0 { parts.append(n == 1 ? "موسم" : (n == 2 ? "موسمين" : "\(n) مواسم")) }
    if !i.isSeries, let t = i.runTimeTicks, t > 0 {
        let m = Int(Double(t) / ticksPerSecond / 60)
        parts.append(m >= 60 ? "\(m / 60)س \(m % 60)د" : "\(m)د")
    }
    if let o = i.officialRating, !o.isEmpty { parts.append(o) }
    return parts.joined(separator: "  ·  ")
}
