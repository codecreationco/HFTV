import SwiftUI
import AVFoundation

@main
struct HFTVApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var delegate

    init() {
        // Posters and backdrops come back often: keep them on disk.
        URLCache.shared = URLCache(memoryCapacity: 80 << 20, diskCapacity: 600 << 20)
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        Theme.applyAppearance()
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(\.layoutDirection, .rightToLeft)
                .environment(\.locale, Locale(identifier: "ar"))
                .preferredColorScheme(.dark)
        }
    }
}

/** The player turns the phone sideways; everything else stays upright. */
final class AppDelegate: NSObject, UIApplicationDelegate {
    static var orientations: UIInterfaceOrientationMask = .portrait

    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        AppDelegate.orientations
    }

    static func lock(_ mask: UIInterfaceOrientationMask, rotateTo: UIInterfaceOrientationMask) {
        orientations = mask
        guard let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene else { return }
        scene.windows.first?.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
        scene.requestGeometryUpdate(.iOS(interfaceOrientations: rotateTo)) { _ in }
    }
}

/** One request to play something: the item, and where to start (nil: where the user stopped). */
struct PlayRequest: Identifiable, Equatable {
    let id = UUID()
    let itemId: String
    var startTicks: Int64? = nil
}

@MainActor
final class PlayerRouter: ObservableObject {
    static let shared = PlayerRouter()
    @Published var request: PlayRequest?

    func play(_ itemId: String, from ticks: Int64? = nil) { request = PlayRequest(itemId: itemId, startTicks: ticks) }
}

/** The navigation stack of one tab. */
@MainActor
final class Nav: ObservableObject {
    @Published var path = NavigationPath()
    func push<V: Hashable>(_ v: V) { path.append(v) }
}

struct RootView: View {
    @State private var loggedIn = Emby.shared.session != nil
    @State private var opening = true

    var body: some View {
        Group {
            if loggedIn {
                MainTabs(onLogout: { Emby.shared.logout(); loggedIn = false })
            } else {
                LoginView { loggedIn = true }
            }
        }
        .background(Theme.fade.ignoresSafeArea())
        .allowsHitTesting(!opening)
        .accessibilityHidden(opening)
        .overlay { if opening { Opening(visible: $opening) } }
    }
}

struct MainTabs: View {
    var onLogout: () -> Void
    @StateObject private var router = PlayerRouter.shared
    @StateObject private var lists = UserLists.shared
    @State private var selection = 0

    var body: some View {
        TabView(selection: $selection) {
            TabStack(selection: $selection) { BrowseView(page: .home, onLogout: onLogout) }.tag(0)
            TabStack(selection: $selection) { MyListView(onLogout: onLogout) }.tag(1)
            TabStack(selection: $selection) { BrowseView(page: .movies, onLogout: onLogout) }.tag(2)
            TabStack(selection: $selection) { BrowseView(page: .series, onLogout: onLogout) }.tag(3)
            TabStack(selection: $selection) { SearchView() }.tag(4)
        }
        .tint(Theme.signal)
        .environmentObject(router)
        .environmentObject(lists)
        .task { await Catalog.shared.prepare(background: true) }
        .fullScreenCover(item: $router.request) { req in
            PlayerView(request: req)
                .environment(\.layoutDirection, .leftToRight)
        }
    }
}

/** A tab with its own navigation: titles open their details page. */
struct TabStack<Content: View>: View {
    @StateObject private var nav = Nav()
    @Binding var selection: Int
    @ViewBuilder var content: () -> Content

    var body: some View {
        NavigationStack(path: $nav.path) {
            content()
                // Inside the stack: from outside, the page does not know the bar covers its end.
                .safeAreaInset(edge: .bottom, spacing: 0) { SignalTabs(selection: $selection) }
                .solidTop()
                .navigationDestination(for: BaseItem.self) { DetailsView(item: $0) }
                .navigationDestination(for: MoreLink.self) { GridView(link: $0).solidTop() }
                .navigationDestination(for: RowLink.self) { RowGrid(link: $0).solidTop() }
        }
        .toolbar(.hidden, for: .tabBar)
        .environmentObject(nav)
    }
}

private struct SignalTabs: View {
    @Binding var selection: Int
    private let labels = ["الرئيسية", "قوائمي", "أفلام", "مسلسلات", "بحث"]
    private let symbols = ["house.fill", "bookmark.fill", "film", "tv", "magnifyingglass"]

    var body: some View {
        HStack(spacing: 0) {
            ForEach(labels.indices, id: \.self) { i in
                Button { selection = i } label: {
                    VStack(spacing: 3) {
                        Image(systemName: symbols[i]).font(.system(size: 17, weight: .medium))
                        Text(labels[i]).font(.plex(10, selection == i ? .bold : .medium)).lineLimit(1)
                    }
                    .foregroundStyle(selection == i ? Theme.signal : Theme.dim)
                    .frame(maxWidth: .infinity, minHeight: 49)
                    .contentShape(Rectangle())
                }
                .accessibilityAddTraits(selection == i ? .isSelected : [])
            }
        }
        .padding(.vertical, 5).padding(.horizontal, 9)
        .background(Theme.surface, in: Capsule())
        .overlay(Capsule().strokeBorder(Theme.bone, lineWidth: 1))
        .padding(.horizontal, 16).padding(.bottom, 4)
        .background(LinearGradient(colors: [.clear, Theme.base], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
    }
}
