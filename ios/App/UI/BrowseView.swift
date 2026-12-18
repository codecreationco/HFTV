import SwiftUI

/** The rows of one page, kept while the app runs; each row loads when it first comes into view. */
@MainActor
final class BrowseModel: ObservableObject {
    let page: Page
    @Published var specs: [ShelfSpec] = []
    @Published var rows: [String: [BaseItem]] = [:]
    @Published var titles: [String: String] = [:]
    @Published var resume: [BaseItem] = []
    private var started = Set<String>()
    private var prepared = false
    private var preparing: Task<Void, Never>?
    /** Rows given up on after a few tries; they get another chance when the page shows again. */
    private var failed = Set<String>()

    init(page: Page) { self.page = page }

    /** In a task of its own: leaving the page does not cut it short. */
    func prepare(force: Bool = false) async {
        if let t = preparing { await t.value }
        if prepared && !force { return }
        let t = Task { await self.build(force: force) }
        preparing = t
        await t.value
        preparing = nil
    }

    private func build(force: Bool) async {
        await UserLists.shared.load(force: force)
        // Without the user's record the personal rows are missing: build again next time the page shows.
        prepared = UserLists.shared.loaded
        if force { rows = [:]; titles = [:]; started = []; failed = [] }
        specs = Shelves.shared.specs(page)
        if page == .home { await loadResume() }
    }

    func loadResume() async {
        async let r = try? Emby.shared.resume()
        async let n = try? Emby.shared.nextUp(limit: 20)
        await Versions.shared.sync()
        // Progress Emby copied over from the other language copy of a title is not the user's.
        let started = await r ?? []
        let next = await n ?? []
        let series = Set(started.compactMap(\.seriesId))
        resume = Library.dedupe(await Versions.shared.filterMine(started + next.filter { !series.contains($0.seriesId ?? "") }))
    }

    func load(_ spec: ShelfSpec) async {
        guard !started.contains(spec.key) else { return }
        started.insert(spec.key)
        // In a task of its own: scrolling past a row or opening a title would cancel it and leave it empty.
        Task {
            for wait in [0, 5, 20] {
                if wait > 0 { try? await Task.sleep(nanoseconds: UInt64(wait) * 1_000_000_000) }
                guard let ranked = await spec.fill() else { continue }
                rows[spec.key] = spec.ordered ? ranked : mixRow(ranked)
                if let t = Shelves.shared.titles[spec.key] { titles[spec.key] = t }
                return
            }
            rows[spec.key] = []
            failed.insert(spec.key)
        }
    }

    func retryFailed() async {
        let again = specs.filter { failed.contains($0.key) }
        failed = []
        for s in again {
            rows[s.key] = nil
            started.remove(s.key)
            await load(s)
        }
    }
}

struct BrowseView: View {
    let page: Page
    var onLogout: () -> Void
    @StateObject private var model: BrowseModel
    @EnvironmentObject var lists: UserLists

    init(page: Page, onLogout: @escaping () -> Void) {
        self.page = page
        self.onLogout = onLogout
        _model = StateObject(wrappedValue: BrowseModel(page: page))
    }

    private var title: String {
        switch page {
        case .home: return "HFTV"
        case .movies: return "أفلام"
        case .series: return "مسلسلات"
        }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 26) {
                let resume = model.resume.filter { !lists.isHidden($0) && !lists.isDismissed($0) }
                if page == .home && !resume.isEmpty {
                    VStack(alignment: .leading, spacing: 10) {
                        RowHeader(title: "أكمل المشاهدة")
                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(spacing: 12) {
                                ForEach(resume) { ThumbCard(item: $0) }
                            }
                            .padding(.horizontal, 16)
                        }
                    }
                }
                ForEach(model.specs) { spec in
                    ShelfRow(spec: spec, model: model)
                }
            }
            .padding(.vertical, 12)
        }
        .background(Theme.base)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(page == .home ? .inline : .large)
        .refreshable { await model.prepare(force: true) }
        .task { await model.prepare() }
        .onAppear {
            Task { await model.retryFailed() }
            if page == .home { Task { await model.loadResume() } }
        }
    }
}

struct ShelfRow: View {
    let spec: ShelfSpec
    @ObservedObject var model: BrowseModel
    @EnvironmentObject var lists: UserLists

    var body: some View {
        // Titles the user hid stay out of every row; only search finds them.
        let items = model.rows[spec.key]?.filter { !lists.isHidden($0) }
        Group {
            if let items, items.isEmpty {
                EmptyView()
            } else {
                VStack(alignment: .leading, spacing: 10) {
                    RowHeader(title: model.titles[spec.key] ?? spec.title, more: spec.more)
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: 12) {
                            if let items {
                                ForEach(items.prefix(40)) { item in
                                    PosterCard(item: item, badge: spec.key == "h:news" ? Shelves.shared.reasons[item.id] : nil)
                                }
                            } else {
                                ForEach(0..<5, id: \.self) { _ in
                                    RoundedRectangle(cornerRadius: 10).fill(Theme.card).frame(width: 118, height: 177)
                                }
                            }
                        }
                        .padding(.horizontal, 16)
                    }
                    if let items, let first = items.first, spec.key == "h:marvel" || spec.key == "h:news" {
                        // What the top of a list to follow is about.
                        if let why = Shelves.shared.reasons[first.id], spec.key == "h:marvel" {
                            Text("التالي: \(first.title)  ·  \(why)").font(.plex(11)).foregroundStyle(Theme.faint).padding(.horizontal, 16)
                        }
                    }
                }
            }
        }
        .task { await model.load(spec) }
    }
}

/** "عرض الكل": every title of a genre, best first. */
struct GridView: View {
    let link: MoreLink
    @State private var items: [BaseItem]?
    @EnvironmentObject var lists: UserLists

    var body: some View {
        ScrollView {
            if let items {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 12)], spacing: 18) {
                    ForEach(items.filter { !lists.isHidden($0) }) { PosterCard(item: $0, width: 104) }
                }
                .padding(16)
            } else {
                ProgressView().padding(40)
            }
        }
        .background(Theme.base)
        .navigationTitle(link.title)
        .task {
            if items != nil { return }
            let views = (try? await Emby.shared.views()) ?? []
            let names = link.type == "Movie" ? ["Movies", "Movies - 4K"] : ["TV", "TV - 4K"]
            let libs = views.filter { v in names.contains { $0.caseInsensitiveCompare(v.title) == .orderedSame } }.map(\.id)
            var all: [BaseItem] = []
            for lib in libs {
                all += (try? await Emby.shared.shelfItems([
                    "ParentId": lib, "IncludeItemTypes": link.type, "Genres": link.genres, "MinCommunityRating": 6.5,
                    "MinPremiereDate": "1990-01-01", "SortBy": "CommunityRating", "SortOrder": "Descending", "Limit": 600,
                ])) ?? []
            }
            items = Library.dedupe(all).filter { Quality.passes($0) && Quality.isLatin($0) && !Quality.isKids($0) }
                .sorted { Quality.score($0) > Quality.score($1) }
        }
    }
}
