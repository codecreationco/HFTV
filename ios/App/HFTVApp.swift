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

    var body: some View {
        Group {
            if loggedIn {
                MainTabs(onLogout: { Emby.shared.logout(); loggedIn = false })
            } else {
                LoginView { loggedIn = true }
            }
        }
        .background(Theme.base.ignoresSafeArea())
    }
}

struct MainTabs: View {
    var onLogout: () -> Void
    @StateObject private var router = PlayerRouter.shared
    @StateObject private var lists = UserLists.shared

    var body: some View {
        TabView {
            TabStack { BrowseView(page: .home, onLogout: onLogout) }
                .tabItem { Label("الرئيسية", systemImage: "house.fill") }
            TabStack { BrowseView(page: .series, onLogout: onLogout) }
                .tabItem { Label("مسلسلات", systemImage: "tv") }
            TabStack { BrowseView(page: .movies, onLogout: onLogout) }
                .tabItem { Label("أفلام", systemImage: "film") }
            TabStack { SearchView() }
                .tabItem { Label("بحث", systemImage: "magnifyingglass") }
            TabStack { MyListView(onLogout: onLogout) }
                .tabItem { Label("قائمتي", systemImage: "bookmark.fill") }
        }
        .tint(Theme.ivory)
        .environmentObject(router)
        .environmentObject(lists)
        .task {
            await lists.load()
            // After the first screen has what it needs.
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            await Catalog.shared.prepare()
        }
        .fullScreenCover(item: $router.request) { req in
            PlayerView(request: req)
                .environment(\.layoutDirection, .leftToRight)
        }
    }
}

/** A tab with its own navigation: titles open their details page. */
struct TabStack<Content: View>: View {
    @StateObject private var nav = Nav()
    @ViewBuilder var content: () -> Content

    var body: some View {
        NavigationStack(path: $nav.path) {
            content()
                .navigationDestination(for: BaseItem.self) { DetailsView(item: $0) }
                .navigationDestination(for: MoreLink.self) { GridView(link: $0) }
        }
        .environmentObject(nav)
    }
}
