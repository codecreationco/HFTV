import Foundation
import Combine

/** Where a title comes from. Anime is a kind of its own, so it has no place here. */
enum Region: Int, Codable, CaseIterable, Identifiable {
    case foreign, arabic, asian, hindi, turkish
    var id: Int { rawValue }
    var name: String { ["أجنبي", "عربي", "آسيوي", "هندي", "تركي"][rawValue] }
}

enum TitleKind: Int, CaseIterable, Identifiable {
    case movie, series, anime
    var id: Int { rawValue }
    var name: String { ["فلم", "مسلسل", "أنمي"][rawValue] }
}

/** One movie or series of the library, as small as searching needs it. */
struct CatalogEntry: Codable, Identifiable {
    var id: String
    var name: String
    var original: String?
    var isSeries: Bool
    var anime: Bool
    var region: Region
    /** Bit n is set when the title is of Genres.all[n]. */
    var genres: UInt32
    var year: Int
    /** The title's provider key ("tmdb:…") where it has one; copies of a title share it. */
    var key: String?
    var fourK: Bool
    var dubbed: Bool
    /** 0 is the newest on the server. */
    var recency: Int
    /** Our rating; nil when too few people rated the title. */
    var score: Double?
    var imdb: Double?
    var votes: Int?
    var critic: Int?

    var kind: TitleKind { anime ? .anime : (isSeries ? .series : .movie) }
    /** Movies and series are numbered apart on TMDB, so the type is part of a title's identity. */
    var group: String { (isSeries ? "s|" : "m|") + (key ?? "\(name)|\(year)") }
}

/** The server names genres in several languages and spellings; these are the ones the app shows. */
enum Genres {
    static let all: [(name: String, words: [String])] = [
        ("دراما", ["Drama", "دراما"]),
        ("كوميديا", ["Comedy", "كوميديا", "كوميدي", "喜剧"]),
        ("أكشن", ["Action", "Action & Adventure", "Action/Adventure", "Martial Arts", "حركة", "فعل", "حركة ومغامرة"]),
        ("مغامرة", ["Adventure", "Action & Adventure", "Action/Adventure", "مغامرة", "حركة ومغامرة"]),
        ("إثارة", ["Thriller", "Suspense", "إثارة", "قصة مثيرة", "تشويق وإثارة"]),
        ("رعب", ["Horror", "رعب"]),
        ("غموض", ["Mystery", "Misterio", "غموض"]),
        ("جريمة", ["Crime", "Film-Noir", "جريمة"]),
        ("خيال علمي", ["Science Fiction", "Sci-Fi", "Sci-Fi & Fantasy", "خيال علمي", "خيال علمي وفانتازيا"]),
        ("فانتازيا", ["Fantasy", "Sci-Fi & Fantasy", "فانتازيا", "خيال علمي وفانتازيا"]),
        ("رومانسي", ["Romance", "رومانسي", "رومنسية"]),
        ("تاريخي", ["History", "تاريخ", "تاريخي"]),
        ("حرب", ["War", "War & Politics", "حرب", "حرب وسياسة"]),
        ("سيرة ذاتية", ["Biography", "سيرة ذاتية"]),
        ("رسوم متحركة", ["Animation", "Anime", "رسوم متحركة", "صور متحركة", "动画"]),
        ("عائلي", ["Family", "عائلي", "للعائلة"]),
        ("أطفال", ["Children", "أطفال"]),
        ("مسلسل قصير", ["Mini-Series"]),
        ("وثائقي", ["Documentary", "وثائقي"]),
        ("رياضة", ["Sport"]),
        ("موسيقى", ["Music", "Musical", "موسيقى"]),
        ("ويسترن", ["Western", "غربي"]),
        ("واقع ومسابقات", ["Reality", "Reality-TV", "Game Show", "تلفزيون الحقيقة", "واقع"]),
        ("برامج حوارية", ["Talk Show", "Talk", "News", "حوار", "عرض ناطق"]),
        ("طبخ وسفر", ["Food", "Travel", "Home and Garden"]),
    ]

    static let bits: [String: UInt32] = {
        var m: [String: UInt32] = [:]
        for (n, g) in all.enumerated() { for w in g.words { m[w, default: 0] |= UInt32(1) << UInt32(n) } }
        return m
    }()

    static func mask(_ names: [String]) -> UInt32 { names.reduce(0) { $0 | (bits[$1] ?? 0) } }
}

/**
 * Our rating. IMDb's average is only as good as the number of people behind it, so every title starts at
 * the average of its own kind and moves to its IMDb rating as votes come in. How many votes that takes
 * depends on the kind: an Arabic series never gets the votes of a Hollywood movie. Critics, where the
 * server has them, weigh one fifth.
 */
enum Rating {
    enum Group { case foreign, documentary, arabic, asian, hindi, turkish, anime }

    static let fewestVotes = 20

    /** Set from the real vote counts of the library (December 2026): votes needed, average of movies, of series. */
    private static func scale(_ g: Group) -> (votes: Double, movie: Double, series: Double) {
        switch g {
        case .foreign: return (5000, 6.2, 7.0)
        case .documentary: return (1500, 6.9, 7.1)
        case .arabic: return (300, 5.9, 6.8)
        case .asian: return (700, 6.5, 7.1)
        case .hindi: return (3000, 6.3, 6.8)
        case .turkish: return (500, 6.1, 6.1)
        case .anime: return (500, 6.75, 6.75)
        }
    }

    static func score(imdb: Double, votes: Int, critic: Int?, group: Group, isSeries: Bool) -> Double? {
        guard votes >= fewestVotes else { return nil }
        let s = scale(group)
        let v = Double(votes)
        let weighted = (imdb * v + (isSeries ? s.series : s.movie) * s.votes) / (v + s.votes)
        guard let critic, group != .arabic else { return weighted }
        return 0.8 * weighted + 0.2 * Double(critic) / 10
    }
}

/**
 * The whole library as a light list on the phone, with our rating: custom search runs on it, so any mix of
 * choices answers at once. Read again from the server once a day; IMDb's public ratings once a week.
 */
@MainActor
final class Catalog: ObservableObject {
    static let shared = Catalog()

    enum State: Equatable { case empty, loading, ready, failed }

    @Published private(set) var state: State = .empty
    private(set) var entries: [CatalogEntry] = []
    private var index: [String: Int] = [:]
    private var working = false

    func entry(_ id: String) -> CatalogEntry? { index[id].map { entries[$0] } }
    /// Only the two IMDb rows need the full index. Other shelves can appear immediately.
    func rankingEntries() async -> [CatalogEntry] {
        if entries.isEmpty && !working { await prepare() }
        if entries.isEmpty && working {
            for await phase in $state.values {
                if phase == .ready || phase == .failed || Task.isCancelled { break }
            }
        }
        return entries
    }

    /** Loads what is saved, then refreshes it when it is old. Safe to call often. */
    func prepare(background: Bool = false) async {
        guard !working, let user = Emby.shared.session?.userId else { return }
        working = true
        defer { working = false }
        if entries.isEmpty {
            state = .loading
            if let saved = await CatalogBuilder.load(user: user) { show(saved.entries) }
        }
        guard entries.isEmpty || CatalogBuilder.isOld(user: user) else { return }
        // Read local ratings during the launch animation. Let active rows get the network first.
        if background {
            try? await Task.sleep(for: .seconds(4))
            guard Emby.shared.session?.userId == user, !Task.isCancelled else {
                if entries.isEmpty { state = .failed }
                return
            }
        }
        if entries.isEmpty { state = .loading }
        do {
            let fresh = try await CatalogBuilder.build(user: user)
            if Emby.shared.session?.userId == user { show(fresh) }
            else if entries.isEmpty { state = .failed }
        } catch {
            if entries.isEmpty { state = .failed }
        }
    }

    private func show(_ e: [CatalogEntry]) {
        entries = e
        index = Dictionary(e.enumerated().map { ($0.element.id, $0.offset) }, uniquingKeysWith: { a, _ in a })
        state = .ready
    }
}

/** Reads the library and IMDb's file and puts them together, away from the main thread. */
enum CatalogBuilder {

    struct Saved: Codable {
        var version: Int
        var user: String
        var entries: [CatalogEntry]
    }

    /** Raised when entries are made differently, so saved lists are made again. */
    private static let version = 1
    private static let day: TimeInterval = 86_400

    private static func file(_ name: String) -> URL {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent(name)
    }
    private static var listFile: URL { file("catalog.json") }
    private static var imdbFile: URL { file("imdb-ratings.tsv.gz") }

    private static func age(_ f: URL) -> TimeInterval {
        guard let d = (try? FileManager.default.attributesOfItem(atPath: f.path))?[.modificationDate] as? Date else { return .infinity }
        return Date().timeIntervalSince(d)
    }

    static func isOld(user: String) -> Bool {
        age(listFile) > day || age(imdbFile) == .infinity
            || UserDefaults.standard.string(forKey: "catalogFor") != "\(version):\(user)"
    }

    static func load(user: String) async -> Saved? {
        await Task.detached(priority: .userInitiated) { () -> Saved? in
            guard let d = try? Data(contentsOf: listFile), let s = try? JSONDecoder().decode(Saved.self, from: d),
                  s.version == version, s.user == user else { return nil }
            return s
        }.value
    }

    static func build(user: String) async throws -> [CatalogEntry] {
        try await Task.detached(priority: .utility) { () async throws -> [CatalogEntry] in
            // Without IMDb's file titles are still found, only without a rating; it is asked for again next time.
            if age(imdbFile) > 7 * day { try? await downloadImdb() }
            var raw: [Raw] = []
            var seen = Set<String>()
            let page = 5000
            var start = 0
            while true {
                let data = try await Emby.shared.catalogPage(start: start, limit: page)
                let items = ((try JSONSerialization.jsonObject(with: data)) as? [String: Any])?["Items"] as? [[String: Any]] ?? []
                for i in items { if let r = Raw(i, recency: raw.count), seen.insert(r.entry.id).inserted { raw.append(r) } }
                start += page
                if items.count < page { break }
            }
            if raw.isEmpty { throw EmbyError(code: 0, message: "ما وصلت المكتبة") }
            shareRegions(&raw)
            let ratings = imdbRatings(for: Set(raw.compactMap(\.imdbId)))
            let entries = raw.map { r -> CatalogEntry in
                var e = r.entry
                if let n = r.imdbId, let (avg, votes) = ratings[n] {
                    e.imdb = avg
                    e.votes = votes
                    e.score = Rating.score(imdb: avg, votes: votes, critic: e.critic, group: r.ratingGroup, isSeries: e.isSeries)
                }
                return e
            }
            let saved = try JSONEncoder().encode(Saved(version: version, user: user, entries: entries))
            try saved.write(to: listFile, options: .atomic)
            UserDefaults.standard.set("\(version):\(user)", forKey: "catalogFor")
            return entries
        }.value
    }

    // ---------------------------------------------------------------- one item of the server

    private struct Raw {
        var entry: CatalogEntry
        var imdbId: Int?
        var documentary: Bool

        var ratingGroup: Rating.Group {
            if entry.anime { return .anime }
            switch entry.region {
            case .arabic: return .arabic
            case .asian: return .asian
            case .hindi: return .hindi
            case .turkish: return .turkish
            case .foreign: return documentary ? .documentary : .foreign
            }
        }

        init?(_ i: [String: Any], recency: Int) {
            guard let id = i["Id"] as? String, let type = i["Type"] as? String else { return nil }
            let path = (i["Path"] as? String ?? "").lowercased()
            func has(_ s: String) -> Bool { path.contains(s) }
            let genres = i["Genres"] as? [String] ?? []
            var ids: [String: String] = [:]
            for (k, v) in i["ProviderIds"] as? [String: Any] ?? [:] { if let s = v as? String, !s.isEmpty { ids[k.lowercased()] = s } }
            let isSeries = type == "Series"
            let dubbed = has("dubbed") || has("مدبلج")
            let region: Region
            if has("/aakt/arabic") || has("/ramadan") || dubbed { region = .arabic }
            else if has("movies_hindi") { region = .hindi }
            else if has("/turkish") { region = .turkish }
            else {
                let from = Raw.region(of: i["ProductionLocations"] as? [String] ?? [])
                region = has("/aakt/asian") || has("movies_asian") ? (from == .hindi ? .hindi : .asian) : (from ?? .foreign)
            }
            let key: String? = ids["tmdb"].map { "tmdb:" + $0 } ?? ids["imdb"].map { "imdb:" + $0 } ?? ids["tvdb"].map { "tvdb:" + $0 }
            let anime = has("/anime/") || (genres.contains("Anime") && !dubbed)
            let critic = (i["CriticRating"] as? NSNumber)?.intValue
            entry = CatalogEntry(
                id: id, name: i["Name"] as? String ?? "", original: i["OriginalTitle"] as? String, isSeries: isSeries,
                anime: anime, region: region, genres: Genres.mask(genres),
                year: i["ProductionYear"] as? Int ?? 0,
                key: key, fourK: has("_4k/") || has("2160p"), dubbed: dubbed, recency: recency,
                score: nil, imdb: nil, votes: nil, critic: critic
            )
            // Some ids come as "Tt123" or "./tt123".
            if let s = ids["imdb"]?.lowercased(), let r = s.range(of: "tt") { imdbId = Int(s[r.upperBound...].prefix { $0.isASCII && $0.isNumber }) }
            documentary = ["s_documentary/", "s_reality/", "/stand-up_comedy/", "s_sports/"].contains { path.contains($0) }
        }

        private static let places: [(Region, Set<String>)] = [
            (.asian, ["Japan", "South Korea", "China", "Hong Kong", "Taiwan", "Thailand", "Indonesia", "Philippines", "Singapore", "Malaysia", "Vietnam"]),
            (.hindi, ["India"]),
            (.turkish, ["Turkey"]),
            (.arabic, ["Egypt", "مصر", "Kuwait", "الكويت", "Saudi Arabia", "المملكة العربية السعودية", "Lebanon", "لبنان", "Syrian Arab Republic",
                       "سوريا", "United Arab Emirates", "الإمارات العربية المتحدة", "Qatar", "Morocco", "Tunisia", "Jordan", "Algeria", "Iraq",
                       "Palestinian Territory"]),
        ]

        /** Only when every country listed is of one region: many American movies are also "from" Japan or the Emirates. */
        private static func region(of countries: [String]) -> Region? {
            guard !countries.isEmpty else { return nil }
            return places.first { p in countries.allSatisfy { p.1.contains($0) } }?.0
        }
    }

    /** The 4K libraries mix every region: a 4K copy takes its region from the title's other copy. */
    private static func shareRegions(_ raw: inout [Raw]) {
        var known: [String: (Region, Bool)] = [:]
        for r in raw where !r.entry.fourK && !r.entry.dubbed && r.entry.key != nil { known[r.entry.group] = (r.entry.region, r.entry.anime) }
        for n in raw.indices where raw[n].entry.fourK {
            if let (region, anime) = known[raw[n].entry.group] {
                raw[n].entry.region = region
                raw[n].entry.anime = anime
            }
        }
    }

    // ---------------------------------------------------------------- IMDb

    /** IMDb's own file for personal use, asked for with a session that knows nothing of our server. */
    private static func downloadImdb() async throws {
        let session = URLSession(configuration: .ephemeral)
        defer { session.finishTasksAndInvalidate() }
        let (tmp, resp) = try await session.download(from: URL(string: "https://datasets.imdbws.com/title.ratings.tsv.gz")!)
        guard (resp as? HTTPURLResponse)?.statusCode == 200 else { throw EmbyError(code: 0, message: "IMDb") }
        try? FileManager.default.removeItem(at: imdbFile)
        try FileManager.default.moveItem(at: tmp, to: imdbFile)
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: imdbFile.path)
    }

    /** Average and votes of the wanted titles, from lines such as "tt0000001⇥5.7⇥2247". */
    private static func imdbRatings(for wanted: Set<Int>) -> [Int: (Double, Int)] {
        guard let packed = try? Data(contentsOf: imdbFile), let text = unpack(packed) else {
            // A broken file is no use next time either.
            try? FileManager.default.removeItem(at: imdbFile)
            return [:]
        }
        var out: [Int: (Double, Int)] = [:]
        out.reserveCapacity(wanted.count)
        text.withUnsafeBytes { (buf: UnsafeRawBufferPointer) in
            var i = 0
            let n = buf.count
            let tab: UInt8 = 9, newline: UInt8 = 10, dot: UInt8 = 46
            func number(_ end: UInt8) -> Int {
                var v = 0
                while i < n, buf[i] != end {
                    let d = buf[i]
                    if d >= 48 && d <= 57 { v = v * 10 + Int(d - 48) }
                    i += 1
                }
                i += 1
                return v
            }
            while i < n, buf[i] != newline { i += 1 }   // the header
            i += 1
            while i < n {
                let id = number(tab)
                // "5.7" → 57; a rating without a decimal would be "10".
                var tenths = 0
                var decimal = false
                while i < n, buf[i] != tab {
                    let d = buf[i]
                    if d == dot { decimal = true } else if d >= 48 && d <= 57 { tenths = tenths * 10 + Int(d - 48) }
                    i += 1
                }
                i += 1
                if !decimal { tenths *= 10 }
                let votes = number(newline)
                if wanted.contains(id) { out[id] = (Double(tenths) / 10, votes) }
            }
        }
        return out
    }

    /** gzip → text. The system unpacks the stream itself, without gzip's 10-byte header and 8-byte trailer. */
    private static func unpack(_ d: Data) -> Data? {
        let b = [UInt8](d.prefix(10))
        guard b.count == 10, d.count > 18 else { return nil }
        // Already unpacked on the way here.
        if b[0] != 0x1f || b[1] != 0x8b { return b[0] == 0x74 ? d : nil }
        guard b[3] == 0 else { return nil }
        let body = d.subdata(in: (d.startIndex + 10)..<(d.endIndex - 8))
        return try? (body as NSData).decompressed(using: .zlib) as Data
    }
}

/** What the user asks for. Several choices in one part mean any of them; the parts are asked for together. */
struct SearchFilter: Equatable {
    enum Order: Int, CaseIterable, Identifiable {
        case rating, newest, added
        var id: Int { rawValue }
        var name: String { ["الأعلى تقييم", "الأحدث إنتاج", "المضاف جديد"][rawValue] }
    }

    var kinds: Set<TitleKind> = []
    var regions: Set<Region> = []
    var genres: UInt32 = 0
    var years: Set<Int> = []
    var low: Double = 0
    var high: Double = 10
    /** With a rating range: also the titles too few people rated. */
    var unrated = false
    var order: Order = .rating

    var ranged: Bool { low > 0 || high < 10 }

    /** How many parts are in use. */
    var count: Int {
        (kinds.isEmpty ? 0 : 1) + (regions.isEmpty ? 0 : 1) + (genres == 0 ? 0 : 1) + (years.isEmpty ? 0 : 1) + (ranged ? 1 : 0)
    }

    func matches(_ e: CatalogEntry) -> Bool {
        if !kinds.isEmpty && !kinds.contains(e.kind) { return false }
        // Anime has no region: it comes when asked for by kind, not under "Asian".
        if !regions.isEmpty && !(e.anime ? kinds.contains(.anime) : regions.contains(e.region)) { return false }
        if genres != 0 && genres & e.genres == 0 { return false }
        if !years.isEmpty && !years.contains(e.year) { return false }
        if ranged {
            guard let s = e.score else { return unrated }
            let shown = (s * 10).rounded() / 10
            if shown < low || shown > high { return false }
        }
        return true
    }

    /** One entry per title, in the order asked for. watched: title key → the copy the user watches. */
    func run(_ all: [CatalogEntry], text: String, watched: [String: String]) -> [CatalogEntry] {
        let words = Self.plain(text).split(separator: " ").map(String.init)
        func rank(_ e: CatalogEntry) -> Int {
            if let k = e.key, let w = watched[k] { if w == e.id { return 0 } }
            return 1 + (e.fourK ? 1 : 0) + (e.dubbed ? 2 : 0)
        }
        var best: [String: CatalogEntry] = [:]
        for e in all where matches(e) {
            if !words.isEmpty {
                let name = Self.plain(e.name + " " + (e.original ?? ""))
                if !words.allSatisfy({ name.contains($0) }) { continue }
            }
            if let cur = best[e.group], rank(cur) <= rank(e) { continue }
            best[e.group] = e
        }
        func byRating(_ a: CatalogEntry, _ b: CatalogEntry) -> Bool {
            let x = a.score ?? -1, y = b.score ?? -1
            return x == y ? a.recency < b.recency : x > y
        }
        switch order {
        case .rating: return best.values.sorted(by: byRating)
        case .newest: return best.values.sorted { $0.year == $1.year ? byRating($0, $1) : $0.year > $1.year }
        case .added: return best.values.sorted { $0.recency < $1.recency }
        }
    }

    /** Case, accents and the Arabic letters people mix up do not matter. */
    static func plain(_ s: String) -> String {
        var t = s.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: Locale(identifier: "en"))
        for (a, b) in [("أ", "ا"), ("إ", "ا"), ("آ", "ا"), ("ى", "ي"), ("ة", "ه")] { t = t.replacingOccurrences(of: a, with: b) }
        return t
    }
}

/** "2.2M", "500K", "850" */
func votesLabel(_ n: Int) -> String {
    if n >= 1_000_000 { return String(format: "%.1fM", Double(n) / 1_000_000) }
    if n >= 1_000 { return "\(n / 1_000)K" }
    return "\(n)"
}

/** The rating shown on a title: ours when the title is in the list on the phone, the server's until then. */
@MainActor
func shownRating(_ i: BaseItem) -> String? {
    let id = i.isEpisode ? (i.seriesId ?? i.id) : i.id
    if let e = Catalog.shared.entry(id) { return e.score.map { String(format: "★ %.1f", $0) } }
    guard let r = i.communityRating, r > 0 else { return nil }
    return String(format: "★ %.1f", r)
}
