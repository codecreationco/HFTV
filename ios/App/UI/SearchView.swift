import SwiftUI

/** Search by name, and custom search by kind, region, genre, year and rating. */
struct SearchView: View {
    @State private var text = ""
    @State private var results: [BaseItem] = []
    @State private var searching = false
    @State private var filter = SearchFilter()
    @State private var choosing = false
    /** Custom search: everything found, and how much of it is on screen. */
    @State private var found: [CatalogEntry] = []
    @State private var loadingMore = false
    /** What the results on screen answer: coming back from a title's page must not start over. */
    @State private var answered: Query?
    @ObservedObject private var catalog = Catalog.shared

    private static let page = 60

    private struct Query: Equatable {
        var text: String
        var filter: SearchFilter
        var ready: Bool
    }

    private var custom: Bool { filter.count > 0 }
    private var query: Query { Query(text: term, filter: filter, ready: catalog.state == .ready) }
    private var term: String { text.trimmingCharacters(in: .whitespaces) }

    var body: some View {
        ScrollView {
            bar
            if custom && catalog.state != .ready {
                preparing
            } else if results.isEmpty && !searching && answered == query && (custom || term.count >= 2) {
                Text("ما لقيت شي").font(.plex(14)).foregroundStyle(Theme.dim).padding(40)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 12)], spacing: 18) {
                ForEach(searching ? [] : results) { item in
                    PosterCard(item: item, width: 104)
                        .onAppear { if custom && item.id == results.last?.id { Task { await more() } } }
                }
            }
            .padding(16)
            if searching || loadingMore { GridSkeleton(count: loadingMore ? 3 : 12) }
        }
        .background(ScreenBackground())
        .navigationTitle("بحث")
        .searchable(text: $text, placement: .navigationBarDrawer(displayMode: .always), prompt: "فلم، مسلسل…")
        .task(id: query) { await search() }
        .sheet(isPresented: $choosing) {
            FilterSheet(filter: $filter, text: term)
                .environment(\.layoutDirection, .rightToLeft)
                .preferredColorScheme(.dark)
        }
    }

    // ---------------------------------------------------------------- the bar above the results

    private var bar: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                PillButton(title: custom ? "بحث مخصص · \(filter.count)" : "بحث مخصص", icon: "slider.horizontal.3") {
                    choosing = true
                    Task { await catalog.prepare() }
                }
                if custom {
                    Menu {
                        Picker("الترتيب", selection: $filter.order) {
                            ForEach(SearchFilter.Order.allCases) { Text($0.name).tag($0) }
                        }
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "arrow.up.arrow.down").font(.system(size: 12, weight: .semibold))
                            Text(filter.order.name).font(.plex(13, .medium))
                        }
                        .foregroundStyle(.white)
                        .padding(.horizontal, 14).padding(.vertical, 11)
                        .background(.white.opacity(0.12), in: Capsule())
                    }
                    Spacer()
                    Button("امسح") { filter = SearchFilter() }.font(.plex(13)).foregroundStyle(Theme.dim)
                }
            }
            if custom && catalog.state == .ready && !searching {
                Text("\(found.count) نتيجة").font(.plex(12)).foregroundStyle(Theme.faint)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16)
        .padding(.top, 10)
    }

    private var preparing: some View {
        VStack(spacing: 14) {
            if catalog.state == .failed {
                Text("ما قدرت أجهّز قائمة المكتبة").font(.plex(14)).foregroundStyle(Theme.dim)
                PillButton(title: "جرّب مرة ثانية", icon: "arrow.clockwise") { Task { await catalog.prepare() } }
            } else {
                GridSkeleton(count: 6)
                Text("أجهّز قائمة المكتبة والتقييمات، أول مرة تاخذ شوي").font(.plex(13)).foregroundStyle(Theme.dim)
            }
        }
        .padding(40)
    }

    // ---------------------------------------------------------------- searching

    private func search() async {
        let asked = query
        if asked == answered { searching = false; return }
        answered = nil
        let term = asked.text
        if custom {
            guard catalog.state == .ready else { results = []; found = []; searching = false; return }
            searching = true
            try? await Task.sleep(nanoseconds: 250_000_000)
            if Task.isCancelled { return }
            let hits = await Self.run(filter, text: term)
            if Task.isCancelled { return }
            let first = await Self.items(hits.prefix(Self.page))
            if Task.isCancelled { return }
            found = hits
            results = first
            searching = false
            answered = asked
            return
        }
        found = []
        guard term.count >= 2 else { results = []; searching = false; return }
        searching = true
        try? await Task.sleep(nanoseconds: 350_000_000)
        if Task.isCancelled { return }
        let hits = (try? await Emby.shared.search(term)) ?? []
        if Task.isCancelled { return }
        // Arabic, Turkish and kids libraries are searched too: here the user asked by name.
        results = Library.dedupe(hits)
        searching = false
        answered = asked
    }

    private func more() async {
        guard !loadingMore, !searching, let last = results.last,
              let at = found.firstIndex(where: { $0.id == last.id }), at + 1 < found.count else { return }
        loadingMore = true
        defer { loadingMore = false }
        let asked = filter
        let next = await Self.items(found[(at + 1)...].prefix(Self.page))
        // The search changed meanwhile: these belong to the old one.
        guard asked == filter, results.last?.id == last.id else { return }
        results += next
    }

    /** Goes through the whole library, away from the main thread. */
    @MainActor
    static func run(_ f: SearchFilter, text: String) async -> [CatalogEntry] {
        let all = Catalog.shared.entries
        let watched = Versions.shared.chosen.mapValues(\.id)
        return await Task.detached(priority: .userInitiated) { f.run(all, text: text, watched: watched) }.value
    }

    /** The full items of these entries, in the same order. */
    private static func items(_ e: ArraySlice<CatalogEntry>) async -> [BaseItem] {
        let ids = e.map(\.id)
        let got = (try? await Emby.shared.byIds(ids)) ?? []
        let byId = Dictionary(got.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        return ids.compactMap { byId[$0] }
    }
}

// ---------------------------------------------------------------- the choices

struct FilterSheet: View {
    @Binding var filter: SearchFilter
    let text: String
    @State private var count: Int?
    @ObservedObject private var catalog = Catalog.shared
    @Environment(\.dismiss) private var dismiss

    private static let thisYear = Calendar(identifier: .gregorian).component(.year, from: Date())

    private struct Span: Identifiable {
        let name: String
        let years: ClosedRange<Int>
        var id: Int { years.lowerBound }
    }

    private static let spans: [Span] = {
        var s = [Span(name: "من 2020", years: 2020...max(thisYear, 2020))]
        for d in stride(from: 2010, through: 1970, by: -10) { s.append(Span(name: "\(d) – \(d + 9)", years: d...(d + 9))) }
        s.append(Span(name: "قبل 1970", years: 1900...1969))
        return s
    }()

    private struct CountKey: Equatable {
        var filter: SearchFilter
        var ready: Bool
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("بحث مخصص").font(.plex(18, .bold)).foregroundStyle(.white)
                Spacer()
                if filter.count > 0 {
                    Button("امسح الكل") { filter = SearchFilter() }.font(.plex(13)).foregroundStyle(Theme.dim)
                }
            }
            .padding(.horizontal, 18).padding(.top, 20).padding(.bottom, 10)
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    part("النوع") {
                        ForEach(TitleKind.allCases) { k in chip(k.name, filter.kinds.contains(k)) { toggle(k, in: &filter.kinds) } }
                    }
                    part("المنطقة") {
                        ForEach(Region.allCases) { r in chip(r.name, filter.regions.contains(r)) { toggle(r, in: &filter.regions) } }
                    }
                    rating
                    part("التصنيف") {
                        ForEach(Genres.all.indices, id: \.self) { n in
                            let bit = UInt32(1) << UInt32(n)
                            chip(Genres.all[n].name, filter.genres & bit != 0) { filter.genres ^= bit }
                        }
                    }
                    years
                }
                .padding(.horizontal, 18).padding(.vertical, 10)
            }
            if count == nil && catalog.state != .failed {
                Skeleton().frame(width: 118, height: 8).breathing()
            }
            PillButton(title: count.map { "اعرض \($0) نتيجة" } ?? "اعرض النتائج", primary: true) { dismiss() }
                .padding(.horizontal, 18).padding(.vertical, 12)
        }
        .background(Theme.surface.ignoresSafeArea())
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .task(id: CountKey(filter: filter, ready: catalog.state == .ready)) {
            guard catalog.state == .ready else { count = nil; return }
            try? await Task.sleep(nanoseconds: 150_000_000)
            if Task.isCancelled { return }
            let n = await SearchView.run(filter, text: text).count
            if !Task.isCancelled { count = n }
        }
    }

    private var rating: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("التقييم").font(.plex(15, .medium)).foregroundStyle(.white)
                Spacer()
                Text(filter.ranged ? String(format: "\u{2066}%g – %g\u{2069}", filter.low, filter.high) : "الكل")
                    .font(.plex(14, .medium)).foregroundStyle(filter.ranged ? Theme.ivory : Theme.dim)
            }
            RangeSlider(low: $filter.low, high: $filter.high)
            if filter.ranged {
                Toggle("أظهر بعد الي بدون تقييم كافي", isOn: $filter.unrated)
                    .font(.plex(13)).foregroundStyle(Theme.dim).tint(Theme.ivory.opacity(0.7))
            }
        }
    }

    private var years: some View {
        VStack(alignment: .leading, spacing: 12) {
            part("السنة") {
                ForEach(Self.spans) { s in
                    let all = Set(s.years)
                    chip(s.name, all.isSubset(of: filter.years)) {
                        if all.isSubset(of: filter.years) { filter.years.subtract(all) } else { filter.years.formUnion(all) }
                    }
                }
            }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 8) {
                    ForEach(Array(stride(from: Self.thisYear, through: 1950, by: -1)), id: \.self) { y in
                        chip(String(y), filter.years.contains(y)) { toggle(y, in: &filter.years) }
                    }
                }
            }
            .frame(height: 38)
        }
    }

    private func toggle<T: Hashable>(_ v: T, in set: inout Set<T>) {
        if set.remove(v) == nil { set.insert(v) }
    }

    private func part<C: View>(_ title: String, @ViewBuilder chips: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.plex(15, .medium)).foregroundStyle(.white)
            FlowLayout(spacing: 8) { chips() }
        }
    }

    private func chip(_ name: String, _ on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(name).font(.plex(13, .medium)).lineLimit(1)
                .foregroundStyle(on ? Theme.onInk : .white)
                .padding(.horizontal, 14).frame(height: 36)
                .background(on ? Theme.ivory : Color.white.opacity(0.1), in: Capsule())
        }
        .buttonStyle(.plain)
    }
}

/** Two handles on one line, half a point at a time; low numbers on the left. */
struct RangeSlider: View {
    @Binding var low: Double
    @Binding var high: Double

    private let knob: CGFloat = 26

    var body: some View {
        GeometryReader { g in
            let w = max(g.size.width - knob, 1)
            let a = w * low / 10, b = w * high / 10
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.2)).frame(height: 4).padding(.horizontal, knob / 2)
                Capsule().fill(Theme.ivory).frame(width: max(b - a, 0), height: 4).offset(x: a + knob / 2)
                handle(at: a) { x in low = min(value(x, w), high - 0.5) }
                handle(at: b) { x in high = max(value(x, w), low + 0.5) }
            }
            .frame(height: g.size.height)
            .coordinateSpace(name: "range")
        }
        .frame(height: 34)
        .environment(\.layoutDirection, .leftToRight)
    }

    private func value(_ x: CGFloat, _ w: CGFloat) -> Double {
        let v = Double((x - knob / 2) / w) * 10
        return (min(max(v, 0), 10) * 2).rounded() / 2
    }

    private func handle(at x: CGFloat, move: @escaping (CGFloat) -> Void) -> some View {
        Circle().fill(.white).frame(width: knob, height: knob)
            .shadow(color: .black.opacity(0.4), radius: 3)
            .contentShape(Circle().inset(by: -10))
            .offset(x: x)
            .gesture(DragGesture(minimumDistance: 0, coordinateSpace: .named("range")).onChanged { move($0.location.x) })
    }
}

/** Chips one after another, on as many lines as they need. SwiftUI mirrors it for Arabic. */
struct FlowLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        let p = place(subviews, width)
        return CGSize(width: width.isFinite ? width : p.width, height: p.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for (s, at) in zip(subviews, place(subviews, bounds.width).points) {
            s.place(at: CGPoint(x: bounds.minX + at.x, y: bounds.minY + at.y), proposal: .unspecified)
        }
    }

    private func place(_ subviews: Subviews, _ width: CGFloat) -> (points: [CGPoint], width: CGFloat, height: CGFloat) {
        var points: [CGPoint] = []
        var x: CGFloat = 0, y: CGFloat = 0, line: CGFloat = 0, widest: CGFloat = 0
        for s in subviews {
            let size = s.sizeThatFits(.unspecified)
            if x > 0 && x + size.width > width { x = 0; y += line + spacing; line = 0 }
            points.append(CGPoint(x: x, y: y))
            x += size.width + spacing
            line = max(line, size.height)
            widest = max(widest, x - spacing)
        }
        return (points, widest, y + line)
    }
}
