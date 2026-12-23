import SwiftUI

/** The rows of one page, kept while the app runs; each row loads when it first comes into view. */
@MainActor
final class BrowseModel: ObservableObject {
    let page: Page
    @Published var specs: [ShelfSpec] = []
    @Published var rows: [String: [BaseItem]] = [:]
    @Published var titles: [String: String] = [:]
    @Published var resume: [BaseItem] = []
    @Published var specsReady = false
    @Published var resumeReady = false
    @Published var generation = 0
    private var complete: [String: [BaseItem]] = [:]
    private var started = Set<String>()
    private var prepared = false
    private var preparing: Task<Void, Never>?
    /** Rows given up on after a few tries; they get another chance when the page shows again. */
    @Published private(set) var failed = Set<String>()

    init(page: Page) { self.page = page }

    /** In a task of its own: leaving the page does not cut it short. */
    func prepare(force: Bool = false) async {
        if let t = preparing { await t.value; if !force { return } }
        if prepared && !force {
            if page == .home { await loadResume() }
            return
        }
        let t = Task { await self.build(force: force) }
        preparing = t
        await t.value
        preparing = nil
    }

    private func build(force: Bool) async {
        async let continuing: Void = refreshIfHome()
        await UserLists.shared.load(force: force)
        prepared = UserLists.shared.loaded
        if force {
            generation += 1
            rows = [:]; complete = [:]; titles = [:]; started = []; failed = []
        }
        specs = Shelves.shared.specs(page)
        specsReady = true
        await continuing
    }

    private func refreshIfHome() async {
        if page == .home { await loadResume() }
    }

    func link(_ spec: ShelfSpec, title: String) -> RowLink? {
        guard spec.more == nil, let all = complete[spec.key], !all.isEmpty else { return nil }
        return RowLink(title: title, items: all)
    }

    func shufflePicks() {
        if let all = complete["h:picks"] { rows["h:picks"] = mixRow(all.shuffled()) }
    }

    func loadResume() async {
        async let r = try? Emby.shared.resume()
        async let n = try? Emby.shared.nextUp(limit: 20)
        await Versions.shared.sync()
        // Titles stopped early, which the server forgot: the app kept where.
        await UserLists.shared.load()
        let early = ((try? await Emby.shared.resumeByIds(Stops.shared.stopped())) ?? [])
            .filter { ($0.userData?.playbackPositionTicks ?? 0) == 0 && !$0.played }
        // Progress Emby copied over from the other language copy of a title is not the user's.
        let downloaded = await r
        let following = await n
        guard !Task.isCancelled else { return }
        if downloaded == nil && following == nil && early.isEmpty { resumeReady = true; return }
        let started = downloaded ?? []
        let next = following ?? []
        var seen = Set<String>()
        let mine = await Versions.shared.filterMine(Library.dedupe(early + started + next))
        // Latest stopped first; titles the app never saw stopped keep the server's order, after them.
        let stops = Stops.shared
        let ordered = mine.enumerated().map { (i: $0.offset, item: $0.element, last: stops.last($0.element)) }
            .sorted { $0.last != $1.last ? $0.last > $1.last : $0.i < $1.i }
            .map(\.item)
        resume = ordered.filter { seen.insert($0.seriesId ?? $0.id).inserted }
        resumeReady = true
    }

    func load(_ spec: ShelfSpec) async {
        guard !started.contains(spec.key) else { return }
        started.insert(spec.key)
        // In a task of its own: scrolling past a row or opening a title would cancel it and leave it empty.
        let revision = generation
        Task {
            for wait in [0, 5, 20] {
                if wait > 0 { try? await Task.sleep(nanoseconds: UInt64(wait) * 1_000_000_000) }
                guard generation == revision else { return }
                guard let ranked = await spec.fill() else { continue }
                guard generation == revision else { return }
                complete[spec.key] = ranked
                rows[spec.key] = spec.ordered ? ranked : mixRow(ranked)
                if let t = Shelves.shared.titles[spec.key] { titles[spec.key] = t }
                return
            }
            guard generation == revision else { return }
            failed.insert(spec.key)
            rows[spec.key] = []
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

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 24) {
                if page == .home {
                    ContinueShelf(items: model.resume.filter { !lists.isHidden($0) && !lists.isDismissed($0) },
                                  loading: !model.resumeReady || !model.specsReady)
                }
                BrowseRows(model: model)
            }
            .padding(.vertical, 12)
        }
        .background(ScreenBackground())
        .navigationTitle(page == .movies ? "أفلام" : page == .series ? "مسلسلات" : "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) { Wordmark().frame(width: 96) }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    if let s = Emby.shared.session { Text(s.userName) }
                    Button(role: .destructive, action: onLogout) { Label("تسجيل خروج", systemImage: "rectangle.portrait.and.arrow.right") }
                } label: { Image(systemName: "person.crop.circle").foregroundStyle(Theme.ink) }
            }
        }
        .refreshable { await model.prepare(force: true) }
        .task {
            await model.retryFailed()
            await model.prepare()
        }
    }
}

private struct ContinueShelf: View {
    let items: [BaseItem]
    let loading: Bool
    @State private var current: String?
    private var width: CGFloat { min(UIScreen.main.bounds.width - 58, 350) }

    @ViewBuilder var body: some View {
        if loading || !items.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("أكمل المشاهدة").font(.plex(17, .bold))
                    Spacer()
                    if !loading && items.count > 1 {
                        let index = items.firstIndex { $0.id == current } ?? 0
                        HStack(spacing: 12) {
                            Button { move(index - 1) } label: { Image(systemName: "chevron.left").frame(width: 32, height: 38) }
                                .accessibilityLabel("السابق في الصف")
                            Text(String(format: "%02d  /  %02d", index + 1, items.count)).font(.system(size: 11, design: .monospaced))
                            Button { move(index + 1) } label: { Image(systemName: "chevron.right").frame(width: 32, height: 38) }
                                .accessibilityLabel("التالي في الصف")
                        }.environment(\.layoutDirection, .leftToRight).foregroundStyle(Theme.dim)
                    }
                }.frame(height: 38).padding(.horizontal, 16)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(spacing: 12) {
                        if loading {
                            ForEach(0..<2, id: \.self) { _ in TicketSkeleton(width: width).breathing() }
                        } else {
                            ForEach(items) { item in ThumbCard(item: item, width: width).id(item.id) }
                        }
                    }
                    .scrollTargetLayout()
                }
                .contentMargins(.horizontal, 16, for: .scrollContent)
                .scrollTargetBehavior(.viewAligned)
                .scrollPosition(id: $current, anchor: .leading)
            }
        }
    }

    private func move(_ index: Int) {
        guard !items.isEmpty else { return }
        withAnimation(.easeOut(duration: 0.2)) { current = items[(index + items.count) % items.count].id }
    }
}

struct BrowseRows: View {
    @ObservedObject var model: BrowseModel
    var body: some View {
        if !model.specsReady {
            ForEach(0..<2, id: \.self) { n in
                VStack(alignment: .leading, spacing: 10) {
                    Skeleton().frame(width: 132, height: 20).padding(.horizontal, 16)
                    RowSkeleton(ranked: n == 0 && model.page == .home)
                }
            }
        } else {
            ForEach(model.specs) { spec in
                ShelfRow(spec: spec, model: model)
            }
        }
    }
}

struct ShelfRow: View {
    let spec: ShelfSpec
    @ObservedObject var model: BrowseModel
    @EnvironmentObject var lists: UserLists

    var body: some View {
        let items = model.rows[spec.key]?.filter { !lists.isHidden($0) }
        let ranked = spec.key == "h:trend"
        let title = model.titles[spec.key] ?? spec.title
        Group {
            if let items, items.isEmpty {
                if model.failed.contains(spec.key) {
                    Button("تعذّر تحميل \(title) · جرّب مرة ثانية") { Task { await model.retryFailed() } }
                        .font(.plex(14)).padding(.horizontal, 16)
                }
            } else {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        RowHeader(title: title, more: spec.more, row: model.link(spec, title: title))
                        if spec.key == "h:picks", items != nil {
                            Button("بدّلها") { model.shufflePicks() }.font(.plex(13)).padding(.trailing, 16)
                        }
                    }
                    if let items {
                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(alignment: .top, spacing: 12) {
                                ForEach(Array(items.prefix(40).enumerated()), id: \.element.id) { index, item in
                                    if ranked {
                                        RankedCard(item: item, rank: index + 1)
                                    } else {
                                        PosterCard(item: item, badge: badge(item, index))
                                    }
                                }
                            }.padding(.horizontal, 16)
                        }
                    } else { RowSkeleton(ranked: ranked) }
                }
            }
        }
        .task(id: model.generation) { await model.load(spec) }
    }

    private func badge(_ item: BaseItem, _ index: Int) -> String? {
        if spec.key == "h:marvel" {
            let watched = item.played || Shelves.shared.reasons[item.id]?.contains("✓ شفته") == true
            return "\(index + 1)" + (watched ? "  ✓ شفته" : "")
        }
        if spec.key.contains(":recent:"), let n = Catalog.shared.entry(item.id)?.votes {
            return "\(votesLabel(n)) votes"
        }
        return nil
    }
}

/// Keeps the full ranked result separate from the mixed sample shown in a row.
struct RowLink: Hashable {
    let title: String
    let items: [BaseItem]
    private let id = UUID()
    init(title: String, items: [BaseItem]) { self.title = title; self.items = items }
    static func == (lhs: Self, rhs: Self) -> Bool { lhs.id == rhs.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

struct RowGrid: View {
    let link: RowLink
    @EnvironmentObject var lists: UserLists
    var body: some View {
        ScrollView {
            if link.items.allSatisfy({ lists.isHidden($0) }) {
                Text("ما فيه عناوين هني").font(.plex(14)).foregroundStyle(Theme.dim).padding(32)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 12)], spacing: 18) {
                ForEach(link.items.filter { !lists.isHidden($0) }) { PosterCard(item: $0, width: 104) }
            }.padding(16)
        }
        .background(ScreenBackground())
        .navigationTitle(link.title)
    }
}


/** Page through the genre as the grid advances. The bottom skeleton triggers the next page. */
struct GridView: View {
    let link: MoreLink
    @EnvironmentObject var lists: UserLists
    @State private var items: [BaseItem] = []
    @State private var libraries: [String]?
    @State private var start = 0
    @State private var done = false
    @State private var failed = false
    @State private var pages = Set<String>()
    private static let pageSize = 120

    var body: some View {
        ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 12)], spacing: 18) {
                ForEach(items.filter { !lists.isHidden($0) }) { PosterCard(item: $0, width: 104) }
                if !done && !failed {
                    ForEach(0..<(items.isEmpty ? 12 : 3), id: \.self) { n in
                        PosterSkeleton(width: 104).breathing()
                            .task(id: start) { if n == 0 { await loadPage() } }
                    }
                }
            }.padding(16)
            if failed {
                Button("تعذّر التحميل · جرّب مرة ثانية") { failed = false }.font(.plex(14)).padding(24)
            } else if done && items.allSatisfy({ lists.isHidden($0) }) {
                Text("ما فيه عناوين هني").font(.plex(14)).foregroundStyle(Theme.dim).padding(32)
            }
        }
        .background(ScreenBackground())
        .navigationTitle(link.title)
    }

    private func loadPage() async {
        do {
            var batch: [BaseItem] = []
            var reading = libraries
            if reading == nil, link.asian {
                let asian = await Shelves.shared.asianLibraries()
                if asian.isEmpty { throw URLError(.cannotLoadFromNetwork) }
                batch = try await Shelves.shared.asianElsewhere()
                reading = asian
            } else if reading == nil {
                let views = try await Emby.shared.views()
                let names = link.type == "Movie" ? ["Movies", "Movies - 4K"] : ["TV", "TV - 4K"]
                reading = views.filter { v in names.contains { $0.caseInsensitiveCompare(v.title) == .orderedSame } }.map(\.id)
            }
            var nextLibraries: [String] = []
            var seen = pages
            for lib in reading ?? [] {
                var query: [String: Any?] = [
                    "ParentId": lib, "IncludeItemTypes": link.type, "SortBy": "CommunityRating,SortName", "SortOrder": "Descending",
                    "StartIndex": start, "Limit": Self.pageSize,
                ]
                if !link.asian {
                    query["Genres"] = link.genres
                    query["MinCommunityRating"] = 6.5
                    query["MinPremiereDate"] = "1990-01-01"
                }
                let page = try await Emby.shared.shelfItems(query)
                guard let first = page.first, seen.insert(first.id).inserted else { continue }
                batch += page
                if page.count == Self.pageSize { nextLibraries.append(lib) }
            }
            // Asian series have their own list, with every one of them in it.
            if !link.asian { batch = await Shelves.shared.withoutAsian(batch) }
            let everything = link.asian
            let merged = await Task.detached(priority: .userInitiated) { [batch, previous = items] in
                let ranked = batch.filter { everything || (Quality.passes($0) && Quality.isLatin($0) && !Quality.isKids($0)) }
                    .sorted { Quality.score($0) > Quality.score($1) }
                return Library.dedupe(previous + ranked)
            }.value
            try Task.checkCancellation()
            items = merged
            pages = seen
            libraries = nextLibraries
            done = nextLibraries.isEmpty
            start += Self.pageSize
        } catch {
            if !Task.isCancelled { failed = true }
        }
    }
}
