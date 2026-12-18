import Foundation

/**
 * What people watch this week, from TMDB, kept to what this server has. The key comes from the user's
 * Emby record. TMDB gets a plain session with none of the Emby headers.
 */
struct Trending {
    let key: String

    private struct Page: Decodable { var results: [Hit] }
    private struct Hit: Decodable { var id: Int; var media_type: String? }

    private static let http = URLSession(configuration: .ephemeral)

    /** kind: "all", "movie" or "tv". Titles in TMDB's order, each once (1080p copy preferred). */
    func week(_ kind: String, pages: Int = 3) async -> [BaseItem] {
        var hits: [Hit] = []
        for p in 1...pages { hits += await fetch(kind, p) }
        var wanted: [(type: String, id: String)] = []
        var seen = Set<String>()
        for h in hits {
            let mt = h.media_type ?? (kind == "tv" ? "tv" : "movie")
            let type = mt == "movie" ? "Movie" : (mt == "tv" ? "Series" : nil)
            guard let type else { continue }
            if seen.insert(type + "|\(h.id)").inserted { wanted.append((type, "\(h.id)")) }
        }
        let ids = Array(Set(wanted.map(\.id)))
        var found: [BaseItem] = []
        for chunk in stride(from: 0, to: ids.count, by: 40).map({ Array(ids[$0..<min($0 + 40, ids.count)]) }) {
            let q: [String: Any?] = [
                "AnyProviderIdEquals": chunk.map { "tmdb.\($0)" }.joined(separator: ","),
                "IncludeItemTypes": "Movie,Series",
            ]
            if let xs = try? await Emby.shared.shelfItems(q) { found += xs } else { LoadTrace.current?.fail() }
        }
        let byKey = Dictionary(grouping: Library.dedupe(found.filter(Quality.allowedPath))) { "\($0.kind)|\($0.provider("Tmdb") ?? "")" }
        return wanted.compactMap { byKey["\($0.type)|\($0.id)"]?.first }
    }

    private func fetch(_ kind: String, _ page: Int) async -> [Hit] {
        // A v4 read token is a long JWT; a v3 key is short and goes in the query.
        let bearer = key.count > 60
        var s = "https://api.themoviedb.org/3/trending/\(kind)/week?page=\(page)"
        if !bearer { s += "&api_key=\(key)" }
        guard let url = URL(string: s) else { return [] }
        var r = URLRequest(url: url)
        r.timeoutInterval = 20
        if bearer { r.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization") }
        guard let (data, resp) = try? await Trending.http.data(for: r),
              (resp as? HTTPURLResponse)?.statusCode == 200,
              let p = try? JSONDecoder().decode(Page.self, from: data) else {
            LoadTrace.current?.fail()
            return []
        }
        return p.results
    }
}
