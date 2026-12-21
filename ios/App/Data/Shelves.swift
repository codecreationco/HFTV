import Foundation

enum Page: String { case home, lists, movies, series }

/** Where a row's "عرض الكل" goes: the full grid of that genre. */
struct MoreLink: Hashable {
    var title: String
    var type: String
    var genres: String
    /** Every Asian series, instead of a genre. */
    var asian = false
}

/** Notes whether a request failed while a row was loading, so an empty row is not mistaken for "nothing to show". */
final class LoadTrace: @unchecked Sendable {
    @TaskLocal static var current: LoadTrace?
    private let lock = NSLock()
    private var _failed = false
    var failed: Bool { lock.lock(); defer { lock.unlock() }; return _failed }
    func fail() { lock.lock(); _failed = true; lock.unlock() }
}

/** One row of a page: its title, and how to fill it (ranked, best first). */
struct ShelfSpec: Identifiable {
    let key: String
    var title: String
    var more: MoreLink? = nil
    /** Kept in its own order (newest, a list to follow); every other row is mixed on each visit. */
    var ordered = false
    let load: () async -> [BaseItem]
    var id: String { key }

    /** The row's titles, or nil when it came out empty because the server did not answer: worth another try. */
    func fill() async -> [BaseItem]? {
        let trace = LoadTrace()
        let list = await LoadTrace.$current.withValue(trace) { await load() }
        return list.isEmpty && trace.failed ? nil : list
    }
}

/** A different row on each visit: drawn from the best of the ranked list, the higher ones more likely. */
func mixRow(_ ranked: [BaseItem], show: Int = 60, pool: Int = 120) -> [BaseItem] {
    Array(ranked.prefix(pool).enumerated()
        .map { (i, item) in (pow(Double.random(in: 0..<1), 1 + Double(i) / 15), item) }
        .sorted { $0.0 > $1.0 }
        .prefix(show)
        .map(\.1))
}

/** A dictionary several tasks may write at once. */
final class Locked<V>: @unchecked Sendable {
    private var map: [String: V] = [:]
    private let lock = NSLock()
    subscript(_ k: String) -> V? {
        get { lock.lock(); defer { lock.unlock() }; return map[k] }
        set { lock.lock(); map[k] = newValue; lock.unlock() }
    }
    func putIfAbsent(_ k: String, _ v: V) { lock.lock(); if map[k] == nil { map[k] = v }; lock.unlock() }
}

/** At most a few requests at once: the server is shared. */
actor Gate {
    private var free: Int
    private var waiters: [CheckedContinuation<Void, Never>] = []
    init(_ n: Int) { free = n }
    func enter() async {
        if free > 0 { free -= 1; return }
        await withCheckedContinuation { waiters.append($0) }
    }
    func leave() {
        if waiters.isEmpty { free += 1 } else { waiters.removeFirst().resume() }
    }
}

/** Runs f on every element at once (through the gate) and keeps the order. */
func parallel<T, R: Sendable>(_ xs: [T], _ f: @escaping (T) async -> R) async -> [R] {
    await withTaskGroup(of: (Int, R).self) { g in
        for (i, x) in xs.enumerated() { g.addTask { (i, await f(x)) } }
        var out = [(Int, R)]()
        for await r in g { out.append(r) }
        return out.sorted { $0.0 < $1.0 }.map(\.1)
    }
}

/** The rows of each page: the same ranking as the TV. */
final class Shelves: @unchecked Sendable {
    static let shared = Shelves()

    private var emby: Emby { Emby.shared }
    private let gate = Gate(8)

    /** Item id → why it is suggested ("يشبه Dark و Lost"). */
    let reasons = Locked<String>()
    /** Row key → a title found while loading ("لأن عجبك Dark"). */
    let titles = Locked<String>()
    /** Series id → its first new episode, for "ناطر الجديد": one tap plays what is new. */
    let jumpTo = Locked<BaseItem>()

    private var personal = Personal(taste: nil, marvel: nil, tmdb: nil, mine: [], waiting: [])

    private struct Libs {
        var movies: [String] = []
        var series: [String] = []
        var anime: [String] = []
        var asian: [String] = []
    }
    private let cacheLock = NSLock()
    private var _libs: Libs?
    private var libsCache: Libs? {
        get { cacheLock.lock(); defer { cacheLock.unlock() }; return _libs }
        set { cacheLock.lock(); _libs = newValue; cacheLock.unlock() }
    }

    private func libs() async -> Libs {
        if let l = libsCache { return l }
        // Not kept when it failed: an empty answer here would empty every row until the app restarts.
        guard let views = try? await limited({ try await self.emby.views() }) else { return Libs() }
        func id(_ n: String) -> String? { views.first { $0.title.caseInsensitiveCompare(n) == .orderedSame }?.id }
        let l = Libs(
            movies: [id("Movies"), id("Movies - 4K")].compactMap { $0 },
            series: [id("TV"), id("TV - 4K")].compactMap { $0 },
            anime: [id("TV - Anime")].compactMap { $0 },
            asian: [id("TV - Asian")].compactMap { $0 }
        )
        libsCache = l
        return l
    }

    private var _asianIds: Set<String>?
    private var _asianTask: Task<Set<String>?, Never>?

    /** Provider ids of the Asian library, read once; empty when the server did not answer, and asked again next time. */
    private func asianIds() async -> Set<String> {
        let task: Task<Set<String>?, Never> = cacheLock.withLock {
            if let known = _asianIds { return Task { known } }
            if let running = _asianTask { return running }
            let t = Task { [self] () -> Set<String>? in
                var ids = Set<String>()
                let asian = await libs().asian
                if asian.isEmpty { return nil }
                for lib in asian {
                    guard let xs = try? await limited({ try await self.emby.titles(lib, type: "Series") }) else { return nil }
                    for x in xs { ids.formUnion(Quality.providerIds(x)) }
                }
                return ids
            }
            _asianTask = t
            return t
        }
        let got = await task.value
        cacheLock.withLock { _asianIds = got ?? _asianIds; _asianTask = nil }
        return got ?? []
    }

    /** Asian series have their own row; every other row, and its "عرض الكل", goes through here. */
    func withoutAsian(_ list: [BaseItem]) async -> [BaseItem] {
        // A single new episode says nothing about its country: its series does.
        let parents = Array(Set(list.filter(\.isEpisode).compactMap(\.seriesId)))
        let series = await items(parents)
        var ids = Set<String>()
        if (list + series).contains(where: Quality.mixedSeries) { ids = await asianIds() }
        let out = Set(series.filter { Quality.asianSeries($0, ids) }.map(\.id))
        return list.filter { i in
            if Quality.asianSeries(i, ids) { return false }
            guard i.isEpisode, let s = i.seriesId else { return true }
            return !out.contains(s)
        }
    }

    func asianLibraries() async -> [String] { await libs().asian }

    /** The Asian series kept in the mixed libraries, for the full list. */
    func asianElsewhere() async throws -> [BaseItem] {
        let ids = await asianIds()
        var found: [String] = []
        for lib in await libs().series {
            let xs = try await limited { try await self.emby.titles(lib, type: "Series") }
            found += xs.filter { Quality.asianSeries($0, ids) }.map(\.id)
        }
        let wanted = found
        return try await limited { try await self.emby.byIds(wanted) }
    }

    /** Tries twice: one lost request must not cost a whole row. */
    private func limited<T>(_ f: () async throws -> T) async throws -> T {
        do {
            return try await gated(f)
        } catch {
            // Gone from the server: asking again gives the same answer.
            if let e = error as? EmbyError, e.code == 400 || e.code == 404 { throw error }
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            do {
                return try await gated(f)
            } catch {
                LoadTrace.current?.fail()
                throw error
            }
        }
    }

    private func gated<T>(_ f: () async throws -> T) async throws -> T {
        await gate.enter()
        defer { Task { await gate.leave() } }
        return try await f()
    }

    private func items(_ ids: [String]) async -> [BaseItem] {
        (try? await limited { try await emby.byIds(ids) }) ?? []
    }

    @MainActor
    func specs(_ page: Page) -> [ShelfSpec] {
        personal = UserLists.shared.personal
        switch page {
        case .home: return homeSpecs(forLists: false)
        case .lists: return homeSpecs(forLists: true)
        case .movies: return movieSpecs()
        case .series: return seriesSpecs()
        }
    }

    // ---------------------------------------------------------------- shared helpers

    private func unique(_ xs: [BaseItem]) -> [BaseItem] {
        var seen = Set<String>()
        return Library.dedupe(xs).filter { seen.insert("\($0.title.lowercased())|\($0.productionYear ?? 0)").inserted }
    }

    private static func general(_ i: BaseItem) -> Bool { Quality.passes(i) && Quality.isLatin(i) && !Quality.isKids(i) }

    private func query(_ libs: [String], _ type: String, _ q: [String: Any?], keep: @escaping (BaseItem) -> Bool = Shelves.general) async -> [BaseItem] {
        let lists = await parallel(libs) { lib -> [BaseItem] in
            var p = q
            p["ParentId"] = lib
            p["IncludeItemTypes"] = type
            return (try? await self.limited { try await self.emby.shelfItems(p) }) ?? []
        }
        let kept = unique(lists.flatMap { $0 }).filter(keep)
        let asian = await self.libs().asian
        if libs == asian { return kept }
        return await withoutAsian(kept)
    }

    private func genre(_ libs: [String], _ type: String, _ genres: String, min: Double = 6.5) async -> [BaseItem] {
        await query(libs, type, [
            "Genres": genres, "MinCommunityRating": min, "MinPremiereDate": "1990-01-01",
            "SortBy": "CommunityRating", "SortOrder": "Descending", "Limit": 300,
        ]).sorted { Quality.score($0) > Quality.score($1) }
    }

    static func classicScore(_ i: BaseItem) -> Double {
        let r: Double = i.communityRating ?? 0
        let c: Double = i.criticRating ?? 0
        return r + c / 100
    }

    private func byScore(_ xs: [BaseItem]) -> [BaseItem] { xs.sorted { Quality.score($0) > Quality.score($1) } }

    private var thisYear: Int { Calendar.current.component(.year, from: Date()) }

    private func trendingSpec(_ key: String, _ title: String, _ kind: String) -> ShelfSpec? {
        guard let k = personal.tmdb, !k.isEmpty else { return nil }
        return ShelfSpec(key: key, title: title, ordered: true) { [self] in
            // Before the numbers are given, so none is missing.
            let list = await withoutAsian(await Trending(key: k).week(kind))
            for (i, item) in list.enumerated() { reasons.putIfAbsent(item.id, "رقم \(i + 1) بالترند هالأسبوع") }
            return list
        }
    }

    /** "أفضل أفلام 2023": the year's titles that pass the quality gate, best first. */
    private func bestOfYear(_ type: String, _ year: Int) -> ShelfSpec {
        let movies = type == "Movie"
        return ShelfSpec(key: "\(movies ? "m" : "s"):y\(year)", title: (movies ? "أفضل أفلام " : "أفضل مسلسلات ") + "\(year)") { [self] in
            let l = await libs()
            let month = Calendar.current.component(.month, from: Date())
            let years = year == thisYear && month < 4 ? "\(year - 1),\(year)" : "\(year)"
            return byScore(await query(movies ? l.movies : l.series, type, ["Years": years, "MinCommunityRating": 6.5, "Limit": 400]))
        }
    }

    /** Genre rows in a new order on each visit, with a past year's best after every two of them. */
    private func withYears(_ rows: [ShelfSpec], _ type: String) -> [ShelfSpec] {
        var years = Array((2020...(thisYear - 1)).reversed()).map { bestOfYear(type, $0) }
        var out: [ShelfSpec] = []
        for (i, r) in rows.shuffled().enumerated() {
            out.append(r)
            if i % 2 == 1, !years.isEmpty { out.append(years.removeFirst()) }
        }
        return out + years
    }

    private func discover(_ type: String, _ new: ShelfSpec, _ rest: [ShelfSpec]) -> [ShelfSpec] {
        let movies = type == "Movie"
        let keys = ["mystery", "horror", "scifi"].map { (movies ? "m:" : "s:") + $0 }
        let other = rest.filter { !keys.contains($0.key) }
        let trend = movies ? trendingSpec("m:trend", "ترند الأفلام هالأسبوع", "movie")
                           : trendingSpec("s:trend", "ترند المسلسلات هالأسبوع", "tv")
        func recent(votes: Bool) -> ShelfSpec {
            let label = votes ? "الأكثر تصويتًا" : "الأعلى تقييمًا"
            return ShelfSpec(key: "\(type):recent:\(votes)", title: label + " · آخر 5 سنوات", ordered: true) { [self] in
                let entries = await Catalog.shared.rankingEntries()
                let year = thisYear
                let candidates = entries.filter {
                    $0.year >= year - 4 && $0.year <= year && $0.isSeries != movies &&
                    !$0.anime && !$0.dubbed && ($0.score ?? 0) >= 7 && !($0.isSeries && $0.region == .asian)
                }
                let sorted = candidates.sorted { a, b in
                    let av = a.votes ?? 0, bv = b.votes ?? 0
                    let ar = a.score ?? 0, br = b.score ?? 0
                    if votes { return av == bv ? ar > br : av > bv }
                    return ar == br ? av > bv : ar > br
                }
                let ids = sorted.prefix(160).map(\.id)
                let got = await items(ids)
                let found = Dictionary(got.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
                return await withoutAsian(unique(ids.compactMap { found[$0] }).filter { Quality.allowedPath($0) && Shelves.general($0) })
            }
        }
        let lead: [ShelfSpec?] = [
            rest.first { $0.key == keys[0] }, recent(votes: true),
            rest.first { $0.key == keys[1] }, new,
            rest.first { $0.key == keys[2] }, recent(votes: false),
            trend, bestOfYear(type, thisYear), movies ? nil : asianSpec()
        ]
        return lead.compactMap { $0 } + withYears(other, type)
    }

    private func movieSpecs() -> [ShelfSpec] {
        func g(_ key: String, _ title: String, _ genres: String) -> ShelfSpec {
            ShelfSpec(key: key, title: title, more: MoreLink(title: title, type: "Movie", genres: genres)) { [self] in
                await genre(await libs().movies, "Movie", genres)
            }
        }
        let new = ShelfSpec(key: "m:new", title: "أُضيف حديثاً", ordered: true) { [self] in
            await query(await libs().movies, "Movie", ["SortBy": "DateCreated", "SortOrder": "Descending", "Limit": 200, "MinCommunityRating": 6.5])
        }
        let rest = [
            g("m:action", "أكشن", "Action"),
            g("m:thriller", "إثارة", "Thriller"),
            g("m:horror", "رعب", "Horror"),
            g("m:crime", "جريمة", "Crime"),
            g("m:mystery", "غموض", "Mystery"),
            g("m:scifi", "خيال علمي", "Science Fiction"),
            g("m:drama", "دراما", "Drama"),
            g("m:comedy", "كوميديا", "Comedy"),
            g("m:war", "حرب وتاريخ", "War|History"),
            g("m:adventure", "مغامرة وفانتازيا", "Adventure|Fantasy"),
            ShelfSpec(key: "m:europe", title: "أوروبي مميز") { [self] in
                byScore(await query(await libs().movies, "Movie", [
                    "MinCommunityRating": 7.0, "MinPremiereDate": "1990-01-01",
                    "SortBy": "CommunityRating", "SortOrder": "Descending", "Limit": 1500,
                ], keep: { Quality.passes($0) && Quality.european($0) && !Quality.isKids($0) }))
            },
            ShelfSpec(key: "m:classics", title: "كلاسيكيات") { [self] in
                await query(await libs().movies, "Movie", [
                    "MinCommunityRating": 8.0, "MaxPremiereDate": "1989-12-31",
                    "SortBy": "CommunityRating", "SortOrder": "Descending", "Limit": 200,
                ], keep: { Quality.classic($0) && Quality.isLatin($0) && !Quality.isKids($0) })
                    .sorted { Shelves.classicScore($0) > Shelves.classicScore($1) }
            },
        ]
        return discover("Movie", new, rest)
    }

    // ---------------------------------------------------------------- series

    /** The one row for Asian series: the best of them on the page, and every one of them in "عرض الكل". */
    private func asianSpec() -> ShelfSpec {
        let title = "مسلسلات آسيوية"
        return ShelfSpec(key: "s:asian", title: title, more: MoreLink(title: title, type: "Series", genres: "", asian: true)) { [self] in
            byScore(await query(await libs().asian, "Series", [
                "MinCommunityRating": 6.5, "SortBy": "CommunityRating", "SortOrder": "Descending", "Limit": 300,
            ], keep: { Quality.passes($0) && !Quality.isKids($0) }))
        }
    }

    private func seriesSpecs() -> [ShelfSpec] {
        func g(_ key: String, _ title: String, _ genres: String) -> ShelfSpec {
            ShelfSpec(key: key, title: title, more: MoreLink(title: title, type: "Series", genres: genres)) { [self] in
                await genre(await libs().series, "Series", genres)
            }
        }
        let new = ShelfSpec(key: "s:new", title: "حلقات جديدة", ordered: true) { [self] in
            let lists = await parallel(await libs().series) { lib in
                (try? await self.limited { try await self.emby.latest(parentId: lib, limit: 40) }) ?? []
            }
            return await withoutAsian(unique(lists.flatMap { $0 }).filter { Quality.isLatin($0) && !Quality.isKids($0) && (!$0.isSeries || Quality.passes($0)) })
        }
        let rest = [
            g("s:drama", "دراما", "Drama"),
            g("s:crime", "جريمة", "Crime"),
            g("s:mystery", "غموض", "Mystery"),
            g("s:scifi", "خيال علمي وفانتازيا", "Science Fiction|Sci-Fi & Fantasy|Fantasy"),
            g("s:horror", "رعب وإثارة", "Horror|Thriller|Suspense"),
            g("s:action", "أكشن ومغامرة", "Action|Adventure|Action & Adventure"),
            g("s:comedy", "كوميديا", "Comedy"),
            g("s:war", "حرب وتاريخ", "War|History|War & Politics"),
            ShelfSpec(key: "s:mini", title: "مسلسلات قصيرة") { [self] in
                byScore(await query(await libs().series, "Series", [
                    "MinCommunityRating": 7.3, "MinPremiereDate": "1990-01-01",
                    "SortBy": "CommunityRating", "SortOrder": "Descending", "Limit": 500,
                ], keep: { i in
                    Shelves.general(i) && (i.genreList.contains("Mini-Series") || (i.childCount == 1 && i.status == "Ended"))
                }))
            },
            ShelfSpec(key: "s:anime", title: "أنمي مختار") { [self] in
                byScore(await query(await libs().anime, "Series", [
                    "MinCommunityRating": 8.0, "MinPremiereDate": "1995-01-01",
                    "SortBy": "CommunityRating", "SortOrder": "Descending", "Limit": 300,
                ], keep: { i in Quality.passes(i) && !Quality.isKids(i) && !i.genreList.contains("Sport") }))
            },
        ]
        return discover("Series", new, rest)
    }

    // ---------------------------------------------------------------- home (personal)

    private struct Seen { var ids: Set<String>; var keys: Set<String>; var names: [String: String]; var series: Set<String> = [] }
    private var _seen: Seen?
    private var seenCache: Seen? {
        get { cacheLock.lock(); defer { cacheLock.unlock() }; return _seen }
        set { cacheLock.lock(); _seen = newValue; cacheLock.unlock() }
    }

    private func seen(_ t: Taste) async -> Seen {
        if let s = seenCache { return s }
        let ids = t.allSeen.union(t.because ?? [])
        // Not kept when it failed, so the next row asks again.
        guard let xs = try? await limited({ try await self.emby.byIds(Array(ids)) }) else { return Seen(ids: ids, keys: [], names: [:]) }
        let s = Seen(ids: ids, keys: Set(xs.compactMap(Library.providerKey)),
                     names: Dictionary(xs.map { ($0.id, $0.title) }, uniquingKeysWith: { a, _ in a }),
                     series: Set(xs.filter(\.isSeries).map(\.id)))
        seenCache = s
        return s
    }

    private func fresh(_ i: BaseItem, _ s: Seen) -> Bool {
        if s.ids.contains(i.id) { return false }
        if let k = Library.providerKey(i), s.keys.contains(k) { return false }
        if i.played || (i.userData?.playedPercentage ?? 0) > 0 || i.positionTicks > 0 { return false }
        return Quality.allowedPath(i) && !Quality.isKids(i)
    }

    /** Hand-picked titles, then what Emby finds "more like" the user's favourites; several pointing to one ranks it higher. */
    private func tasteRow(_ row: TasteRow, _ t: Taste) async -> [BaseItem] {
        let s = await seen(t)
        async let picks = items(row.picks ?? [])
        let seeds = row.seeds ?? []
        let similar = await parallel(seeds) { id in (try? await self.limited { try await self.emby.similar(id) }) ?? [] }
        var weight: [String: Double] = [:]
        var best: [String: BaseItem] = [:]
        var order: [String] = []
        var from: [String: [String: Double]] = [:]
        func add(_ i: BaseItem, _ w: Double, _ seed: String? = nil) {
            let k = Library.dedupeKey(i)
            if let cur = best[k] {
                if Library.is4K(cur) && !Library.is4K(i) { best[k] = i }
            } else {
                best[k] = i
                order.append(k)
            }
            weight[k, default: 0] += w
            if let seed { from[k, default: [:]][seed, default: 0] += w }
        }
        for i in await picks { add(i, 2.4) }
        let genres = row.genres ?? []
        for (seed, list) in zip(seeds, similar) {
            for (pos, i) in list.enumerated() where genres.isEmpty || i.genreList.contains(where: { genres.contains($0) }) {
                add(i, 1.0 / (1 + Double(pos) / 6), seed)
            }
        }
        let asian = row.asian ?? false
        let western = Set(await withoutAsian(Array(best.values)).map(\.id))
        let ranked = order
            .compactMap { k -> (String, BaseItem)? in best[k].map { (k, $0) } }
            .filter { western.contains($0.1.id) && fresh($0.1, s) && Quality.passes($0.1) && (asian || Quality.isLatin($0.1) || Quality.asianPath($0.1)) }
            .map { pair -> (String, BaseItem, Double) in
                let w: Double = weight[pair.0] ?? 0
                return (pair.0, pair.1, w + 0.35 * Quality.score(pair.1))
            }
            .sorted { $0.2 > $1.2 }
            .map { ($0.0, $0.1) }
        for (k, i) in ranked {
            let names = (from[k] ?? [:]).sorted { $0.value > $1.value }.compactMap { s.names[$0.key] }.prefix(2)
            reasons.putIfAbsent(i.id, names.isEmpty ? "اخترته لك" : "يشبه " + names.joined(separator: " و "))
        }
        return ranked.map(\.1)
    }

    /** Keep the original order, including entries already marked as watched. */
    private func watchList(_ w: WatchList) async -> [BaseItem] {
        let entries = w.items ?? []
        var ids: [String] = []
        for e in entries where !ids.contains(e.id) { ids.append(e.id) }
        let found = Dictionary(await items(ids).map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        var seasonal: [String] = []
        for e in entries where e.season != nil && !seasonal.contains(e.id) { seasonal.append(e.id) }
        let seasonLists = await parallel(seasonal) { id in (try? await self.limited { try await self.emby.seasons(id) }) ?? [] }
        let seasons = Dictionary(zip(seasonal, seasonLists).map { ($0, $1) }, uniquingKeysWith: { a, _ in a })
        let labels = ["", "لازم", "إذا عندك وقت", "مو لازم بس مؤثر", "مو لازم بس حلو", "مو لازم"]
        var out: [BaseItem] = []
        var shown = Set<String>()
        for e in entries {
            guard let i = found[e.id], !shown.contains(e.id) else { continue }
            let finished: Bool
            if e.done == true { finished = true }
            else if let n = e.season { finished = seasons[e.id]?.first(where: { $0.indexNumber == n })?.played ?? false }
            else { finished = i.played }
            shown.insert(e.id)
            out.append(i)
            let p = e.prio ?? 5
            let parts = [p >= 0 && p < labels.count ? labels[p] : "", e.season.map { "الموسم \($0)" } ?? "", e.note ?? ""]
            reasons[i.id] = ((finished ? ["✓ شفته"] : []) + parts).filter { !$0.isEmpty }.joined(separator: "  ·  ")
        }
        return out
    }

    /** "ناطر الجديد": only the series that got something new since the user caught up. */
    func waitingNews(_ waiting: [Waiting]) async -> [BaseItem] {
        let news = await parallel(waiting) { w in (w.id, await UserLists.news(w)) }.filter { $0.1 != nil }
        if news.isEmpty { return [] }
        let found = Dictionary(await items(news.map(\.0)).map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        return news.compactMap { pair -> BaseItem? in
            let (id, n) = pair
            guard let i = found[id], let n else { return nil }
            reasons[id] = n.label
            jumpTo[id] = n.first
            return i
        }
    }

    private func homeSpecs(forLists: Bool) -> [ShelfSpec] {
        let t = personal.taste
        var personalRows: [String: ShelfSpec] = [:]
        var personalOrder: [String] = []
        if let t {
            for r in t.rows ?? [] {
                let key = "h:\(r.key)"
                personalRows[key] = ShelfSpec(key: key, title: r.title) { [self] in await tasteRow(r, t) }
                personalOrder.append(key)
            }
        }
        var because: ShelfSpec?
        if let t, let list = t.because, !list.isEmpty {
            let day = Calendar.current.ordinality(of: .day, in: .year, for: Date()) ?? 0
            because = ShelfSpec(key: "h:because", title: "لأنك تحب") { [self] in
                let known = await seen(t)
                let shows = list.filter { known.series.contains($0) }
                guard !shows.isEmpty else { return [] }
                let seed = shows[day % shows.count]
                if let n = known.names[seed] { titles["h:because"] = "لأنك تحب \(n)" }
                return await tasteRow(TasteRow(key: "because", title: "", seeds: [seed]), t).filter(\.isSeries)
            }
        }
        let fresh = ShelfSpec(key: "h:fresh", title: "جديد ويستاهل") { [self] in
            let l = await libs()
            let since = ISO8601DateFormatter().string(from: Date().addingTimeInterval(-365 * 86400)).prefix(10)
            let q: [String: Any?] = ["MinPremiereDate": String(since), "MinCommunityRating": 7.0, "Limit": 200]
            async let m = query(l.movies, "Movie", q)
            async let s = query(l.series, "Series", q)
            return byScore(await m + s)
        }
        let picks = ShelfSpec(key: "h:picks", title: "مختارات") { [self] in
            var history = Seen(ids: [], keys: [], names: [:])
            if let t { history = await seen(t) }
            let l = await libs()
            let q: [String: Any?] = [
                "MinCommunityRating": 8.0, "MinPremiereDate": "1990-01-01",
                "SortBy": "CommunityRating", "SortOrder": "Descending", "Limit": 150,
            ]
            async let m = query(l.movies, "Movie", q)
            async let s = query(l.series, "Series", q)
            let candidates = await m + s
            return candidates.filter { self.fresh($0, history) }.shuffled()
        }
        let faded = (t?.faded).flatMap { ids in
            ids.isEmpty ? nil : ShelfSpec(key: "h:faded", title: "عجبتك وما كمّلتها") { [self] in await items(ids).filter { !$0.played } }
        }
        if !forLists {
            let rows: [ShelfSpec?] = [trendingSpec("h:trend", "ترند المسلسلات", "tv"), because, fresh, picks]
            return rows.compactMap { $0 }
        }
        let marvel = personal.marvel.map { w in
            ShelfSpec(key: "h:marvel", title: "قائمة مارفل", ordered: true) { [self] in await watchList(w) }
        }
        var archive = bestOfYear(Bool.random() ? "Movie" : "Series", Int.random(in: 2020...(thisYear - 1)))
        archive.title = "من الأرشيف · " + archive.title
        let extras: [ShelfSpec?] = [archive, faded]
        return [marvel].compactMap { $0 } + personalOrder.compactMap { personalRows[$0] } + extras.compactMap { $0 }
    }
}
